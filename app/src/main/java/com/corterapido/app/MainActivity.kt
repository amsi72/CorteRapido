package com.corterapido.app

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.Intent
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
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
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
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private enum class EditMode(val titleRes: Int, val shortRes: Int, val descRes: Int, val iconRes: Int) {
        TRIM(R.string.mode_trim_title, R.string.mode_trim_short, R.string.mode_trim_desc, R.drawable.ic_cut),
        CROP(R.string.mode_crop_title, R.string.mode_crop_short, R.string.mode_crop_desc, R.drawable.ic_crop),
        MERGE(R.string.mode_merge_title, R.string.mode_merge_short, R.string.mode_merge_desc, R.drawable.ic_merge),
        SILENCE(R.string.mode_silence_title, R.string.mode_silence_short, R.string.mode_silence_desc, R.drawable.ic_silence),
        SPLIT(R.string.mode_split_title, R.string.mode_split_short, R.string.mode_split_desc, R.drawable.ic_split)
    }

    companion object {
        private const val KEY_URIS = "state_uris"
        private const val KEY_MODE = "state_mode"
        private const val KEY_START_MS = "state_start_ms"
        private const val KEY_END_MS = "state_end_ms"
        private const val KEY_DUR_MS = "state_dur_ms"
        private const val KEY_FPS = "state_fps"
        private const val KEY_SPEED = "state_speed"
        private const val KEY_HAS_RANGE = "state_has_range"
        private const val KEY_PLAY_POS = "state_play_pos"
        private const val KEY_IS_PLAYING = "state_is_playing"
        private const val KEY_MEDIA_INDEX = "state_media_index"
    }

    private val selectedVideos = mutableListOf<Uri>()
    private var currentMode = EditMode.TRIM
    private var currentDurationMs: Long = 30_000L
    private var currentFps: Int = 30
    private var currentSpeed: Float = 1.0f
    private var hasUserRange: Boolean = false
    private var isUpdatingTimeFields = false
    private var isUpdatingCropFields = false
    private var isFullscreen = false

    private val speedValues = floatArrayOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f)
    private val speedLabels = arrayOf("0,5x (Slow 2x)", "0,75x (Slow)", "1x (Normal)", "1,5x", "2x", "2,5x", "3x")

    private var screenWakeLock: PowerManager.WakeLock? = null

    private lateinit var rootStack: FrameLayout
    private lateinit var mainUiLayout: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var fullscreenVideoHost: FrameLayout
    private lateinit var fullscreenTimeText: TextView
    private lateinit var fullscreenSpeedBtn: TextView

    private lateinit var statusText: TextView
    private lateinit var folderStatusText: TextView
    private lateinit var previewHintText: TextView
    private lateinit var previewFrame: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var cropOverlayView: CropOverlayView
    private lateinit var speedBtnText: TextView
    private var exoPlayer: ExoPlayer? = null

    private lateinit var activeModeButtonText: TextView
    private val modeChipViews = mutableMapOf<EditMode, LinearLayout>()
    private val modeChipLabels = mutableMapOf<EditMode, TextView>()

    // Contextual panels
    private lateinit var trimPanel: LinearLayout
    private lateinit var cropPanel: LinearLayout
    private lateinit var mergePanel: LinearLayout
    private lateinit var silencePanel: LinearLayout
    private lateinit var splitPanel: LinearLayout

    // Trim controls
    private lateinit var timelineTrimView: TimelineTrimView
    private lateinit var markRow: LinearLayout
    private lateinit var landscapeMarkHost: LinearLayout
    private lateinit var liveTimeText: TextView
    private lateinit var startMinInput: EditText
    private lateinit var startSecInput: EditText
    private lateinit var startFrameInput: EditText
    private lateinit var endMinInput: EditText
    private lateinit var endSecInput: EditText
    private lateinit var endFrameInput: EditText

    // Crop controls
    private lateinit var cropSpinner: Spinner
    private lateinit var cropLeftInput: EditText
    private lateinit var cropRightInput: EditText
    private lateinit var cropTopInput: EditText
    private lateinit var cropBottomInput: EditText

    // Merge controls
    private lateinit var mergeOrderListContainer: LinearLayout

    // Split controls
    private lateinit var splitSpinner: Spinner
    private lateinit var splitCustomRow: LinearLayout
    private lateinit var splitCustomInput: EditText
    private lateinit var splitUnitSpinner: Spinner
    private val splitPresets = listOf(10, 15, 20, 30, 45, 60, 90)

    private val processingListener: (String, Boolean, String?) -> Unit = { status, finished, saved ->
        runOnUiThread {
            statusText.text = status
            if (finished && saved != null) {
                Toast.makeText(this, getString(R.string.toast_saved, saved), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val playbackTicker = object : Runnable {
        override fun run() {
            val player = exoPlayer
            if (player != null && selectedVideos.isNotEmpty()) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                timelineTrimView.updatePlayhead(pos)
                val formatted = getString(R.string.live_time_label, formatTimeCode(pos), currentFps)
                liveTimeText.text = formatted
                if (isFullscreen) {
                    fullscreenTimeText.text = formatted
                }
            }
            uiHandler.postDelayed(this, 100L)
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
            hasUserRange = false
            onVideosUpdated()
        }
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            StorageHelper.saveOutputFolderUri(this, treeUri)
            val name = StorageHelper.getFolderDisplayName(this)
            folderStatusText.text = getString(R.string.folder_label, name)
            Toast.makeText(this, getString(R.string.folder_updated, name), Toast.LENGTH_SHORT).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        rootStack = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0F1722"))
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

        // Top Bar (Title + Save Location indicator + Floating Mode + 3-dots menu)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#141E2B"))
            setPadding(14.dp(), 8.dp(), 6.dp(), 8.dp())
        }

        topBar.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        // Save location pill with folder icon + label
        val savePillBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1C2D42"))
            cornerRadius = 14.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#2B4C7E"))
        }
        val saveLocationBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = savePillBg
            setPadding(8.dp(), 5.dp(), 9.dp(), 5.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 4.dp() }
            setOnClickListener { pickFolderLauncher.launch(StorageHelper.getOutputFolderUri(this@MainActivity)) }
        }
        saveLocationBtn.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_folder_save)
            layoutParams = LinearLayout.LayoutParams(17.dp(), 17.dp()).apply { marginEnd = 5.dp() }
        })
        saveLocationBtn.addView(TextView(this).apply {
            text = getString(R.string.save_location_short)
            setTextColor(Color.parseColor("#90CAF9"))
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
        })
        topBar.addView(saveLocationBtn)

        // Floating window toggle button
        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_float)
            background = null
            setPadding(8.dp(), 6.dp(), 8.dp(), 6.dp())
            contentDescription = getString(R.string.floating_mode_desc)
            setOnClickListener { launchFloatingWindow() }
        })

        // 3-dots menu button (replaces 'i')
        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_more)
            background = null
            setPadding(8.dp(), 6.dp(), 8.dp(), 6.dp())
            contentDescription = getString(R.string.menu_more_desc)
            setOnClickListener { startActivity(Intent(this@MainActivity, AboutActivity::class.java)) }
        })

        mainUiLayout.addView(topBar)

        // Single-screen non-scrolling container
        val contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(10.dp(), 8.dp(), 10.dp(), 8.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        fun makeCard(bottomMarginDp: Int = 8): LinearLayout {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#182332"))
                cornerRadius = 14.dp().toFloat()
                setStroke(1.dp(), Color.parseColor("#2B4162"))
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg
                setPadding(10.dp(), 8.dp(), 10.dp(), 8.dp())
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
            bgColor: String = "#1E88E5",
            strokeColor: String? = null,
            verticalPadDp: Int = 9,
            onClick: () -> Unit
        ): LinearLayout {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor(bgColor))
                cornerRadius = 20.dp().toFloat()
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
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }

        fun makeSmallNumField(hintText: String, defaultVal: String, allowDecimal: Boolean = false): EditText {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1722"))
                cornerRadius = 8.dp().toFloat()
                setStroke(1.dp(), Color.parseColor("#2B4C7E"))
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

        // 1. Compact Header Card (Status + Destination + Select Videos)
        val headerCard = makeCard(8)
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val statusCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 8.dp()
            }
        }
        statusText = TextView(this).apply {
            text = getString(R.string.status_initial)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        folderStatusText = TextView(this).apply {
            text = getString(R.string.folder_label, StorageHelper.getFolderDisplayName(this@MainActivity))
            setTextColor(Color.parseColor("#90CAF9"))
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 2.dp(), 0, 0)
            setOnClickListener { pickFolderLauncher.launch(StorageHelper.getOutputFolderUri(this@MainActivity)) }
        }
        statusCol.addView(statusText)
        statusCol.addView(folderStatusText)

        val selectBtn = makePillButton(getString(R.string.select_videos), bgColor = "#1E88E5", verticalPadDp = 8) {
            pickVideosLauncher.launch(arrayOf("video/*"))
        }
        statusRow.addView(statusCol)
        statusRow.addView(selectBtn)
        headerCard.addView(statusRow)
        contentLayout.addView(headerCard)

        // 2. Flexible Preview Card (weight=1f so everything fits on screen with zero vertical scroll)
        val previewCard = makeCard(8).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { bottomMargin = 8.dp() }
        }

        previewHintText = TextView(this).apply {
            text = getString(R.string.preview_empty)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, 0, 0, 4.dp())
        }
        previewFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setBackgroundColor(Color.BLACK)
        }
        playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            useController = true
        }
        cropOverlayView = CropOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
            onCropRectChanged = { l, t, r, b ->
                isUpdatingCropFields = true
                if (cropSpinner.selectedItemPosition != CropPreset.FREE.ordinal) {
                    cropSpinner.setSelection(CropPreset.FREE.ordinal)
                }
                cropLeftInput.setText(l.roundToInt().toString())
                cropTopInput.setText(t.roundToInt().toString())
                cropRightInput.setText(r.roundToInt().toString())
                cropBottomInput.setText(b.roundToInt().toString())
                isUpdatingCropFields = false
            }
        }
        previewFrame.addView(playerView)
        previewFrame.addView(cropOverlayView)

        // Compact player control strip (Live time + Speed + Fullscreen)
        val playerControlsStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 6.dp(), 0, 0)
        }
        liveTimeText = TextView(this).apply {
            text = getString(R.string.live_time_label, "00:00:00", currentFps)
            setTextColor(Color.parseColor("#64B5F6"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val miniChipBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1C2D42"))
            cornerRadius = 12.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#2B4C7E"))
        }
        val speedBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = miniChipBg
            setPadding(8.dp(), 4.dp(), 8.dp(), 4.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 6.dp() }
            setOnClickListener { showSpeedDialog() }
        }
        speedBtn.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_speed)
            layoutParams = LinearLayout.LayoutParams(15.dp(), 15.dp()).apply { marginEnd = 4.dp() }
        })
        speedBtnText = TextView(this).apply {
            text = formatSpeedShort(currentSpeed)
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        speedBtn.addView(speedBtnText)

        val fsBtnBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1C2D42"))
            cornerRadius = 12.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#2B4C7E"))
        }
        val fullscreenBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = fsBtnBg
            setPadding(8.dp(), 4.dp(), 8.dp(), 4.dp())
            setOnClickListener { enterFullscreen() }
        }
        fullscreenBtn.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_fullscreen)
            layoutParams = LinearLayout.LayoutParams(15.dp(), 15.dp()).apply { marginEnd = 4.dp() }
        })
        fullscreenBtn.addView(TextView(this).apply {
            text = getString(R.string.fullscreen_enter)
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
        })

        playerControlsStrip.addView(liveTimeText)
        playerControlsStrip.addView(speedBtn)
        playerControlsStrip.addView(fullscreenBtn)

        landscapeMarkHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 6.dp(), 0, 0)
        }
        previewCard.addView(previewHintText)
        previewCard.addView(previewFrame)
        previewCard.addView(landscapeMarkHost)
        previewCard.addView(playerControlsStrip)
        contentLayout.addView(previewCard)

        // 3. Mode Switcher (Dialog picker + ALL 5 modes visible simultaneously with ZERO horizontal scroll)
        val modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8.dp() }
        }

        val modePickerBtnBg = GradientDrawable().apply {
            setColor(Color.parseColor("#182332"))
            cornerRadius = 12.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#42A5F5"))
        }
        val modePickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = modePickerBtnBg
            setPadding(12.dp(), 7.dp(), 12.dp(), 7.dp())
            setOnClickListener { showEditModeDialog() }
        }
        modePickerRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_mode)
            layoutParams = LinearLayout.LayoutParams(18.dp(), 18.dp()).apply { marginEnd = 8.dp() }
        })
        activeModeButtonText = TextView(this).apply {
            text = getString(R.string.edit_mode_change, getString(currentMode.titleRes))
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        modePickerRow.addView(activeModeButtonText)
        modePickerRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#64B5F6"))
            layoutParams = LinearLayout.LayoutParams(18.dp(), 18.dp())
        })
        modeBar.addView(modePickerRow)

        val fixedModesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 6.dp(), 0, 0)
        }
        EditMode.entries.forEachIndexed { idx, mode ->
            val chipContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(2.dp(), 5.dp(), 2.dp(), 5.dp())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < EditMode.entries.lastIndex) marginEnd = 4.dp()
                }
                setOnClickListener { switchEditMode(mode) }
            }
            chipContainer.addView(ImageView(this).apply {
                setImageResource(mode.iconRes)
                layoutParams = LinearLayout.LayoutParams(16.dp(), 16.dp()).apply { bottomMargin = 2.dp() }
            })
            val lbl = TextView(this).apply {
                text = getString(mode.shortRes)
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            chipContainer.addView(lbl)
            modeChipViews[mode] = chipContainer
            modeChipLabels[mode] = lbl
            fixedModesRow.addView(chipContainer)
        }
        modeBar.addView(fixedModesRow)
        contentLayout.addView(modeBar)

        // 4A. TRIM PANEL
        trimPanel = makeCard(0)
        timelineTrimView = TimelineTrimView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            onRangeChanged = { startMs, endMs, fromUser ->
                hasUserRange = true
                syncInputsFromMs(startMs, endMs)
                if (fromUser) {
                    exoPlayer?.seekTo(startMs)
                }
            }
        }
        trimPanel.addView(timelineTrimView)

        markRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4.dp(), 0, 6.dp())
        }
        markRow.addView(makePillButton(
            getString(R.string.mark_start_now),
            bgColor = "#1C2D42",
            strokeColor = "#42A5F5",
            verticalPadDp = 7
        ) { markStartFromPlayback() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 6.dp()
            }
        })
        markRow.addView(makePillButton(
            getString(R.string.mark_end_now),
            bgColor = "#1C2D42",
            strokeColor = "#42A5F5",
            verticalPadDp = 7
        ) { markEndFromPlayback() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        trimPanel.addView(markRow)

        val timeWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingTimeFields) return
                val sMs = readStartMsFromInputs()
                val eMs = readEndMsFromInputs()
                if (eMs > sMs) {
                    hasUserRange = true
                    timelineTrimView.updateRange(sMs, eMs, notify = false)
                }
            }
        }

        fun makeTimeRow(labelRes: Int, minEd: EditText, secEd: EditText, frEd: EditText): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, 5.dp())
                addView(TextView(this@MainActivity).apply {
                    text = getString(labelRes)
                    setTextColor(Color.parseColor("#CBD5E1"))
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(44.dp(), LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                addView(minEd)
                addView(secEd)
                addView(frEd)
            }
        }

        startMinInput = makeSmallNumField(getString(R.string.unit_min), "00").apply { addTextChangedListener(timeWatcher) }
        startSecInput = makeSmallNumField(getString(R.string.unit_sec), "00").apply { addTextChangedListener(timeWatcher) }
        startFrameInput = makeSmallNumField(getString(R.string.unit_frame), "00").apply { addTextChangedListener(timeWatcher) }

        endMinInput = makeSmallNumField(getString(R.string.unit_min), "00").apply { addTextChangedListener(timeWatcher) }
        endSecInput = makeSmallNumField(getString(R.string.unit_sec), "10").apply { addTextChangedListener(timeWatcher) }
        endFrameInput = makeSmallNumField(getString(R.string.unit_frame), "00").apply { addTextChangedListener(timeWatcher) }

        trimPanel.addView(makeTimeRow(R.string.trim_start_label, startMinInput, startSecInput, startFrameInput))
        trimPanel.addView(makeTimeRow(R.string.trim_end_label, endMinInput, endSecInput, endFrameInput))

        val primaryActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4.dp(), 0, 0)
        }
        primaryActionsRow.addView(makePillButton(getString(R.string.btn_cut_short), R.drawable.ic_cut, "#1E88E5", verticalPadDp = 9) {
            val firstVideo = selectedVideos.firstOrNull()
            if (firstVideo == null) {
                Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            } else {
                performTrim(firstVideo)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 8.dp()
            }
        })
        primaryActionsRow.addView(makePillButton(getString(R.string.btn_merge_short), R.drawable.ic_merge, "#1565C0", verticalPadDp = 9) {
            switchEditMode(EditMode.MERGE)
            if (selectedVideos.size < 2) {
                Toast.makeText(this, getString(R.string.toast_choose_two), Toast.LENGTH_SHORT).show()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        trimPanel.addView(primaryActionsRow)
        contentLayout.addView(trimPanel)

        // 4B. CROP PANEL
        cropPanel = makeCard(0)
        cropPanel.addView(TextView(this).apply {
            text = getString(R.string.crop_drag_hint)
            setTextColor(Color.parseColor("#64B5F6"))
            textSize = 11.5f
            setPadding(0, 0, 0, 6.dp())
        })
        val cropLabels = CropPreset.entries.map { getString(it.labelRes) }
        cropSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, cropLabels)
        }
        cropSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val preset = CropPreset.entries[position]
                if (!isUpdatingCropFields && preset != CropPreset.FREE) {
                    cropOverlayView.applyPresetRatio(preset.targetRatio)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        cropPanel.addView(cropSpinner)

        val cropWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingCropFields) return
                val l = cropLeftInput.text.toString().toFloatOrNull() ?: 0f
                val r = cropRightInput.text.toString().toFloatOrNull() ?: 100f
                val t = cropTopInput.text.toString().toFloatOrNull() ?: 0f
                val b = cropBottomInput.text.toString().toFloatOrNull() ?: 100f
                cropOverlayView.setRectPercent(l, t, r, b)
            }
        }
        val cropInputsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 6.dp(), 0, 8.dp())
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

        cropPanel.addView(makePillButton(getString(R.string.apply_crop_only), R.drawable.ic_crop, "#1E88E5") {
            val firstVideo = selectedVideos.firstOrNull()
            if (firstVideo == null) {
                Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            } else {
                performCropOnly(firstVideo)
            }
        })
        contentLayout.addView(cropPanel)

        // 4C. MERGE PANEL
        mergePanel = makeCard(0)
        mergePanel.addView(TextView(this).apply {
            text = getString(R.string.merge_order_hint)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(0, 0, 0, 6.dp())
        })
        val mergeScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                115.dp()
            ).apply { bottomMargin = 8.dp() }
        }
        mergeOrderListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mergeScroll.addView(mergeOrderListContainer)
        mergePanel.addView(mergeScroll)
        mergePanel.addView(makePillButton(getString(R.string.merge_videos), R.drawable.ic_merge, "#1E88E5") {
            if (selectedVideos.size < 2) {
                Toast.makeText(this, getString(R.string.toast_choose_two), Toast.LENGTH_SHORT).show()
            } else {
                performMerge()
            }
        })
        contentLayout.addView(mergePanel)

        // 4D. SILENCE PANEL
        silencePanel = makeCard(0)
        silencePanel.addView(TextView(this).apply {
            text = getString(R.string.mode_silence_desc)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            setPadding(0, 0, 0, 10.dp())
        })
        silencePanel.addView(makePillButton(getString(R.string.remove_silence_btn), R.drawable.ic_silence, "#1E88E5") {
            val firstVideo = selectedVideos.firstOrNull()
            if (firstVideo == null) {
                Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            } else {
                performSilenceRemoval(firstVideo)
            }
        })
        contentLayout.addView(silencePanel)

        // 4E. SPLIT PANEL (with Seconds / Minutes selector in Personalizado)
        splitPanel = makeCard(0)
        val splitOptions = splitPresets.map { "${it}s" } + getString(R.string.split_custom_option)
        splitSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, splitOptions)
        }
        splitCustomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, 6.dp(), 0, 2.dp())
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
        splitPanel.addView(makePillButton(getString(R.string.split_video_btn), R.drawable.ic_split, "#1E88E5") {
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
            ).apply { topMargin = 8.dp() }
        })
        contentLayout.addView(splitPanel)

        mainUiLayout.addView(contentLayout)
        rootStack.addView(mainUiLayout)

        // Fullscreen Overlay Container (with live timecode, speed, Mark Start, Mark End)
        fullscreenContainer = buildFullscreenOverlay(dp)
        fullscreenContainer.visibility = View.GONE
        rootStack.addView(fullscreenContainer)

        setContentView(rootStack)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreen) {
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

        maybeAutoCheckUpdates()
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

        // Top overlay bar: live timecode + speed + exit fullscreen
        val topOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#990F1722"))
            setPadding(16.dp(), 12.dp(), 12.dp(), 10.dp())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }
        fullscreenTimeText = TextView(this).apply {
            text = getString(R.string.live_time_label, "00:00:00", currentFps)
            setTextColor(Color.parseColor("#64B5F6"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        fullscreenSpeedBtn = TextView(this).apply {
            text = formatSpeedShort(currentSpeed)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E3A5F"))
                cornerRadius = 14.dp().toFloat()
                setStroke(1.dp(), Color.parseColor("#42A5F5"))
            }
            setPadding(12.dp(), 6.dp(), 12.dp(), 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 8.dp() }
            setOnClickListener { showSpeedDialog() }
        }
        val exitBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E88E5"))
                cornerRadius = 14.dp().toFloat()
            }
            setPadding(10.dp(), 6.dp(), 12.dp(), 6.dp())
            setOnClickListener { exitFullscreen() }
        }
        exitBtn.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_fullscreen_exit)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(18.dp(), 18.dp()).apply { marginEnd = 5.dp() }
        })
        exitBtn.addView(TextView(this).apply {
            text = getString(R.string.fullscreen_exit)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        })

        topOverlay.addView(fullscreenTimeText)
        topOverlay.addView(fullscreenSpeedBtn)
        topOverlay.addView(exitBtn)
        fsTopStack.addView(topOverlay)
        fsColumn.addView(fsTopStack)

        // Bottom bar right below the video player: Mark Start / Mark End during fullscreen playback
        val bottomOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#141E2B"))
            setPadding(16.dp(), 8.dp(), 16.dp(), 10.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        fun makeFsMarkBtn(labelRes: Int, action: () -> Unit): TextView {
            return TextView(this).apply {
                text = getString(labelRes)
                setTextColor(Color.WHITE)
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E3A5F"))
                    cornerRadius = 18.dp().toFloat()
                    setStroke(1.dp(), Color.parseColor("#42A5F5"))
                }
                setPadding(16.dp(), 9.dp(), 16.dp(), 9.dp())
                setOnClickListener { action() }
            }
        }

        bottomOverlay.addView(makeFsMarkBtn(R.string.mark_start_now) { markStartFromPlayback() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 10.dp()
            }
        })
        bottomOverlay.addView(makeFsMarkBtn(R.string.mark_end_now) { markEndFromPlayback() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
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
        val wasPlaying = exoPlayer?.isPlaying == true
        val currentPos = exoPlayer?.currentPosition ?: 0L
        isFullscreen = true
        (playerView.parent as? ViewGroup)?.removeView(playerView)
        fullscreenVideoHost.addView(
            playerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        playerView.player = exoPlayer
        exoPlayer?.let { p ->
            if (currentPos > 0L) p.seekTo(currentPos)
            p.playWhenReady = wasPlaying
        }
        fullscreenSpeedBtn.text = formatSpeedShort(currentSpeed)
        fullscreenContainer.visibility = View.VISIBLE
        mainUiLayout.visibility = View.GONE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun exitFullscreen() {
        if (!isFullscreen) return
        val wasPlaying = exoPlayer?.isPlaying == true
        val currentPos = exoPlayer?.currentPosition ?: 0L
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
        playerView.player = exoPlayer
        exoPlayer?.let { p ->
            if (currentPos > 0L) p.seekTo(currentPos)
            p.playWhenReady = wasPlaying
        }
        fullscreenContainer.visibility = View.GONE
        mainUiLayout.visibility = View.VISIBLE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        // Re-sync timeline & exact fields explicitly so marks made in landscape are preserved 100%
        syncInputsFromMs(timelineTrimView.startMs, timelineTrimView.endMs)
        timelineTrimView.invalidate()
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
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, getString(R.string.floating_permission_hint), Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        startService(Intent(this, FloatingWindowService::class.java))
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
        FloatingBridge.getStatusSummary = {
            val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
            if (selectedVideos.isEmpty()) {
                getString(R.string.floating_ready)
            } else {
                "${formatTimeCode(pos)} | ${formatTimeCode(timelineTrimView.startMs)} - ${formatTimeCode(timelineTrimView.endMs)}"
            }
        }
    }

    private fun switchEditMode(mode: EditMode) {
        currentMode = mode
        activeModeButtonText.text = getString(R.string.edit_mode_change, getString(mode.titleRes))

        val dp = resources.displayMetrics.density
        modeChipViews.forEach { (m, box) ->
            val selected = m == mode
            val bg = GradientDrawable().apply {
                setColor(if (selected) Color.parseColor("#1E88E5") else Color.parseColor("#182332"))
                cornerRadius = 12f * dp
                setStroke((1 * dp).toInt(), Color.parseColor(if (selected) "#64B5F6" else "#2B4162"))
            }
            box.background = bg
            modeChipLabels[m]?.setTextColor(if (selected) Color.WHITE else Color.parseColor("#94A3B8"))
        }

        trimPanel.visibility = if (mode == EditMode.TRIM) View.VISIBLE else View.GONE
        cropPanel.visibility = if (mode == EditMode.CROP) View.VISIBLE else View.GONE
        mergePanel.visibility = if (mode == EditMode.MERGE) View.VISIBLE else View.GONE
        silencePanel.visibility = if (mode == EditMode.SILENCE) View.VISIBLE else View.GONE
        splitPanel.visibility = if (mode == EditMode.SPLIT) View.VISIBLE else View.GONE

        cropOverlayView.visibility = if (mode == EditMode.CROP) View.VISIBLE else View.GONE
        if (mode == EditMode.CROP && cropSpinner.selectedItemPosition == CropPreset.ORIGINAL.ordinal) {
            cropSpinner.setSelection(CropPreset.FREE.ordinal)
            cropOverlayView.setRectPercent(5f, 5f, 95f, 95f)
        }
        if (mode == EditMode.MERGE) {
            rebuildMergeOrderList()
        }
        updateMarkRowPlacement()
    }

    private fun updateMarkRowPlacement(orientation: Int = resources.configuration.orientation) {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        val shouldMoveUnderPlayer = isLandscape && currentMode == EditMode.TRIM
        val currentParent = markRow.parent as? ViewGroup
        if (shouldMoveUnderPlayer) {
            if (currentParent != landscapeMarkHost) {
                currentParent?.removeView(markRow)
                landscapeMarkHost.addView(markRow)
            }
            landscapeMarkHost.visibility = View.VISIBLE
        } else {
            if (currentParent != trimPanel) {
                currentParent?.removeView(markRow)
                val insertIndex = (trimPanel.indexOfChild(timelineTrimView) + 1).coerceIn(0, trimPanel.childCount)
                trimPanel.addView(markRow, insertIndex)
            }
            landscapeMarkHost.visibility = View.GONE
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateMarkRowPlacement(newConfig.orientation)
        // Preserve active video, playback state, and cut markers seamlessly across portrait/landscape rotation
        syncInputsFromMs(timelineTrimView.startMs, timelineTrimView.endMs)
        timelineTrimView.invalidate()
    }

    private fun showEditModeDialog() {
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val containerBg = GradientDrawable().apply {
            setColor(Color.parseColor("#141E2B"))
            cornerRadius = 22.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#2B4C7E"))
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
                setColor(Color.parseColor("#1A2636"))
                cornerRadius = 16.dp().toFloat()
                setStroke(
                    if (selected) 2.dp() else 1.dp(),
                    Color.parseColor(if (selected) "#42A5F5" else "#2B4162")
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
            setTextColor(Color.parseColor("#64B5F6"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
            setPadding(12.dp(), 10.dp(), 6.dp(), 4.dp())
            setOnClickListener { dialog.dismiss() }
        })

        dialog.setContentView(root)
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.90f).toInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
    }

    private class ModeDiagramView(context: Context, private val mode: EditMode) : View(context) {
        private val dp = resources.displayMetrics.density
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            style = Paint.Style.FILL
        }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1D4E89")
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
            color = Color.parseColor("#42A5F5")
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
            }
        }
    }

    private fun initPlayer() {
        exoPlayer = ExoPlayer.Builder(this).build().also { player ->
            playerView.player = player
            player.setPlaybackSpeed(currentSpeed)
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY && player.duration > 0L) {
                        if (selectedVideos.size == 1 && !hasUserRange && player.duration != currentDurationMs) {
                            currentDurationMs = player.duration
                            timelineTrimView.setDurationAndRange(currentDurationMs, 0L, currentDurationMs)
                            syncInputsFromMs(0L, currentDurationMs)
                        }
                    }
                }
            })
        }
    }

    private fun onVideosUpdated() {
        statusText.text = getString(R.string.status_selected, selectedVideos.size)
        val firstUri = selectedVideos.firstOrNull()
        if (firstUri != null) {
            val (dur, fps) = readVideoMetadata(firstUri)
            currentDurationMs = max(1000L, dur)
            currentFps = fps.coerceIn(15, 120)
            if (!hasUserRange) {
                timelineTrimView.setDurationAndRange(currentDurationMs, 0L, currentDurationMs)
                syncInputsFromMs(0L, currentDurationMs)
            }
        }
        updateMergePreview()
        rebuildMergeOrderList()
    }

    private fun readVideoMetadata(uri: Uri): Pair<Long, Int> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 30_000L
            val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()?.roundToInt() ?: 30
            dur to (if (fps > 0) fps else 30)
        } catch (_: Exception) {
            30_000L to 30
        } finally {
            retriever.release()
        }
    }

    private fun updateMergePreview() {
        val player = exoPlayer ?: return
        if (selectedVideos.isEmpty()) {
            player.clearMediaItems()
            previewHintText.visibility = View.VISIBLE
            return
        }
        previewHintText.visibility = View.GONE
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
                setColor(Color.parseColor("#111A26"))
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), Color.parseColor("#2B4162"))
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
                setTextColor(Color.parseColor("#64B5F6"))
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
                updateMergePreview()
                rebuildMergeOrderList()
            })

            row.addView(makeOrderBtn("↓", index < selectedVideos.lastIndex, "#64B5F6") {
                val moved = selectedVideos.removeAt(index)
                selectedVideos.add(index + 1, moved)
                updateMergePreview()
                rebuildMergeOrderList()
            })

            row.addView(makeOrderBtn("✕", true, "#EF5350") {
                selectedVideos.removeAt(index)
                statusText.text = if (selectedVideos.isEmpty()) {
                    getString(R.string.status_initial)
                } else {
                    getString(R.string.status_selected, selectedVideos.size)
                }
                updateMergePreview()
                rebuildMergeOrderList()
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

    private fun markStartFromPlayback() {
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        val pos = player.currentPosition.coerceIn(0L, max(0L, currentDurationMs - 100L))
        val newEnd = if (timelineTrimView.endMs <= pos + 100L) currentDurationMs else timelineTrimView.endMs
        hasUserRange = true
        timelineTrimView.updateRange(pos, newEnd, notify = false)
        syncInputsFromMs(pos, newEnd)
        Toast.makeText(this, getString(R.string.toast_marked_start, formatTimeCode(pos)), Toast.LENGTH_SHORT).show()
    }

    private fun markEndFromPlayback() {
        val player = exoPlayer
        if (player == null || selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        val pos = player.currentPosition.coerceIn(100L, currentDurationMs)
        val newStart = if (timelineTrimView.startMs >= pos - 100L) 0L else timelineTrimView.startMs
        hasUserRange = true
        timelineTrimView.updateRange(newStart, pos, notify = false)
        syncInputsFromMs(newStart, pos)
        Toast.makeText(this, getString(R.string.toast_marked_end, formatTimeCode(pos)), Toast.LENGTH_SHORT).show()
    }

    private fun formatTimeCode(ms: Long): String {
        val totalSec = ms / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        val remMs = ms % 1000L
        val frame = ((remMs * currentFps) / 1000L).toInt().coerceIn(0, currentFps - 1)
        return String.format("%02d:%02d:%02d", mins, secs, frame)
    }

    private fun syncInputsFromMs(startMs: Long, endMs: Long) {
        isUpdatingTimeFields = true
        val sTotalSec = startMs / 1000L
        val sMin = sTotalSec / 60L
        val sSec = sTotalSec % 60L
        val sFr = (((startMs % 1000L) * currentFps) / 1000L).toInt().coerceIn(0, currentFps - 1)
        startMinInput.setText(String.format("%02d", sMin))
        startSecInput.setText(String.format("%02d", sSec))
        startFrameInput.setText(String.format("%02d", sFr))

        val eTotalSec = endMs / 1000L
        val eMin = eTotalSec / 60L
        val eSec = eTotalSec % 60L
        val eFr = (((endMs % 1000L) * currentFps) / 1000L).toInt().coerceIn(0, currentFps - 1)
        endMinInput.setText(String.format("%02d", eMin))
        endSecInput.setText(String.format("%02d", eSec))
        endFrameInput.setText(String.format("%02d", eFr))
        isUpdatingTimeFields = false
    }

    private fun readStartMsFromInputs(): Long {
        val m = startMinInput.text.toString().toLongOrNull() ?: 0L
        val s = startSecInput.text.toString().toLongOrNull() ?: 0L
        val f = startFrameInput.text.toString().toLongOrNull() ?: 0L
        val frameMs = ((f * 1000L) / max(1, currentFps))
        return (m * 60_000L) + (s * 1000L) + frameMs
    }

    private fun readEndMsFromInputs(): Long {
        val m = endMinInput.text.toString().toLongOrNull() ?: 0L
        val s = endSecInput.text.toString().toLongOrNull() ?: 0L
        val f = endFrameInput.text.toString().toLongOrNull() ?: 0L
        val frameMs = ((f * 1000L) / max(1, currentFps))
        return (m * 60_000L) + (s * 1000L) + frameMs
    }

    private fun currentCropConfig(): CropConfig {
        val preset = CropPreset.entries[cropSpinner.selectedItemPosition]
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
                hasUserRange = false
                onVideosUpdated()
            }
        }
    }

    private fun startProcessingService(intent: Intent) {
        if (VideoProcessingService.isRunning) {
            Toast.makeText(this, getString(R.string.toast_busy), Toast.LENGTH_SHORT).show()
            return
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun performTrim(uri: Uri) {
        val startMs = readStartMsFromInputs()
        val endMs = readEndMsFromInputs()
        if (startMs < 0L || endMs <= startMs) {
            Toast.makeText(this, getString(R.string.toast_invalid_time), Toast.LENGTH_SHORT).show()
            return
        }
        statusText.text = getString(R.string.status_trimming)
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_TRIM
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
            putExtra(VideoProcessingService.EXTRA_START_MS, startMs)
            putExtra(VideoProcessingService.EXTRA_END_MS, endMs)
        }
        startProcessingService(intent)
    }

    private fun performCropOnly(uri: Uri) {
        val crop = currentCropConfig()
        if (!crop.isActive()) {
            Toast.makeText(this, getString(R.string.toast_choose_crop), Toast.LENGTH_SHORT).show()
            return
        }
        statusText.text = getString(R.string.status_cropping)
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_CROP
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
            putExtra(VideoProcessingService.EXTRA_CROP_PRESET, crop.preset.ordinal)
            putExtra(VideoProcessingService.EXTRA_CROP_LEFT, crop.leftPercent)
            putExtra(VideoProcessingService.EXTRA_CROP_RIGHT, crop.rightPercent)
            putExtra(VideoProcessingService.EXTRA_CROP_TOP, crop.topPercent)
            putExtra(VideoProcessingService.EXTRA_CROP_BOTTOM, crop.bottomPercent)
        }
        startProcessingService(intent)
    }

    private fun performMerge() {
        statusText.text = getString(R.string.status_merging)
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_MERGE
            putStringArrayListExtra(
                VideoProcessingService.EXTRA_URIS,
                ArrayList(selectedVideos.map { it.toString() })
            )
        }
        startProcessingService(intent)
    }

    private fun performSilenceRemoval(uri: Uri) {
        statusText.text = getString(R.string.status_analyzing_audio)
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_SILENCE
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
        }
        startProcessingService(intent)
    }

    private fun performSplit(uri: Uri) {
        val pos = splitSpinner.selectedItemPosition
        val durationSec = if (pos < splitPresets.size) {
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

        statusText.text = getString(R.string.status_splitting)
        val intent = Intent(this, VideoProcessingService::class.java).apply {
            action = VideoProcessingService.ACTION_SPLIT
            putExtra(VideoProcessingService.EXTRA_URI, uri.toString())
            putExtra(VideoProcessingService.EXTRA_SPLIT_SECONDS, durationSec)
        }
        startProcessingService(intent)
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
        outState.putFloat(KEY_SPEED, currentSpeed)
        outState.putBoolean(KEY_HAS_RANGE, hasUserRange)
        outState.putLong(KEY_PLAY_POS, exoPlayer?.currentPosition ?: 0L)
        outState.putBoolean(KEY_IS_PLAYING, exoPlayer?.isPlaying == true)
        outState.putInt(KEY_MEDIA_INDEX, exoPlayer?.currentMediaItemIndex ?: 0)
    }

    private fun restoreSavedState(state: Bundle) {
        val uris = state.getStringArrayList(KEY_URIS)
        if (!uris.isNullOrEmpty()) {
            selectedVideos.clear()
            selectedVideos.addAll(uris.map { Uri.parse(it) })
        }
        currentDurationMs = state.getLong(KEY_DUR_MS, 30_000L)
        currentFps = state.getInt(KEY_FPS, 30)
        currentSpeed = state.getFloat(KEY_SPEED, 1.0f)
        hasUserRange = state.getBoolean(KEY_HAS_RANGE, false)
        val startMs = state.getLong(KEY_START_MS, 0L)
        val endMs = state.getLong(KEY_END_MS, currentDurationMs)

        speedBtnText.text = formatSpeedShort(currentSpeed)
        fullscreenSpeedBtn.text = formatSpeedShort(currentSpeed)
        timelineTrimView.setDurationAndRange(currentDurationMs, startMs, endMs)
        syncInputsFromMs(startMs, endMs)

        val modeIdx = state.getInt(KEY_MODE, 0)
        switchEditMode(EditMode.entries.getOrElse(modeIdx) { EditMode.TRIM })
        if (selectedVideos.isNotEmpty()) {
            statusText.text = getString(R.string.status_selected, selectedVideos.size)
            updateMergePreview()
            val savedMediaIdx = state.getInt(KEY_MEDIA_INDEX, 0).coerceIn(0, selectedVideos.lastIndex)
            val savedPos = state.getLong(KEY_PLAY_POS, 0L).coerceAtLeast(0L)
            val wasPlaying = state.getBoolean(KEY_IS_PLAYING, false)
            exoPlayer?.seekTo(savedMediaIdx, savedPos)
            exoPlayer?.playWhenReady = wasPlaying
            rebuildMergeOrderList()
        }
    }

    private fun maybeAutoCheckUpdates() {
        val prefs = getSharedPreferences(AboutActivity.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(AboutActivity.KEY_AUTO_CHECK, true)) return

        lifecycleScope.launch {
            val result = UpdateChecker.checkForUpdates(BuildConfig.VERSION_NAME)
            if (result is UpdateCheckResult.UpdateAvailable && !isFinishing) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(getString(R.string.update_available_title, result.latestVersion))
                    .setMessage(getString(R.string.update_available_message, result.latestVersion))
                    .setPositiveButton(R.string.update_download) { _, _ ->
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.releaseUrl)))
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
            statusText.text = VideoProcessingService.lastStatus
        }
        uiHandler.post(playbackTicker)
    }

    override fun onResume() {
        super.onResume()
        acquireScreenWakeLock()
    }

    override fun onPause() {
        releaseScreenWakeLock()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        releaseScreenWakeLock()
        uiHandler.removeCallbacks(playbackTicker)
        VideoProcessingService.removeListener(processingListener)
    }

    override fun onDestroy() {
        releaseScreenWakeLock()
        uiHandler.removeCallbacks(playbackTicker)
        VideoProcessingService.removeListener(processingListener)
        FloatingBridge.onTogglePlay = null
        FloatingBridge.onMarkStart = null
        FloatingBridge.onMarkEnd = null
        FloatingBridge.getStatusSummary = null
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }
}
