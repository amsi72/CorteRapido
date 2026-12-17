package com.corterapido.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {

    private val selectedVideos = mutableListOf<Uri>()
    private lateinit var statusText: TextView
    private lateinit var previewHintText: TextView
    private lateinit var playerView: PlayerView
    private var exoPlayer: ExoPlayer? = null

    private lateinit var cropSpinner: Spinner
    private lateinit var freeCropRow: LinearLayout
    private lateinit var cropLeftInput: EditText
    private lateinit var cropRightInput: EditText
    private lateinit var cropTopInput: EditText
    private lateinit var cropBottomInput: EditText

    private lateinit var trimStartInput: EditText
    private lateinit var trimEndInput: EditText

    private lateinit var splitSpinner: Spinner
    private lateinit var splitCustomInput: EditText

    private val splitPresets = listOf(10, 15, 20, 30, 45, 60, 90)

    private val pickVideosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedVideos.clear()
            selectedVideos.addAll(uris)
            statusText.text = getString(R.string.status_selected, selectedVideos.size)
            updateMergePreview()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val outerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1E2631"))
        }

        ViewCompat.setOnApplyWindowInsetsListener(outerLayout) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#182029"))
            setPadding(20.dp(), 14.dp(), 14.dp(), 14.dp())
        }

        topBar.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_info)
            background = null
            setPadding(8.dp(), 8.dp(), 8.dp(), 8.dp())
            contentDescription = getString(R.string.about_title)
            setOnClickListener {
                startActivity(Intent(this@MainActivity, AboutActivity::class.java))
            }
        })

        outerLayout.addView(topBar)

        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(), 16.dp(), 16.dp(), 28.dp())
        }

        fun makeSectionCard(title: String? = null): LinearLayout {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#232D3B"))
                cornerRadius = 14.dp().toFloat()
                setStroke(1.dp(), Color.parseColor("#334155"))
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg
                setPadding(14.dp(), 14.dp(), 14.dp(), 14.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 14.dp()
                }
                if (title != null) {
                    addView(TextView(this@MainActivity).apply {
                        text = title
                        setTextColor(Color.parseColor("#38BDF8"))
                        textSize = 15f
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, 0, 0, 10.dp())
                    })
                }
            }
        }

        fun makeNumberInput(hintText: String, defaultVal: String): EditText {
            return EditText(this).apply {
                hint = hintText
                setText(defaultVal)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#94A3B8"))
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 6.dp()
                }
            }
        }

        // Status & Video Selection Card
        val selectionCard = makeSectionCard()
        statusText = TextView(this).apply {
            text = getString(R.string.status_initial)
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(0, 0, 0, 10.dp())
        }
        val selectButton = Button(this).apply {
            text = getString(R.string.select_videos)
            setOnClickListener {
                pickVideosLauncher.launch(arrayOf("video/*"))
            }
        }
        selectionCard.addView(statusText)
        selectionCard.addView(selectButton)
        rootLayout.addView(selectionCard)

        // Merge Preview Card
        val previewCard = makeSectionCard(getString(R.string.preview_title))
        previewHintText = TextView(this).apply {
            text = getString(R.string.preview_empty)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setPadding(0, 0, 0, 8.dp())
        }
        playerView = PlayerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                210.dp()
            )
            useController = true
            setBackgroundColor(Color.BLACK)
        }
        previewCard.addView(previewHintText)
        previewCard.addView(playerView)
        rootLayout.addView(previewCard)

        // Crop Card
        val cropCard = makeSectionCard(getString(R.string.section_crop))
        val cropLabels = CropPreset.entries.map { getString(it.labelRes) }
        cropSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                cropLabels
            )
        }
        freeCropRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(0, 8.dp(), 0, 0)
        }
        cropLeftInput = makeNumberInput(getString(R.string.crop_left_hint), "0")
        cropRightInput = makeNumberInput(getString(R.string.crop_right_hint), "100")
        cropTopInput = makeNumberInput(getString(R.string.crop_top_hint), "0")
        cropBottomInput = makeNumberInput(getString(R.string.crop_bottom_hint), "100")
        freeCropRow.addView(cropLeftInput)
        freeCropRow.addView(cropRightInput)
        freeCropRow.addView(cropTopInput)
        freeCropRow.addView(cropBottomInput)

        cropSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                freeCropRow.visibility =
                    if (CropPreset.entries[position] == CropPreset.FREE) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        cropCard.addView(cropSpinner)
        cropCard.addView(freeCropRow)
        rootLayout.addView(cropCard)

        // Trim Card
        val trimCard = makeSectionCard(getString(R.string.section_trim))
        val trimTimesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 8.dp())
        }
        trimStartInput = makeNumberInput(getString(R.string.trim_start_hint), "10")
        trimEndInput = makeNumberInput(getString(R.string.trim_end_hint), "20")
        trimTimesRow.addView(trimStartInput)
        trimTimesRow.addView(trimEndInput)

        val trimButton = Button(this).apply {
            text = getString(R.string.trim_first_video)
            setOnClickListener {
                val firstVideo = selectedVideos.firstOrNull()
                if (firstVideo == null) {
                    Toast.makeText(this@MainActivity, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
                } else {
                    performTrim(firstVideo)
                }
            }
        }
        trimCard.addView(trimTimesRow)
        trimCard.addView(trimButton)
        rootLayout.addView(trimCard)

        // Merge Card
        val mergeCard = makeSectionCard(getString(R.string.section_merge))
        val mergeButton = Button(this).apply {
            text = getString(R.string.merge_videos)
            setOnClickListener {
                if (selectedVideos.size < 2) {
                    Toast.makeText(this@MainActivity, getString(R.string.toast_choose_two), Toast.LENGTH_SHORT).show()
                } else {
                    performMerge()
                }
            }
        }
        mergeCard.addView(mergeButton)
        rootLayout.addView(mergeCard)

        // Auto Silence Removal Card
        val silenceCard = makeSectionCard(getString(R.string.section_silence))
        val silenceButton = Button(this).apply {
            text = getString(R.string.remove_silence_btn)
            setOnClickListener {
                val firstVideo = selectedVideos.firstOrNull()
                if (firstVideo == null) {
                    Toast.makeText(this@MainActivity, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
                } else {
                    performSilenceRemoval(firstVideo)
                }
            }
        }
        silenceCard.addView(silenceButton)
        rootLayout.addView(silenceCard)

        // Split Video Card
        val splitCard = makeSectionCard(getString(R.string.section_split))
        val splitOptions = splitPresets.map { "${it}s" } + getString(R.string.split_custom_option)
        splitSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                splitOptions
            )
        }
        splitCustomInput = EditText(this).apply {
            hint = getString(R.string.split_custom_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            inputType = InputType.TYPE_CLASS_NUMBER
            visibility = View.GONE
        }
        splitSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                splitCustomInput.visibility =
                    if (position == splitPresets.size) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        val splitButton = Button(this).apply {
            text = getString(R.string.split_video_btn)
            setOnClickListener {
                val firstVideo = selectedVideos.firstOrNull()
                if (firstVideo == null) {
                    Toast.makeText(this@MainActivity, getString(R.string.toast_choose_video), Toast.LENGTH_SHORT).show()
                } else {
                    performSplit(firstVideo)
                }
            }
        }
        splitCard.addView(splitSpinner)
        splitCard.addView(splitCustomInput)
        splitCard.addView(splitButton)
        rootLayout.addView(splitCard)

        scrollView.addView(rootLayout)
        outerLayout.addView(scrollView)
        setContentView(outerLayout)

        initPlayer()
        handleIncomingIntent(intent)
        maybeAutoCheckUpdates()
    }

    private fun initPlayer() {
        exoPlayer = ExoPlayer.Builder(this).build().also { player ->
            playerView.player = player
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
        player.prepare()
    }

    private fun currentCropConfig(): CropConfig {
        val preset = CropPreset.entries[cropSpinner.selectedItemPosition]
        if (preset != CropPreset.FREE) {
            return CropConfig(preset = preset)
        }
        val left = cropLeftInput.text.toString().toFloatOrNull() ?: 0f
        val right = cropRightInput.text.toString().toFloatOrNull() ?: 100f
        val top = cropTopInput.text.toString().toFloatOrNull() ?: 0f
        val bottom = cropBottomInput.text.toString().toFloatOrNull() ?: 100f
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
                statusText.text = getString(R.string.status_selected, selectedVideos.size)
                updateMergePreview()
            }
        }
    }

    private fun getMoviesDir(): File {
        val moviesDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        if (!moviesDir.exists()) {
            moviesDir.mkdirs()
        }
        return moviesDir
    }

    private fun performTrim(uri: Uri) {
        val startSec = trimStartInput.text.toString().toDoubleOrNull() ?: 0.0
        val endSec = trimEndInput.text.toString().toDoubleOrNull() ?: 0.0
        if (startSec < 0.0 || endSec <= startSec) {
            Toast.makeText(this, getString(R.string.toast_invalid_time), Toast.LENGTH_SHORT).show()
            return
        }

        val outputFile = File(getMoviesDir(), "corte_${System.currentTimeMillis()}.mp4")
        val crop = currentCropConfig()
        statusText.text = getString(R.string.status_trimming)

        lifecycleScope.launch {
            val trimmer = VideoTrimmer(this@MainActivity)
            val result = trimmer.trim(
                inputUri = uri,
                startMs = (startSec * 1000.0).toLong(),
                endMs = (endSec * 1000.0).toLong(),
                outputPath = outputFile.absolutePath,
                cropConfig = crop,
                onProgress = { progress ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_trim_progress, progress)
                    }
                }
            )

            runOnUiThread {
                result.onSuccess { path ->
                    statusText.text = getString(R.string.status_trim_done, path)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_saved, path), Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    statusText.text = getString(R.string.status_failed, error.localizedMessage ?: error.toString())
                }
            }
        }
    }

    private fun performMerge() {
        val outputFile = File(getMoviesDir(), "juncao_${System.currentTimeMillis()}.mp4")
        val crop = currentCropConfig()
        statusText.text = getString(R.string.status_merging)

        lifecycleScope.launch {
            val merger = VideoMerger(this@MainActivity)
            val result = merger.merge(
                inputUris = selectedVideos.toList(),
                outputPath = outputFile.absolutePath,
                cropConfig = crop,
                onProgress = { progress ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_merge_progress, progress)
                    }
                }
            )

            runOnUiThread {
                result.onSuccess { path ->
                    statusText.text = getString(R.string.status_merge_done, path)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_saved, path), Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    statusText.text = getString(R.string.status_failed, error.localizedMessage ?: error.toString())
                }
            }
        }
    }

    private fun performSilenceRemoval(uri: Uri) {
        val outputFile = File(getMoviesDir(), "sem_silencio_${System.currentTimeMillis()}.mp4")
        val crop = currentCropConfig()
        statusText.text = getString(R.string.status_analyzing_audio)

        lifecycleScope.launch {
            val remover = SilenceRemover(this@MainActivity)
            val result = remover.removeSilence(
                inputUri = uri,
                outputPath = outputFile.absolutePath,
                cropConfig = crop,
                onProgress = { progress ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_silence_progress, progress)
                    }
                }
            )

            runOnUiThread {
                result.onSuccess { path ->
                    statusText.text = getString(R.string.status_silence_done, path)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_saved, path), Toast.LENGTH_LONG).show()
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
            splitCustomInput.text.toString().toIntOrNull() ?: 0
        }

        if (durationSec <= 0) {
            Toast.makeText(this, getString(R.string.toast_invalid_split), Toast.LENGTH_SHORT).show()
            return
        }

        val outDir = getMoviesDir()
        val crop = currentCropConfig()
        statusText.text = getString(R.string.status_splitting)

        lifecycleScope.launch {
            val splitter = VideoSplitter(this@MainActivity)
            val result = splitter.split(
                inputUri = uri,
                segmentDurationSec = durationSec,
                outputDir = outDir,
                cropConfig = crop,
                onSegmentProgress = { part, total, overall ->
                    runOnUiThread {
                        statusText.text = getString(R.string.status_split_progress, part, total, overall)
                    }
                }
            )

            runOnUiThread {
                result.onSuccess { paths ->
                    statusText.text = getString(R.string.status_split_done, paths.size, outDir.absolutePath)
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.toast_saved, outDir.absolutePath),
                        Toast.LENGTH_LONG
                    ).show()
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

    override fun onStop() {
        super.onStop()
        exoPlayer?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        exoPlayer?.release()
        exoPlayer = null
    }
}
