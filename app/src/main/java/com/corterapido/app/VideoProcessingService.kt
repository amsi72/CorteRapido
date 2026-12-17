package com.corterapido.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

class VideoProcessingService : Service() {

    companion object {
        const val ACTION_TRIM = "com.corterapido.app.ACTION_TRIM"
        const val ACTION_CROP = "com.corterapido.app.ACTION_CROP"
        const val ACTION_MERGE = "com.corterapido.app.ACTION_MERGE"
        const val ACTION_SILENCE = "com.corterapido.app.ACTION_SILENCE"
        const val ACTION_SPLIT = "com.corterapido.app.ACTION_SPLIT"

        const val EXTRA_URI = "extra_uri"
        const val EXTRA_URIS = "extra_uris"
        const val EXTRA_START_MS = "extra_start_ms"
        const val EXTRA_END_MS = "extra_end_ms"
        const val EXTRA_CROP_PRESET = "extra_crop_preset"
        const val EXTRA_CROP_LEFT = "extra_crop_left"
        const val EXTRA_CROP_RIGHT = "extra_crop_right"
        const val EXTRA_CROP_TOP = "extra_crop_top"
        const val EXTRA_CROP_BOTTOM = "extra_crop_bottom"
        const val EXTRA_SPLIT_SECONDS = "extra_split_seconds"

        private const val CHANNEL_ID = "corte_rapido_processing"
        private const val NOTIF_ID = 7201

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var lastStatus: String = ""
            private set

        private val listeners = mutableSetOf<(String, Boolean, String?) -> Unit>()

        fun addListener(listener: (status: String, finished: Boolean, savedPath: String?) -> Unit) {
            synchronized(listeners) { listeners.add(listener) }
        }

        fun removeListener(listener: (status: String, finished: Boolean, savedPath: String?) -> Unit) {
            synchronized(listeners) { listeners.remove(listener) }
        }

        private fun notifyListeners(status: String, finished: Boolean = false, savedPath: String? = null) {
            lastStatus = status
            val copy = synchronized(listeners) { listeners.toList() }
            copy.forEach { it(status, finished, savedPath) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cpuWakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val initialNotif = buildNotification(getString(R.string.notif_processing_title), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, initialNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        } else {
            startForeground(NOTIF_ID, initialNotif)
        }

        acquireCpuWakeLock()
        isRunning = true

        serviceScope.launch {
            try {
                when (intent.action) {
                    ACTION_TRIM -> runTrim(intent)
                    ACTION_CROP -> runCrop(intent)
                    ACTION_MERGE -> runMerge(intent)
                    ACTION_SILENCE -> runSilence(intent)
                    ACTION_SPLIT -> runSplit(intent)
                }
            } finally {
                isRunning = false
                releaseCpuWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    private suspend fun runTrim(intent: Intent) {
        val uri = Uri.parse(intent.getStringExtra(EXTRA_URI) ?: return)
        val startMs = intent.getLongExtra(EXTRA_START_MS, 0L)
        val endMs = intent.getLongExtra(EXTRA_END_MS, 0L)
        val fileName = "corte_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)

        notifyListeners(getString(R.string.status_trimming))
        val trimmer = VideoTrimmer(this)
        val result = trimmer.trim(uri, startMs, endMs, workFile.absolutePath, null) { progress ->
            val msg = getString(R.string.status_trim_progress, progress)
            updateNotification(msg, progress)
            notifyListeners(msg)
        }
        val finalResult = result.fold(
            onSuccess = { StorageHelper.finalizeFile(this, workFile, fileName) },
            onFailure = { Result.failure(it) }
        )
        finalResult.onSuccess { saved ->
            notifyListeners(getString(R.string.status_trim_done, saved), true, saved)
        }.onFailure { err ->
            notifyListeners(getString(R.string.status_failed, err.localizedMessage ?: err.toString()), true, null)
        }
    }

    private suspend fun runCrop(intent: Intent) {
        val uri = Uri.parse(intent.getStringExtra(EXTRA_URI) ?: return)
        val presetIdx = intent.getIntExtra(EXTRA_CROP_PRESET, 0)
        val crop = CropConfig(
            preset = CropPreset.entries.getOrElse(presetIdx) { CropPreset.FREE },
            leftPercent = intent.getFloatExtra(EXTRA_CROP_LEFT, 0f),
            rightPercent = intent.getFloatExtra(EXTRA_CROP_RIGHT, 100f),
            topPercent = intent.getFloatExtra(EXTRA_CROP_TOP, 0f),
            bottomPercent = intent.getFloatExtra(EXTRA_CROP_BOTTOM, 100f)
        )
        val fileName = "crop_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)

        notifyListeners(getString(R.string.status_cropping))
        val cropper = VideoCropper(this)
        val result = cropper.crop(uri, workFile.absolutePath, crop) { progress ->
            val msg = getString(R.string.status_crop_progress, progress)
            updateNotification(msg, progress)
            notifyListeners(msg)
        }
        val finalResult = result.fold(
            onSuccess = { StorageHelper.finalizeFile(this, workFile, fileName) },
            onFailure = { Result.failure(it) }
        )
        finalResult.onSuccess { saved ->
            notifyListeners(getString(R.string.status_crop_done, saved), true, saved)
        }.onFailure { err ->
            notifyListeners(getString(R.string.status_failed, err.localizedMessage ?: err.toString()), true, null)
        }
    }

    private suspend fun runMerge(intent: Intent) {
        val uriStrings = intent.getStringArrayListExtra(EXTRA_URIS) ?: return
        val uris = uriStrings.map { Uri.parse(it) }
        val fileName = "juncao_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)

        notifyListeners(getString(R.string.status_merging))
        val merger = VideoMerger(this)
        val result = merger.merge(uris, workFile.absolutePath, null) { progress ->
            val msg = getString(R.string.status_merge_progress, progress)
            updateNotification(msg, progress)
            notifyListeners(msg)
        }
        val finalResult = result.fold(
            onSuccess = { StorageHelper.finalizeFile(this, workFile, fileName) },
            onFailure = { Result.failure(it) }
        )
        finalResult.onSuccess { saved ->
            notifyListeners(getString(R.string.status_merge_done, saved), true, saved)
        }.onFailure { err ->
            notifyListeners(getString(R.string.status_failed, err.localizedMessage ?: err.toString()), true, null)
        }
    }

    private suspend fun runSilence(intent: Intent) {
        val uri = Uri.parse(intent.getStringExtra(EXTRA_URI) ?: return)
        val fileName = "sem_silencio_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)

        notifyListeners(getString(R.string.status_analyzing_audio))
        val remover = SilenceRemover(this)
        val result = remover.removeSilence(
            inputUri = uri,
            outputPath = workFile.absolutePath,
            cropConfig = null,
            onProgress = { progress ->
            val msg = getString(R.string.status_silence_progress, progress)
            updateNotification(msg, progress)
            notifyListeners(msg)
        })
        val finalResult = result.fold(
            onSuccess = { StorageHelper.finalizeFile(this, workFile, fileName) },
            onFailure = { Result.failure(it) }
        )
        finalResult.onSuccess { saved ->
            notifyListeners(getString(R.string.status_silence_done, saved), true, saved)
        }.onFailure { err ->
            notifyListeners(getString(R.string.status_failed, err.localizedMessage ?: err.toString()), true, null)
        }
    }

    private suspend fun runSplit(intent: Intent) {
        val uri = Uri.parse(intent.getStringExtra(EXTRA_URI) ?: return)
        val durationSec = intent.getIntExtra(EXTRA_SPLIT_SECONDS, 30)
        val hasCustomFolder = StorageHelper.getOutputFolderUri(this) != null
        val workDir = if (hasCustomFolder) File(cacheDir, "split_${System.currentTimeMillis()}") else StorageHelper.getDefaultMoviesDir(this)

        notifyListeners(getString(R.string.status_splitting))
        val splitter = VideoSplitter(this)
        val result = splitter.split(uri, durationSec, workDir, null) { part, total, overall ->
            val msg = getString(R.string.status_split_progress, part, total, overall)
            updateNotification(msg, overall)
            notifyListeners(msg)
        }
        val finalResult = result.fold(
            onSuccess = { paths ->
                if (hasCustomFolder) {
                    paths.forEach { p ->
                        val f = File(p)
                        StorageHelper.finalizeFile(this, f, f.name)
                    }
                    workDir.deleteRecursively()
                }
                Result.success(paths.size)
            },
            onFailure = { Result.failure(it) }
        )
        finalResult.onSuccess { count ->
            val folderLabel = StorageHelper.getFolderDisplayName(this)
            notifyListeners(getString(R.string.status_split_done, count, folderLabel), true, folderLabel)
        }.onFailure { err ->
            notifyListeners(getString(R.string.status_failed, err.localizedMessage ?: err.toString()), true, null)
        }
    }

    private fun acquireCpuWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CorteRapido:ProcessingWakeLock").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseCpuWakeLock() {
        try {
            cpuWakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        } finally {
            cpuWakeLock = null
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                )
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(text: String, progress: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cut)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setProgress(100, progress.coerceIn(0, 100), progress <= 0)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun updateNotification(text: String, progress: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text, progress))
    }

    override fun onDestroy() {
        releaseCpuWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
