package com.corterapido.app

import android.app.Dialog
import android.content.Context
import android.content.Intent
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
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private enum class EditMode(
        val titleRes: Int,
        val shortTitleRes: Int,
        val descRes: Int,
        val iconRes: Int
    ) {
        TRIM(R.string.mode_trim_title, R.string.mode_trim_short, R.string.mode_trim_desc, R.drawable.ic_cut),
        CROP(R.string.mode_crop_title, R.string.mode_crop_short, R.string.mode_crop_desc, R.drawable.ic_crop),
        MERGE(R.string.mode_merge_title, R.string.mode_merge_short, R.string.mode_merge_desc, R.drawable.ic_merge),
        SILENCE(R.string.mode_silence_title, R.string.mode_silence_short, R.string.mode_silence_desc, R.drawable.ic_silence),
        SPLIT(R.string.mode_split_title, R.string.mode_split_short, R.string.mode_split_desc, R.drawable.ic_split)
    }

    private val selectedVideos = mutableListOf<Uri>()
    private var currentMode = EditMode.TRIM
    private var currentDurationMs: Long = 30_000L
    private var currentFps: Int = 30
    private var currentSpeed: Float = 1.0f
    private var isUpdatingTimeFields = false
    private var isUpdatingCropFields = false

    private val playbackSpeeds = listOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f)

    private lateinit var statusText: TextView
    private lateinit var folderStatusText: TextView
    private lateinit var previewHintText: TextView
    private lateinit var previewFrame: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var cropOverlayView: CropOverlayView
    private var exoPlayer: ExoPlayer? = null

    private lateinit var speedButtonText: TextView
    private lateinit var liveTimeText: TextView
    private lateinit var activeModeButtonText: TextView
    private val modeTabViews = mutableMapOf<EditMode, Pair<LinearLayout, TextView>>()

    // Fullscreen dialog live references
    private var fullscreenDialog: Dialog? = null
    private var fsLiveTimeText: TextView? = null
    private var fsRangeText: TextView? = null
    private var fsSpeedText: TextView? = null

    // Contextual panels
    private lateinit var trimPanel: LinearLayout
    private lateinit var cropPanel: LinearLayout
    private lateinit var mergePanel: LinearLayout
    private lateinit var silencePanel: LinearLayout
    private lateinit var splitPanel: LinearLayout

    // Trim controls
    private lateinit var timelineTrimView: TimelineTrimView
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

    private val uiHandler = Handler(Looper.getMainLooper())
    private val playbackTicker = object : Runnable {
        override fun run() {
            val player = exoPlayer
            if (player != null && selectedVideos.isNotEmpty()) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                timelineTrimView.updatePlayhead(pos)
                val timeStr = getString(R.string.live_time_label, formatTimeCode(pos), currentFps)
                liveTimeText.text = timeStr
                fsLiveTimeText?.text = timeStr
                fsRangeText?.text = getString(
                    R.string.fs_range_label,
                    formatTimeCode(timelineTrimView.startMs),
                    formatTimeCode(timelineTrimView.endMs)
                )
            }
            uiHandler.postDelayed(this, 100L)
        }
    }

    private val pickVideosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedVideos.clear()
            selectedVideos.addAll(uris)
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val outerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#12161A"))
        }

        ViewCompat.setOnApplyWindowInsetsListener(outerLayout) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Top Bar: App Name + Labeled Save Folder Pill + 3-dots Menu (About)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#181E24"))
            setPadding(14.dp(), 8.dp(), 8.dp(), 8.dp())
        }

        topBar.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        val saveFolderPillBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1D2A3A"))
            cornerRadius = 16.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#2B4C7E"))
        }
        val saveFolderPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = saveFolderPillBg
            setPadding(10.dp(), 5.dp(), 10.dp(), 5.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 4.dp() }
            setOnClickListener { pickFolderLauncher.launch(StorageHelper.getOutputFolderUri(this@MainActivity)) }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_save_folder)
                layoutParams = LinearLayout.LayoutParams(18.dp(), 18.dp()).apply { marginEnd = 5.dp() }
            })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.save_location_short)
                setTextColor(Color.parseColor("#BBDEFB"))
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
            })
        }
        topBar.addView(saveFolderPill)

        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_more_vert)
            background = null
            setPadding(8.dp(), 6.dp(), 8.dp(), 6.dp())
            contentDescription = getString(R.string.about_title)
            setOnClickListener { startActivity(Intent(this@MainActivity, AboutActivity::class.java)) }
        })

        outerLayout.addView(topBar)

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp(), 8.dp(), 12.dp(), 10.dp())
        }

        fun makeCard(): LinearLayout {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#1D2229"))
                cornerRadius = 14.dp().toFloat()
                setStroke(1.dp(), Color.parseColor("#2B394A"))
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg
                setPadding(12.dp(), 9.dp(), 12.dp(), 9.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 8.dp()
                }
            }
        }

        fun makePillButton(
            label: String,
            iconRes: Int? = null,
            bgColor: String = "#1E88E5",
            strokeColor: String? = null,
            compact: Boolean = false,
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
                val vPad = if (compact) 7.dp() else 10.dp()
                val hPad = if (compact) 10.dp() else 14.dp()
                setPadding(hPad, vPad, hPad, vPad)
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                if (iconRes != null) {
                    val iconSz = if (compact) 16.dp() else 18.dp()
                    addView(ImageView(this@MainActivity).apply {
                        setImageResource(iconRes)
                        layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply {
                            marginEnd = 6.dp()
                        }
                    })
                }
                addView(TextView(this@MainActivity).apply {
                    text = label
                    setTextColor(Color.WHITE)
                    textSize = if (compact) 12.5f else 13.5f
                    typeface = Typeface.DEFAULT_BOLD
                })
            }
        }

        fun makeSmallNumField(hintText: String, defaultVal: String, allowDecimal: Boolean = false): EditText {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#12161A"))
                cornerRadius = 7.dp().toFloat()
                setStroke(1.dp(), Color.parseColor("#35475E"))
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

        // 1. Compact Header Strip (Status + Save Folder + Select Videos)
        val headerCard = makeCard()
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
            maxLines = 2
            typeface = Typeface.DEFAULT_BOLD
        }
        folderStatusText = TextView(this).apply {
            text = getString(R.string.folder_label, StorageHelper.getFolderDisplayName(this@MainActivity))
            setTextColor(Color.parseColor("#90CAF9"))
            textSize = 11.5f
            maxLines = 1
            setPadding(0, 2.dp(), 0, 0)
            setOnClickListener { pickFolderLauncher.launch(StorageHelper.getOutputFolderUri(this@MainActivity)) }
        }
        statusCol.addView(statusText)
        statusCol.addView(folderStatusText)

        val selectBtn = makePillButton(getString(R.string.select_videos), bgColor = "#1E88E5", compact = true) {
            pickVideosLauncher.launch(arrayOf("video/*"))
        }
        statusRow.addView(statusCol)
        statusRow.addView(selectBtn)
        headerCard.addView(statusRow)
        rootLayout.addView(headerCard)

        // 2. Preview Card with Speed Control + Fullscreen Button + Crop Overlay
        val previewCard = makeCard()
        val previewToolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 6.dp())
        }

        liveTimeText = TextView(this).apply {
            text = getString(R.string.live_time_label, "00:00:00", currentFps)
            setTextColor(Color.parseColor("#64B5F6"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        previewToolbar.addView(liveTimeText)

        val speedPillBg = GradientDrawable().apply {
            setColor(Color.parseColor("#182536"))
            cornerRadius = 14.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#42A5F5"))
        }
        val speedPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = speedPillBg
            setPadding(8.dp(), 4.dp(), 8.dp(), 4.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 6.dp() }
            setOnClickListener { showSpeedMenu(this) }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_speed)
                layoutParams = LinearLayout.LayoutParams(15.dp(), 15.dp()).apply { marginEnd = 4.dp() }
            })
            speedButtonText = TextView(this@MainActivity).apply {
                text = formatSpeedLabel(currentSpeed)
                setTextColor(Color.WHITE)
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
            }
            addView(speedButtonText)
        }
        previewToolbar.addView(speedPill)

        val fsBtnBg = GradientDrawable().apply {
            setColor(Color.parseColor("#182536"))
            cornerRadius = 14.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#42A5F5"))
        }
        val fullscreenBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_fullscreen)
            background = fsBtnBg
            setPadding(6.dp(), 4.dp(), 6.dp(), 4.dp())
            contentDescription = getString(R.string.fullscreen_open)
            setOnClickListener { openFullscreenPlayer() }
        }
        previewToolbar.addView(fullscreenBtn)
        previewCard.addView(previewToolbar)

        previewHintText = TextView(this).apply {
            text = getString(R.string.preview_empty)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, 0, 0, 4.dp())
        }
        previewFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                168.dp()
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
        previewCard.addView(previewHintText)
        previewCard.addView(previewFrame)
        rootLayout.addView(previewCard)

        // 3. Mode Switcher (Compact header + ALL 5 modes visible without horizontal scrolling)
        val modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8.dp() }
        }

        val modePickerBtnBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1D2229"))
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
            layoutParams = LinearLayout.LayoutParams(18.dp(), 18.dp())
        })
        modeBar.addView(modePickerRow)

        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 6.dp(), 0, 0)
        }
        EditMode.entries.forEachIndexed { idx, mode ->
            val tabBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(2.dp(), 6.dp(), 2.dp(), 6.dp())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < EditMode.entries.size - 1) marginEnd = 4.dp()
                }
                setOnClickListener { switchEditMode(mode) }
            }
            val tabIcon = ImageView(this).apply {
                setImageResource(mode.iconRes)
                layoutParams = LinearLayout.LayoutParams(16.dp(), 16.dp()).apply { bottomMargin = 2.dp() }
            }
            val tabLabel = TextView(this).apply {
                text = getString(mode.shortTitleRes)
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                maxLines = 1
            }
            tabBox.addView(tabIcon)
            tabBox.addView(tabLabel)
            modeTabViews[mode] = tabBox to tabLabel
            tabsRow.addView(tabBox)
        }
        modeBar.addView(tabsRow)
        rootLayout.addView(modeBar)

        // 4A. TRIM PANEL (Compact: Timeline + Mark Start/End + Exact min:seg:fr + Cortar/Juntar)
        trimPanel = makeCard()
        timelineTrimView = TimelineTrimView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            onRangeChanged = { startMs, endMs, fromUser ->
                syncInputsFromMs(startMs, endMs)
                if (fromUser) {
                    exoPlayer?.seekTo(startMs)
                }
            }
        }
        trimPanel.addView(timelineTrimView)

        val markRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4.dp(), 0, 6.dp())
        }
        val markStartBtn = makePillButton(
            getString(R.string.mark_start_now),
            bgColor = "#182536",
            strokeColor = "#42A5F5",
            compact = true
        ) { markStartFromPlayback() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 6.dp()
            }
        }
        val markEndBtn = makePillButton(
            getString(R.string.mark_end_now),
            bgColor = "#182536",
            strokeColor = "#42A5F5",
            compact = true
        ) { markEndFromPlayback() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        markRow.addView(markStartBtn)
        markRow.addView(markEndBtn)
        trimPanel.addView(markRow)

        val timeWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingTimeFields) return
                val sMs = readStartMsFromInputs()
                val eMs = readEndMsFromInputs()
                if (eMs > sMs) {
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
        val cutBtn = makePillButton(getString(R.string.btn_cut_short), R.drawable.ic_cut, "#1E88E5") {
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
        }
        val quickMergeBtn = makePillButton(getString(R.string.btn_merge_short), R.drawable.ic_merge, "#1565C0") {
            switchEditMode(EditMode.MERGE)
            if (selectedVideos.size < 2) {
                Toast.makeText(this, getString(R.string.toast_choose_two), Toast.LENGTH_SHORT).show()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        primaryActionsRow.addView(cutBtn)
        primaryActionsRow.addView(quickMergeBtn)
        trimPanel.addView(primaryActionsRow)
        rootLayout.addView(trimPanel)

        // 4B. CROP PANEL
        cropPanel = makeCard()
        cropPanel.addView(TextView(this).apply {
            text = getString(R.string.crop_drag_hint)
            setTextColor(Color.parseColor("#64B5F6"))
            textSize = 12f
            setPadding(0, 0, 0, 6.dp())
        })
        val cropLabels = CropPreset.entries.map { getString(it.labelRes) }
        cropSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                cropLabels
            )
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
            setPadding(0, 8.dp(), 0, 10.dp())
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
        rootLayout.addView(cropPanel)

        // 4C. MERGE PANEL
        mergePanel = makeCard()
        mergePanel.addView(TextView(this).apply {
            text = getString(R.string.merge_order_hint)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12.5f
            setPadding(0, 0, 0, 6.dp())
        })
        mergeOrderListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 8.dp())
        }
        mergePanel.addView(mergeOrderListContainer)
        mergePanel.addView(makePillButton(getString(R.string.merge_videos), R.drawable.ic_merge, "#1E88E5") {
            if (selectedVideos.size < 2) {
                Toast.makeText(this, getString(R.string.toast_choose_two), Toast.LENGTH_SHORT).show()
            } else {
                performMerge()
            }
        })
        rootLayout.addView(mergePanel)

        // 4D. SILENCE REMOVAL PANEL
        silencePanel = makeCard()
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
        rootLayout.addView(silencePanel)

        // 4E. SPLIT PANEL (with Custom Seconds OR Minutes selector)
        splitPanel = makeCard()
        val splitOptions = splitPresets.map { "${it}s" } + getString(R.string.split_custom_option)
        splitSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                splitOptions
            )
        }
        splitCustomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, 6.dp(), 0, 0)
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
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                unitOptions
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        splitCustomRow.addView(splitCustomInput)
        splitCustomRow.addView(splitUnitSpinner)

        splitSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                splitCustomRow.visibility =
                    if (position == splitPresets.size) View.VISIBLE else View.GONE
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
        rootLayout.addView(splitPanel)

        scrollView.addView(rootLayout)
        outerLayout.addView(scrollView)
        setContentView(outerLayout)

        initPlayer()
        switchEditMode(EditMode.TRIM)
        handleIncomingIntent(intent)
        maybeAutoCheckUpdates()
    }

    private fun formatSpeedLabel(speed: Float): String {
        return when (speed) {
            0.5f -> "0.5x"
            0.75f -> "0.75x"
            1.0f -> "1x"
            1.5f -> "1.5x"
            2.0f -> "2x"
            2.5f -> "2.5x"
            3.0f -> "3x"
            else -> "${speed}x"
        }
    }

    private fun showSpeedMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        playbackSpeeds.forEachIndexed { idx, spd ->
            val label = when {
                spd < 1.0f -> "${formatSpeedLabel(spd)} (${getString(R.string.speed_slow)})"
                spd == 1.0f -> "${formatSpeedLabel(spd)} (${getString(R.string.speed_normal)})"
                else -> formatSpeedLabel(spd)
            }
            popup.menu.add(0, idx, idx, label)
        }
        popup.setOnMenuItemClickListener { item ->
            val chosen = playbackSpeeds.getOrElse(item.itemId) { 1.0f }
            applyPlaybackSpeed(chosen)
            true
        }
        popup.show()
    }

    private fun applyPlaybackSpeed(speed: Float) {
        currentSpeed = speed
        exoPlayer?.setPlaybackSpeed(speed)
        val label = formatSpeedLabel(speed)
        speedButtonText.text = label
        fsSpeedText?.text = label
    }

    private fun openFullscreenPlayer() {
        if (selectedVideos.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
            return
        }
        if (fullscreenDialog?.isShowing == true) return

        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val fsRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        // Top fullscreen overlay bar: Live time + Speed + Exit
        val fsTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#CC12161A"))
            setPadding(12.dp(), 10.dp(), 10.dp(), 10.dp())
        }

        val liveTv = TextView(this).apply {
            val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
            text = getString(R.string.live_time_label, formatTimeCode(pos), currentFps)
            setTextColor(Color.parseColor("#64B5F6"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        fsLiveTimeText = liveTv
        fsTopBar.addView(liveTv)

        val fsSpeedBg = GradientDrawable().apply {
            setColor(Color.parseColor("#182536"))
            cornerRadius = 14.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#42A5F5"))
        }
        val fsSpeedPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = fsSpeedBg
            setPadding(10.dp(), 6.dp(), 10.dp(), 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 8.dp() }
            setOnClickListener { showSpeedMenu(this) }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_speed)
                layoutParams = LinearLayout.LayoutParams(16.dp(), 16.dp()).apply { marginEnd = 4.dp() }
            })
            val spdTv = TextView(this@MainActivity).apply {
                text = formatSpeedLabel(currentSpeed)
                setTextColor(Color.WHITE)
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
            }
            fsSpeedText = spdTv
            addView(spdTv)
        }
        fsTopBar.addView(fsSpeedPill)

        val exitBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_fullscreen_exit)
            background = null
            setPadding(8.dp(), 6.dp(), 8.dp(), 6.dp())
            contentDescription = getString(R.string.fullscreen_exit)
            setOnClickListener { dialog.dismiss() }
        }
        fsTopBar.addView(exitBtn)
        fsRoot.addView(fsTopBar)

        // Detach playerView from previewFrame and place in fullscreen container
        val fsPlayerHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setBackgroundColor(Color.BLACK)
        }
        (playerView.parent as? ViewGroup)?.removeView(playerView)
        fsPlayerHolder.addView(
            playerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        fsRoot.addView(fsPlayerHolder)

        // Bottom fullscreen overlay bar: Range indicator + Mark Start + Mark End + Done
        val fsBottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#CC12161A"))
            setPadding(12.dp(), 8.dp(), 12.dp(), 12.dp())
        }

        val rangeTv = TextView(this).apply {
            text = getString(
                R.string.fs_range_label,
                formatTimeCode(timelineTrimView.startMs),
                formatTimeCode(timelineTrimView.endMs)
            )
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 8.dp())
        }
        fsRangeText = rangeTv
        fsBottomBar.addView(rangeTv)

        val fsBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeFsBtn(label: String, bgHex: String, strokeHex: String?, onClick: () -> Unit): TextView {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 18.dp().toFloat()
                if (strokeHex != null) setStroke(1.dp(), Color.parseColor(strokeHex))
            }
            return TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = bg
                setPadding(10.dp(), 9.dp(), 10.dp(), 9.dp())
                setOnClickListener { onClick() }
            }
        }

        val fsMarkStart = makeFsBtn(getString(R.string.mark_start_now), "#182536", "#42A5F5") {
            markStartFromPlayback()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 6.dp()
            }
        }

        val fsMarkEnd = makeFsBtn(getString(R.string.mark_end_now), "#182536", "#42A5F5") {
            markEndFromPlayback()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 6.dp()
            }
        }

        val fsDone = makeFsBtn(getString(R.string.fullscreen_done), "#1E88E5", null) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        fsBtnRow.addView(fsMarkStart)
        fsBtnRow.addView(fsMarkEnd)
        fsBtnRow.addView(fsDone)
        fsBottomBar.addView(fsBtnRow)
        fsRoot.addView(fsBottomBar)

        dialog.setContentView(fsRoot)
        dialog.setOnDismissListener {
            (playerView.parent as? ViewGroup)?.removeView(playerView)
            previewFrame.addView(
                playerView,
                0,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            fsLiveTimeText = null
            fsRangeText = null
            fsSpeedText = null
            fullscreenDialog = null
        }

        fullscreenDialog = dialog
        dialog.show()
    }

    private fun switchEditMode(mode: EditMode) {
        currentMode = mode
        activeModeButtonText.text = getString(R.string.edit_mode_change, getString(mode.titleRes))

        val dp = resources.displayMetrics.density
        modeTabViews.forEach { (m, pair) ->
            val (box, label) = pair
            val selected = m == mode
            val bg = GradientDrawable().apply {
                setColor(if (selected) Color.parseColor("#1E88E5") else Color.parseColor("#1D2229"))
                cornerRadius = 12f * dp
                setStroke((1 * dp).toInt(), Color.parseColor(if (selected) "#64B5F6" else "#2B394A"))
            }
            box.background = bg
            label.setTextColor(if (selected) Color.WHITE else Color.parseColor("#94A3B8"))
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
    }

    private fun showEditModeDialog() {
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val containerBg = GradientDrawable().apply {
            setColor(Color.parseColor("#161B20"))
            cornerRadius = 22.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#2B3B4E"))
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
                setColor(Color.parseColor("#20242B"))
                cornerRadius = 16.dp().toFloat()
                setStroke(
                    if (selected) 2.dp() else 1.dp(),
                    Color.parseColor(if (selected) "#42A5F5" else "#3B424D")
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
            color = Color.parseColor("#7E848E")
            style = Paint.Style.FILL
        }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1D4E89")
            style = Paint.Style.FILL
        }
        private val warnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#A68285")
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
                    canvas.drawRect(cropRect, handlePaint.apply { style = Paint.Style.STROKE })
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
                        if (selectedVideos.size == 1 && player.duration != currentDurationMs) {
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
            timelineTrimView.setDurationAndRange(currentDurationMs, 0L, currentDurationMs)
            syncInputsFromMs(0L, currentDurationMs)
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
                setColor(Color.parseColor("#14191F"))
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), Color.parseColor("#2E3843"))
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
                text = "${index + 1}."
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
            } ?: getString(R.string.video_fallback_name, fallbackIndex)
        } catch (_: Exception) {
            getString(R.string.video_fallback_name, fallbackIndex)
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
                onVideosUpdated()
            }
        }
    }

    private fun performTrim(uri: Uri) {
        val startMs = readStartMsFromInputs()
        val endMs = readEndMsFromInputs()
        if (startMs < 0L || endMs <= startMs) {
            Toast.makeText(this, getString(R.string.toast_invalid_time), Toast.LENGTH_SHORT).show()
            return
        }

        val fileName = "corte_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)
        statusText.text = getString(R.string.status_trimming)

        lifecycleScope.launch {
            val trimmer = VideoTrimmer(this@MainActivity)
            val result = trimmer.trim(
                inputUri = uri,
                startMs = startMs,
                endMs = endMs,
                outputPath = workFile.absolutePath,
                cropConfig = null,
                onProgress = { progress ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_trim_progress, progress)
                    }
                }
            )

            val finalResult = result.fold(
                onSuccess = { StorageHelper.finalizeFile(this@MainActivity, workFile, fileName) },
                onFailure = { Result.failure(it) }
            )

            runOnUiThread {
                finalResult.onSuccess { saved ->
                    statusText.text = getString(R.string.status_trim_done, saved)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_saved, saved), Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    statusText.text = getString(R.string.status_failed, error.localizedMessage ?: error.toString())
                }
            }
        }
    }

    private fun performCropOnly(uri: Uri) {
        val crop = currentCropConfig()
        if (!crop.isActive()) {
            Toast.makeText(this, getString(R.string.toast_choose_crop), Toast.LENGTH_SHORT).show()
            return
        }

        val fileName = "crop_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)
        statusText.text = getString(R.string.status_cropping)

        lifecycleScope.launch {
            val cropper = VideoCropper(this@MainActivity)
            val result = cropper.crop(
                inputUri = uri,
                outputPath = workFile.absolutePath,
                cropConfig = crop,
                onProgress = { progress ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_crop_progress, progress)
                    }
                }
            )

            val finalResult = result.fold(
                onSuccess = { StorageHelper.finalizeFile(this@MainActivity, workFile, fileName) },
                onFailure = { Result.failure(it) }
            )

            runOnUiThread {
                finalResult.onSuccess { saved ->
                    statusText.text = getString(R.string.status_crop_done, saved)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_saved, saved), Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    statusText.text = getString(R.string.status_failed, error.localizedMessage ?: error.toString())
                }
            }
        }
    }

    private fun performMerge() {
        val fileName = "juncao_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)
        statusText.text = getString(R.string.status_merging)

        lifecycleScope.launch {
            val merger = VideoMerger(this@MainActivity)
            val result = merger.merge(
                inputUris = selectedVideos.toList(),
                outputPath = workFile.absolutePath,
                cropConfig = null,
                onProgress = { progress ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_merge_progress, progress)
                    }
                }
            )

            val finalResult = result.fold(
                onSuccess = { StorageHelper.finalizeFile(this@MainActivity, workFile, fileName) },
                onFailure = { Result.failure(it) }
            )

            runOnUiThread {
                finalResult.onSuccess { saved ->
                    statusText.text = getString(R.string.status_merge_done, saved)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_saved, saved), Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    statusText.text = getString(R.string.status_failed, error.localizedMessage ?: error.toString())
                }
            }
        }
    }

    private fun performSilenceRemoval(uri: Uri) {
        val fileName = "sem_silencio_${System.currentTimeMillis()}.mp4"
        val workFile = StorageHelper.prepareWorkFile(this, fileName)
        statusText.text = getString(R.string.status_analyzing_audio)

        lifecycleScope.launch {
            val remover = SilenceRemover(this@MainActivity)
            val result = remover.removeSilence(
                inputUri = uri,
                outputPath = workFile.absolutePath,
                cropConfig = null,
                onProgress = { progress ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_silence_progress, progress)
                    }
                }
            )

            val finalResult = result.fold(
                onSuccess = { StorageHelper.finalizeFile(this@MainActivity, workFile, fileName) },
                onFailure = { Result.failure(it) }
            )

            runOnUiThread {
                finalResult.onSuccess { saved ->
                    statusText.text = getString(R.string.status_silence_done, saved)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_saved, saved), Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    statusText.text = getString(R.string.status_failed, error.localizedMessage ?: error.toString())
                }
            }
        }
    }

    private fun performSplit(uri: Uri) {
        val pos = splitSpinner.selectedItemPosition
        val durationSec = if (pos < splitPresets.size) {
            splitPresets[pos]
        } else {
            val rawVal = splitCustomInput.text.toString().toIntOrNull() ?: 0
            val isMinutes = splitUnitSpinner.selectedItemPosition == 1
            if (isMinutes) rawVal * 60 else rawVal
        }

        if (durationSec <= 0) {
            Toast.makeText(this, getString(R.string.toast_invalid_split), Toast.LENGTH_SHORT).show()
            return
        }

        val hasCustomFolder = StorageHelper.getOutputFolderUri(this) != null
        val workDir = if (hasCustomFolder) File(cacheDir, "split_${System.currentTimeMillis()}") else StorageHelper.getDefaultMoviesDir(this)
        statusText.text = getString(R.string.status_splitting)

        lifecycleScope.launch {
            val splitter = VideoSplitter(this@MainActivity)
            val result = splitter.split(
                inputUri = uri,
                segmentDurationSec = durationSec,
                outputDir = workDir,
                cropConfig = null,
                onSegmentProgress = { part, total, overall ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_split_progress, part, total, overall)
                    }
                }
            )

            val finalResult = result.fold(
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
                onFailure = { Result.failure(it) }
            )

            runOnUiThread {
                finalResult.onSuccess { count ->
                    val folderLabel = StorageHelper.getFolderDisplayName(this@MainActivity)
                    statusText.text = getString(R.string.status_split_done, count, folderLabel)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_saved, folderLabel), Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    statusText.text = getString(R.string.status_failed, error.localizedMessage ?: error.toString())
                }
            }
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
        uiHandler.post(playbackTicker)
    }

    override fun onStop() {
        super.onStop()
        uiHandler.removeCallbacks(playbackTicker)
        exoPlayer?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        fullscreenDialog?.dismiss()
        uiHandler.removeCallbacks(playbackTicker)
        exoPlayer?.release()
        exoPlayer = null
    }
}
