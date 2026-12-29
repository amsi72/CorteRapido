package com.corterapido.app

import android.Manifest
import android.app.Dialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class MainActivity : AppCompatActivity() {

    private enum class EditMode(val titleRes: Int, val shortRes: Int, val descRes: Int, val iconRes: Int) {
        TRIM(R.string.mode_trim_title, R.string.mode_trim_short, R.string.mode_trim_desc, R.drawable.ic_cut),
        CROP(R.string.mode_crop_title, R.string.mode_crop_short, R.string.mode_crop_desc, R.drawable.ic_crop),
        MERGE(R.string.mode_merge_title, R.string.mode_merge_short, R.string.mode_merge_desc, R.drawable.ic_merge),
        SILENCE(R.string.mode_silence_title, R.string.mode_silence_short, R.string.mode_silence_desc, R.drawable.ic_silence),
        SPLIT(R.string.mode_split_title, R.string.mode_split_short, R.string.mode_split_desc, R.drawable.ic_split),
        COMPRESS(R.string.mode_compress_title, R.string.mode_compress_short, R.string.mode_compress_desc, R.drawable.ic_compress),
        REMOVE(R.string.mode_remove_title, R.string.mode_remove_short, R.string.mode_remove_desc, R.drawable.ic_remove_segment)
    }

    private enum class MenuScreen { ROOT, COLORS, LANGUAGES }

    private data class VideoMeta(val durationMs: Long, val fps: Int, val aspectRatio: Float)

    companion object {
        private const val KEY_URIS = "state_uris"
        private const val KEY_MODE = "state_mode"
        private const val KEY_START_MS = "state_start_ms"
        private const val KEY_END_MS = "state_end_ms"
        private const val KEY_DUR_MS = "state_dur_ms"
        private const val KEY_FPS = "state_fps"
        private const val KEY_VIDEO_RATIO = "state_video_ratio"
        private const val KEY_SPEED = "state_speed"
        private const val KEY_HAS_RANGE = "state_has_range"
        private const val KEY_PLAY_POS = "state_play_pos"
        private const val KEY_IS_PLAYING = "state_is_playing"
        private const val KEY_MEDIA_INDEX = "state_media_index"
        private const val KEY_CROP_PRESET = "state_crop_preset"
        private const val KEY_CROP_L = "state_crop_l"
        private const val KEY_CROP_T = "state_crop_t"
        private const val KEY_CROP_R = "state_crop_r"
        private const val KEY_CROP_B = "state_crop_b"
        private const val KEY_TIME_ENABLED = "state_time_enabled"
        private const val KEY_CROP_ENABLED = "state_crop_enabled"
        private const val KEY_SILENCE_ENABLED = "state_silence_enabled"
        private const val KEY_COMPRESS_ENABLED = "state_compress_enabled"
        private const val KEY_REMOVED_RANGES = "state_removed_ranges"
        private const val KEY_PENDING_REMOVE_START = "state_pending_remove_start"
        private const val KEY_PENDING_CAMERA_URI = "state_pending_camera_uri"
        private const val KEY_PENDING_CAMERA_PATH = "state_pending_camera_path"
        private const val SEEK_WATCHDOG_MS = 180L
        private const val HOLD_SETTLE_GRACE_MS = 180L

        fun computeFrameStepMs(fps: Int): Long {
            val safeFps = fps.coerceIn(10, 120)
            return (1000.0 / safeFps).roundToLong().coerceAtLeast(1L)
        }

        internal fun computeSingleFrameTargetMs(
            direction: Int,
            currentPosMs: Long,
            playerCurrentPosMs: Long,
            lastRenderedPtsUs: Long,
            observedDeltaUs: Long,
            nominalStepMs: Long,
            maxPosMs: Long,
            retryMultiplier: Int = 1
        ): Long {
            val safeMax = maxPosMs.coerceAtLeast(0L)
            if (safeMax == 0L) return 0L
            val safeNominalUs = nominalStepMs.coerceAtLeast(1L) * 1000L
            val mult = retryMultiplier.coerceAtLeast(1)
            var targetMs = if (direction >= 0) {
                if (lastRenderedPtsUs >= 0L) {
                    val probeUs = if (mult == 1) 2_000L else safeNominalUs * (mult - 1)
                    ((lastRenderedPtsUs + probeUs) / 1000L).coerceIn(0L, safeMax)
                } else {
                    (currentPosMs + nominalStepMs.coerceAtLeast(1L) * mult).coerceIn(0L, safeMax)
                }
            } else {
                val frameUs = if (observedDeltaUs in 4_000L..150_000L) observedDeltaUs else safeNominalUs
                val baseBackUs = max((frameUs * 1.25).roundToLong(), frameUs + 2_000L)
                val backUs = baseBackUs * mult
                val anchorUs = if (lastRenderedPtsUs >= 0L) lastRenderedPtsUs else currentPosMs.coerceAtLeast(0L) * 1000L
                ((anchorUs - backUs).coerceAtLeast(0L) / 1000L).coerceIn(0L, safeMax)
            }
            if (targetMs == playerCurrentPosMs) {
                if (direction >= 0 && targetMs < safeMax) {
                    targetMs += 1L
                } else if (direction < 0 && targetMs > 0L) {
                    targetMs -= 1L
                }
            }
            return targetMs
        }

        private const val DEFAULT_VIDEO_RATIO = 16f / 9f
        private const val ACTION_LEAVE_CLOSE = "com.corterapido.app.ACTION_LEAVE_CLOSE"
        private const val ACTION_LEAVE_BACKGROUND = "com.corterapido.app.ACTION_LEAVE_BACKGROUND"
        private const val EXTRA_REQUEST_FLOAT = "extra_request_float"
        private const val LEAVE_CHANNEL_ID = "corte_rapido_leave_prompt"
        private const val LEAVE_NOTIF_ID = 7202
        private const val BG_CHANNEL_ID = "corte_rapido_background"
        private const val BG_NOTIF_ID = 7205
    }

    private val selectedVideos = mutableListOf<Uri>()
    private val removedSegments = mutableListOf<Pair<Long, Long>>()
    private var pendingRemoveStartMs: Long? = null
    private var currentMode = EditMode.TRIM
    private var currentDurationMs: Long = 30_000L
    private var currentFps: Int = 30
    private var currentVideoAspectRatio: Float = DEFAULT_VIDEO_RATIO
    private var currentSpeed: Float = 1.0f
    private var hasUserRange: Boolean = false
    private var timeFilterEnabled: Boolean = false
    private var cropFilterEnabled: Boolean = false
    private var silenceFilterEnabled: Boolean = false
    private var compressFilterEnabled: Boolean = false
    private var isUpdatingCropFields = false
    private var lastSelectedCropPresetIdx = CropPreset.ORIGINAL.ordinal
    private var isFullscreen = false
    private var suppressLeavePrompt = false
    private var isRailFiltersExpanded = false

    private val speedValues = floatArrayOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f)
    private val speedLabels = arrayOf("0,5x (Slow 2x)", "0,75x (Slow)", "1x (Normal)", "1,5x", "2x", "2,5x", "3x")

    private var screenWakeLock: PowerManager.WakeLock? = null

    private lateinit var rootStack: FrameLayout
    private lateinit var mainUiLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var contentLayout: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var mainMenuOverlay: FrameLayout
    private lateinit var mainMenuCard: LinearLayout
    private lateinit var sideRailHandle: FrameLayout
    private lateinit var sideRailOverlay: FrameLayout
    private lateinit var sideRailPanel: LinearLayout
    private lateinit var railFiltersPopup: LinearLayout
    private lateinit var railFiltersBtn: LinearLayout
    private lateinit var railFiltersLabel: TextView
    private var mainMenuScreen: MenuScreen = MenuScreen.ROOT
    private var appliedTheme: AppThemePalette = AppThemePalette.BLUE_DARK
    private lateinit var fullscreenVideoHost: FrameLayout
    private lateinit var fullscreenTimeText: TextView
    private lateinit var fullscreenSpeedBtn: TextView

    private lateinit var folderStatusText: TextView
    private lateinit var processingBanner: TextView
    private lateinit var previewWrapper: FrameLayout
    private lateinit var previewCard: LinearLayout
    private lateinit var previewHintText: TextView
    private lateinit var previewHost: FrameLayout
    private lateinit var previewFrame: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var playerControlsStrip: LinearLayout
    private lateinit var cropOverlayView: CropOverlayView
    private lateinit var speedBtnText: TextView
    private var exoPlayer: ExoPlayer? = null

    private lateinit var activeFiltersRow: LinearLayout
    private lateinit var filterTimeChip: TextView
    private lateinit var filterCropChip: TextView
    private lateinit var filterSilenceChip: TextView
    private lateinit var filterCompressChip: TextView
    private lateinit var modePickerRow: LinearLayout
    private lateinit var modeBar: LinearLayout
    private lateinit var activeModeButtonText: TextView
    private val modeChipViews = mutableMapOf<EditMode, LinearLayout>()
    private val modeChipIcons = mutableMapOf<EditMode, ImageView>()
    private val modeChipLabels = mutableMapOf<EditMode, TextView>()
    private val railModeContainers = mutableMapOf<EditMode, FrameLayout>()
    private val railModeIcons = mutableMapOf<EditMode, ImageView>()
    private val railModeLabels = mutableMapOf<EditMode, TextView>()
    private val undoButtons = mutableListOf<View>()
    private val removeStartButtons = mutableListOf<View>()
    private val removeEndButtons = mutableListOf<View>()
    private val previewButtons = mutableListOf<View>()
    private var isPreviewActive = false
    private var isGeneratingPreview = false
    private var previewJob: Job? = null
    private var previewFile: File? = null
    private var previewOutputName: String = ""
    private var previewBytesBefore: Long = 0L
    private var previewSourceUris: List<Uri> = emptyList()
    private var previewCompressionApplied: Boolean = false
    private var previewMode: EditMode = EditMode.TRIM
    private var prePreviewMediaIndex = 0
    private var prePreviewPosMs = 0L
    private var prePreviewAspectRatio = DEFAULT_VIDEO_RATIO
    private lateinit var previewApprovalBar: LinearLayout
    private lateinit var previewApprovalInfo: TextView
    private lateinit var previewApproveBtnText: TextView
    private lateinit var fsPreviewApprovalBar: LinearLayout
    private lateinit var fsPreviewApprovalInfo: TextView
    private lateinit var fsPreviewApproveBtnText: TextView
    private var portraitJogWheel: JogWheelView? = null
    private var fullscreenJogWheel: JogWheelView? = null
    private var scrubEngine: VideoScrubEngine? = null
    private lateinit var scrubOverlayView: ImageView
    private var pendingHideScrubOverlay: Boolean = false
    private val hideScrubOverlayRunnable = Runnable {
        if (::scrubOverlayView.isInitialized && !isJogInteracting) {
            scrubOverlayView.visibility = View.GONE
            scrubOverlayView.setImageBitmap(null)
        }
        pendingHideScrubOverlay = false
    }
    @Volatile private var lastRenderedFramePtsUs: Long = -1L
    @Volatile private var prevRenderedFramePtsUs: Long = -1L
    @Volatile private var observedFrameDeltaUs: Long = 0L
    @Volatile private var playbackSeekGeneration: Long = 0L
    private var activeSeekGeneration: Long = 0L
    private var virtualScrubPosUs: Long = -1L
    private var lastRequestedSeekMs: Long = -1L
    private var isJogInteracting: Boolean = false
    private var didMultiFrameScrubDuringInteraction: Boolean = false
    private var isSeekInFlight: Boolean = false
    private var isDispatchingOwnSeek: Boolean = false
    private var dispatchedSeekMs: Long = -1L
    private var pendingQueuedSeekMs: Long = -1L
    private var holdGraceUntilUptimeMs: Long = 0L
    private var pendingStepRetryDir: Int = 0
    private var pendingStepRetryOriginPtsUs: Long = -1L
    private var pendingStepRetryCount: Int = 0
    private var lastEmptyVideoToastUptimeMs: Long = 0L
    private val seekWatchdogRunnable = Runnable {
        onSeekSettled(activeSeekGeneration)
    }

    // Contextual panels
    private lateinit var trimPanel: LinearLayout
    private lateinit var cropPanel: LinearLayout
    private lateinit var mergePanel: LinearLayout
    private lateinit var silencePanel: LinearLayout
    private lateinit var splitPanel: LinearLayout
    private lateinit var compressPanel: LinearLayout

    // Trim controls
    private lateinit var timelineTrimView: TimelineTrimView
    private lateinit var removedSegmentsCaption: TextView
    private lateinit var trimActionRow: LinearLayout
    private lateinit var liveTimeText: TextView

    // Crop controls
    private lateinit var cropHintText: TextView
    private lateinit var cropSpinner: Spinner
    private lateinit var cropLeftInput: EditText
    private lateinit var cropRightInput: EditText
    private lateinit var cropTopInput: EditText
    private lateinit var cropBottomInput: EditText

    // Merge controls
    private lateinit var mergeScroll: ScrollView
    private lateinit var mergeOrderListContainer: LinearLayout

    // Split controls
    private lateinit var splitSpinner: Spinner
    private lateinit var splitCustomRow: LinearLayout
    private lateinit var splitCustomInput: EditText
    private lateinit var splitUnitSpinner: Spinner
    private val splitPresets = listOf(10, 15, 20, 30, 45, 60, 90)

    // Compress controls
    private val compressPresetChips = mutableMapOf<CompressionPreset, TextView>()
    private lateinit var compressTargetBox: LinearLayout
    private lateinit var compressTargetValueText: TextView
    private lateinit var compressTargetSeekBar: SeekBar
    private lateinit var compressQuickTargetsRow: LinearLayout
    private lateinit var compressSummaryText: TextView

    private val deleteOriginalLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            Toast.makeText(this, getString(R.string.compress_original_deleted), Toast.LENGTH_SHORT).show()
        }
    }

    private val leaveActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_LEAVE_CLOSE -> {
                    cancelLeavePromptNotification()
                    cancelBackgroundStandbyNotification()
                    stopService(Intent(this@MainActivity, FloatingWindowService::class.java))
                    finishAndRemoveTask()
                }
                ACTION_LEAVE_BACKGROUND -> {
                    cancelLeavePromptNotification()
                    showBackgroundStandbyNotification()
                }
            }
        }
    }

    private val processingListener: (String, Boolean, String?) -> Unit = { status, finished, saved ->
        runOnUiThread {
            if (!finished) {
                processingBanner.text = status
                processingBanner.visibility = View.VISIBLE
            } else {
                processingBanner.visibility = View.GONE
                if (saved != null) {
                    showCompletionDialog(status)
                } else {
                    Toast.makeText(this, status, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val playbackTicker = object : Runnable {
        override fun run() {
            val player = exoPlayer
            if (player != null && selectedVideos.isNotEmpty() &&
                !isJogInteracting && !isSeekInFlight &&
                pendingQueuedSeekMs < 0L &&
                SystemClock.uptimeMillis() >= holdGraceUntilUptimeMs
            ) {
                val pos = if (player.isPlaying) {
                    virtualScrubPosUs = -1L
                    player.currentPosition.coerceAtLeast(0L)
                } else {
                    currentEffectivePositionMs()
                }
                updatePlayheadAndCounters(pos)
            }
            uiHandler.postDelayed(this, 80L)
        }
    }

    private val pickVideosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { u ->
                try {
                    contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
            }
            selectedVideos.clear()
            selectedVideos.addAll(uris)
            removedSegments.clear()
            pendingRemoveStartMs = null
            hasUserRange = false
            timeFilterEnabled = false
            cropFilterEnabled = false
            silenceFilterEnabled = false
            compressFilterEnabled = false
            onVideosUpdated()
        }
    }

    private var pendingCameraUri: Uri? = null
    private var pendingCameraFile: File? = null

    private val captureVideoLauncher = registerForActivityResult(
        ActivityResultContracts.CaptureVideo()
    ) { saved ->
        val uri = pendingCameraUri
        val file = pendingCameraFile
        pendingCameraUri = null
        pendingCameraFile = null
        if (saved && uri != null) {
            selectedVideos.clear()
            selectedVideos.add(uri)
            removedSegments.clear()
            pendingRemoveStartMs = null
            hasUserRange = false
            timeFilterEnabled = false
            cropFilterEnabled = false
            silenceFilterEnabled = false
            compressFilterEnabled = false
            onVideosUpdated()
        } else {
            try {
                if (file != null && file.exists() && file.length() == 0L) file.delete()
            } catch (_: Exception) {
            }
        }
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            if (StorageHelper.saveOutputFolderUri(this, treeUri)) {
                val name = StorageHelper.getFolderDisplayName(this)
                folderStatusText.text = getString(R.string.folder_label, name)
                Toast.makeText(this, getString(R.string.folder_updated, name), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.status_failed, "permissão da pasta"), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedTheme = AppThemeManager.current(this)
        AppThemeManager.applyWindowBars(this, appliedTheme)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        ContextCompat.registerReceiver(
            this,
            leaveActionReceiver,
            IntentFilter().apply {
                addAction(ACTION_LEAVE_CLOSE)
                addAction(ACTION_LEAVE_BACKGROUND)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        rootStack = FrameLayout(this).apply {
            setBackgroundColor(appliedTheme.bg)
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    post {
                        applyOrientationLayout(resources.configuration.orientation)
                        constrainSideRailHeight()
                    }
                }
            }
        }

        mainUiLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(mainUiLayout) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Top Bar
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(appliedTheme.bar)
            setPadding(8.dp(), 6.dp(), 4.dp(), 6.dp())
        }

        val topBtnHeight = 34.dp()
        val savePillBg = GradientDrawable().apply {
            setColor(appliedTheme.chip)
            cornerRadius = 17.dp().toFloat()
            setStroke(1.dp(), appliedTheme.borderAccent)
        }
        val saveLocationBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = savePillBg
            setPadding(9.dp(), 0, 9.dp(), 0)
            layoutParams = LinearLayout.LayoutParams(0, topBtnHeight, 1f).apply {
                marginEnd = 5.dp()
            }
            setOnClickListener {
                suppressLeavePrompt = true
                pickFolderLauncher.launch(StorageHelper.getOutputFolderUri(this@MainActivity))
            }
        }
        saveLocationBtn.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_folder_save)
            layoutParams = LinearLayout.LayoutParams(15.dp(), 15.dp()).apply { marginEnd = 5.dp() }
        })
        folderStatusText = TextView(this).apply {
            text = getString(R.string.folder_label, StorageHelper.getFolderDisplayName(this@MainActivity))
            setTextColor(appliedTheme.accentLight)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        saveLocationBtn.addView(folderStatusText)
        topBar.addView(saveLocationBtn)

        val selectBtnBg = GradientDrawable().apply {
            setColor(appliedTheme.chip)
            cornerRadius = 17.dp().toFloat()
            setStroke(1.dp(), appliedTheme.borderAccent)
        }
        val selectBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = selectBtnBg
            setPadding(8.dp(), 0, 8.dp(), 0)
            layoutParams = LinearLayout.LayoutParams(0, topBtnHeight, 1f).apply {
                marginEnd = 4.dp()
            }
            setOnClickListener {
                suppressLeavePrompt = true
                pickVideosLauncher.launch(arrayOf("video/*"))
            }
        }
        selectBtn.addView(TextView(this).apply {
            text = getString(R.string.select_videos)
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        topBar.addView(selectBtn)

        val topPreviewBtn = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(appliedTheme.chip)
                cornerRadius = 17.dp().toFloat()
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            contentDescription = getString(R.string.preview_live_btn)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(topBtnHeight, topBtnHeight).apply {
                marginEnd = 4.dp()
            }
            setOnClickListener { toggleLivePreview() }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_preview)
                layoutParams = FrameLayout.LayoutParams(19.dp(), 19.dp(), Gravity.CENTER)
            })
        }
        previewButtons.add(topPreviewBtn)
        topBar.addView(topPreviewBtn)

        val topGenerateBg = GradientDrawable().apply {
            setColor(appliedTheme.primary)
            cornerRadius = 17.dp().toFloat()
        }
        val topGenerateBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = topGenerateBg
            contentDescription = getString(R.string.btn_generate_video)
            setPadding(11.dp(), 0, 11.dp(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                topBtnHeight
            ).apply {
                marginEnd = 4.dp()
            }
            setOnClickListener { triggerTrimAction() }
        }
        topGenerateBtn.addView(TextView(this).apply {
            text = getString(R.string.btn_generate_short)
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            maxLines = 1
        })
        topBar.addView(topGenerateBtn)

        val cameraBtnBg = GradientDrawable().apply {
            setColor(appliedTheme.chip)
            cornerRadius = 17.dp().toFloat()
            setStroke(1.dp(), appliedTheme.borderAccent)
        }
        val cameraBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = cameraBtnBg
            contentDescription = getString(R.string.camera_record_desc)
            layoutParams = LinearLayout.LayoutParams(topBtnHeight, topBtnHeight).apply {
                marginEnd = 2.dp()
            }
            setOnClickListener { launchCameraCapture() }
        }
        cameraBtn.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_camera)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(17.dp(), 17.dp())
        })
        topBar.addView(cameraBtn)

        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_float)
            background = null
            setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp())
            contentDescription = getString(R.string.floating_mode_desc)
            setOnClickListener { launchFloatingWindow() }
        })

        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_more)
            background = null
            setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp())
            contentDescription = getString(R.string.menu_more_desc)
            setOnClickListener { toggleMainMenu() }
        })

        mainUiLayout.addView(topBar)

        processingBanner = TextView(this).apply {
            setBackgroundColor(appliedTheme.bannerBg)
            setTextColor(appliedTheme.accentLight)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(8.dp(), 4.dp(), 8.dp(), 4.dp())
            visibility = View.GONE
        }
        mainUiLayout.addView(processingBanner)

        contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8.dp(), 6.dp(), 8.dp(), 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        fun makeCard(bottomMarginDp: Int = 6): LinearLayout {
            val bg = GradientDrawable().apply {
                setColor(appliedTheme.card)
                cornerRadius = 14.dp().toFloat()
                setStroke(1.dp(), appliedTheme.border)
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg
                setPadding(8.dp(), 6.dp(), 8.dp(), 6.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = bottomMarginDp.dp()
                }
            }
        }

        fun makePillButton(
            label: String,
            iconRes: Int? = null,
            bgColor: String = appliedTheme.primaryHex,
            strokeColor: String? = null,
            verticalPadDp: Int = 8,
            onClick: () -> Unit
        ): LinearLayout {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor(bgColor))
                cornerRadius = 18.dp().toFloat()
                if (strokeColor != null) {
                    setStroke(1.dp(), Color.parseColor(strokeColor))
                }
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = bg
                setPadding(12.dp(), verticalPadDp.dp(), 12.dp(), verticalPadDp.dp())
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                if (iconRes != null) {
                    addView(ImageView(this@MainActivity).apply {
                        setImageResource(iconRes)
                        layoutParams = LinearLayout.LayoutParams(17.dp(), 17.dp()).apply {
                            marginEnd = 6.dp()
                        }
                    })
                }
                addView(TextView(this@MainActivity).apply {
                    text = label
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    textAlignment = View.TEXT_ALIGNMENT_CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }

        fun makeSmallNumField(hintText: String, defaultVal: String, allowDecimal: Boolean = false): EditText {
            val bg = GradientDrawable().apply {
                setColor(appliedTheme.bg)
                cornerRadius = 8.dp().toFloat()
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            return EditText(this).apply {
                hint = hintText
                setText(defaultVal)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 12.5f
                gravity = Gravity.CENTER
                background = bg
                setPadding(4.dp(), 5.dp(), 4.dp(), 5.dp())
                inputType = if (allowDecimal) {
                    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                } else {
                    InputType.TYPE_CLASS_NUMBER
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 5.dp()
                }
            }
        }

        // 1. Preview Wrapper
        previewWrapper = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    post { updatePlayerAspectLayout() }
                }
            }
        }

        previewCard = makeCard(6).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply { bottomMargin = 6.dp() }
        }

        previewHintText = TextView(this).apply {
            text = getString(R.string.preview_empty)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 4.dp())
        }

        previewHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        previewFrame = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                180.dp(),
                Gravity.CENTER
            )
            setBackgroundColor(Color.BLACK)
        }

        playerView = (LayoutInflater.from(this).inflate(R.layout.view_player, previewFrame, false) as PlayerView).apply {
            controllerAutoShow = false
        }
        scrubOverlayView = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        scrubEngine = VideoScrubEngine(
            context = this,
            onFrameReady = { _, bitmap ->
                if (!isFinishing && !isDestroyed && ::scrubOverlayView.isInitialized && isJogInteracting) {
                    uiHandler.removeCallbacks(hideScrubOverlayRunnable)
                    pendingHideScrubOverlay = false
                    scrubOverlayView.setImageBitmap(bitmap)
                    if (scrubOverlayView.visibility != View.VISIBLE) {
                        scrubOverlayView.visibility = View.VISIBLE
                    }
                }
            },
            onFallbackNeeded = { targetUs ->
                if (!isFinishing && !isDestroyed && selectedVideos.isNotEmpty()) {
                    val targetMs = (targetUs.coerceAtLeast(0L) / 1000L).coerceIn(0L, currentPlayerMaxPosMs())
                    requestCoalescedExactSeek(targetMs)
                }
            }
        )
        cropOverlayView = CropOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
            onCropRectChanged = { l, t, r, b ->
                isUpdatingCropFields = true
                if (cropSpinner.selectedItemPosition != CropPreset.FREE.ordinal) {
                    lastSelectedCropPresetIdx = CropPreset.FREE.ordinal
                    cropSpinner.setSelection(CropPreset.FREE.ordinal, false)
                }
                cropLeftInput.setText(l.roundToInt().toString())
                cropTopInput.setText(t.roundToInt().toString())
                cropRightInput.setText(r.roundToInt().toString())
                cropBottomInput.setText(b.roundToInt().toString())
                isUpdatingCropFields = false
                cropFilterEnabled = true
                updateActiveFiltersUi()
            }
        }
        previewFrame.addView(playerView)
        previewFrame.addView(scrubOverlayView)
        previewFrame.addView(cropOverlayView)
        previewHost.addView(previewFrame)

        playerControlsStrip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 5.dp(), 0, 0)
        }
        liveTimeText = TextView(this).apply {
            text = getString(R.string.cut_duration_counter, "00:00.00", "00:30.00")
            setTextColor(appliedTheme.accentLight)
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 4.dp() }
        }

        val stripRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        fun makeSmallStripIconBtn(iconRes: Int, descRes: Int, widthDp: Int, heightDp: Int, iconDp: Int, marginEndDp: Int, action: () -> Unit): FrameLayout {
            val bg = GradientDrawable().apply {
                setColor(appliedTheme.chip)
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            return FrameLayout(this).apply {
                background = bg
                contentDescription = getString(descRes)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(widthDp.dp(), heightDp.dp()).apply {
                    marginEnd = marginEndDp.dp()
                }
                setOnClickListener { action() }
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(iconRes)
                    layoutParams = FrameLayout.LayoutParams(iconDp.dp(), iconDp.dp(), Gravity.CENTER)
                })
            }
        }

        val jogWheelView = JogWheelView(this).apply {
            contentDescription = getString(R.string.jog_wheel_desc)
            applyThemeColors(appliedTheme.accentStrong, appliedTheme.borderAccent)
            layoutParams = LinearLayout.LayoutParams(0, 34.dp(), 1f).apply {
                marginEnd = 6.dp()
            }
            onInteractionStart = {
                beginJogInteraction()
            }
            onStepSingleFrame = { dir ->
                stepSingleFrame(dir)
            }
            onStepFrame = { delta ->
                scrubByFrames(delta)
            }
            onInteractionEnd = {
                endJogInteraction()
            }
        }
        portraitJogWheel = jogWheelView

        val miniChipBg = GradientDrawable().apply {
            setColor(appliedTheme.chip)
            cornerRadius = 10.dp().toFloat()
            setStroke(1.dp(), appliedTheme.borderAccent)
        }
        val speedBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = miniChipBg
            setPadding(8.dp(), 0, 8.dp(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                34.dp()
            ).apply { marginEnd = 5.dp() }
            setOnClickListener { showSpeedDialog() }
        }
        speedBtn.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_speed)
            layoutParams = LinearLayout.LayoutParams(14.dp(), 14.dp()).apply { marginEnd = 3.dp() }
        })
        speedBtnText = TextView(this).apply {
            text = formatSpeedShort(currentSpeed)
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        speedBtn.addView(speedBtnText)

        val fullscreenBtn = makeSmallStripIconBtn(R.drawable.ic_fullscreen, R.string.fullscreen_enter, 34, 34, 17, 0) {
            enterFullscreen()
        }

        stripRow.addView(jogWheelView)
        stripRow.addView(speedBtn)
        stripRow.addView(fullscreenBtn)
        playerControlsStrip.addView(liveTimeText)
        playerControlsStrip.addView(stripRow)

        val builtApproval = buildPreviewApprovalBar(dp)
        previewApprovalBar = builtApproval.first
        previewApprovalInfo = builtApproval.second
        previewApproveBtnText = builtApproval.third
        previewApprovalBar.visibility = View.GONE

        trimActionRow = buildTrimActionRow(dp).apply {
            setPadding(0, 6.dp(), 0, 0)
        }

        previewCard.addView(previewHintText)
        previewCard.addView(previewHost)
        previewCard.addView(playerControlsStrip)
        previewCard.addView(previewApprovalBar)
        previewCard.addView(trimActionRow)
        previewWrapper.addView(previewCard)
        contentLayout.addView(previewWrapper)

        // 2A. TRIM PANEL
        trimPanel = makeCard(6)
        timelineTrimView = TimelineTrimView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            onRangeChanged = { _, _, _ ->
                hasUserRange = true
                timeFilterEnabled = true
                updateActiveFiltersUi()
                refreshCounterNow()
            }
            onHandleScrubbed = { targetMs ->
                previewTimelineHandleMs(targetMs)
            }
            onHandleScrubEnded = {
                endJogInteraction()
            }
        }
        trimPanel.addView(timelineTrimView)
        removedSegmentsCaption = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(4.dp(), 2.dp(), 4.dp(), 0)
            visibility = View.GONE
        }
        trimPanel.addView(removedSegmentsCaption)
        contentLayout.addView(trimPanel)

        // 2B. CROP PANEL
        cropPanel = makeCard(6)
        cropHintText = TextView(this).apply {
            text = getString(R.string.crop_drag_hint)
            setTextColor(appliedTheme.accent)
            textSize = 11.5f
            setPadding(0, 0, 0, 4.dp())
        }
        cropPanel.addView(cropHintText)
        val cropLabels = CropPreset.entries.map { getString(it.labelRes) }
        cropSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, cropLabels)
        }
        cropSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isUpdatingCropFields || position == lastSelectedCropPresetIdx) return
                lastSelectedCropPresetIdx = position
                val preset = CropPreset.entries[position]
                when (preset) {
                    CropPreset.ORIGINAL -> {
                        cropOverlayView.setRectPercent(0f, 0f, 100f, 100f)
                        cropFilterEnabled = false
                        syncCropInputsFromOverlay()
                    }
                    CropPreset.FREE -> {
                        cropFilterEnabled = currentCropConfig().isActive()
                    }
                    else -> {
                        cropOverlayView.applyPresetRatio(preset.targetRatio, currentVideoAspectRatio)
                        cropFilterEnabled = true
                        syncCropInputsFromOverlay()
                    }
                }
                updateActiveFiltersUi()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        cropPanel.addView(cropSpinner)

        val cropWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingCropFields) return
                if (cropSpinner.selectedItemPosition != CropPreset.FREE.ordinal) {
                    lastSelectedCropPresetIdx = CropPreset.FREE.ordinal
                    cropSpinner.setSelection(CropPreset.FREE.ordinal, false)
                }
                val l = cropLeftInput.text.toString().toFloatOrNull() ?: 0f
                val r = cropRightInput.text.toString().toFloatOrNull() ?: 100f
                val t = cropTopInput.text.toString().toFloatOrNull() ?: 0f
                val b = cropBottomInput.text.toString().toFloatOrNull() ?: 100f
                cropOverlayView.setRectPercent(l, t, r, b)
                cropFilterEnabled = currentCropConfig().isActive()
                updateActiveFiltersUi()
            }
        }
        val cropInputsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4.dp(), 0, 6.dp())
        }
        cropLeftInput = makeSmallNumField(getString(R.string.crop_left_hint), "5", true).apply { addTextChangedListener(cropWatcher) }
        cropRightInput = makeSmallNumField(getString(R.string.crop_right_hint), "95", true).apply { addTextChangedListener(cropWatcher) }
        cropTopInput = makeSmallNumField(getString(R.string.crop_top_hint), "5", true).apply { addTextChangedListener(cropWatcher) }
        cropBottomInput = makeSmallNumField(getString(R.string.crop_bottom_hint), "95", true).apply { addTextChangedListener(cropWatcher) }
        cropInputsRow.addView(cropLeftInput)
        cropInputsRow.addView(cropRightInput)
        cropInputsRow.addView(cropTopInput)
        cropInputsRow.addView(cropBottomInput)
        cropPanel.addView(cropInputsRow)

        cropPanel.addView(makePillButton(getString(R.string.apply_crop_only), R.drawable.ic_crop, appliedTheme.primaryHex) {
            val firstVideo = selectedVideos.firstOrNull()
            if (firstVideo == null) {
                Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            } else {
                performCropOnly(firstVideo)
            }
        })
        contentLayout.addView(cropPanel)

        // 2C. MERGE PANEL
        mergePanel = makeCard(6)
        mergePanel.addView(TextView(this).apply {
            text = getString(R.string.merge_order_hint)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(0, 0, 0, 4.dp())
        })
        mergeScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                96.dp()
            ).apply { bottomMargin = 6.dp() }
        }
        mergeOrderListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mergeScroll.addView(mergeOrderListContainer)
        mergePanel.addView(mergeScroll)
        mergePanel.addView(makePillButton(getString(R.string.merge_videos), R.drawable.ic_merge, appliedTheme.primaryHex) {
            if (selectedVideos.size < 2) {
                Toast.makeText(this, getString(R.string.toast_choose_two), Toast.LENGTH_SHORT).show()
            } else {
                performMerge()
            }
        })
        contentLayout.addView(mergePanel)

        // 2D. SILENCE PANEL
        silencePanel = makeCard(6)
        silencePanel.addView(TextView(this).apply {
            text = getString(R.string.mode_silence_desc)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12.5f
            setPadding(0, 0, 0, 8.dp())
        })
        silencePanel.addView(makePillButton(getString(R.string.remove_silence_btn), R.drawable.ic_silence, appliedTheme.primaryHex) {
            val firstVideo = selectedVideos.firstOrNull()
            if (firstVideo == null) {
                Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            } else {
                performSilenceRemoval(firstVideo)
            }
        })
        contentLayout.addView(silencePanel)

        // 2E. SPLIT PANEL
        splitPanel = makeCard(6)
        val splitOptions = splitPresets.map { "${it}s" } + getString(R.string.split_custom_option)
        splitSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, splitOptions)
        }
        splitCustomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, 4.dp(), 0, 2.dp())
        }
        splitCustomInput = EditText(this).apply {
            hint = getString(R.string.split_custom_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f).apply {
                marginEnd = 8.dp()
            }
        }
        val unitOptions = listOf(
            getString(R.string.split_unit_seconds),
            getString(R.string.split_unit_minutes)
        )
        splitUnitSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, unitOptions)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        splitCustomRow.addView(splitCustomInput)
        splitCustomRow.addView(splitUnitSpinner)

        splitSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                splitCustomRow.visibility = if (position == splitPresets.size) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        splitPanel.addView(splitSpinner)
        splitPanel.addView(splitCustomRow)
        splitPanel.addView(makePillButton(getString(R.string.split_video_btn), R.drawable.ic_split, appliedTheme.primaryHex) {
            val firstVideo = selectedVideos.firstOrNull()
            if (firstVideo == null) {
                Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            } else {
                performSplit(firstVideo)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6.dp() }
        })
        contentLayout.addView(splitPanel)

        // 2F. COMPRESS PANEL (Compact: presets + logarithmic target size slider + Advanced button + Compress action)
        compressPanel = makeCard(6)
        val presetsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 5.dp() }
        }
        val presetEntries = listOf(
            CompressionPreset.HIGH to R.string.compress_preset_high,
            CompressionPreset.MEDIUM to R.string.compress_preset_medium,
            CompressionPreset.LOW to R.string.compress_preset_low,
            CompressionPreset.TARGET_SIZE to R.string.compress_preset_target
        )
        presetEntries.forEachIndexed { idx, (preset, labelRes) ->
            val chip = TextView(this).apply {
                text = getString(labelRes)
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(4.dp(), 5.dp(), 4.dp(), 5.dp())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < presetEntries.lastIndex) marginEnd = 4.dp()
                }
                setOnClickListener {
                    val updated = CompressionPrefs.load(this@MainActivity).copy(preset = preset)
                    CompressionPrefs.save(this@MainActivity, updated)
                    compressFilterEnabled = true
                    updateActiveFiltersUi()
                    refreshCompressPanelUi()
                }
            }
            compressPresetChips[preset] = chip
            presetsBar.addView(chip)
        }
        compressPanel.addView(presetsBar)

        compressTargetBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, 4.dp())
        }
        val targetHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        compressTargetValueText = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(appliedTheme.accentLight)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        compressQuickTargetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        targetHeader.addView(compressTargetValueText)
        targetHeader.addView(compressQuickTargetsRow)
        compressTargetBox.addView(targetHeader)

        compressTargetSeekBar = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val mb = CompressionPrefs.sliderProgressToMb(progress)
                    val updated = CompressionPrefs.load(this@MainActivity).copy(
                        preset = CompressionPreset.TARGET_SIZE,
                        targetSizeMb = mb
                    )
                    CompressionPrefs.save(this@MainActivity, updated)
                    compressFilterEnabled = true
                    updateActiveFiltersUi()
                    refreshCompressSummaryOnly()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        compressTargetBox.addView(compressTargetSeekBar)
        compressPanel.addView(compressTargetBox)

        compressSummaryText = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, 5.dp())
        }
        compressPanel.addView(compressSummaryText)

        val compressActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val advBtn = makePillButton(
            label = getString(R.string.compress_advanced_btn),
            iconRes = null,
            bgColor = appliedTheme.chipHex,
            strokeColor = appliedTheme.accentStrongHex,
            verticalPadDp = 7
        ) {
            suppressLeavePrompt = true
            startActivity(Intent(this@MainActivity, CompressionSettingsActivity::class.java))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 6.dp() }
        }
        val runCompressBtn = makePillButton(
            label = getString(R.string.compress_run_btn),
            iconRes = R.drawable.ic_compress,
            bgColor = appliedTheme.primaryHex,
            verticalPadDp = 7
        ) {
            if (selectedVideos.isEmpty()) {
                Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            } else {
                performCompress()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        compressActionRow.addView(advBtn)
        compressActionRow.addView(runCompressBtn)
        compressPanel.addView(compressActionRow)
        contentLayout.addView(compressPanel)

        // 3. Legacy mode/filter containers kept hidden; exposed via collapsible vertical side rail
        modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val modePickerBtnBg = GradientDrawable().apply {
            setColor(appliedTheme.card)
            cornerRadius = 12.dp().toFloat()
            setStroke(1.dp(), appliedTheme.accentStrong)
        }
        modePickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = modePickerBtnBg
            setPadding(12.dp(), 6.dp(), 12.dp(), 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 5.dp() }
            setOnClickListener { showEditModeDialog() }
        }
        modePickerRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_mode)
            layoutParams = LinearLayout.LayoutParams(16.dp(), 16.dp()).apply { marginEnd = 8.dp() }
        })
        activeModeButtonText = TextView(this).apply {
            text = getString(R.string.edit_mode_change, getString(currentMode.titleRes))
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        modePickerRow.addView(activeModeButtonText)
        modePickerRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            imageTintList = ColorStateList.valueOf(appliedTheme.accent)
            layoutParams = LinearLayout.LayoutParams(16.dp(), 16.dp())
        })
        modeBar.addView(modePickerRow)

        activeFiltersRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 4.dp() }
        }

        fun makeFilterChip(labelRes: Int, marginEndDp: Int, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = getString(labelRes)
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(3.dp(), 2.dp(), 3.dp(), 2.dp())
                layoutParams = LinearLayout.LayoutParams(0, 24.dp(), 1f).apply {
                    if (marginEndDp > 0) marginEnd = marginEndDp.dp()
                }
                setOnClickListener { onClick() }
            }
        }

        filterTimeChip = makeFilterChip(R.string.active_filter_time, 4) {
            if (selectedVideos.isEmpty()) {
                Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            } else {
                timeFilterEnabled = !timeFilterEnabled
                updateActiveFiltersUi()
            }
        }
        filterCropChip = makeFilterChip(R.string.active_filter_crop, 4) {
            if (cropFilterEnabled) {
                cropFilterEnabled = false
                updateActiveFiltersUi()
            } else if (currentCropConfig().isActive()) {
                cropFilterEnabled = true
                updateActiveFiltersUi()
            } else {
                switchEditMode(EditMode.CROP)
                Toast.makeText(this, getString(R.string.toast_choose_crop), Toast.LENGTH_SHORT).show()
            }
        }
        filterSilenceChip = makeFilterChip(R.string.active_filter_silence, 4) {
            silenceFilterEnabled = !silenceFilterEnabled
            updateActiveFiltersUi()
        }
        filterCompressChip = makeFilterChip(R.string.active_filter_compress, 0) {
            compressFilterEnabled = !compressFilterEnabled
            updateActiveFiltersUi()
        }

        activeFiltersRow.addView(filterTimeChip)
        activeFiltersRow.addView(filterCropChip)
        activeFiltersRow.addView(filterSilenceChip)
        activeFiltersRow.addView(filterCompressChip)
        modeBar.addView(activeFiltersRow)

        val fixedModesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        EditMode.entries.forEachIndexed { idx, mode ->
            val chipContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(1.dp(), 5.dp(), 1.dp(), 5.dp())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < EditMode.entries.lastIndex) marginEnd = 3.dp()
                }
                setOnClickListener { switchEditMode(mode) }
            }
            val iconView = ImageView(this).apply {
                setImageResource(mode.iconRes)
                layoutParams = LinearLayout.LayoutParams(15.dp(), 15.dp()).apply { bottomMargin = 2.dp() }
            }
            val lbl = TextView(this).apply {
                text = getString(mode.shortRes)
                textSize = 9.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            chipContainer.addView(iconView)
            chipContainer.addView(lbl)
            modeChipViews[mode] = chipContainer
            modeChipIcons[mode] = iconView
            modeChipLabels[mode] = lbl
            fixedModesRow.addView(chipContainer)
        }
        modeBar.addView(fixedModesRow)
        contentLayout.addView(modeBar)

        mainUiLayout.addView(contentLayout)
        rootStack.addView(mainUiLayout)

        sideRailHandle = buildSideRailHandle(dp)
        rootStack.addView(sideRailHandle)

        sideRailOverlay = buildSideRailOverlay(dp)
        sideRailOverlay.visibility = View.GONE
        rootStack.addView(sideRailOverlay)

        mainMenuOverlay = buildMainMenuOverlay(dp)
        mainMenuOverlay.visibility = View.GONE
        rootStack.addView(mainMenuOverlay)

        fullscreenContainer = buildFullscreenOverlay(dp)
        fullscreenContainer.visibility = View.GONE
        rootStack.addView(fullscreenContainer)

        setContentView(rootStack)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::mainMenuOverlay.isInitialized && mainMenuOverlay.visibility == View.VISIBLE) {
                    if (mainMenuScreen != MenuScreen.ROOT) {
                        renderMainMenuRoot()
                    } else {
                        hideMainMenu()
                    }
                } else if (::sideRailOverlay.isInitialized && sideRailOverlay.visibility == View.VISIBLE) {
                    hideSideRail()
                } else if (isFullscreen) {
                    exitFullscreen()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        initPlayer()
        setupFloatingBridge()
        requestNotificationPermissionIfNeeded()

        if (savedInstanceState != null) {
            restoreSavedState(savedInstanceState)
        } else {
            switchEditMode(EditMode.TRIM)
            handleIncomingIntent(intent)
        }
        refreshCompressPanelUi()
        applyOrientationLayout(resources.configuration.orientation)
        maybeAutoCheckUpdates()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun buildSideRailHandle(dp: Float): FrameLayout {
        fun Int.dp() = (this * dp).toInt()
        val handleBg = GradientDrawable().apply {
            setColor(appliedTheme.bar)
            cornerRadii = floatArrayOf(
                0f, 0f,
                16.dp().toFloat(), 16.dp().toFloat(),
                16.dp().toFloat(), 16.dp().toFloat(),
                0f, 0f
            )
            setStroke(1.dp(), appliedTheme.borderAccent)
        }
        return FrameLayout(this).apply {
            background = handleBg
            elevation = 8f * dp
            contentDescription = getString(R.string.rail_expand_desc)
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(
                28.dp(),
                84.dp(),
                Gravity.START or Gravity.CENTER_VERTICAL
            )
            setOnClickListener { showSideRail() }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = ColorStateList.valueOf(appliedTheme.accentLight)
                layoutParams = FrameLayout.LayoutParams(20.dp(), 20.dp(), Gravity.CENTER)
            })
        }
    }

    private fun buildSideRailOverlay(dp: Float): FrameLayout {
        fun Int.dp() = (this * dp).toInt()

        val overlay = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#44000000"))
            isClickable = true
            isFocusable = true
            setOnClickListener { hideSideRail() }
        }

        val railBg = GradientDrawable().apply {
            setColor(appliedTheme.bar)
            cornerRadii = floatArrayOf(
                0f, 0f,
                18.dp().toFloat(), 18.dp().toFloat(),
                18.dp().toFloat(), 18.dp().toFloat(),
                0f, 0f
            )
            setStroke(1.dp(), appliedTheme.borderAccent)
        }

        val railOuter = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = railBg
            elevation = 12f * dp
            isClickable = true
            isFocusable = true
            setPadding(6.dp(), 8.dp(), 6.dp(), 8.dp())
            layoutParams = FrameLayout.LayoutParams(
                74.dp(),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            )
        }

        // Collapse chevron at top
        val collapseBtn = FrameLayout(this).apply {
            contentDescription = getString(R.string.rail_collapse_desc)
            setPadding(0, 4.dp(), 0, 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                34.dp()
            ).apply { bottomMargin = 2.dp() }
            setOnClickListener { hideSideRail() }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_chevron_left)
                imageTintList = ColorStateList.valueOf(appliedTheme.accentLight)
                layoutParams = FrameLayout.LayoutParams(22.dp(), 22.dp(), Gravity.CENTER)
            })
        }
        railOuter.addView(collapseBtn)
        railOuter.addView(makeMenuDivider(dp))

        val railScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        sideRailPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 6.dp(), 0, 4.dp())
        }

        EditMode.entries.forEach { mode ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(2.dp(), 4.dp(), 2.dp(), 5.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 3.dp() }
                setOnClickListener {
                    switchEditMode(mode)
                    hideSideRail()
                }
            }
            val iconCircle = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(38.dp(), 38.dp()).apply {
                    bottomMargin = 2.dp()
                }
            }
            val iconImg = ImageView(this).apply {
                setImageResource(mode.iconRes)
                layoutParams = FrameLayout.LayoutParams(19.dp(), 19.dp(), Gravity.CENTER)
            }
            iconCircle.addView(iconImg)
            val label = TextView(this).apply {
                text = getString(mode.shortRes)
                textSize = 9.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            item.addView(iconCircle)
            item.addView(label)
            railModeContainers[mode] = iconCircle
            railModeIcons[mode] = iconImg
            railModeLabels[mode] = label
            sideRailPanel.addView(item)
        }

        sideRailPanel.addView(makeMenuDivider(dp))

        railFiltersBtn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(2.dp(), 6.dp(), 2.dp(), 4.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 2.dp() }
            setOnClickListener { toggleRailFilters() }
        }
        val filterCircle = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(appliedTheme.chip)
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            layoutParams = LinearLayout.LayoutParams(38.dp(), 38.dp()).apply {
                bottomMargin = 2.dp()
            }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_filters)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
                layoutParams = FrameLayout.LayoutParams(18.dp(), 18.dp(), Gravity.CENTER)
            })
        }
        railFiltersLabel = TextView(this).apply {
            text = getString(R.string.rail_filters_label)
            textSize = 9.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        railFiltersBtn.addView(filterCircle)
        railFiltersBtn.addView(railFiltersLabel)
        sideRailPanel.addView(railFiltersBtn)

        railScroll.addView(sideRailPanel)
        railOuter.addView(railScroll)

        // Pop-out filters card positioned to the right of the left-edge expanded rail
        val popupBg = GradientDrawable().apply {
            setColor(appliedTheme.card)
            cornerRadius = 16.dp().toFloat()
            setStroke(1.dp(), appliedTheme.borderAccent)
        }
        railFiltersPopup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = popupBg
            elevation = 12f * dp
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
            layoutParams = FrameLayout.LayoutParams(
                172.dp(),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            ).apply {
                marginStart = 82.dp()
            }
        }
        railFiltersPopup.addView(TextView(this).apply {
            text = getString(R.string.rail_filters_title)
            setTextColor(appliedTheme.accentLight)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(2.dp(), 0, 2.dp(), 8.dp())
        })

        // Re-parent existing filter chips into the pop-out vertical card
        fun moveChipToPopup(chip: TextView) {
            (chip.parent as? ViewGroup)?.removeView(chip)
            chip.textSize = 12.5f
            chip.setPadding(10.dp(), 8.dp(), 10.dp(), 8.dp())
            chip.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 6.dp() }
            railFiltersPopup.addView(chip)
        }
        moveChipToPopup(filterTimeChip)
        moveChipToPopup(filterCropChip)
        moveChipToPopup(filterSilenceChip)
        moveChipToPopup(filterCompressChip)

        overlay.addView(railFiltersPopup)
        overlay.addView(railOuter)
        return overlay
    }

    private fun toggleRailFilters() {
        isRailFiltersExpanded = !isRailFiltersExpanded
        if (::railFiltersPopup.isInitialized) {
            railFiltersPopup.visibility = if (isRailFiltersExpanded) View.VISIBLE else View.GONE
        }
    }

    private fun constrainSideRailHeight() {
        if (!::sideRailOverlay.isInitialized || sideRailOverlay.visibility != View.VISIBLE) return
        val dp = resources.displayMetrics.density
        val winH = if (::rootStack.isInitialized && rootStack.height > 0) rootStack.height else resources.displayMetrics.heightPixels
        val maxH = (winH - mainUiLayout.paddingTop - mainUiLayout.paddingBottom - (24 * dp).toInt()).coerceAtLeast((180 * dp).toInt())
        val railOuter = sideRailOverlay.getChildAt(1) ?: return
        val lp = railOuter.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = mainUiLayout.paddingLeft
        if (maxH > 0) {
            railOuter.post {
                val measured = railOuter.height
                if (measured > maxH && lp.height != maxH) {
                    lp.height = maxH
                    railOuter.layoutParams = lp
                } else if (lp.height != FrameLayout.LayoutParams.WRAP_CONTENT && measured < maxH) {
                    lp.height = FrameLayout.LayoutParams.WRAP_CONTENT
                    railOuter.layoutParams = lp
                }
            }
        }
    }

    private fun showSideRail() {
        hideMainMenu()
        if (!::sideRailOverlay.isInitialized) return
        val dp = resources.displayMetrics.density
        val railOuter = sideRailOverlay.getChildAt(1)
        val lp = railOuter.layoutParams as FrameLayout.LayoutParams
        lp.height = FrameLayout.LayoutParams.WRAP_CONTENT
        lp.leftMargin = mainUiLayout.paddingLeft
        railOuter.layoutParams = lp
        if (::sideRailPanel.isInitialized) {
            val scrollParent = sideRailPanel.parent as? ScrollView
            scrollParent?.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        (railFiltersPopup.layoutParams as? FrameLayout.LayoutParams)?.let { plp ->
            plp.marginStart = mainUiLayout.paddingLeft + (82 * dp).toInt()
            railFiltersPopup.layoutParams = plp
        }
        isRailFiltersExpanded = false
        railFiltersPopup.visibility = View.GONE
        refreshSideRailUi()
        sideRailHandle.visibility = View.GONE
        sideRailOverlay.visibility = View.VISIBLE
        constrainSideRailHeight()
    }

    private fun hideSideRail() {
        isRailFiltersExpanded = false
        if (::railFiltersPopup.isInitialized) {
            railFiltersPopup.visibility = View.GONE
        }
        if (::sideRailOverlay.isInitialized) {
            sideRailOverlay.visibility = View.GONE
        }
        if (::sideRailHandle.isInitialized && !isFullscreen) {
            sideRailHandle.visibility = View.VISIBLE
        }
    }

    private fun refreshSideRailUi() {
        val dp = resources.displayMetrics.density
        EditMode.entries.forEach { mode ->
            val selected = mode == currentMode
            val circle = railModeContainers[mode] ?: return@forEach
            val icon = railModeIcons[mode] ?: return@forEach
            val label = railModeLabels[mode] ?: return@forEach
            circle.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (selected) appliedTheme.primary else appliedTheme.chip)
                setStroke((1 * dp).toInt(), if (selected) appliedTheme.accentLight else appliedTheme.border)
            }
            icon.imageTintList = ColorStateList.valueOf(if (selected) Color.WHITE else Color.parseColor("#CBD5E1"))
            label.setTextColor(if (selected) appliedTheme.accentLight else Color.parseColor("#94A3B8"))
        }
        val activeCount = listOf(
            timeFilterEnabled,
            cropFilterEnabled && currentCropConfig().isActive(),
            silenceFilterEnabled,
            compressFilterEnabled
        ).count { it }
        if (::railFiltersLabel.isInitialized) {
            railFiltersLabel.text = if (activeCount > 0) {
                getString(R.string.rail_filters_count, activeCount)
            } else {
                getString(R.string.rail_filters_label)
            }
            railFiltersLabel.setTextColor(if (activeCount > 0) appliedTheme.accentLight else Color.parseColor("#CBD5E1"))
        }
    }

    private fun buildMainMenuOverlay(dp: Float): FrameLayout {
        fun Int.dp() = (this * dp).toInt()

        val overlay = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#33000000"))
            isClickable = true
            isFocusable = true
            setOnClickListener { hideMainMenu() }
        }

        val cardBg = GradientDrawable().apply {
            setColor(appliedTheme.card)
            cornerRadius = 16.dp().toFloat()
            setStroke(1.dp(), appliedTheme.border)
        }

        mainMenuCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            elevation = 10f * dp
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(
                228.dp(),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = 52.dp()
                marginEnd = 10.dp()
            }
        }

        renderMainMenuRoot()
        overlay.addView(mainMenuCard)
        return overlay
    }

    private fun makeMenuDivider(dp: Float): View {
        return View(this).apply {
            setBackgroundColor(appliedTheme.border)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt().coerceAtLeast(1)
            )
        }
    }

    private fun renderMainMenuRoot() {
        mainMenuScreen = MenuScreen.ROOT
        mainMenuCard.removeAllViews()
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        fun makeCalcFlowMenuItem(iconRes: Int, labelRes: Int, onClick: () -> Unit): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(18.dp(), 16.dp(), 18.dp(), 16.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener { onClick() }
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
                    layoutParams = LinearLayout.LayoutParams(22.dp(), 22.dp()).apply {
                        marginEnd = 16.dp()
                    }
                })
                addView(TextView(this@MainActivity).apply {
                    text = getString(labelRes)
                    setTextColor(Color.WHITE)
                    textSize = 15.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                })
            }
        }

        mainMenuCard.addView(makeCalcFlowMenuItem(R.drawable.ic_palette, R.string.menu_colors) {
            renderColorsSubmenu()
        })
        mainMenuCard.addView(makeMenuDivider(dp))
        mainMenuCard.addView(makeCalcFlowMenuItem(R.drawable.ic_language, R.string.menu_language) {
            renderLanguageSubmenu()
        })
        mainMenuCard.addView(makeMenuDivider(dp))
        mainMenuCard.addView(makeCalcFlowMenuItem(R.drawable.ic_support, R.string.menu_support) {
            hideMainMenu()
            suppressLeavePrompt = true
            startActivity(Intent(this@MainActivity, SupportActivity::class.java))
        })
        mainMenuCard.addView(makeMenuDivider(dp))
        mainMenuCard.addView(makeCalcFlowMenuItem(R.drawable.ic_info, R.string.about_title) {
            hideMainMenu()
            suppressLeavePrompt = true
            startActivity(Intent(this@MainActivity, AboutActivity::class.java))
        })
    }

    private fun renderColorsSubmenu() {
        mainMenuScreen = MenuScreen.COLORS
        mainMenuCard.removeAllViews()
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(), 15.dp(), 16.dp(), 15.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { renderMainMenuRoot() }
        }
        headerRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
            layoutParams = LinearLayout.LayoutParams(20.dp(), 20.dp()).apply {
                marginEnd = 12.dp()
            }
        })
        headerRow.addView(TextView(this).apply {
            text = getString(R.string.menu_colors)
            setTextColor(Color.WHITE)
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        mainMenuCard.addView(headerRow)
        mainMenuCard.addView(makeMenuDivider(dp))

        val palettes = AppThemePalette.entries
        palettes.forEachIndexed { idx, palette ->
            val isSelected = palette == appliedTheme
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(16.dp(), 14.dp(), 18.dp(), 14.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    hideMainMenu()
                    if (!isSelected) {
                        AppThemeManager.save(this@MainActivity, palette)
                        recreate()
                    }
                }
            }
            val swatchBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (palette == AppThemePalette.AMOLED) Color.BLACK else palette.primary)
                setStroke(2.dp(), palette.accentLight)
            }
            row.addView(View(this).apply {
                background = swatchBg
                layoutParams = LinearLayout.LayoutParams(16.dp(), 16.dp()).apply {
                    marginEnd = 14.dp()
                }
            })
            row.addView(TextView(this).apply {
                text = getString(palette.labelRes)
                setTextColor(if (isSelected) appliedTheme.accent else Color.WHITE)
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (isSelected) {
                row.addView(TextView(this).apply {
                    text = "✓"
                    setTextColor(appliedTheme.accent)
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                })
            }
            mainMenuCard.addView(row)
            if (idx < palettes.lastIndex) {
                mainMenuCard.addView(makeMenuDivider(dp))
            }
        }
    }

    private fun resolveActiveLanguageCode(): String {
        val appTags = AppCompatDelegate.getApplicationLocales().toLanguageTags().lowercase()
        val tag = if (appTags.isNotBlank()) {
            appTags
        } else {
            resources.configuration.locales[0]?.language?.lowercase() ?: "pt"
        }
        return when {
            tag.startsWith("en") -> "en"
            tag.startsWith("es") -> "es"
            else -> "pt"
        }
    }

    private fun renderLanguageSubmenu() {
        mainMenuScreen = MenuScreen.LANGUAGES
        mainMenuCard.removeAllViews()
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(), 15.dp(), 16.dp(), 15.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { renderMainMenuRoot() }
        }
        headerRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
            layoutParams = LinearLayout.LayoutParams(20.dp(), 20.dp()).apply {
                marginEnd = 12.dp()
            }
        })
        headerRow.addView(TextView(this).apply {
            text = getString(R.string.menu_language)
            setTextColor(Color.WHITE)
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        mainMenuCard.addView(headerRow)
        mainMenuCard.addView(makeMenuDivider(dp))

        val activeCode = resolveActiveLanguageCode()
        val languages = listOf(
            "pt" to R.string.language_pt,
            "en" to R.string.language_en,
            "es" to R.string.language_es
        )

        languages.forEachIndexed { idx, (code, labelRes) ->
            val isSelected = code == activeCode
            val accentColor = appliedTheme.accent
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(18.dp(), 16.dp(), 18.dp(), 16.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    hideMainMenu()
                    if (!isSelected) {
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(code))
                    }
                }
            }
            row.addView(TextView(this).apply {
                text = getString(labelRes)
                setTextColor(if (isSelected) accentColor else Color.WHITE)
                textSize = 15.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (isSelected) {
                row.addView(TextView(this).apply {
                    text = "✓"
                    setTextColor(accentColor)
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                })
            }
            mainMenuCard.addView(row)
            if (idx < languages.lastIndex) {
                mainMenuCard.addView(makeMenuDivider(dp))
            }
        }
    }

    private fun toggleMainMenu() {
        if (mainMenuOverlay.visibility == View.VISIBLE) {
            hideMainMenu()
        } else {
            hideSideRail()
            renderMainMenuRoot()
            val dp = resources.displayMetrics.density
            val topBarBottom = mainUiLayout.paddingTop + topBar.height
            val lp = mainMenuCard.layoutParams as FrameLayout.LayoutParams
            lp.topMargin = if (topBarBottom > 0) topBarBottom + (4 * dp).toInt() else (52 * dp).toInt()
            lp.marginEnd = mainUiLayout.paddingRight + (10 * dp).toInt()
            mainMenuCard.layoutParams = lp
            mainMenuOverlay.visibility = View.VISIBLE
        }
    }

    private fun hideMainMenu() {
        mainMenuScreen = MenuScreen.ROOT
        if (::mainMenuOverlay.isInitialized) {
            mainMenuOverlay.visibility = View.GONE
        }
    }

    private fun refreshCompressPanelUi() {
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()
        val cfg = CompressionPrefs.load(this)

        compressPresetChips.forEach { (preset, chip) ->
            val selected = preset == cfg.preset
            val bg = GradientDrawable().apply {
                setColor(if (selected) appliedTheme.primary else appliedTheme.bar)
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), if (selected) appliedTheme.accent else appliedTheme.border)
            }
            chip.background = bg
            chip.setTextColor(if (selected) Color.WHITE else Color.parseColor("#94A3B8"))
        }

        compressTargetBox.visibility = if (cfg.preset == CompressionPreset.TARGET_SIZE) View.VISIBLE else View.GONE
        compressTargetSeekBar.progress = CompressionPrefs.mbToSliderProgress(cfg.targetSizeMb)

        compressQuickTargetsRow.removeAllViews()
        val quickTargets = CompressionPrefs.getQuickTargetsMb(this)
        quickTargets.forEachIndexed { idx, mb ->
            val pillBg = GradientDrawable().apply {
                setColor(appliedTheme.chip)
                cornerRadius = 8.dp().toFloat()
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            val btn = TextView(this).apply {
                text = "${mb}MB"
                setTextColor(Color.WHITE)
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = pillBg
                setPadding(7.dp(), 3.dp(), 7.dp(), 3.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx < quickTargets.lastIndex) marginEnd = 4.dp()
                }
                setOnClickListener {
                    val updated = CompressionPrefs.load(this@MainActivity).copy(
                        preset = CompressionPreset.TARGET_SIZE,
                        targetSizeMb = mb.toFloat()
                    )
                    CompressionPrefs.save(this@MainActivity, updated)
                    compressTargetSeekBar.progress = CompressionPrefs.mbToSliderProgress(mb.toFloat())
                    compressFilterEnabled = true
                    updateActiveFiltersUi()
                    refreshCompressSummaryOnly()
                }
            }
            compressQuickTargetsRow.addView(btn)
        }

        refreshCompressSummaryOnly()
    }

    private fun refreshCompressSummaryOnly() {
        val cfg = CompressionPrefs.load(this)
        compressTargetValueText.text = getString(R.string.compress_target_value, cfg.targetSizeMb)
        val firstUri = selectedVideos.firstOrNull()
        val resText = when {
            cfg.maxHeight == CompressionConfig.RESOLUTION_KEEP_ORIGINAL -> getString(R.string.compress_original_short)
            cfg.maxHeight > 0 -> "${cfg.maxHeight}p"
            else -> getString(R.string.compress_auto_short)
        }
        val fpsText = if (cfg.targetFps > 0) "${cfg.targetFps}fps" else getString(R.string.compress_auto_short)
        val audioText = if (cfg.removeAudio) getString(R.string.compress_no_audio_short) else "${cfg.audioBitrateKbps}k"
        val baseLine = "${cfg.codec.tag.uppercase()} • $resText • $fpsText • $audioText"
        if (firstUri != null) {
            val origBytes = StorageHelper.readFileSizeBytes(this, firstUri)
            val plan = cfg.resolveForVideo(this, firstUri)
            val estStr = CompressionPrefs.formatBytes(plan.estimatedBytes)
            val origStr = CompressionPrefs.formatBytes(origBytes)
            val warn = if (plan.warningMessage != null) " ⚠ ${plan.warningMessage}" else ""
            compressSummaryText.text = "$baseLine\n${getString(R.string.compress_estimate_line, origStr, estStr)}$warn"
        } else {
            val savedTotal = CompressionPrefs.formatBytes(CompressionPrefs.getTotalSavedBytes(this))
            compressSummaryText.text = "$baseLine • ${getString(R.string.compress_total_saved, savedTotal)}"
        }
    }

    private fun buildTrimActionRow(dp: Float): LinearLayout {
        fun Int.dp() = (this * dp).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeIconActionBtn(iconRes: Int, descRes: Int, marginEndDp: Int, action: () -> Unit): LinearLayout {
            val bg = GradientDrawable().apply {
                setColor(appliedTheme.chip)
                cornerRadius = 12.dp().toFloat()
                setStroke(1.dp(), appliedTheme.accentStrong)
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = bg
                contentDescription = getString(descRes)
                setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp())
                layoutParams = LinearLayout.LayoutParams(0, 36.dp(), 1f).apply {
                    if (marginEndDp > 0) marginEnd = marginEndDp.dp()
                }
                setOnClickListener { action() }
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(iconRes)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        20.dp()
                    )
                })
            }
        }

        row.addView(makeIconActionBtn(R.drawable.ic_mark_start, R.string.mark_start_now, 6) {
            markStartFromPlayback()
        })
        row.addView(makeIconActionBtn(R.drawable.ic_mark_end, R.string.mark_end_now, 6) {
            markEndFromPlayback()
        })
        row.addView(makeIconActionBtn(R.drawable.ic_clock, R.string.exact_time_dialog_title, 6) {
            showExactTimeDialog()
        })
        val removeStartBtn = makeIconActionBtn(R.drawable.ic_remove_start, R.string.mark_remove_start_now, 6) {
            markRemoveStartFromPlayback()
        }
        removeStartButtons.add(removeStartBtn)
        row.addView(removeStartBtn)
        val removeEndBtn = makeIconActionBtn(R.drawable.ic_remove_end, R.string.mark_remove_end_now, 6) {
            markRemoveEndFromPlayback()
        }
        removeEndButtons.add(removeEndBtn)
        row.addView(removeEndBtn)
        val undoBtn = makeIconActionBtn(R.drawable.ic_undo, R.string.undo_removed_segment, 0) {
            undoLastRemovedSegment()
        }.apply {
            val hasUndo = pendingRemoveStartMs != null || removedSegments.isNotEmpty()
            alpha = if (hasUndo) 1.0f else 0.4f
            isEnabled = hasUndo
        }
        undoButtons.add(undoBtn)
        row.addView(undoBtn)

        return row
    }

    private fun buildPreviewApprovalBar(dp: Float): Triple<LinearLayout, TextView, TextView> {
        fun Int.dp() = (this * dp).toInt()
        val barBg = GradientDrawable().apply {
            setColor(appliedTheme.bar)
            cornerRadius = 12.dp().toFloat()
            setStroke(1.dp(), appliedTheme.accentStrong)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = barBg
            setPadding(10.dp(), 6.dp(), 8.dp(), 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 6.dp()
            }
        }
        val infoText = TextView(this).apply {
            text = ""
            setTextColor(appliedTheme.accentLight)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 6.dp()
            }
        }
        val backBtn = TextView(this).apply {
            text = getString(R.string.preview_back_edit)
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(appliedTheme.chip)
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            setPadding(10.dp(), 6.dp(), 10.dp(), 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 6.dp() }
            setOnClickListener { stopLivePreview() }
        }
        val approveText = TextView(this).apply {
            text = getString(R.string.preview_approve_save)
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(appliedTheme.primary)
                cornerRadius = 10.dp().toFloat()
            }
            setPadding(12.dp(), 6.dp(), 12.dp(), 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { approveRenderedPreview() }
        }
        bar.addView(infoText)
        bar.addView(backBtn)
        bar.addView(approveText)
        return Triple(bar, infoText, approveText)
    }

    private fun buildFullscreenOverlay(dp: Float): FrameLayout {
        fun Int.dp() = (this * dp).toInt()
        val container = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
        }

        val fsColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val fsTopStack = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        fullscreenVideoHost = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        fsTopStack.addView(fullscreenVideoHost)

        val topOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#990F1722"))
            setPadding(12.dp(), 8.dp(), 10.dp(), 8.dp())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }
        fullscreenTimeText = TextView(this).apply {
            text = getString(R.string.cut_duration_counter, "00:00.00", "00:30.00")
            setTextColor(appliedTheme.accentLight)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = 8.dp()
            }
        }

        val fsJogWheelView = JogWheelView(this).apply {
            contentDescription = getString(R.string.jog_wheel_desc)
            applyThemeColors(appliedTheme.accentStrong, appliedTheme.accentStrong)
            layoutParams = LinearLayout.LayoutParams(0, 32.dp(), 1f).apply {
                marginEnd = 8.dp()
            }
            onInteractionStart = {
                beginJogInteraction()
            }
            onStepSingleFrame = { dir ->
                stepSingleFrame(dir)
            }
            onStepFrame = { delta ->
                scrubByFrames(delta)
            }
            onInteractionEnd = {
                endJogInteraction()
            }
        }
        fullscreenJogWheel = fsJogWheelView

        fullscreenSpeedBtn = TextView(this).apply {
            text = formatSpeedShort(currentSpeed)
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(appliedTheme.chipActive)
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), appliedTheme.accentStrong)
            }
            setPadding(10.dp(), 0, 10.dp(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                30.dp()
            ).apply { marginEnd = 6.dp() }
            setOnClickListener { showSpeedDialog() }
        }

        val fsPreviewBtn = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(appliedTheme.chipActive)
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            contentDescription = getString(R.string.preview_live_btn)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(34.dp(), 30.dp()).apply {
                marginEnd = 6.dp()
            }
            setOnClickListener { toggleLivePreview() }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_preview)
                layoutParams = FrameLayout.LayoutParams(18.dp(), 18.dp(), Gravity.CENTER)
            })
        }
        previewButtons.add(fsPreviewBtn)

        val fsGenerateBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(appliedTheme.primary)
                cornerRadius = 10.dp().toFloat()
            }
            contentDescription = getString(R.string.btn_generate_video)
            setPadding(12.dp(), 0, 12.dp(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                30.dp()
            ).apply { marginEnd = 6.dp() }
            setOnClickListener { triggerTrimAction() }
        }
        fsGenerateBtn.addView(TextView(this).apply {
            text = getString(R.string.btn_generate_short)
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            maxLines = 1
        })

        val exitBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(appliedTheme.chipActive)
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            setPadding(9.dp(), 0, 10.dp(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                30.dp()
            )
            setOnClickListener { exitFullscreen() }
        }
        exitBtn.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_fullscreen_exit)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(15.dp(), 15.dp()).apply { marginEnd = 4.dp() }
        })
        exitBtn.addView(TextView(this).apply {
            text = getString(R.string.fullscreen_exit)
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })

        topOverlay.addView(fullscreenTimeText)
        topOverlay.addView(fsJogWheelView)
        topOverlay.addView(fullscreenSpeedBtn)
        topOverlay.addView(fsPreviewBtn)
        topOverlay.addView(fsGenerateBtn)
        topOverlay.addView(exitBtn)
        fsTopStack.addView(topOverlay)
        fsColumn.addView(fsTopStack)

        val builtFsApproval = buildPreviewApprovalBar(dp)
        fsPreviewApprovalBar = builtFsApproval.first.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.apply {
                topMargin = 0
                leftMargin = 10.dp()
                rightMargin = 10.dp()
                bottomMargin = 4.dp()
            }
            visibility = View.GONE
        }
        fsPreviewApprovalInfo = builtFsApproval.second
        fsPreviewApproveBtnText = builtFsApproval.third
        fsColumn.addView(fsPreviewApprovalBar)

        val bottomOverlay = buildTrimActionRow(dp).apply {
            setBackgroundColor(appliedTheme.bar)
            setPadding(14.dp(), 6.dp(), 14.dp(), 8.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        fsColumn.addView(bottomOverlay)
        container.addView(fsColumn)

        return container
    }

    private fun enterFullscreen() {
        if (isFullscreen) return
        if (selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        val player = exoPlayer
        val wasPlaying = player?.isPlaying == true
        isFullscreen = true
        (playerView.parent as? ViewGroup)?.removeView(playerView)
        fullscreenVideoHost.addView(
            playerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        if (::scrubOverlayView.isInitialized) {
            (scrubOverlayView.parent as? ViewGroup)?.removeView(scrubOverlayView)
            fullscreenVideoHost.addView(
                scrubOverlayView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        playerView.player = null
        playerView.player = player
        playerView.requestLayout()
        player?.playWhenReady = wasPlaying

        fullscreenSpeedBtn.text = formatSpeedShort(currentSpeed)
        hideSideRail()
        if (::sideRailHandle.isInitialized) {
            sideRailHandle.visibility = View.GONE
        }
        fullscreenContainer.visibility = View.VISIBLE
        mainUiLayout.visibility = View.GONE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun exitFullscreen() {
        if (!isFullscreen) return
        val player = exoPlayer
        val wasPlaying = player?.isPlaying == true
        isFullscreen = false
        (playerView.parent as? ViewGroup)?.removeView(playerView)
        previewFrame.addView(
            playerView,
            0,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        if (::scrubOverlayView.isInitialized) {
            (scrubOverlayView.parent as? ViewGroup)?.removeView(scrubOverlayView)
            previewFrame.addView(
                scrubOverlayView,
                1,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        playerView.player = null
        playerView.player = player
        playerView.requestLayout()
        player?.playWhenReady = wasPlaying

        fullscreenContainer.visibility = View.GONE
        mainUiLayout.visibility = View.VISIBLE
        if (::sideRailHandle.isInitialized) {
            sideRailHandle.visibility = View.VISIBLE
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        previewWrapper.post { updatePlayerAspectLayout() }
        timelineTrimView.invalidate()
        refreshCounterNow()
    }

    private fun updatePlayerAspectLayout() {
        if (isFullscreen) return
        val wrapperW = previewWrapper.width
        val wrapperH = previewWrapper.height
        if (wrapperW <= 0 || wrapperH <= 0) return

        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val cardLp = previewCard.layoutParams as? ViewGroup.MarginLayoutParams
        val cardVertMargins = (cardLp?.topMargin ?: 0) + (cardLp?.bottomMargin ?: 0)
        val availW = (wrapperW - previewCard.paddingLeft - previewCard.paddingRight - (cardLp?.leftMargin ?: 0) - (cardLp?.rightMargin ?: 0)).coerceAtLeast(1)

        val hintH = if (previewHintText.visibility == View.VISIBLE) {
            previewHintText.measuredHeight.takeIf { it > 0 } ?: 18.dp()
        } else 0
        val stripH = playerControlsStrip.measuredHeight.takeIf { it > 0 } ?: 54.dp()
        val approvalH = if (::previewApprovalBar.isInitialized && previewApprovalBar.visibility == View.VISIBLE) {
            (previewApprovalBar.measuredHeight.takeIf { it > 0 } ?: 42.dp()) + 6.dp()
        } else 0
        val actionH = if (trimActionRow.visibility == View.VISIBLE) {
            trimActionRow.measuredHeight.takeIf { it > 0 } ?: 40.dp()
        } else 0
        val cardChromeH = previewCard.paddingTop + previewCard.paddingBottom + cardVertMargins + hintH + stripH + approvalH + actionH
        val availH = (wrapperH - cardChromeH).coerceAtLeast(64.dp())

        val ratio = currentVideoAspectRatio.coerceIn(0.25f, 4.0f)
        var targetW = availW
        var targetH = (targetW / ratio).roundToInt()
        if (targetH > availH) {
            targetH = availH
            targetW = (targetH * ratio).roundToInt().coerceAtMost(availW)
        }
        targetW = targetW.coerceAtLeast(1)
        targetH = targetH.coerceAtLeast(1)

        val lp = previewFrame.layoutParams as FrameLayout.LayoutParams
        if (lp.width != targetW || lp.height != targetH || lp.gravity != Gravity.CENTER) {
            lp.width = targetW
            lp.height = targetH
            lp.gravity = Gravity.CENTER
            previewFrame.layoutParams = lp
            playerView.requestLayout()
            cropOverlayView.requestLayout()
        }
        reapplyCropPresetIfNeeded()
    }

    private fun reapplyCropPresetIfNeeded() {
        val pos = cropSpinner.selectedItemPosition
        val preset = CropPreset.entries.getOrElse(pos) { CropPreset.ORIGINAL }
        if (preset != CropPreset.ORIGINAL && preset != CropPreset.FREE) {
            cropOverlayView.applyPresetRatio(preset.targetRatio, currentVideoAspectRatio)
            syncCropInputsFromOverlay()
        }
    }

    private fun syncCropInputsFromOverlay() {
        isUpdatingCropFields = true
        cropLeftInput.setText((cropOverlayView.leftFrac * 100f).roundToInt().toString())
        cropTopInput.setText((cropOverlayView.topFrac * 100f).roundToInt().toString())
        cropRightInput.setText((cropOverlayView.rightFrac * 100f).roundToInt().toString())
        cropBottomInput.setText((cropOverlayView.bottomFrac * 100f).roundToInt().toString())
        isUpdatingCropFields = false
    }

    private fun showExactTimeDialog() {
        if (selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp(), 14.dp(), 20.dp(), 6.dp())
        }

        fun makeNumBox(hintRes: Int, initialVal: Long): EditText {
            val bg = GradientDrawable().apply {
                setColor(appliedTheme.bg)
                cornerRadius = 8.dp().toFloat()
                setStroke(1.dp(), appliedTheme.borderAccent)
            }
            return EditText(this).apply {
                hint = getString(hintRes)
                setText(String.format("%02d", initialVal))
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 14f
                gravity = Gravity.CENTER
                background = bg
                setPadding(6.dp(), 8.dp(), 6.dp(), 8.dp())
                inputType = InputType.TYPE_CLASS_NUMBER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 6.dp()
                }
            }
        }

        fun splitToMinSecFr(ms: Long): Triple<Long, Long, Long> {
            val totalSec = ms / 1000L
            val mins = totalSec / 60L
            val secs = totalSec % 60L
            val fr = (((ms % 1000L) * currentFps) / 1000L).coerceIn(0L, (currentFps - 1).toLong())
            return Triple(mins, secs, fr)
        }

        val (sM, sS, sF) = splitToMinSecFr(timelineTrimView.startMs)
        val (eM, eS, eF) = splitToMinSecFr(timelineTrimView.endMs)

        val startMinEd = makeNumBox(R.string.unit_min, sM)
        val startSecEd = makeNumBox(R.string.unit_sec, sS)
        val startFrEd = makeNumBox(R.string.unit_frame, sF)

        val endMinEd = makeNumBox(R.string.unit_min, eM)
        val endSecEd = makeNumBox(R.string.unit_sec, eS)
        val endFrEd = makeNumBox(R.string.unit_frame, eF)

        fun addTimeRow(labelRes: Int, mEd: EditText, sEd: EditText, fEd: EditText) {
            root.addView(TextView(this).apply {
                text = "${getString(labelRes)} (${getString(R.string.unit_min)}:${getString(R.string.unit_sec)}:${getString(R.string.unit_frame)})"
                setTextColor(appliedTheme.accentLight)
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 6.dp(), 0, 4.dp())
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(mEd)
            row.addView(sEd)
            row.addView(fEd)
            root.addView(row)
        }

        addTimeRow(R.string.trim_start_label, startMinEd, startSecEd, startFrEd)
        addTimeRow(R.string.trim_end_label, endMinEd, endSecEd, endFrEd)

        AlertDialog.Builder(this)
            .setTitle(R.string.exact_time_dialog_title)
            .setView(root)
            .setPositiveButton(R.string.exact_time_apply) { _, _ ->
                fun toMs(mEd: EditText, sEd: EditText, fEd: EditText): Long {
                    val m = mEd.text.toString().toLongOrNull() ?: 0L
                    val s = sEd.text.toString().toLongOrNull() ?: 0L
                    val f = fEd.text.toString().toLongOrNull() ?: 0L
                    val frameMs = (f * 1000L) / max(1, currentFps)
                    return (m * 60_000L) + (s * 1000L) + frameMs
                }
                val newStart = toMs(startMinEd, startSecEd, startFrEd)
                val newEnd = toMs(endMinEd, endSecEd, endFrEd)
                if (newStart < 0L || newEnd <= newStart) {
                    Toast.makeText(this, getString(R.string.toast_invalid_time), Toast.LENGTH_SHORT).show()
                } else {
                    hasUserRange = true
                    timeFilterEnabled = true
                    timelineTrimView.updateRange(newStart, newEnd, notify = false)
                    val clampedStart = newStart.coerceIn(0L, currentPlayerMaxPosMs())
                    virtualScrubPosUs = clampedStart * 1000L
                    requestCoalescedExactSeek(clampedStart)
                    updateActiveFiltersUi()
                    updatePlayheadAndCounters(clampedStart)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun resolveShareableUri(): Uri? {
        VideoProcessingService.lastSavedUri?.let { return it }
        val localPath = VideoProcessingService.lastSavedLocalPath ?: return null
        val file = File(localPath)
        if (!file.exists()) return null
        return try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (_: Exception) {
            null
        }
    }

    private fun shareLastVideo() {
        val shareUri = resolveShareableUri()
        if (shareUri == null) {
            Toast.makeText(this, getString(R.string.share_unavailable), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            suppressLeavePrompt = true
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, shareUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.share_video)))
        } catch (_: Exception) {
            suppressLeavePrompt = false
            Toast.makeText(this, getString(R.string.share_unavailable), Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestDeleteOriginalIfEnabled() {
        if (!VideoProcessingService.lastShouldOfferDeleteOriginal) return
        val sources = VideoProcessingService.lastSourceUris
        if (sources.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mediaUris = sources.filter { it.authority == "media" }
            if (mediaUris.isNotEmpty()) {
                try {
                    suppressLeavePrompt = true
                    val pi = MediaStore.createDeleteRequest(contentResolver, mediaUris)
                    deleteOriginalLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } catch (_: Exception) {
                    suppressLeavePrompt = false
                }
            }
        }
    }

    private fun showCompletionDialog(message: String) {
        if (isFinishing || isDestroyed) return
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.done_dialog_title)
            .setMessage(message)
            .setPositiveButton(R.string.ok) { _, _ ->
                requestDeleteOriginalIfEnabled()
            }
            .setNeutralButton(R.string.open_folder) { _, _ ->
                openOutputFolder()
            }
        if (resolveShareableUri() != null) {
            builder.setNegativeButton(R.string.share_video) { _, _ ->
                shareLastVideo()
            }
        }
        builder.show()
        refreshCompressSummaryOnly()
    }

    private fun openOutputFolder() {
        val treeUri = StorageHelper.getOutputFolderUri(this)
        val candidates = mutableListOf<Intent>()

        if (treeUri != null) {
            try {
                val docId = DocumentsContract.getTreeDocumentId(treeUri)
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                candidates.add(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                )
            } catch (_: Exception) {
            }
            candidates.add(Intent(Intent.ACTION_VIEW, treeUri).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } else {
            val moviesDocUri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3AMovies")
            candidates.add(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(moviesDocUri, DocumentsContract.Document.MIME_TYPE_DIR)
                }
            )
            candidates.add(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse("content://com.android.externalstorage.documents/root/primary"), DocumentsContract.Document.MIME_TYPE_DIR)
                }
            )
        }

        for (intent in candidates) {
            try {
                suppressLeavePrompt = true
                startActivity(intent)
                return
            } catch (_: Exception) {
                suppressLeavePrompt = false
            }
        }
        Toast.makeText(this, getString(R.string.open_folder_unavailable), Toast.LENGTH_SHORT).show()
    }

    private fun showSpeedDialog() {
        val checkedIdx = speedValues.indexOfFirst { it == currentSpeed }.coerceAtLeast(2)
        AlertDialog.Builder(this)
            .setTitle(R.string.speed_dialog_title)
            .setSingleChoiceItems(speedLabels, checkedIdx) { dialog, which ->
                currentSpeed = speedValues[which]
                exoPlayer?.setPlaybackSpeed(currentSpeed)
                val shortText = formatSpeedShort(currentSpeed)
                speedBtnText.text = shortText
                fullscreenSpeedBtn.text = shortText
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun formatSpeedShort(speed: Float): String {
        return when (speed) {
            0.5f -> "0,5x"
            0.75f -> "0,75x"
            1.0f -> "1x"
            1.5f -> "1,5x"
            2.0f -> "2x"
            2.5f -> "2,5x"
            3.0f -> "3x"
            else -> "${speed}x"
        }
    }

    private fun launchFloatingWindow() {
        suppressLeavePrompt = true
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, getString(R.string.floating_permission_hint), Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            if (runCatching { startActivity(intent) }.isFailure) {
                val details = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
                runCatching { startActivity(details) }
            }
            return
        }
        val svcIntent = Intent(this, FloatingWindowService::class.java).apply {
            action = FloatingWindowService.ACTION_SHOW_OVERLAY
        }
        startService(svcIntent)
        moveTaskToBack(true)
    }

    private fun setupFloatingBridge() {
        FloatingBridge.onTogglePlay = {
            runOnUiThread {
                val p = exoPlayer ?: return@runOnUiThread
                if (p.isPlaying) p.pause() else p.play()
            }
        }
        FloatingBridge.onMarkStart = {
            runOnUiThread { markStartFromPlayback() }
        }
        FloatingBridge.onMarkEnd = {
            runOnUiThread { markEndFromPlayback() }
        }
        FloatingBridge.onKeepBackground = {
            runOnUiThread { showBackgroundStandbyNotification() }
        }
        FloatingBridge.onCloseApp = {
            runOnUiThread {
                cancelLeavePromptNotification()
                cancelBackgroundStandbyNotification()
                finishAndRemoveTask()
            }
        }
        FloatingBridge.getStatusSummary = {
            if (selectedVideos.isEmpty()) {
                getString(R.string.floating_ready)
            } else {
                buildLiveCounterText(currentEffectivePositionMs())
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (suppressLeavePrompt || isFinishing || isDestroyed || isChangingConfigurations) return
        if (VideoProcessingService.isRunning || FloatingWindowService.isRunning) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return

        if (Settings.canDrawOverlays(this)) {
            try {
                startService(Intent(this, FloatingWindowService::class.java).apply {
                    action = FloatingWindowService.ACTION_SHOW_LEAVE_PROMPT
                })
            } catch (_: Exception) {
            }
        } else {
            showLeavePromptNotification()
        }
    }

    private fun showLeavePromptNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(LEAVE_CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            LEAVE_CHANNEL_ID,
                            getString(R.string.leave_notif_channel_name),
                            NotificationManager.IMPORTANCE_HIGH
                        )
                    )
                }
            }

            val floatIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_REQUEST_FLOAT, true)
            }
            val floatPi = PendingIntent.getActivity(
                this,
                7203,
                floatIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val closeIntent = Intent(ACTION_LEAVE_CLOSE).setPackage(packageName)
            val closePi = PendingIntent.getBroadcast(
                this,
                7204,
                closeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val bgIntent = Intent(ACTION_LEAVE_BACKGROUND).setPackage(packageName)
            val bgPi = PendingIntent.getBroadcast(
                this,
                7206,
                bgIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = NotificationCompat.Builder(this, LEAVE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_cut)
                .setContentTitle(getString(R.string.leave_prompt_title))
                .setContentText(getString(R.string.leave_prompt_message))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(floatPi)
                .addAction(0, getString(R.string.leave_prompt_keep_floating), floatPi)
                .addAction(0, getString(R.string.leave_prompt_background), bgPi)
                .addAction(0, getString(R.string.leave_prompt_close), closePi)
                .build()

            nm.notify(LEAVE_NOTIF_ID, notif)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    private fun cancelLeavePromptNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.cancel(LEAVE_NOTIF_ID)
        } catch (_: Exception) {
        }
    }

    private fun showBackgroundStandbyNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(BG_CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            BG_CHANNEL_ID,
                            getString(R.string.bg_notif_channel_name),
                            NotificationManager.IMPORTANCE_LOW
                        )
                    )
                }
            }

            val openIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPi = PendingIntent.getActivity(
                this,
                7207,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val floatIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_REQUEST_FLOAT, true)
            }
            val floatPi = PendingIntent.getActivity(
                this,
                7208,
                floatIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val closeIntent = Intent(ACTION_LEAVE_CLOSE).setPackage(packageName)
            val closePi = PendingIntent.getBroadcast(
                this,
                7209,
                closeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = NotificationCompat.Builder(this, BG_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_cut)
                .setContentTitle(getString(R.string.bg_standby_title))
                .setContentText(getString(R.string.bg_standby_message))
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(openPi)
                .addAction(0, getString(R.string.floating_open_app), openPi)
                .addAction(0, getString(R.string.leave_prompt_keep_floating), floatPi)
                .addAction(0, getString(R.string.leave_prompt_close), closePi)
                .build()

            nm.notify(BG_NOTIF_ID, notif)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    private fun cancelBackgroundStandbyNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.cancel(BG_NOTIF_ID)
        } catch (_: Exception) {
        }
    }

    private fun switchEditMode(mode: EditMode) {
        currentMode = mode
        activeModeButtonText.text = getString(R.string.edit_mode_change, getString(mode.titleRes))

        val dp = resources.displayMetrics.density
        modeChipViews.forEach { (m, box) ->
            val selected = m == mode
            val bg = GradientDrawable().apply {
                setColor(if (selected) appliedTheme.primary else appliedTheme.card)
                cornerRadius = 12f * dp
                setStroke((1 * dp).toInt(), if (selected) appliedTheme.accent else appliedTheme.border)
            }
            box.background = bg
            modeChipLabels[m]?.setTextColor(if (selected) Color.WHITE else Color.parseColor("#94A3B8"))
        }

        val isCutMode = mode == EditMode.TRIM || mode == EditMode.REMOVE
        trimActionRow.visibility = if (isCutMode) View.VISIBLE else View.GONE
        trimPanel.visibility = if (isCutMode) View.VISIBLE else View.GONE
        cropPanel.visibility = if (mode == EditMode.CROP) View.VISIBLE else View.GONE
        mergePanel.visibility = if (mode == EditMode.MERGE) View.VISIBLE else View.GONE
        silencePanel.visibility = if (mode == EditMode.SILENCE) View.VISIBLE else View.GONE
        splitPanel.visibility = if (mode == EditMode.SPLIT) View.VISIBLE else View.GONE
        compressPanel.visibility = if (mode == EditMode.COMPRESS) View.VISIBLE else View.GONE

        cropOverlayView.visibility = if (mode == EditMode.CROP) View.VISIBLE else View.GONE
        if (mode == EditMode.CROP) {
            if (cropSpinner.selectedItemPosition == CropPreset.ORIGINAL.ordinal) {
                isUpdatingCropFields = true
                lastSelectedCropPresetIdx = CropPreset.FREE.ordinal
                cropSpinner.setSelection(CropPreset.FREE.ordinal, false)
                cropOverlayView.setRectPercent(5f, 5f, 95f, 95f)
                isUpdatingCropFields = false
                syncCropInputsFromOverlay()
            } else {
                reapplyCropPresetIfNeeded()
            }
        }
        if (mode == EditMode.MERGE) {
            rebuildMergeOrderList()
        }
        if (mode == EditMode.COMPRESS) {
            refreshCompressPanelUi()
        }
        updateRemovedSegmentsUi()
        updateActiveFiltersUi()
        refreshSideRailUi()
        refreshCounterNow()
        previewWrapper.post { updatePlayerAspectLayout() }
    }

    private fun updateActiveFiltersUi() {
        val dp = resources.displayMetrics.density
        fun styleChip(chip: TextView, labelRes: Int, enabled: Boolean) {
            val bg = GradientDrawable().apply {
                setColor(if (enabled) appliedTheme.primaryDark else appliedTheme.bar)
                cornerRadius = 10f * dp
                setStroke((1 * dp).toInt(), if (enabled) appliedTheme.accent else appliedTheme.border)
            }
            chip.background = bg
            val base = getString(labelRes)
            chip.text = if (enabled) getString(R.string.active_filter_on, base) else base
            chip.setTextColor(if (enabled) Color.WHITE else Color.parseColor("#94A3B8"))
        }
        styleChip(filterTimeChip, R.string.active_filter_time, timeFilterEnabled)
        styleChip(filterCropChip, R.string.active_filter_crop, cropFilterEnabled && currentCropConfig().isActive())
        styleChip(filterSilenceChip, R.string.active_filter_silence, silenceFilterEnabled)
        styleChip(filterCompressChip, R.string.active_filter_compress, compressFilterEnabled)
        refreshSideRailUi()
    }

    private fun applyOrientationLayout(orientation: Int) {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val winWidthPx = if (::rootStack.isInitialized && rootStack.width > 0) rootStack.width else resources.displayMetrics.widthPixels
        val winWidthDp = if (dp > 0f) winWidthPx / dp else 360f
        val isWideWindow = winWidthDp >= 780f
        val maxContentPx = 960.dp()
        val extraSidePad = if (isWideWindow && winWidthPx > maxContentPx) {
            ((winWidthPx - maxContentPx) / 2)
        } else 0

        val baseLeft = if (isWideWindow) 44.dp() else if (isLandscape) 34.dp() else 14.dp()
        val baseRight = if (isWideWindow) 16.dp() else if (isLandscape) 6.dp() else 8.dp()
        topBar.setPadding(
            8.dp() + extraSidePad,
            if (isLandscape) 4.dp() else 6.dp(),
            4.dp() + extraSidePad,
            if (isLandscape) 4.dp() else 6.dp()
        )
        contentLayout.setPadding(
            max(baseLeft, baseLeft + extraSidePad),
            if (isLandscape) 4.dp() else 6.dp(),
            max(baseRight, baseRight + extraSidePad),
            if (isLandscape) 4.dp() else 6.dp()
        )

        val cardPadH = if (isWideWindow) 12.dp() else if (isLandscape) 6.dp() else 8.dp()
        val cardPadV = if (isWideWindow) 8.dp() else if (isLandscape) 4.dp() else 6.dp()
        val cardBottom = if (isLandscape && !isWideWindow) 4.dp() else 6.dp()
        listOf(previewCard, trimPanel, cropPanel, mergePanel, silencePanel, splitPanel, compressPanel).forEach { card ->
            card.setPadding(cardPadH, cardPadV, cardPadH, cardPadV)
            (card.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = cardBottom
        }

        val actionH = if (isWideWindow) 38.dp() else if (isLandscape) 32.dp() else 36.dp()
        for (i in 0 until trimActionRow.childCount) {
            trimActionRow.getChildAt(i)?.layoutParams?.height = actionH
        }
        trimActionRow.requestLayout()

        cropHintText.visibility = if (isLandscape && !isWideWindow) View.GONE else View.VISIBLE
        mergeScroll.layoutParams = (mergeScroll.layoutParams as LinearLayout.LayoutParams).apply {
            height = if (isWideWindow) 140.dp() else if (isLandscape) 62.dp() else 96.dp()
            bottomMargin = if (isLandscape && !isWideWindow) 4.dp() else 6.dp()
        }
        timelineTrimView.setCompact(isLandscape && !isWideWindow)

        modeBar.visibility = View.GONE
        modePickerRow.visibility = View.GONE

        if (::sideRailHandle.isInitialized && !isFullscreen) {
            sideRailHandle.visibility = if (sideRailOverlay.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        previewWrapper.post { updatePlayerAspectLayout() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus
            val typingInField = focused is EditText
            when (event.keyCode) {
                KeyEvent.KEYCODE_ESCAPE -> {
                    if (::mainMenuOverlay.isInitialized && mainMenuOverlay.visibility == View.VISIBLE) {
                        hideMainMenu()
                        return true
                    }
                    if (::sideRailOverlay.isInitialized && sideRailOverlay.visibility == View.VISIBLE) {
                        hideSideRail()
                        return true
                    }
                    if (isPreviewActive || isGeneratingPreview) {
                        stopLivePreview()
                        return true
                    }
                    if (isFullscreen) {
                        exitFullscreen()
                        return true
                    }
                }
                KeyEvent.KEYCODE_SPACE -> if (!typingInField && selectedVideos.isNotEmpty()) {
                    exoPlayer?.let { p -> if (p.isPlaying) p.pause() else p.play() }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> if (!typingInField && selectedVideos.isNotEmpty()) {
                    if (event.repeatCount == 0) {
                        stepSingleFrame(-1)
                    } else {
                        scrubByFrames(-JogWheelView.computeHoldFramesPerStep(event.repeatCount))
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (!typingInField && selectedVideos.isNotEmpty()) {
                    if (event.repeatCount == 0) {
                        stepSingleFrame(1)
                    } else {
                        scrubByFrames(JogWheelView.computeHoldFramesPerStep(event.repeatCount))
                    }
                    return true
                }
                KeyEvent.KEYCODE_I -> if (!typingInField && selectedVideos.isNotEmpty()) {
                    markStartFromPlayback()
                    return true
                }
                KeyEvent.KEYCODE_O -> if (!typingInField && selectedVideos.isNotEmpty()) {
                    markEndFromPlayback()
                    return true
                }
                KeyEvent.KEYCODE_Z -> if (!typingInField && event.isCtrlPressed) {
                    undoLastRemovedSegment()
                    return true
                }
            }
        } else if (event.action == KeyEvent.ACTION_UP) {
            if ((event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) && isJogInteracting) {
                endJogInteraction()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isFullscreen && newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) {
            exitFullscreen()
        }
        applyOrientationLayout(newConfig.orientation)
        constrainSideRailHeight()
        playerView.requestLayout()
        cropOverlayView.invalidate()
        timelineTrimView.invalidate()
        refreshCounterNow()
    }

    private fun showEditModeDialog() {
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val containerBg = GradientDrawable().apply {
            setColor(appliedTheme.bar)
            cornerRadius = 22.dp().toFloat()
            setStroke(1.dp(), appliedTheme.borderAccent)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = containerBg
            setPadding(18.dp(), 18.dp(), 18.dp(), 14.dp())
        }

        root.addView(TextView(this).apply {
            text = getString(R.string.edit_mode_dialog_title)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(4.dp(), 0, 4.dp(), 14.dp())
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        EditMode.entries.forEach { mode ->
            val selected = mode == currentMode
            val cardBg = GradientDrawable().apply {
                setColor(appliedTheme.cardAlt)
                cornerRadius = 16.dp().toFloat()
                setStroke(
                    if (selected) 2.dp() else 1.dp(),
                    if (selected) appliedTheme.accentStrong else appliedTheme.border
                )
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg
                setPadding(14.dp(), 12.dp(), 14.dp(), 12.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 10.dp() }
                setOnClickListener {
                    switchEditMode(mode)
                    dialog.dismiss()
                }
            }

            card.addView(ModeDiagramView(this, mode).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    34.dp()
                ).apply { bottomMargin = 10.dp() }
            })

            card.addView(TextView(this).apply {
                text = getString(mode.titleRes)
                setTextColor(Color.WHITE)
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
            })

            card.addView(TextView(this).apply {
                text = getString(mode.descRes)
                setTextColor(Color.parseColor("#B0BEC5"))
                textSize = 13f
                setPadding(0, 3.dp(), 0, 0)
            })

            list.addView(card)
        }

        scroll.addView(list)
        root.addView(scroll)

        root.addView(TextView(this).apply {
            text = getString(R.string.cancel)
            setTextColor(appliedTheme.accent)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
            setPadding(12.dp(), 10.dp(), 6.dp(), 4.dp())
            setOnClickListener { dialog.dismiss() }
        })

        dialog.setContentView(root)
        val winW = if (::rootStack.isInitialized && rootStack.width > 0) rootStack.width else resources.displayMetrics.widthPixels
        dialog.window?.setLayout(
            minOf((winW * 0.90f).toInt(), 520.dp()),
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
    }

    private class ModeDiagramView(context: Context, private val mode: EditMode) : View(context) {
        private val dp = resources.displayMetrics.density
        private val theme = AppThemeManager.current(context)
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            style = Paint.Style.FILL
        }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.primaryDark
            style = Paint.Style.FILL
        }
        private val warnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#5C6BC0")
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * dp
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.accentStrong
            style = Paint.Style.FILL
            strokeWidth = 2.5f * dp
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val padY = 5f * dp
            val r = 6f * dp
            val barRect = RectF(2f * dp, padY, w - 2f * dp, h - padY)

            when (mode) {
                EditMode.TRIM -> {
                    canvas.drawRoundRect(barRect, r, r, trackPaint)
                    val x1 = w * 0.22f
                    val x2 = w * 0.78f
                    canvas.drawRect(x1, padY, x2, h - padY, accentPaint)
                    canvas.drawRoundRect(barRect, r, r, borderPaint)
                    canvas.drawLine(x1, padY, x1, h - padY, handlePaint)
                    canvas.drawLine(x2, padY, x2, h - padY, handlePaint)
                    canvas.drawCircle(x1, padY, 3.5f * dp, handlePaint)
                    canvas.drawCircle(x1, h - padY, 3.5f * dp, handlePaint)
                    canvas.drawCircle(x2, padY, 3.5f * dp, handlePaint)
                    canvas.drawCircle(x2, h - padY, 3.5f * dp, handlePaint)
                }
                EditMode.CROP -> {
                    canvas.drawRoundRect(barRect, r, r, trackPaint)
                    val cropRect = RectF(w * 0.30f, padY + 3f * dp, w * 0.70f, h - padY - 3f * dp)
                    canvas.drawRect(cropRect, accentPaint)
                    handlePaint.style = Paint.Style.STROKE
                    canvas.drawRect(cropRect, handlePaint)
                    handlePaint.style = Paint.Style.FILL
                    canvas.drawRoundRect(barRect, r, r, borderPaint)
                }
                EditMode.MERGE -> {
                    val seg1 = RectF(2f * dp, padY, w * 0.46f, h - padY)
                    val seg2 = RectF(w * 0.54f, padY, w - 2f * dp, h - padY)
                    canvas.drawRoundRect(seg1, r, r, accentPaint)
                    canvas.drawRoundRect(seg1, r, r, borderPaint)
                    canvas.drawRoundRect(seg2, r, r, accentPaint)
                    canvas.drawRoundRect(seg2, r, r, borderPaint)
                }
                EditMode.SILENCE -> {
                    canvas.drawRoundRect(barRect, r, r, accentPaint)
                    canvas.drawRect(w * 0.20f, padY, w * 0.38f, h - padY, warnPaint)
                    canvas.drawRect(w * 0.60f, padY, w * 0.78f, h - padY, warnPaint)
                    canvas.drawRoundRect(barRect, r, r, borderPaint)
                }
                EditMode.SPLIT -> {
                    canvas.drawRoundRect(barRect, r, r, accentPaint)
                    canvas.drawRoundRect(barRect, r, r, borderPaint)
                    for (i in 1..3) {
                        val x = w * (i / 4f)
                        canvas.drawLine(x, padY, x, h - padY, handlePaint)
                    }
                }
                EditMode.COMPRESS -> {
                    canvas.drawRoundRect(barRect, r, r, trackPaint)
                    val smallRect = RectF(w * 0.28f, padY + 3f * dp, w * 0.72f, h - padY - 3f * dp)
                    canvas.drawRoundRect(smallRect, r, r, accentPaint)
                    canvas.drawRoundRect(smallRect, r, r, borderPaint)
                    canvas.drawLine(w * 0.12f, h / 2f, w * 0.24f, h / 2f, handlePaint)
                    canvas.drawLine(w * 0.88f, h / 2f, w * 0.76f, h / 2f, handlePaint)
                }
                EditMode.REMOVE -> {
                    val removePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.parseColor("#EF5350")
                        style = Paint.Style.FILL
                    }
                    canvas.drawRoundRect(barRect, r, r, accentPaint)
                    canvas.drawRect(w * 0.22f, padY, w * 0.40f, h - padY, removePaint)
                    canvas.drawRect(w * 0.62f, padY, w * 0.78f, h - padY, removePaint)
                    canvas.drawRoundRect(barRect, r, r, borderPaint)
                    canvas.drawCircle(w * 0.22f, h / 2f, 3f * dp, handlePaint)
                    canvas.drawCircle(w * 0.40f, h / 2f, 3f * dp, handlePaint)
                    canvas.drawCircle(w * 0.62f, h / 2f, 3f * dp, handlePaint)
                    canvas.drawCircle(w * 0.78f, h / 2f, 3f * dp, handlePaint)
                }
            }
        }
    }

    private fun initPlayer() {
        exoPlayer = ExoPlayer.Builder(this).build().also { player ->
            playerView.player = player
            player.setSeekParameters(SeekParameters.EXACT)
            player.setPlaybackSpeed(currentSpeed)
            player.setVideoFrameMetadataListener { presentationTimeUs, _, format, _ ->
                val prevPts = prevRenderedFramePtsUs
                if (prevPts >= 0L) {
                    val delta = abs(presentationTimeUs - prevPts)
                    if (delta in 4_000L..150_000L) {
                        val curObs = observedFrameDeltaUs
                        observedFrameDeltaUs = if (curObs <= 0L) {
                            delta
                        } else {
                            ((curObs * 3L + delta) / 4L)
                        }
                    }
                }
                prevRenderedFramePtsUs = presentationTimeUs
                lastRenderedFramePtsUs = presentationTimeUs
                val genAtRender = playbackSeekGeneration
                val reportedFps = format.frameRate

                uiHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (reportedFps > 1f && reportedFps.isFinite()) {
                        currentFps = reportedFps.roundToInt().coerceIn(10, 120)
                    }
                    val p = exoPlayer ?: return@post
                    if (!p.isPlaying && !p.playWhenReady) {
                        val retryDir = pendingStepRetryDir
                        val originPts = pendingStepRetryOriginPtsUs
                        val sameOrWrongSide = (retryDir < 0 && presentationTimeUs >= originPts) ||
                            (retryDir > 0 && presentationTimeUs <= originPts)
                        if (retryDir != 0 && originPts >= 0L && sameOrWrongSide &&
                            pendingStepRetryCount < 3 && genAtRender == activeSeekGeneration &&
                            pendingQueuedSeekMs < 0L && !isJogInteracting
                        ) {
                            pendingStepRetryCount++
                            val maxPos = currentPlayerMaxPosMs(p)
                            val retryTarget = computeSingleFrameTargetMs(
                                direction = retryDir,
                                currentPosMs = ((originPts + 500L) / 1000L).coerceAtLeast(0L),
                                playerCurrentPosMs = p.currentPosition.coerceAtLeast(0L),
                                lastRenderedPtsUs = originPts,
                                observedDeltaUs = observedFrameDeltaUs,
                                nominalStepMs = computeFrameStepMs(currentFps),
                                maxPosMs = maxPos,
                                retryMultiplier = 1 shl pendingStepRetryCount
                            )
                            val atBoundary = (retryDir < 0 && originPts <= 1_000L) ||
                                (retryDir > 0 && ((originPts + 500L) / 1000L) >= maxPos)
                            if (!atBoundary) {
                                virtualScrubPosUs = retryTarget * 1000L
                                dispatchExactSeekNow(retryTarget)
                                return@post
                            }
                        }
                        if (genAtRender == activeSeekGeneration) {
                            pendingStepRetryDir = 0
                            pendingStepRetryOriginPtsUs = -1L
                            pendingStepRetryCount = 0
                            onSeekSettled(genAtRender)
                            if (!isJogInteracting && !isSeekInFlight && pendingQueuedSeekMs < 0L) {
                                val exactMs = ((presentationTimeUs + 500L) / 1000L).coerceAtLeast(0L)
                                virtualScrubPosUs = presentationTimeUs.coerceAtLeast(0L)
                                updatePlayheadAndCounters(exactMs)
                                if (pendingHideScrubOverlay) {
                                    uiHandler.removeCallbacks(hideScrubOverlayRunnable)
                                    hideScrubOverlayRunnable.run()
                                }
                            }
                        }
                    }
                }
            }
            player.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) {
                        uiHandler.removeCallbacks(hideScrubOverlayRunnable)
                        pendingHideScrubOverlay = false
                        if (::scrubOverlayView.isInitialized) {
                            scrubOverlayView.visibility = View.GONE
                            scrubOverlayView.setImageBitmap(null)
                        }
                        virtualScrubPosUs = -1L
                        pendingStepRetryDir = 0
                        pendingStepRetryOriginPtsUs = -1L
                        pendingStepRetryCount = 0
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    lastRenderedFramePtsUs = -1L
                    prevRenderedFramePtsUs = -1L
                    virtualScrubPosUs = -1L
                    pendingStepRetryDir = 0
                    pendingStepRetryOriginPtsUs = -1L
                    pendingStepRetryCount = 0
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY && player.duration > 0L) {
                        if (!isPreviewActive && selectedVideos.size == 1 && !hasUserRange && player.duration != currentDurationMs) {
                            currentDurationMs = player.duration
                            timelineTrimView.setDurationAndRange(currentDurationMs, 0L, currentDurationMs)
                            refreshCounterNow()
                        }
                    } else if (playbackState == Player.STATE_ENDED) {
                        if (isSeekInFlight) {
                            onSeekSettled(activeSeekGeneration)
                        }
                        if (!isJogInteracting) {
                            player.pause()
                            pendingStepRetryDir = 0
                            pendingStepRetryOriginPtsUs = -1L
                            pendingStepRetryCount = 0
                            virtualScrubPosUs = 0L
                            isDispatchingOwnSeek = true
                            try {
                                player.seekTo(0, 0L)
                            } finally {
                                isDispatchingOwnSeek = false
                            }
                            updatePlayheadAndCounters(0L)
                        }
                    }
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK &&
                        !isDispatchingOwnSeek && !isJogInteracting &&
                        !isSeekInFlight && pendingQueuedSeekMs < 0L &&
                        SystemClock.uptimeMillis() >= holdGraceUntilUptimeMs
                    ) {
                        val newMs = newPosition.positionMs.coerceAtLeast(0L)
                        virtualScrubPosUs = newMs * 1000L
                        updatePlayheadAndCounters(newMs)
                    }
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        val rawRatio = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                        val orientedRatio = if (videoSize.unappliedRotationDegrees == 90 || videoSize.unappliedRotationDegrees == 270) {
                            if (rawRatio > 0.05f) 1f / rawRatio else DEFAULT_VIDEO_RATIO
                        } else {
                            rawRatio
                        }
                        if (orientedRatio in 0.25f..4.0f && abs(orientedRatio - currentVideoAspectRatio) > 0.01f) {
                            currentVideoAspectRatio = orientedRatio
                            previewWrapper.post { updatePlayerAspectLayout() }
                        }
                    }
                }
            })
        }
    }

    private fun onVideosUpdated() {
        cancelJogAndScrub()
        virtualScrubPosUs = -1L
        lastRenderedFramePtsUs = -1L
        prevRenderedFramePtsUs = -1L
        observedFrameDeltaUs = 0L
        previewJob?.cancel()
        previewJob = null
        isGeneratingPreview = false
        if (isPreviewActive) {
            isPreviewActive = false
            setPreviewApprovalVisible(false)
            updatePreviewButtonsUi()
        }
        cleanupPreviewFile()
        val firstUri = selectedVideos.firstOrNull()
        if (firstUri != null) {
            val meta = readVideoMetadata(firstUri)
            currentDurationMs = max(1000L, meta.durationMs)
            currentFps = meta.fps.coerceIn(10, 120)
            currentVideoAspectRatio = meta.aspectRatio
            if (!hasUserRange) {
                timelineTrimView.setDurationAndRange(currentDurationMs, 0L, currentDurationMs)
            }
        } else {
            currentVideoAspectRatio = DEFAULT_VIDEO_RATIO
        }
        timelineTrimView.setRemovedRanges(removedSegments)
        timelineTrimView.setPendingRemoveStart(pendingRemoveStartMs)
        updateRemovedSegmentsUi()
        updateMergePreview()
        rebuildMergeOrderList()
        updateActiveFiltersUi()
        refreshCompressSummaryOnly()
        previewWrapper.post { updatePlayerAspectLayout() }
        refreshCounterNow()
    }

    private fun readVideoMetadata(uri: Uri): VideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 30_000L
            val extractorFps = detectVideoTrackFps(uri)
            val frameCountFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toLongOrNull()?.takeIf { it > 0L && dur > 0L }
                ?.let { ((it * 1000.0) / dur.toDouble()).roundToInt() }
                ?.takeIf { it in 10..240 }
            val captureFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()?.roundToInt()?.takeIf { it in 10..240 }
            val fps = (extractorFps ?: frameCountFps ?: captureFps ?: 30).coerceIn(10, 120)
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (w, h) = if (rot == 90 || rot == 270) rawH to rawW else rawW to rawH
            val ratio = if (w > 0 && h > 0) (w.toFloat() / h.toFloat()).coerceIn(0.25f, 4.0f) else DEFAULT_VIDEO_RATIO
            VideoMeta(dur, fps, ratio)
        } catch (_: Exception) {
            VideoMeta(30_000L, 30, DEFAULT_VIDEO_RATIO)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun detectVideoTrackFps(uri: Uri): Int? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(this, uri, null)
            var foundFps: Int? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    val fpsVal = runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE).roundToInt() }
                        .getOrElse { runCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrNull() }
                    if (fpsVal != null && fpsVal in 10..240) {
                        foundFps = fpsVal
                        break
                    }
                }
            }
            foundFps
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun updateMergePreview() {
        val player = exoPlayer ?: return
        if (selectedVideos.isEmpty()) {
            scrubEngine?.bindSource(null)
            player.clearMediaItems()
            currentVideoAspectRatio = DEFAULT_VIDEO_RATIO
            previewHintText.visibility = View.VISIBLE
            previewWrapper.post { updatePlayerAspectLayout() }
            return
        }
        previewHintText.visibility = View.GONE
        scrubEngine?.bindSource(if (selectedVideos.size == 1) selectedVideos.first() else null, currentFps)
        val mediaItems = selectedVideos.map { MediaItem.fromUri(it) }
        player.setMediaItems(mediaItems)
        player.setPlaybackSpeed(currentSpeed)
        player.prepare()
    }

    private fun rebuildMergeOrderList() {
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()
        mergeOrderListContainer.removeAllViews()

        selectedVideos.forEachIndexed { index, uri ->
            val rowBg = GradientDrawable().apply {
                setColor(appliedTheme.bg)
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), appliedTheme.border)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                setPadding(10.dp(), 6.dp(), 8.dp(), 6.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 5.dp() }
            }

            row.addView(TextView(this).apply {
                text = "${index + 1}º"
                setTextColor(appliedTheme.accent)
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(28.dp(), LinearLayout.LayoutParams.WRAP_CONTENT)
            })

            row.addView(TextView(this).apply {
                text = resolveDisplayName(uri, index + 1)
                setTextColor(Color.WHITE)
                textSize = 12.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })

            fun makeOrderBtn(symbol: String, enabled: Boolean, color: String, action: () -> Unit): TextView {
                return TextView(this).apply {
                    text = symbol
                    setTextColor(if (enabled) Color.parseColor(color) else Color.parseColor("#475569"))
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(7.dp(), 3.dp(), 7.dp(), 3.dp())
                    isEnabled = enabled
                    setOnClickListener { action() }
                }
            }

            row.addView(makeOrderBtn("↑", index > 0, "#64B5F6") {
                val moved = selectedVideos.removeAt(index)
                selectedVideos.add(index - 1, moved)
                onVideosUpdated()
            })

            row.addView(makeOrderBtn("↓", index < selectedVideos.lastIndex, "#64B5F6") {
                val moved = selectedVideos.removeAt(index)
                selectedVideos.add(index + 1, moved)
                onVideosUpdated()
            })

            row.addView(makeOrderBtn("✕", true, "#EF5350") {
                selectedVideos.removeAt(index)
                if (index == 0 || selectedVideos.isEmpty()) {
                    removedSegments.clear()
                    pendingRemoveStartMs = null
                    hasUserRange = false
                }
                onVideosUpdated()
            })

            mergeOrderListContainer.addView(row)
        }
    }

    private fun resolveDisplayName(uri: Uri, fallbackIndex: Int): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: "Vídeo $fallbackIndex"
        } catch (_: Exception) {
            "Vídeo $fallbackIndex"
        }
    }

    private fun currentPlayerMaxPosMs(player: ExoPlayer? = exoPlayer): Long {
        return (player?.duration?.takeIf { it > 0L } ?: currentDurationMs).coerceAtLeast(0L)
    }

    private fun effectiveFrameUs(): Long {
        val obs = observedFrameDeltaUs
        return if (obs in 4_000L..150_000L) obs else (computeFrameStepMs(currentFps) * 1000L)
    }

    private fun currentEffectivePositionUs(): Long {
        val player = exoPlayer ?: return 0L
        val maxUs = currentPlayerMaxPosMs(player) * 1000L
        if (player.isPlaying) {
            return (player.currentPosition.coerceAtLeast(0L) * 1000L).coerceAtMost(maxUs)
        }
        if (virtualScrubPosUs >= 0L) {
            return virtualScrubPosUs.coerceIn(0L, maxUs)
        }
        val pts = lastRenderedFramePtsUs
        if (pts >= 0L) {
            return pts.coerceIn(0L, maxUs)
        }
        return (player.currentPosition.coerceAtLeast(0L) * 1000L).coerceAtMost(maxUs)
    }

    private fun currentEffectivePositionMs(): Long {
        return ((currentEffectivePositionUs() + 500L) / 1000L).coerceAtLeast(0L)
    }

    private fun updatePlayheadAndCounters(posMs: Long) {
        val clamped = posMs.coerceIn(0L, currentPlayerMaxPosMs())
        timelineTrimView.updatePlayhead(clamped)
        val counterText = buildLiveCounterText(clamped)
        liveTimeText.text = counterText
        if (::fullscreenTimeText.isInitialized) {
            fullscreenTimeText.text = counterText
        }
    }

    private fun showChooseVideoToastThrottled() {
        val now = SystemClock.uptimeMillis()
        if (now - lastEmptyVideoToastUptimeMs >= 1500L) {
            lastEmptyVideoToastUptimeMs = now
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
        }
    }

    private fun preparePausedForScrub(player: ExoPlayer) {
        if (isPreviewActive || isGeneratingPreview) {
            stopLivePreview()
        }
        if (player.playbackState == Player.STATE_IDLE && selectedVideos.isNotEmpty()) {
            player.prepare()
        }
        if (player.playWhenReady || player.isPlaying) {
            player.pause()
        }
        player.setSeekParameters(SeekParameters.EXACT)
    }

    private fun markStartFromPlayback() {
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        val pos = currentEffectivePositionMs().coerceIn(0L, max(0L, currentDurationMs - 100L))
        val newEnd = if (timelineTrimView.endMs <= pos + 100L) currentDurationMs else timelineTrimView.endMs
        hasUserRange = true
        timeFilterEnabled = true
        timelineTrimView.updateRange(pos, newEnd, notify = false)
        updateActiveFiltersUi()
        refreshCounterNow()
    }

    private fun markEndFromPlayback() {
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        val safeMax = max(100L, currentDurationMs)
        val pos = currentEffectivePositionMs().coerceIn(100L, safeMax)
        val newStart = if (timelineTrimView.startMs >= pos - 100L) 0L else timelineTrimView.startMs
        hasUserRange = true
        timeFilterEnabled = true
        timelineTrimView.updateRange(newStart, pos, notify = false)
        updateActiveFiltersUi()
        refreshCounterNow()
    }

    private fun beginJogInteraction() {
        val player = exoPlayer ?: return
        if (selectedVideos.isEmpty()) return
        val wasPlaying = player.isPlaying || player.playWhenReady
        preparePausedForScrub(player)
        playerView.hideController()
        uiHandler.removeCallbacks(hideScrubOverlayRunnable)
        pendingHideScrubOverlay = false
        pendingStepRetryDir = 0
        pendingStepRetryOriginPtsUs = -1L
        pendingStepRetryCount = 0
        didMultiFrameScrubDuringInteraction = false
        if (!isJogInteracting) {
            if (wasPlaying || virtualScrubPosUs < 0L) {
                val pts = lastRenderedFramePtsUs
                val maxUs = currentPlayerMaxPosMs(player) * 1000L
                virtualScrubPosUs = if (pts >= 0L) {
                    pts.coerceIn(0L, maxUs)
                } else {
                    (player.currentPosition.coerceAtLeast(0L) * 1000L).coerceAtMost(maxUs)
                }
            }
            isJogInteracting = true
        }
    }

    private fun stepSingleFrame(direction: Int) {
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            showChooseVideoToastThrottled()
            return
        }
        val dir = if (direction >= 0) 1 else -1
        val wasPlaying = player.isPlaying || player.playWhenReady
        preparePausedForScrub(player)
        val maxPos = currentPlayerMaxPosMs(player)
        val maxUs = maxPos * 1000L
        val nominalStepMs = computeFrameStepMs(currentFps)
        val stepUs = effectiveFrameUs()

        if (!isSeekInFlight && pendingQueuedSeekMs < 0L) {
            val anchorPtsUs = when {
                lastRenderedFramePtsUs >= 0L -> lastRenderedFramePtsUs
                !wasPlaying && virtualScrubPosUs >= 0L -> virtualScrubPosUs
                else -> -1L
            }
            val curMs = currentEffectivePositionMs()
            val targetMs = computeSingleFrameTargetMs(
                direction = dir,
                currentPosMs = curMs,
                playerCurrentPosMs = player.currentPosition.coerceAtLeast(0L),
                lastRenderedPtsUs = anchorPtsUs,
                observedDeltaUs = observedFrameDeltaUs,
                nominalStepMs = nominalStepMs,
                maxPosMs = maxPos
            )
            pendingStepRetryDir = if (anchorPtsUs >= 0L) dir else 0
            pendingStepRetryOriginPtsUs = anchorPtsUs
            pendingStepRetryCount = 0
            val baseUs = if (anchorPtsUs >= 0L) anchorPtsUs else curMs * 1000L
            virtualScrubPosUs = (baseUs + dir * stepUs).coerceIn(0L, maxUs)
            lastRequestedSeekMs = targetMs
            holdGraceUntilUptimeMs = SystemClock.uptimeMillis() + HOLD_SETTLE_GRACE_MS
            updatePlayheadAndCounters(currentEffectivePositionMs())
            requestCoalescedExactSeek(targetMs)
        } else {
            pendingStepRetryDir = 0
            pendingStepRetryOriginPtsUs = -1L
            pendingStepRetryCount = 0
            val baseUs = currentEffectivePositionUs()
            virtualScrubPosUs = (baseUs + dir * stepUs).coerceIn(0L, maxUs)
            val targetMs = ((virtualScrubPosUs - stepUs / 2L).coerceAtLeast(0L) / 1000L).coerceIn(0L, maxPos)
            lastRequestedSeekMs = targetMs
            holdGraceUntilUptimeMs = SystemClock.uptimeMillis() + HOLD_SETTLE_GRACE_MS
            updatePlayheadAndCounters(currentEffectivePositionMs())
            requestCoalescedExactSeek(targetMs)
        }
    }

    private fun scrubByFrames(deltaFrames: Int) {
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            showChooseVideoToastThrottled()
            return
        }
        if (deltaFrames == 0) return
        if (!isJogInteracting) {
            beginJogInteraction()
        }
        preparePausedForScrub(player)
        didMultiFrameScrubDuringInteraction = true
        pendingStepRetryDir = 0
        pendingStepRetryOriginPtsUs = -1L
        pendingStepRetryCount = 0

        val maxPos = currentPlayerMaxPosMs(player)
        val maxUs = maxPos * 1000L
        val stepUs = effectiveFrameUs()
        val baseUs = currentEffectivePositionUs()
        virtualScrubPosUs = (baseUs + deltaFrames.toLong() * stepUs).coerceIn(0L, maxUs)
        val targetMs = ((virtualScrubPosUs - stepUs / 2L).coerceAtLeast(0L) / 1000L).coerceIn(0L, maxPos)
        lastRequestedSeekMs = targetMs
        holdGraceUntilUptimeMs = SystemClock.uptimeMillis() + HOLD_SETTLE_GRACE_MS
        updatePlayheadAndCounters(currentEffectivePositionMs())
        val engine = scrubEngine
        if (engine != null && selectedVideos.size == 1 && !isPreviewActive) {
            engine.bindSource(selectedVideos.first(), currentFps)
            engine.requestFrame(virtualScrubPosUs)
        } else {
            requestCoalescedExactSeek(targetMs)
        }
    }

    private fun previewTimelineHandleMs(targetMs: Long) {
        val player = exoPlayer ?: return
        if (selectedVideos.isEmpty()) return
        if (!isJogInteracting) {
            beginJogInteraction()
        }
        preparePausedForScrub(player)
        didMultiFrameScrubDuringInteraction = true
        pendingStepRetryDir = 0
        pendingStepRetryOriginPtsUs = -1L
        pendingStepRetryCount = 0

        val clamped = targetMs.coerceIn(0L, currentPlayerMaxPosMs(player))
        virtualScrubPosUs = clamped * 1000L
        lastRequestedSeekMs = clamped
        holdGraceUntilUptimeMs = SystemClock.uptimeMillis() + HOLD_SETTLE_GRACE_MS
        updatePlayheadAndCounters(clamped)
        val engine = scrubEngine
        if (engine != null && selectedVideos.size == 1 && !isPreviewActive) {
            engine.bindSource(selectedVideos.first(), currentFps)
            engine.requestFrame(virtualScrubPosUs)
        } else {
            requestCoalescedExactSeek(clamped)
        }
    }

    private fun requestCoalescedExactSeek(targetMs: Long) {
        val player = exoPlayer ?: return
        if (selectedVideos.isEmpty()) return
        val clamped = targetMs.coerceIn(0L, currentPlayerMaxPosMs(player))
        if (!isSeekInFlight) {
            pendingQueuedSeekMs = -1L
            dispatchExactSeekNow(clamped)
        } else if (clamped != dispatchedSeekMs) {
            pendingQueuedSeekMs = clamped
        }
    }

    private fun dispatchExactSeekNow(targetMs: Long) {
        val player = exoPlayer ?: return
        if (selectedVideos.isEmpty()) return
        val clamped = targetMs.coerceIn(0L, currentPlayerMaxPosMs(player))
        uiHandler.removeCallbacks(seekWatchdogRunnable)
        val gen = ++activeSeekGeneration
        isSeekInFlight = true
        dispatchedSeekMs = clamped
        runCatching {
            Handler(player.playbackLooper).post {
                playbackSeekGeneration = gen
            }
        }
        isDispatchingOwnSeek = true
        try {
            player.seekTo(clamped)
        } finally {
            isDispatchingOwnSeek = false
        }
        uiHandler.postDelayed(seekWatchdogRunnable, SEEK_WATCHDOG_MS)
    }

    private fun onSeekSettled(settledGeneration: Long) {
        if (settledGeneration != activeSeekGeneration) return
        uiHandler.removeCallbacks(seekWatchdogRunnable)
        val nextTarget = pendingQueuedSeekMs
        if (nextTarget >= 0L) {
            pendingQueuedSeekMs = -1L
            if (nextTarget != dispatchedSeekMs) {
                dispatchExactSeekNow(nextTarget)
                return
            }
        }
        isSeekInFlight = false
        holdGraceUntilUptimeMs = max(holdGraceUntilUptimeMs, SystemClock.uptimeMillis() + 120L)
    }

    private fun endJogInteraction() {
        val wasInteracting = isJogInteracting
        val hadMultiScrub = didMultiFrameScrubDuringInteraction
        isJogInteracting = false
        didMultiFrameScrubDuringInteraction = false
        if (!wasInteracting) return
        holdGraceUntilUptimeMs = SystemClock.uptimeMillis() + HOLD_SETTLE_GRACE_MS
        val player = exoPlayer ?: run {
            uiHandler.removeCallbacks(hideScrubOverlayRunnable)
            hideScrubOverlayRunnable.run()
            return
        }
        if (selectedVideos.isEmpty()) {
            uiHandler.removeCallbacks(hideScrubOverlayRunnable)
            hideScrubOverlayRunnable.run()
            return
        }
        player.setSeekParameters(SeekParameters.EXACT)
        val overlayVisible = ::scrubOverlayView.isInitialized && scrubOverlayView.visibility == View.VISIBLE
        if (hadMultiScrub && lastRequestedSeekMs >= 0L) {
            val clamped = lastRequestedSeekMs.coerceIn(0L, currentPlayerMaxPosMs(player))
            if (overlayVisible) {
                pendingHideScrubOverlay = true
                uiHandler.removeCallbacks(hideScrubOverlayRunnable)
                uiHandler.postDelayed(hideScrubOverlayRunnable, 220L)
                requestCoalescedExactSeek(clamped)
            } else if (clamped != dispatchedSeekMs && clamped != pendingQueuedSeekMs) {
                requestCoalescedExactSeek(clamped)
            }
            updatePlayheadAndCounters(currentEffectivePositionMs())
        } else if (overlayVisible) {
            uiHandler.removeCallbacks(hideScrubOverlayRunnable)
            hideScrubOverlayRunnable.run()
        }
    }

    private fun cancelPendingScrub() {
        uiHandler.removeCallbacks(seekWatchdogRunnable)
        uiHandler.removeCallbacks(hideScrubOverlayRunnable)
        pendingHideScrubOverlay = false
        if (::scrubOverlayView.isInitialized) {
            scrubOverlayView.visibility = View.GONE
            scrubOverlayView.setImageBitmap(null)
        }
        isJogInteracting = false
        didMultiFrameScrubDuringInteraction = false
        isSeekInFlight = false
        pendingQueuedSeekMs = -1L
        dispatchedSeekMs = -1L
        lastRequestedSeekMs = -1L
        pendingStepRetryDir = 0
        pendingStepRetryOriginPtsUs = -1L
        pendingStepRetryCount = 0
        exoPlayer?.setSeekParameters(SeekParameters.EXACT)
    }

    private fun cancelJogAndScrub() {
        portraitJogWheel?.cancelInteraction()
        fullscreenJogWheel?.cancelInteraction()
        cancelPendingScrub()
    }

    private fun markRemoveStartFromPlayback() {
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        val pos = currentEffectivePositionMs().coerceIn(0L, max(0L, currentDurationMs - SegmentRemover.MIN_SEGMENT_MS))
        pendingRemoveStartMs = pos
        timelineTrimView.setPendingRemoveStart(pos)
        updateRemovedSegmentsUi()
    }

    private fun markRemoveEndFromPlayback() {
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        val segStart = pendingRemoveStartMs
        if (segStart == null) {
            Toast.makeText(this, getString(R.string.toast_mark_remove_start_first), Toast.LENGTH_SHORT).show()
            return
        }
        val segEnd = currentEffectivePositionMs().coerceIn(0L, currentDurationMs)
        if (segEnd - segStart < SegmentRemover.MIN_SEGMENT_MS) {
            Toast.makeText(this, getString(R.string.toast_invalid_time), Toast.LENGTH_SHORT).show()
            return
        }
        val candidate = removedSegments + (segStart to segEnd)
        val remainingMs = SegmentRemover.computeFinalDurationMs(
            durationMs = currentDurationMs,
            removedRanges = candidate
        )
        if (remainingMs < SegmentRemover.MIN_SEGMENT_MS) {
            Toast.makeText(this, getString(R.string.toast_cannot_remove_all), Toast.LENGTH_SHORT).show()
            return
        }
        removedSegments.add(segStart to segEnd)
        pendingRemoveStartMs = null
        timelineTrimView.setPendingRemoveStart(null)
        timelineTrimView.setRemovedRanges(removedSegments)
        updateRemovedSegmentsUi()
        updateActiveFiltersUi()
        refreshCounterNow()
    }

    private fun undoLastRemovedSegment() {
        if (pendingRemoveStartMs != null) {
            pendingRemoveStartMs = null
            timelineTrimView.setPendingRemoveStart(null)
            updateRemovedSegmentsUi()
            Toast.makeText(this, getString(R.string.toast_remove_mark_cancelled), Toast.LENGTH_SHORT).show()
            return
        }
        if (removedSegments.isEmpty()) return
        removedSegments.removeAt(removedSegments.lastIndex)
        timelineTrimView.setRemovedRanges(removedSegments)
        updateRemovedSegmentsUi()
        refreshCounterNow()
        Toast.makeText(this, getString(R.string.toast_segment_restored), Toast.LENGTH_SHORT).show()
    }

    private fun updateRemovedSegmentsUi() {
        val dp = resources.displayMetrics.density
        val count = SegmentRemover.normalizeRemovedRanges(currentDurationMs, removedSegments).size
        val hasPending = pendingRemoveStartMs != null
        val hasUndo = hasPending || removedSegments.isNotEmpty()

        removeStartButtons.forEach { btn ->
            btn.background = GradientDrawable().apply {
                setColor(if (hasPending) Color.parseColor("#4A1E24") else appliedTheme.chip)
                cornerRadius = 12f * dp
                setStroke((1 * dp).toInt(), if (hasPending) Color.parseColor("#FF5252") else appliedTheme.accentStrong)
            }
        }
        removeEndButtons.forEach { btn ->
            btn.alpha = if (hasPending) 1.0f else 0.55f
            btn.background = GradientDrawable().apply {
                setColor(if (hasPending) Color.parseColor("#4A1E24") else appliedTheme.chip)
                cornerRadius = 12f * dp
                setStroke((1 * dp).toInt(), if (hasPending) Color.parseColor("#FF5252") else appliedTheme.accentStrong)
            }
        }
        undoButtons.forEach { btn ->
            btn.alpha = if (hasUndo) 1.0f else 0.4f
            btn.isEnabled = hasUndo
        }
        if (::removedSegmentsCaption.isInitialized) {
            val pending = pendingRemoveStartMs
            if (pending != null) {
                removedSegmentsCaption.text = getString(
                    R.string.remove_pending_summary,
                    formatMinSecCs(pending)
                )
                removedSegmentsCaption.visibility = View.VISIBLE
            } else if (count > 0) {
                val finalMs = SegmentRemover.computeFinalDurationMs(
                    durationMs = currentDurationMs,
                    removedRanges = removedSegments,
                    rangeStartMs = if (timeFilterEnabled) timelineTrimView.startMs else 0L,
                    rangeEndMs = if (timeFilterEnabled) timelineTrimView.endMs else null
                )
                removedSegmentsCaption.text = getString(
                    R.string.removed_segments_summary,
                    count,
                    formatMinSecCs(finalMs)
                )
                removedSegmentsCaption.visibility = View.VISIBLE
            } else if (currentMode == EditMode.REMOVE) {
                removedSegmentsCaption.text = getString(R.string.remove_mode_hint)
                removedSegmentsCaption.visibility = View.VISIBLE
            } else {
                removedSegmentsCaption.visibility = View.GONE
            }
        }
    }

    private fun updatePreviewButtonsUi() {
        val dp = resources.displayMetrics.density
        val active = isPreviewActive || isGeneratingPreview
        previewButtons.forEach { btn ->
            btn.background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#4A1E24") else appliedTheme.chip)
                cornerRadius = (if (btn.layoutParams?.height == (30 * dp).toInt()) 10f else 17f) * dp
                setStroke((1 * dp).toInt(), if (active) Color.parseColor("#FF5252") else appliedTheme.borderAccent)
            }
            btn.contentDescription = getString(if (active) R.string.preview_live_stop else R.string.preview_live_btn)
        }
    }

    private fun setPreviewApprovalVisible(visible: Boolean, info: String = "", approveLabel: String = "") {
        val vis = if (visible) View.VISIBLE else View.GONE
        if (::previewApprovalBar.isInitialized) {
            previewApprovalBar.visibility = vis
            if (visible) {
                previewApprovalInfo.text = info
                previewApproveBtnText.text = approveLabel
            }
        }
        if (::fsPreviewApprovalBar.isInitialized) {
            fsPreviewApprovalBar.visibility = vis
            if (visible) {
                fsPreviewApprovalInfo.text = info
                fsPreviewApproveBtnText.text = approveLabel
            }
        }
        previewWrapper.post { updatePlayerAspectLayout() }
    }

    private fun cleanupPreviewFile() {
        val current = previewFile
        previewFile = null
        try {
            if (current != null && current.exists()) current.delete()
        } catch (_: Exception) {
        }
        try {
            cacheDir.listFiles()?.filter { it.name.startsWith("preview_temp_") && it.name.endsWith(".mp4") }
                ?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    private fun toggleLivePreview() {
        if (isGeneratingPreview) {
            previewJob?.cancel()
            previewJob = null
            isGeneratingPreview = false
            processingBanner.visibility = View.GONE
            cleanupPreviewFile()
            updatePreviewButtonsUi()
            Toast.makeText(this, getString(R.string.preview_cancelled), Toast.LENGTH_SHORT).show()
            return
        }
        if (isPreviewActive) {
            stopLivePreview()
            return
        }
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        if (VideoProcessingService.isRunning) {
            Toast.makeText(this, getString(R.string.toast_busy), Toast.LENGTH_SHORT).show()
            return
        }

        val modeSnapshot = currentMode
        if (modeSnapshot == EditMode.MERGE && selectedVideos.size < 2) {
            Toast.makeText(this, getString(R.string.toast_choose_two), Toast.LENGTH_SHORT).show()
            return
        }

        val firstUri = selectedVideos.first()
        val urisSnapshot = selectedVideos.toList()
        val removedSnapshot = removedSegments.toList()
        val cropCfg = currentCropConfig()
        val useCrop = (cropFilterEnabled || modeSnapshot == EditMode.CROP) && cropCfg.isActive()
        val activeCrop = if (useCrop) cropCfg else null
        val useSilence = silenceFilterEnabled || modeSnapshot == EditMode.SILENCE
        val useCompress = compressFilterEnabled || modeSnapshot == EditMode.COMPRESS
        val activeCompression = if (useCompress) CompressionPrefs.load(this) else null
        val forceTime = modeSnapshot == EditMode.TRIM && removedSnapshot.isEmpty() && activeCrop == null && !useSilence && activeCompression == null
        val useTime = (timeFilterEnabled || forceTime) && timelineTrimView.endMs > timelineTrimView.startMs
        val rangeStart = if (useTime) timelineTrimView.startMs else 0L
        val rangeEnd = if (useTime) timelineTrimView.endMs else null

        if (useTime && (rangeStart < 0L || (rangeEnd != null && rangeEnd <= rangeStart))) {
            Toast.makeText(this, getString(R.string.toast_invalid_time), Toast.LENGTH_SHORT).show()
            return
        }

        cancelJogAndScrub()
        prePreviewPosMs = currentEffectivePositionMs()
        player.pause()
        prePreviewMediaIndex = player.currentMediaItemIndex.coerceIn(0, selectedVideos.lastIndex)
        prePreviewAspectRatio = currentVideoAspectRatio

        cleanupPreviewFile()
        val tempFile = File(cacheDir, "preview_temp_${System.currentTimeMillis()}.mp4")
        previewFile = tempFile
        previewMode = modeSnapshot
        previewSourceUris = if (modeSnapshot == EditMode.MERGE) urisSnapshot else listOf(firstUri)
        previewCompressionApplied = activeCompression != null
        previewBytesBefore = if (modeSnapshot == EditMode.MERGE) {
            urisSnapshot.sumOf { StorageHelper.readFileSizeBytes(this, it) }
        } else {
            StorageHelper.readFileSizeBytes(this, firstUri)
        }
        previewOutputName = when {
            activeCompression != null && modeSnapshot != EditMode.MERGE && modeSnapshot != EditMode.SPLIT -> {
                val plan = activeCompression.resolveForVideo(this, firstUri)
                StorageHelper.buildCompressedFileName(this, firstUri, activeCompression, plan)
            }
            modeSnapshot == EditMode.MERGE -> "juncao_${System.currentTimeMillis()}.mp4"
            removedSnapshot.isNotEmpty() || modeSnapshot == EditMode.REMOVE -> "sem_trechos_${System.currentTimeMillis()}.mp4"
            useSilence -> "sem_silencio_${System.currentTimeMillis()}.mp4"
            useCrop && !useTime -> "crop_${System.currentTimeMillis()}.mp4"
            else -> "corte_${System.currentTimeMillis()}.mp4"
        }

        isGeneratingPreview = true
        updatePreviewButtonsUi()
        processingBanner.text = getString(R.string.preview_generating_start)
        processingBanner.visibility = View.VISIBLE

        val onProgress: (Int) -> Unit = { progress ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed && isGeneratingPreview) {
                    processingBanner.text = getString(R.string.preview_generating, progress.coerceIn(0, 100))
                }
            }
        }

        previewJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    when {
                        modeSnapshot == EditMode.MERGE -> {
                            VideoMerger(this@MainActivity).merge(
                                inputUris = urisSnapshot,
                                outputPath = tempFile.absolutePath,
                                rangeStartMs = rangeStart,
                                rangeEndMs = rangeEnd,
                                removeSilence = useSilence,
                                cropConfig = activeCrop,
                                compressionConfig = activeCompression,
                                onProgress = onProgress
                            )
                        }
                        removedSnapshot.isNotEmpty() -> {
                            SegmentRemover(this@MainActivity).removeSegments(
                                inputUri = firstUri,
                                outputPath = tempFile.absolutePath,
                                removedRanges = removedSnapshot,
                                rangeStartMs = rangeStart,
                                rangeEndMs = rangeEnd,
                                removeSilence = useSilence,
                                cropConfig = activeCrop,
                                compressionConfig = activeCompression,
                                onProgress = onProgress
                            )
                        }
                        useSilence -> {
                            SilenceRemover(this@MainActivity).removeSilence(
                                inputUri = firstUri,
                                outputPath = tempFile.absolutePath,
                                rangeStartMs = rangeStart,
                                rangeEndMs = rangeEnd,
                                cropConfig = activeCrop,
                                compressionConfig = activeCompression,
                                onProgress = onProgress
                            )
                        }
                        useTime -> {
                            val sr = SilenceRemover(this@MainActivity)
                            val dur = sr.readDurationMs(firstUri)
                            if (dur <= 0L) {
                                Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo."))
                            } else {
                                val (s, e) = SilenceRemover.resolveEffectiveRange(dur, rangeStart, rangeEnd)
                                VideoTrimmer(this@MainActivity).trim(
                                    inputUri = firstUri,
                                    startMs = s,
                                    endMs = e,
                                    outputPath = tempFile.absolutePath,
                                    cropConfig = activeCrop,
                                    compressionConfig = activeCompression,
                                    onProgress = onProgress
                                )
                            }
                        }
                        activeCrop != null -> {
                            VideoCropper(this@MainActivity).crop(
                                inputUri = firstUri,
                                outputPath = tempFile.absolutePath,
                                cropConfig = activeCrop,
                                compressionConfig = activeCompression,
                                onProgress = onProgress
                            )
                        }
                        activeCompression != null -> {
                            VideoCompressor(this@MainActivity).compress(
                                inputUri = firstUri,
                                outputPath = tempFile.absolutePath,
                                compressionConfig = activeCompression,
                                cropConfig = null,
                                onProgress = onProgress
                            )
                        }
                        else -> {
                            val sr = SilenceRemover(this@MainActivity)
                            val dur = sr.readDurationMs(firstUri)
                            if (dur <= 0L) {
                                Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo."))
                            } else {
                                VideoTrimmer(this@MainActivity).trim(
                                    inputUri = firstUri,
                                    startMs = 0L,
                                    endMs = dur,
                                    outputPath = tempFile.absolutePath,
                                    cropConfig = null,
                                    compressionConfig = null,
                                    onProgress = onProgress
                                )
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }

            isGeneratingPreview = false
            previewJob = null
            processingBanner.visibility = View.GONE

            if (isFinishing || isDestroyed) {
                cleanupPreviewFile()
                return@launch
            }

            result.onSuccess {
                if (!tempFile.exists() || tempFile.length() <= 0L) {
                    cleanupPreviewFile()
                    updatePreviewButtonsUi()
                    Toast.makeText(this@MainActivity, getString(R.string.status_failed, "preview"), Toast.LENGTH_LONG).show()
                    return@onSuccess
                }

                val previewUri = Uri.fromFile(tempFile)
                val meta = readVideoMetadata(previewUri)
                val sizeStr = CompressionPrefs.formatBytes(tempFile.length())
                val durStr = formatMinSecCs(meta.durationMs)
                val infoLabel = if (modeSnapshot == EditMode.SPLIT) {
                    val pos = splitSpinner.selectedItemPosition
                    val sec = if (pos in splitPresets.indices) splitPresets[pos] else ((splitCustomInput.text.toString().toIntOrNull() ?: 30) * (if (splitUnitSpinner.selectedItemPosition == 1) 60 else 1))
                    val parts = if (sec > 0) kotlin.math.ceil(meta.durationMs / (sec * 1000.0)).toInt().coerceAtLeast(1) else 1
                    getString(R.string.preview_split_info, parts, sec.coerceAtLeast(1)) + " • $sizeStr"
                } else {
                    getString(R.string.preview_ready_info, durStr, sizeStr)
                }
                val approveLabel = getString(
                    if (modeSnapshot == EditMode.SPLIT) R.string.preview_approve_split else R.string.preview_approve_save
                )

                isPreviewActive = true
                currentVideoAspectRatio = meta.aspectRatio
                cropOverlayView.visibility = View.GONE
                updatePreviewButtonsUi()
                setPreviewApprovalVisible(true, infoLabel, approveLabel)

                virtualScrubPosUs = -1L
                lastRenderedFramePtsUs = -1L
                prevRenderedFramePtsUs = -1L
                player.setMediaItem(MediaItem.fromUri(previewUri))
                player.setPlaybackSpeed(currentSpeed)
                player.prepare()
                isDispatchingOwnSeek = true
                try {
                    player.seekTo(0, 0L)
                } finally {
                    isDispatchingOwnSeek = false
                }
                player.play()
                previewWrapper.post { updatePlayerAspectLayout() }
            }.onFailure { err ->
                cleanupPreviewFile()
                updatePreviewButtonsUi()
                Toast.makeText(this@MainActivity, getString(R.string.status_failed, err.localizedMessage ?: err.toString()), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun approveRenderedPreview() {
        val file = previewFile
        if (file == null || !file.exists()) {
            stopLivePreview()
            return
        }
        exoPlayer?.pause()

        if (previewMode == EditMode.SPLIT) {
            val pos = splitSpinner.selectedItemPosition
            val durationSec = if (pos in splitPresets.indices) {
                splitPresets[pos]
            } else {
                val rawValue = splitCustomInput.text.toString().toIntOrNull() ?: 0
                val multiplier = if (splitUnitSpinner.selectedItemPosition == 1) 60 else 1
                rawValue * multiplier
            }
            if (durationSec <= 0) {
                Toast.makeText(this, getString(R.string.toast_invalid_split), Toast.LENGTH_SHORT).show()
                return
            }
            val preparedFile = file
            previewFile = null
            isPreviewActive = false
            setPreviewApprovalVisible(false)
            updatePreviewButtonsUi()
            currentVideoAspectRatio = prePreviewAspectRatio
            cropOverlayView.visibility = if (currentMode == EditMode.CROP) View.VISIBLE else View.GONE
            processingBanner.text = getString(R.string.status_splitting)
            processingBanner.visibility = View.VISIBLE

            lifecycleScope.launch {
                val hasCustomFolder = StorageHelper.getOutputFolderUri(this@MainActivity) != null
                val workDir = if (hasCustomFolder) File(cacheDir, "split_${System.currentTimeMillis()}") else StorageHelper.getDefaultMoviesDir(this@MainActivity)
                val res = withContext(Dispatchers.IO) {
                    try {
                        val splitRes = VideoSplitter(this@MainActivity).split(
                            inputUri = Uri.fromFile(preparedFile),
                            segmentDurationSec = durationSec,
                            outputDir = workDir,
                            rangeStartMs = 0L,
                            rangeEndMs = null,
                            removeSilence = false,
                            cropConfig = null,
                            compressionConfig = null,
                            onSegmentProgress = { part, total, overall ->
                                runOnUiThread {
                                    processingBanner.text = getString(R.string.status_split_progress, part, total, overall)
                                }
                            }
                        )
                        splitRes.fold(
                            onSuccess = { paths ->
                                if (hasCustomFolder) {
                                    paths.forEach { p ->
                                        val f = File(p)
                                        StorageHelper.finalizeFile(this@MainActivity, f, f.name)
                                    }
                                    workDir.deleteRecursively()
                                }
                                Result.success(paths.size)
                            },
                            onFailure = { err ->
                                if (hasCustomFolder) workDir.deleteRecursively()
                                Result.failure(err)
                            }
                        )
                    } finally {
                        try {
                            if (preparedFile.exists()) preparedFile.delete()
                        } catch (_: Exception) {
                        }
                    }
                }
                processingBanner.visibility = View.GONE
                restorePlayerAfterPreview()
                res.onSuccess { count ->
                    val folderLabel = StorageHelper.getFolderDisplayName(this@MainActivity)
                    showCompletionDialog(getString(R.string.status_split_done, count, folderLabel))
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, getString(R.string.status_failed, err.localizedMessage ?: err.toString()), Toast.LENGTH_LONG).show()
                }
            }
            return
        }

        // Non-split modes: move the already-rendered preview file directly (instant, zero re-encode!)
        val fileName = previewOutputName.ifBlank { "corte_${System.currentTimeMillis()}.mp4" }
        val bytesBefore = previewBytesBefore
        val bytesAfter = file.length()
        val srcUris = previewSourceUris
        val compressUsed = previewCompressionApplied
        val tempToMove = file
        previewFile = null
        processingBanner.text = getString(R.string.preview_saving)
        processingBanner.visibility = View.VISIBLE

        lifecycleScope.launch {
            val savedResult = withContext(Dispatchers.IO) {
                try {
                    val destWork = StorageHelper.prepareWorkFile(this@MainActivity, fileName)
                    if (destWork.absolutePath != tempToMove.absolutePath) {
                        tempToMove.inputStream().use { input ->
                            destWork.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    StorageHelper.finalizeFileWithUri(this@MainActivity, destWork, fileName)
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    try {
                        if (tempToMove.exists()) tempToMove.delete()
                    } catch (_: Exception) {
                    }
                }
            }

            processingBanner.visibility = View.GONE
            isPreviewActive = false
            setPreviewApprovalVisible(false)
            updatePreviewButtonsUi()
            restorePlayerAfterPreview()

            savedResult.onSuccess { saved ->
                val offerDelete = compressUsed && CompressionPrefs.load(this@MainActivity).deleteOriginalAfter
                VideoProcessingService.recordExternalSavedResult(
                    contentUri = saved.contentUri,
                    localPath = saved.localFilePath,
                    sourceUris = srcUris,
                    shouldOfferDeleteOriginal = offerDelete
                )
                val extra = if (compressUsed && bytesBefore > 0L && bytesAfter > 0L) {
                    val diff = bytesBefore - bytesAfter
                    if (diff > 0L) {
                        CompressionPrefs.addSavedBytes(this@MainActivity, diff)
                        val pct = ((diff * 100.0) / bytesBefore).toInt().coerceIn(0, 99)
                        "\n" + getString(R.string.compress_savings_line, CompressionPrefs.formatBytes(bytesBefore), CompressionPrefs.formatBytes(bytesAfter), pct)
                    } else {
                        "\n" + getString(R.string.compress_size_line, CompressionPrefs.formatBytes(bytesBefore), CompressionPrefs.formatBytes(bytesAfter))
                    }
                } else ""
                showCompletionDialog(getString(R.string.preview_saved_done, saved.displayPath) + extra)
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, getString(R.string.status_failed, err.localizedMessage ?: err.toString()), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restorePlayerAfterPreview() {
        cancelJogAndScrub()
        currentVideoAspectRatio = prePreviewAspectRatio
        cropOverlayView.visibility = if (currentMode == EditMode.CROP) View.VISIBLE else View.GONE
        val player = exoPlayer ?: return
        if (selectedVideos.isNotEmpty()) {
            val restoredPos = prePreviewPosMs.coerceAtLeast(0L)
            lastRenderedFramePtsUs = -1L
            prevRenderedFramePtsUs = -1L
            virtualScrubPosUs = restoredPos * 1000L
            val mediaItems = selectedVideos.map { MediaItem.fromUri(it) }
            player.setMediaItems(mediaItems)
            player.setPlaybackSpeed(currentSpeed)
            player.setSeekParameters(SeekParameters.EXACT)
            player.prepare()
            val safeIdx = prePreviewMediaIndex.coerceIn(0, selectedVideos.lastIndex)
            isDispatchingOwnSeek = true
            try {
                player.seekTo(safeIdx, restoredPos)
            } finally {
                isDispatchingOwnSeek = false
            }
            player.pause()
        }
        previewWrapper.post { updatePlayerAspectLayout() }
        refreshCounterNow()
    }

    private fun stopLivePreview() {
        previewJob?.cancel()
        previewJob = null
        isGeneratingPreview = false
        processingBanner.visibility = View.GONE
        cleanupPreviewFile()
        if (!isPreviewActive) {
            updatePreviewButtonsUi()
            return
        }
        isPreviewActive = false
        setPreviewApprovalVisible(false)
        updatePreviewButtonsUi()
        restorePlayerAfterPreview()
    }

    private fun triggerTrimAction() {
        if (isPreviewActive || isGeneratingPreview) stopLivePreview()
        val firstVideo = selectedVideos.firstOrNull()
        if (firstVideo == null) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
        } else if (removedSegments.isNotEmpty()) {
            performRemoveSegments(firstVideo)
        } else {
            performTrim(firstVideo)
        }
    }

    private fun formatMinSecCs(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalSec = safe / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        val cs = (safe % 1000L) / 10L
        return String.format("%02d:%02d.%02d", mins, secs, cs)
    }

    private fun buildLiveCounterText(currentPosMs: Long): String {
        return if (removedSegments.isNotEmpty()) {
            val finalDur = SegmentRemover.computeFinalDurationMs(
                durationMs = currentDurationMs,
                removedRanges = removedSegments,
                rangeStartMs = if (timeFilterEnabled) timelineTrimView.startMs else 0L,
                rangeEndMs = if (timeFilterEnabled) timelineTrimView.endMs else null
            )
            getString(R.string.cut_duration_counter, formatMinSecCs(currentPosMs), formatMinSecCs(finalDur))
        } else if (currentMode == EditMode.TRIM) {
            val selectionDur = (timelineTrimView.endMs - timelineTrimView.startMs).coerceAtLeast(0L)
            val elapsedFromCut = (currentPosMs - timelineTrimView.startMs).coerceIn(0L, selectionDur)
            getString(R.string.cut_duration_counter, formatMinSecCs(elapsedFromCut), formatMinSecCs(selectionDur))
        } else {
            getString(R.string.cut_duration_counter, formatMinSecCs(currentPosMs), formatMinSecCs(currentDurationMs))
        }
    }

    private fun refreshCounterNow() {
        val pos = if (selectedVideos.isNotEmpty()) currentEffectivePositionMs() else 0L
        val text = buildLiveCounterText(pos)
        liveTimeText.text = text
        if (::fullscreenTimeText.isInitialized) {
            fullscreenTimeText.text = text
        }
    }

    private fun currentCropConfig(): CropConfig {
        val presetIdx = cropSpinner.selectedItemPosition.coerceIn(0, CropPreset.entries.lastIndex)
        val preset = CropPreset.entries[presetIdx]
        if (preset != CropPreset.FREE) {
            return CropConfig(preset = preset)
        }
        val left = cropLeftInput.text.toString().toFloatOrNull() ?: (cropOverlayView.leftFrac * 100f)
        val right = cropRightInput.text.toString().toFloatOrNull() ?: (cropOverlayView.rightFrac * 100f)
        val top = cropTopInput.text.toString().toFloatOrNull() ?: (cropOverlayView.topFrac * 100f)
        val bottom = cropBottomInput.text.toString().toFloatOrNull() ?: (cropOverlayView.bottomFrac * 100f)
        return CropConfig(
            preset = CropPreset.FREE,
            leftPercent = left,
            rightPercent = right,
            topPercent = top,
            bottomPercent = bottom
        )
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_FLOAT, false) == true) {
            intent.removeExtra(EXTRA_REQUEST_FLOAT)
            cancelLeavePromptNotification()
            launchFloatingWindow()
            return
        }
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("video/") == true) {
            val sharedUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (sharedUri != null) {
                selectedVideos.clear()
                selectedVideos.add(sharedUri)
                removedSegments.clear()
                pendingRemoveStartMs = null
                hasUserRange = false
                timeFilterEnabled = false
                cropFilterEnabled = false
                silenceFilterEnabled = false
                compressFilterEnabled = false
                onVideosUpdated()
            }
        }
    }

    private fun launchCameraCapture() {
        try {
            suppressLeavePrompt = true
            val dir = StorageHelper.getDefaultMoviesDir(this)
            val file = File(dir, "camera_${System.currentTimeMillis()}.mp4")
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            pendingCameraFile = file
            pendingCameraUri = uri
            captureVideoLauncher.launch(uri)
        } catch (_: Exception) {
            suppressLeavePrompt = false
            Toast.makeText(this, getString(R.string.camera_unavailable), Toast.LENGTH_SHORT).show()
        }
    }

    private fun startProcessingService(intent: Intent, initialMsg: String) {
        if (VideoProcessingService.isRunning) {
            Toast.makeText(this, getString(R.string.toast_busy), Toast.LENGTH_SHORT).show()
            return
        }
        exoPlayer?.pause()
        processingBanner.text = initialMsg
        processingBanner.visibility = View.VISIBLE
        if (runCatching { ContextCompat.startForegroundService(this, intent) }.isFailure) {
            processingBanner.visibility = View.GONE
            Toast.makeText(this, getString(R.string.status_failed, "FGS"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun attachCombinedExtras(
        intent: Intent,
        forceTime: Boolean = false,
        forceCrop: Boolean = false,
        forceSilence: Boolean = false,
        forceCompress: Boolean = false
    ) {
        val startMs = timelineTrimView.startMs
        val endMs = timelineTrimView.endMs
        val useTime = (timeFilterEnabled || forceTime) && endMs > startMs
        intent.putExtra(VideoProcessingService.EXTRA_APPLY_TIME, useTime)
        if (useTime) {
            intent.putExtra(VideoProcessingService.EXTRA_START_MS, startMs)
            intent.putExtra(VideoProcessingService.EXTRA_END_MS, endMs)
        }

        val crop = currentCropConfig()
        val useCrop = (cropFilterEnabled || forceCrop) && crop.isActive()
        if (useCrop) {
            intent.putExtra(VideoProcessingService.EXTRA_CROP_PRESET, crop.preset.ordinal)
            intent.putExtra(VideoProcessingService.EXTRA_CROP_LEFT, crop.leftPercent)
            intent.putExtra(VideoProcessingService.EXTRA_CROP_RIGHT, crop.rightPercent)
            intent.putExtra(VideoProcessingService.EXTRA_CROP_TOP, crop.topPercent)
            intent.putExtra(VideoProcessingService.EXTRA_CROP_BOTTOM, crop.bottomPercent)
        }

        intent.putExtra(VideoProcessingService.EXTRA_REMOVE_SILENCE, silenceFilterEnabled || forceSilence)
        intent.putExtra(VideoProcessingService.EXTRA_APPLY_COMPRESS, compressFilterEnabled || forceCompress)
    }

    private fun performTrim(uri: Uri) {
        val forceTime = !cropFilterEnabled && !silenceFilterEnabled && !compressFilterEnabled
        val useTime = timeFilterEnabled || forceTime
        val startMs = timelineTrimView.startMs
        val endMs = timelineTrimView.endMs
        if (useTime && (startMs < 0L || endMs <= startMs)) {
            Toast.makeText(this, getString(R.string.toast_invalid_time), Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_TRIM
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
            attachCombinedExtras(this, forceTime = forceTime)
        }
        startProcessingService(intent, getString(R.string.status_trimming))
    }

    private fun performCropOnly(uri: Uri) {
        val crop = currentCropConfig()
        if (!crop.isActive() && !timeFilterEnabled && !silenceFilterEnabled && !compressFilterEnabled) {
            Toast.makeText(this, getString(R.string.toast_choose_crop), Toast.LENGTH_SHORT).show()
            return
        }
        if (crop.isActive()) {
            cropFilterEnabled = true
            updateActiveFiltersUi()
        }
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_CROP
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
            attachCombinedExtras(this, forceCrop = crop.isActive())
        }
        startProcessingService(intent, getString(R.string.status_cropping))
    }

    private fun performMerge() {
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_MERGE
            putStringArrayListExtra(
                VideoProcessingService.EXTRA_URIS,
                ArrayList(selectedVideos.map { it.toString() })
            )
            attachCombinedExtras(this)
        }
        startProcessingService(intent, getString(R.string.status_merging))
    }

    private fun performSilenceRemoval(uri: Uri) {
        silenceFilterEnabled = true
        updateActiveFiltersUi()
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_SILENCE
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
            attachCombinedExtras(this, forceSilence = true)
        }
        startProcessingService(intent, getString(R.string.status_analyzing_audio))
    }

    private fun performSplit(uri: Uri) {
        val pos = splitSpinner.selectedItemPosition
        val durationSec = if (pos in splitPresets.indices) {
            splitPresets[pos]
        } else {
            val rawValue = splitCustomInput.text.toString().toIntOrNull() ?: 0
            val multiplier = if (splitUnitSpinner.selectedItemPosition == 1) 60 else 1
            rawValue * multiplier
        }

        if (durationSec <= 0) {
            Toast.makeText(this, getString(R.string.toast_invalid_split), Toast.LENGTH_SHORT).show()
            return
        }

        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_SPLIT
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
            putExtra(VideoProcessingService.EXTRA_SPLIT_SECONDS, durationSec)
            attachCombinedExtras(this)
        }
        startProcessingService(intent, getString(R.string.status_splitting))
    }

    private fun performCompress() {
        compressFilterEnabled = true
        updateActiveFiltersUi()
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_COMPRESS
            putStringArrayListExtra(
                VideoProcessingService.EXTRA_URIS,
                ArrayList(selectedVideos.map { it.toString() })
            )
            attachCombinedExtras(this, forceCompress = true)
        }
        startProcessingService(intent, getString(R.string.status_compressing))
    }

    private fun performRemoveSegments(uri: Uri) {
        val flat = LongArray(removedSegments.size * 2)
        removedSegments.forEachIndexed { idx, (s, e) ->
            flat[idx * 2] = s
            flat[idx * 2 + 1] = e
        }
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_REMOVE_SEGMENTS
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
            putExtra(VideoProcessingService.EXTRA_REMOVED_RANGES, flat)
            attachCombinedExtras(this)
        }
        startProcessingService(intent, getString(R.string.status_removing_segments))
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun acquireScreenWakeLock() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try {
            if (screenWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                @Suppress("DEPRECATION")
                screenWakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                    "CorteRapido:ScreenWakeLock"
                ).apply { setReferenceCounted(false) }
            }
            if (screenWakeLock?.isHeld == false) {
                screenWakeLock?.acquire(60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseScreenWakeLock() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try {
            screenWakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        } finally {
            screenWakeLock = null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KEY_URIS, ArrayList(selectedVideos.map { it.toString() }))
        outState.putInt(KEY_MODE, currentMode.ordinal)
        outState.putLong(KEY_START_MS, timelineTrimView.startMs)
        outState.putLong(KEY_END_MS, timelineTrimView.endMs)
        outState.putLong(KEY_DUR_MS, currentDurationMs)
        outState.putInt(KEY_FPS, currentFps)
        outState.putFloat(KEY_VIDEO_RATIO, currentVideoAspectRatio)
        outState.putFloat(KEY_SPEED, currentSpeed)
        outState.putBoolean(KEY_HAS_RANGE, hasUserRange)
        outState.putLong(KEY_PLAY_POS, if (selectedVideos.isNotEmpty()) currentEffectivePositionMs() else 0L)
        outState.putBoolean(KEY_IS_PLAYING, exoPlayer?.isPlaying == true)
        outState.putInt(KEY_MEDIA_INDEX, exoPlayer?.currentMediaItemIndex ?: 0)
        outState.putInt(KEY_CROP_PRESET, cropSpinner.selectedItemPosition)
        outState.putFloat(KEY_CROP_L, cropOverlayView.leftFrac * 100f)
        outState.putFloat(KEY_CROP_T, cropOverlayView.topFrac * 100f)
        outState.putFloat(KEY_CROP_R, cropOverlayView.rightFrac * 100f)
        outState.putFloat(KEY_CROP_B, cropOverlayView.bottomFrac * 100f)
        outState.putBoolean(KEY_TIME_ENABLED, timeFilterEnabled)
        outState.putBoolean(KEY_CROP_ENABLED, cropFilterEnabled)
        outState.putBoolean(KEY_SILENCE_ENABLED, silenceFilterEnabled)
        outState.putBoolean(KEY_COMPRESS_ENABLED, compressFilterEnabled)
        val flat = LongArray(removedSegments.size * 2)
        removedSegments.forEachIndexed { idx, (s, e) ->
            flat[idx * 2] = s
            flat[idx * 2 + 1] = e
        }
        outState.putLongArray(KEY_REMOVED_RANGES, flat)
        outState.putLong(KEY_PENDING_REMOVE_START, pendingRemoveStartMs ?: -1L)
        outState.putString(KEY_PENDING_CAMERA_URI, pendingCameraUri?.toString())
        outState.putString(KEY_PENDING_CAMERA_PATH, pendingCameraFile?.absolutePath)
    }

    private fun restoreSavedState(state: Bundle) {
        val savedCamUri = state.getString(KEY_PENDING_CAMERA_URI)
        val savedCamPath = state.getString(KEY_PENDING_CAMERA_PATH)
        pendingCameraUri = savedCamUri?.let { Uri.parse(it) }
        pendingCameraFile = savedCamPath?.let { File(it) }
        val uris = state.getStringArrayList(KEY_URIS)
        if (!uris.isNullOrEmpty()) {
            selectedVideos.clear()
            selectedVideos.addAll(uris.map { Uri.parse(it) })
        }
        currentDurationMs = state.getLong(KEY_DUR_MS, 30_000L)
        currentFps = state.getInt(KEY_FPS, 30).coerceIn(10, 120)
        currentVideoAspectRatio = state.getFloat(KEY_VIDEO_RATIO, DEFAULT_VIDEO_RATIO).coerceIn(0.25f, 4.0f)
        currentSpeed = state.getFloat(KEY_SPEED, 1.0f)
        hasUserRange = state.getBoolean(KEY_HAS_RANGE, false)
        timeFilterEnabled = state.getBoolean(KEY_TIME_ENABLED, false)
        cropFilterEnabled = state.getBoolean(KEY_CROP_ENABLED, false)
        silenceFilterEnabled = state.getBoolean(KEY_SILENCE_ENABLED, false)
        compressFilterEnabled = state.getBoolean(KEY_COMPRESS_ENABLED, false)
        val startMs = state.getLong(KEY_START_MS, 0L)
        val endMs = state.getLong(KEY_END_MS, currentDurationMs)

        removedSegments.clear()
        val savedRanges = state.getLongArray(KEY_REMOVED_RANGES)
        if (savedRanges != null && savedRanges.size >= 2) {
            var i = 0
            while (i + 1 < savedRanges.size) {
                val s = savedRanges[i]
                val e = savedRanges[i + 1]
                if (e > s) removedSegments.add(s to e)
                i += 2
            }
        }
        val savedPending = state.getLong(KEY_PENDING_REMOVE_START, -1L)
        pendingRemoveStartMs = if (savedPending >= 0L) savedPending else null

        val savedCropPreset = state.getInt(KEY_CROP_PRESET, CropPreset.ORIGINAL.ordinal)
            .coerceIn(0, CropPreset.entries.lastIndex)
        val cL = state.getFloat(KEY_CROP_L, 5f)
        val cT = state.getFloat(KEY_CROP_T, 5f)
        val cR = state.getFloat(KEY_CROP_R, 95f)
        val cB = state.getFloat(KEY_CROP_B, 95f)

        isUpdatingCropFields = true
        lastSelectedCropPresetIdx = savedCropPreset
        cropSpinner.setSelection(savedCropPreset, false)
        cropOverlayView.setRectPercent(cL, cT, cR, cB)
        isUpdatingCropFields = false
        syncCropInputsFromOverlay()

        speedBtnText.text = formatSpeedShort(currentSpeed)
        fullscreenSpeedBtn.text = formatSpeedShort(currentSpeed)
        timelineTrimView.setDurationAndRange(currentDurationMs, startMs, endMs)
        timelineTrimView.setRemovedRanges(removedSegments)
        timelineTrimView.setPendingRemoveStart(pendingRemoveStartMs)

        val modeIdx = state.getInt(KEY_MODE, 0)
        switchEditMode(EditMode.entries.getOrElse(modeIdx) { EditMode.TRIM })
        if (selectedVideos.isNotEmpty()) {
            updateMergePreview()
            val savedMediaIdx = state.getInt(KEY_MEDIA_INDEX, 0).coerceIn(0, selectedVideos.lastIndex)
            val savedPos = state.getLong(KEY_PLAY_POS, 0L).coerceAtLeast(0L)
            val wasPlaying = state.getBoolean(KEY_IS_PLAYING, false)
            virtualScrubPosUs = if (wasPlaying) -1L else savedPos * 1000L
            isDispatchingOwnSeek = true
            try {
                exoPlayer?.seekTo(savedMediaIdx, savedPos)
            } finally {
                isDispatchingOwnSeek = false
            }
            exoPlayer?.playWhenReady = wasPlaying
            rebuildMergeOrderList()
        }
        previewWrapper.post { updatePlayerAspectLayout() }
        refreshCounterNow()
    }

    private fun maybeAutoCheckUpdates() {
        val prefs = getSharedPreferences(AboutActivity.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(AboutActivity.KEY_AUTO_CHECK, true)) return

        lifecycleScope.launch {
            val result = UpdateChecker.checkForUpdates(BuildConfig.VERSION_NAME)
            if (result is UpdateCheckResult.UpdateAvailable && !isFinishing && !isDestroyed) {
                val actionLabelRes = if (result.apkUrl != null) {
                    R.string.update_install_now
                } else {
                    R.string.update_download
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(getString(R.string.update_available_title, result.latestVersion))
                    .setMessage(getString(R.string.update_available_message, result.latestVersion))
                    .setPositiveButton(actionLabelRes) { _, _ ->
                        suppressLeavePrompt = true
                        lifecycleScope.launch {
                            UpdateChecker.downloadAndInstallUpdate(
                                context = this@MainActivity,
                                apkUrl = result.apkUrl,
                                releaseUrl = result.releaseUrl
                            ) { msg ->
                                if (!isFinishing && !isDestroyed) {
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                    .setNegativeButton(R.string.update_later, null)
                    .show()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        VideoProcessingService.addListener(processingListener)
        if (VideoProcessingService.isRunning && VideoProcessingService.lastStatus.isNotBlank()) {
            processingBanner.text = VideoProcessingService.lastStatus
            processingBanner.visibility = View.VISIBLE
        } else {
            processingBanner.visibility = View.GONE
        }
        uiHandler.post(playbackTicker)
    }

    override fun onResume() {
        super.onResume()
        if (AppThemeManager.current(this) != appliedTheme) {
            recreate()
            return
        }
        suppressLeavePrompt = false
        cancelLeavePromptNotification()
        cancelBackgroundStandbyNotification()
        if (FloatingWindowService.isPromptShowing) {
            try {
                startService(Intent(this, FloatingWindowService::class.java).apply {
                    action = FloatingWindowService.ACTION_DISMISS_LEAVE_PROMPT
                })
            } catch (_: Exception) {
            }
        }
        refreshCompressPanelUi()
        acquireScreenWakeLock()
    }

    override fun onPause() {
        cancelJogAndScrub()
        releaseScreenWakeLock()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        cancelJogAndScrub()
        releaseScreenWakeLock()
        uiHandler.removeCallbacks(playbackTicker)
        VideoProcessingService.removeListener(processingListener)
    }

    override fun onDestroy() {
        cancelJogAndScrub()
        previewJob?.cancel()
        previewJob = null
        isGeneratingPreview = false
        cleanupPreviewFile()
        releaseScreenWakeLock()
        cancelLeavePromptNotification()
        cancelBackgroundStandbyNotification()
        try {
            unregisterReceiver(leaveActionReceiver)
        } catch (_: Exception) {
        }
        uiHandler.removeCallbacks(playbackTicker)
        VideoProcessingService.removeListener(processingListener)
        FloatingBridge.onTogglePlay = null
        FloatingBridge.onMarkStart = null
        FloatingBridge.onMarkEnd = null
        FloatingBridge.onKeepBackground = null
        FloatingBridge.onCloseApp = null
        FloatingBridge.getStatusSummary = null
        scrubEngine?.release()
        scrubEngine = null
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }
}
