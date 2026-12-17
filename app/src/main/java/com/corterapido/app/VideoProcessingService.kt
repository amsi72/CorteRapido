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
        const val EXTRA_APPLY_TIME = "extra_apply_time"
        const val EXTRA_START_MS = "extra_start_ms"
        const val EXTRA_END_MS = "extra_end_ms"
        const val EXTRA_CROP_PRESET = "extra_crop_preset"
        const val EXTRA_CROP_LEFT = "extra_crop_left"
        const val EXTRA_CROP_RIGHT = "extra_crop_right"
        const val EXTRA_CROP_TOP = "extra_crop_top"
        const val EXTRA_CROP_BOTTOM = "extra_crop_bottom"
        const val EXTRA_REMOVE_SILENCE = "extra_remove_silence"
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
                    ACTION_TRIM -> runSingleVideo(
                        intent = intent,
                        prefix = "corte",
                        startMsgRes = R.string.status_trimming,
                        progressMsgRes = R.string.status_trim_progress,
                        doneMsgRes = R.string.status_trim_done
                    )
                    ACTION_CROP -> runSingleVideo(
                        intent = intent,
                        prefix = "crop",
                        startMsgRes = R.string.status_cropping,
                        progressMsgRes = R.string.status_crop_progress,
                        doneMsgRes = R.string.status_crop_done
                    )
                    ACTION_SILENCE -> runSingleVideo(
                        intent = intent,
                        prefix = "sem_silencio",
                        startMsgRes = R.string.status_analyzing_audio,
                        progressMsgRes = R.string.status_silence_progress,
                        doneMsgRes = R.string.status_silence_done,
                        forceSilence = true
                    )
                    ACTION_MERGE -> runMerge(intent)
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

    private fun extractCropConfig(intent: Intent): CropConfig? {
        if (!intent.hasExtra(EXTRA_CROP_PRESET)) return null
        val presetIdx = intent.getIntExtra(EXTRA_CROP_PRESET, CropPreset.ORIGINAL.ordinal)
        val preset = CropPreset.entries.getOrElse(presetIdx) { CropPreset.ORIGINAL }
        val cfg = CropConfig(
            preset = preset,
            leftPercent = intent.getFloatExtra(EXTRA_CROP_LEFT, 0f),
            rightPercent = intent.getFloatExtra(EXTRA_CROP_RIGHT, 100f),
            topPercent = intent.getFloatExtra(EXTRA_CROP_TOP, 0f),
            bottomPercent = intent.getFloatExtra(EXTRA_CROP_BOTTOM, 100f)
        )
        return if (cfg.isActive()) cfg else null
    }

    private fun extractTimeRange(intent: Intent): Pair<Long, Long?> {
        if (!intent.getBooleanExtra(EXTRA_APPLY_TIME, false)) return 0L to null
        val startMs = intent.getLongExtra(EXTRA_START_MS, 0L).coerceAtLeast(0L)
        val endMs = intent.getLongExtra(EXTRA_END_MS, 0L)
        return if (endMs > startMs) startMs to endMs else startMs to null
    }

    private suspend fun runSingleVideo(
        intent: Intent,
        prefix: String,
        startMsgRes: Int,
        progressMsgRes: Int,
        doneMsgRes: Int,
        forceSilence: Boolean = false
    ) {
        val uri = Uri.parse(intent.getStringExtra(EXTRA_URI) ?: return)
        val (startMs, endMs) = extractTimeRange(intent)
        val hasTimeFilter = startMs > 0L || endMs != null
        val crop = extractCropConfig(intent)
        val removeSilence = forceSilence || intent.getBooleanExtra(EXTRA_REMOVE_SILENCE, false)

        val fileName = "${prefix}_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)

        notifyListeners(getString(startMsgRes))
        val onProgress: (Int) -> Unit = { progress ->
            val msg = getString(progressMsgRes, progress)
            updateNotification(msg, progress)
            notifyListeners(msg)
        }

        val result = when {
            removeSilence -> {
                val remover = SilenceRemover(this)
                remover.removeSilence(
                    inputUri = uri,
                    outputPath = workFile.absolutePath,
                    rangeStartMs = startMs,
                    rangeEndMs = endMs,
                    cropConfig = crop,
                    onProgress = onProgress
                )
            }
            hasTimeFilter -> {
                val silenceRemover = SilenceRemover(this)
                val durationMs = silenceRemover.readDurationMs(uri)
                if (durationMs <= 0L) {
                    Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo."))
                } else {
                    val (safeStart, safeEnd) = SilenceRemover.resolveEffectiveRange(durationMs, startMs, endMs)
                    val trimmer = VideoTrimmer(this)
                    trimmer.trim(
                        inputUri = uri,
                        startMs = safeStart,
                        endMs = safeEnd,
                        outputPath = workFile.absolutePath,
                        cropConfig = crop,
                        onProgress = onProgress
                    )
                }
            }
            crop != null -> {
                val cropper = VideoCropper(this)
                cropper.crop(
                    inputUri = uri,
                    outputPath = workFile.absolutePath,
                    cropConfig = crop,
                    onProgress = onProgress
                )
            }
            else -> {
                val silenceRemover = SilenceRemover(this)
                val durationMs = silenceRemover.readDurationMs(uri)
                if (durationMs <= 0L) {
                    Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo."))
                } else {
                    val trimmer = VideoTrimmer(this)
                    trimmer.trim(
                        inputUri = uri,
                        startMs = 0L,
                        endMs = durationMs,
                        outputPath = workFile.absolutePath,
                        cropConfig = null,
                        onProgress = onProgress
                    )
                }
            }
        }

        val finalResult = result.fold(
            onSuccess = { StorageHelper.finalizeFile(this, workFile, fileName) },
            onFailure = { err ->
                try {
                    if (workFile.exists()) workFile.delete()
                } catch (_: Exception) {
                }
                Result.failure(err)
            }
        )
        finalResult.onSuccess { saved ->
            notifyListeners(getString(doneMsgRes, saved), true, saved)
        }.onFailure { err ->
            notifyListeners(getString(R.string.status_failed, err.localizedMessage ?: err.toString()), true, null)
        }
    }

    private suspend fun runMerge(intent: Intent) {
        val uriStrings = intent.getStringArrayListExtra(EXTRA_URIS) ?: return
        val uris = uriStrings.map { Uri.parse(it) }
        val (startMs, endMs) = extractTimeRange(intent)
        val crop = extractCropConfig(intent)
        val removeSilence = intent.getBooleanExtra(EXTRA_REMOVE_SILENCE, false)

        val fileName = "juncao_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)

        notifyListeners(getString(R.string.status_merging))
        val merger = VideoMerger(this)
        val result = merger.merge(
            inputUris = uris,
            outputPath = workFile.absolutePath,
            rangeStartMs = startMs,
            rangeEndMs = endMs,
            removeSilence = removeSilence,
            cropConfig = crop,
            onProgress = { progress ->
                val msg = getString(R.string.status_merge_progress, progress)
                updateNotification(msg, progress)
                notifyListeners(msg)
            }
        )
        val finalResult = result.fold(
            onSuccess = { StorageHelper.finalizeFile(this, workFile, fileName) },
            onFailure = { err ->
                try {
                    if (workFile.exists()) workFile.delete()
                } catch (_: Exception) {
                }
                Result.failure(err)
            }
        )
        finalResult.onSuccess { saved ->
            notifyListeners(getString(R.string.status_merge_done, saved), true, saved)
        }.onFailure { err ->
            notifyListeners(getString(R.string.status_failed, err.localizedMessage ?: err.toString()), true, null)
        }
    }

    private suspend fun runSplit(intent: Intent) {
        val uri = Uri.parse(intent.getStringExtra(EXTRA_URI) ?: return)
        val durationSec = intent.getIntExtra(EXTRA_SPLIT_SECONDS, 30)
        val (startMs, endMs) = extractTimeRange(intent)
        val crop = extractCropConfig(intent)
        val removeSilence = intent.getBooleanExtra(EXTRA_REMOVE_SILENCE, false)

        val hasCustomFolder = StorageHelper.getOutputFolderUri(this) != null
        val workDir = if (hasCustomFolder) File(cacheDir, "split_${System.currentTimeMillis()}") else StorageHelper.getDefaultMoviesDir(this)

        notifyListeners(getString(R.string.status_splitting))
        val splitter = VideoSplitter(this)
        val result = splitter.split(
            inputUri = uri,
            segmentDurationSec = durationSec,
            outputDir = workDir,
            rangeStartMs = startMs,
            rangeEndMs = endMs,
            removeSilence = removeSilence,
            cropConfig = crop,
            onSegmentProgress = { part, total, overall ->
                val msg = getString(R.string.status_split_progress, part, total, overall)
                updateNotification(msg, overall)
                notifyListeners(msg)
            }
        )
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
            onFailure = { err ->
                if (hasCustomFolder) {
                    try {
                        workDir.deleteRecursively()
                    } catch (_: Exception) {
                    }
                }
                Result.failure(err)
            }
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
