package com.corterapido.app

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.roundToInt

class CompressionSettingsActivity : AppCompatActivity() {

    private val resolutionValues = listOf(
        CompressionConfig.RESOLUTION_AUTO,
        CompressionConfig.RESOLUTION_KEEP_ORIGINAL,
        1080,
        720,
        480,
        360
    )
    private val fpsValues = listOf(0, 60, 30, 24)
    private val audioValues = listOf(64, 96, 128, 192, 256)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val theme = AppThemeManager.current(this)
        AppThemeManager.applyWindowBars(this, theme)

        var cfg = CompressionPrefs.load(this)
        val codecs = CompressionPrefs.availableCodecs()
        val quickTargets = CompressionPrefs.getQuickTargetsMb(this)

        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val outerBg = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
        }

        ViewCompat.setOnApplyWindowInsetsListener(outerBg) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            view.setPadding(
                12.dp() + bars.left,
                12.dp() + bars.top,
                12.dp() + bars.right,
                12.dp() + bars.bottom
            )
            insets
        }

        val cardBg = GradientDrawable().apply {
            setColor(theme.card)
            cornerRadius = 20.dp().toFloat()
            setStroke(1.dp(), theme.border)
        }

        val cardContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        val topBarBg = GradientDrawable().apply {
            setColor(theme.bar)
            cornerRadii = floatArrayOf(
                20.dp().toFloat(), 20.dp().toFloat(),
                20.dp().toFloat(), 20.dp().toFloat(),
                0f, 0f, 0f, 0f
            )
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = topBarBg
            setPadding(20.dp(), 14.dp(), 14.dp(), 14.dp())
        }
        topBar.addView(TextView(this).apply {
            text = getString(R.string.compress_advanced_title)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            background = null
            setPadding(10.dp(), 6.dp(), 10.dp(), 6.dp())
            contentDescription = getString(R.string.compress_advanced_title)
            setOnClickListener { finish() }
        })
        cardContainer.addView(topBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18.dp(), 16.dp(), 18.dp(), 22.dp())
        }

        fun makeSectionLabel(resId: Int): TextView = TextView(this).apply {
            text = getString(resId)
            setTextColor(theme.accentLight)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 10.dp(), 0, 4.dp())
        }

        fun makeField(initial: String, isNum: Boolean = false): EditText {
            val bg = GradientDrawable().apply {
                setColor(theme.bg)
                cornerRadius = 10.dp().toFloat()
                setStroke(1.dp(), theme.borderAccent)
            }
            return EditText(this).apply {
                setText(initial)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 13.5f
                background = bg
                setPadding(10.dp(), 8.dp(), 10.dp(), 8.dp())
                if (isNum) {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    gravity = Gravity.CENTER
                }
            }
        }

        fun makeSwitchRow(labelRes: Int, initial: Boolean): Pair<LinearLayout, MaterialSwitch> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 10.dp(), 0, 6.dp())
            }
            row.addView(TextView(this).apply {
                text = getString(labelRes)
                setTextColor(Color.WHITE)
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val sw = MaterialSwitch(this).apply {
                isChecked = initial
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(theme.primary, Color.parseColor("#3B4D63"))
                )
                thumbTintList = ColorStateList.valueOf(Color.WHITE)
            }
            row.addView(sw)
            return row to sw
        }

        // Total saved banner
        val savedBoxBg = GradientDrawable().apply {
            setColor(theme.bar)
            cornerRadius = 14.dp().toFloat()
            setStroke(1.dp(), theme.borderAccent)
        }
        val savedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = savedBoxBg
            setPadding(14.dp(), 12.dp(), 14.dp(), 12.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8.dp() }
        }
        val totalSavedText = TextView(this).apply {
            text = getString(
                R.string.compress_total_saved,
                CompressionPrefs.formatBytes(CompressionPrefs.getTotalSavedBytes(this@CompressionSettingsActivity))
            )
            setTextColor(theme.accentLight)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val resetSavedBtn = TextView(this).apply {
            text = getString(R.string.compress_reset_stats)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(8.dp(), 4.dp(), 4.dp(), 4.dp())
            setOnClickListener {
                CompressionPrefs.resetTotalSavedBytes(this@CompressionSettingsActivity)
                totalSavedText.text = getString(
                    R.string.compress_total_saved,
                    CompressionPrefs.formatBytes(0L)
                )
            }
        }
        savedRow.addView(totalSavedText)
        savedRow.addView(resetSavedBtn)
        content.addView(savedRow)

        // Codec
        content.addView(makeSectionLabel(R.string.compress_codec_label))
        val codecSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@CompressionSettingsActivity, android.R.layout.simple_spinner_dropdown_item, codecs.map { it.label })
            setSelection(codecs.indexOf(cfg.codec).coerceAtLeast(0))
        }
        content.addView(codecSpinner)

        // Resolution
        content.addView(makeSectionLabel(R.string.compress_resolution_label))
        val resLabels = listOf(
            getString(R.string.compress_res_auto),
            getString(R.string.compress_res_keep_original),
            "1080p",
            "720p",
            "480p",
            "360p"
        )
        val resSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@CompressionSettingsActivity, android.R.layout.simple_spinner_dropdown_item, resLabels)
            setSelection(resolutionValues.indexOf(cfg.maxHeight).coerceAtLeast(0))
        }
        content.addView(resSpinner)

        // FPS
        content.addView(makeSectionLabel(R.string.compress_fps_label))
        val fpsLabels = listOf(
            getString(R.string.compress_original_auto),
            "60 fps",
            "30 fps",
            "24 fps"
        )
        val fpsSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@CompressionSettingsActivity, android.R.layout.simple_spinner_dropdown_item, fpsLabels)
            setSelection(fpsValues.indexOf(cfg.targetFps).coerceAtLeast(0))
        }
        content.addView(fpsSpinner)

        // Audio bitrate
        content.addView(makeSectionLabel(R.string.compress_audio_label))
        val audioSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@CompressionSettingsActivity, android.R.layout.simple_spinner_dropdown_item, audioValues.map { "${it} kbps (AAC)" })
            setSelection(audioValues.indexOf(cfg.audioBitrateKbps).coerceAtLeast(2))
        }
        content.addView(audioSpinner)

        // Switches: remove audio, smart auto-adjust, delete original
        val (removeAudioRow, removeAudioSwitch) = makeSwitchRow(R.string.compress_remove_audio, cfg.removeAudio)
        content.addView(removeAudioRow)

        val (autoAdjustRow, autoAdjustSwitch) = makeSwitchRow(R.string.compress_auto_adjust, cfg.autoAdjust)
        content.addView(autoAdjustRow)

        val (deleteOrigRow, deleteOrigSwitch) = makeSwitchRow(R.string.compress_delete_original, cfg.deleteOriginalAfter)
        content.addView(deleteOrigRow)

        // Editable quality presets (%)
        content.addView(makeSectionLabel(R.string.compress_presets_edit_label))
        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val highInput = makeField((cfg.highScale * 100f).roundToInt().toString(), true).apply {
            hint = getString(R.string.compress_preset_high)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6.dp() }
        }
        val medInput = makeField((cfg.mediumScale * 100f).roundToInt().toString(), true).apply {
            hint = getString(R.string.compress_preset_medium)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6.dp() }
        }
        val lowInput = makeField((cfg.lowScale * 100f).roundToInt().toString(), true).apply {
            hint = getString(R.string.compress_preset_low)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        presetsRow.addView(highInput)
        presetsRow.addView(medInput)
        presetsRow.addView(lowInput)
        content.addView(presetsRow)

        // Editable quick target MB shortcuts (Discord / WhatsApp / Email)
        content.addView(makeSectionLabel(R.string.compress_quick_targets_label))
        val targetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val t1Input = makeField(quickTargets[0].toString(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6.dp() }
        }
        val t2Input = makeField(quickTargets[1].toString(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6.dp() }
        }
        val t3Input = makeField(quickTargets[2].toString(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        targetsRow.addView(t1Input)
        targetsRow.addView(t2Input)
        targetsRow.addView(t3Input)
        content.addView(targetsRow)

        // Filename template
        content.addView(makeSectionLabel(R.string.compress_filename_pattern_label))
        val patternInput = makeField(cfg.fileNamePattern, false).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 4.dp() }
        }
        content.addView(patternInput)
        content.addView(TextView(this).apply {
            text = getString(R.string.compress_filename_pattern_hint)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, 0, 0, 16.dp())
        })

        // Save button
        val saveBtnBg = GradientDrawable().apply {
            setColor(theme.primary)
            cornerRadius = 14.dp().toFloat()
        }
        val saveBtn = TextView(this).apply {
            text = getString(R.string.compress_save_settings)
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            background = saveBtnBg
            setPadding(14.dp(), 12.dp(), 14.dp(), 12.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                val chosenCodec = codecs.getOrElse(codecSpinner.selectedItemPosition) { VideoCodecOption.H264 }
                val highPct = (highInput.text.toString().toIntOrNull() ?: 75).coerceIn(15, 95) / 100f
                val medPct = (medInput.text.toString().toIntOrNull() ?: 50).coerceIn(10, 85) / 100f
                val lowPct = (lowInput.text.toString().toIntOrNull() ?: 30).coerceIn(5, 70) / 100f
                val safeMedPct = medPct.coerceAtMost(highPct)
                val safeLowPct = lowPct.coerceAtMost(safeMedPct)
                cfg = cfg.copy(
                    codec = chosenCodec,
                    maxHeight = resolutionValues.getOrElse(resSpinner.selectedItemPosition) { 0 },
                    targetFps = fpsValues.getOrElse(fpsSpinner.selectedItemPosition) { 0 },
                    audioBitrateKbps = audioValues.getOrElse(audioSpinner.selectedItemPosition) { 128 },
                    removeAudio = removeAudioSwitch.isChecked,
                    autoAdjust = autoAdjustSwitch.isChecked,
                    deleteOriginalAfter = deleteOrigSwitch.isChecked,
                    highScale = highPct,
                    mediumScale = safeMedPct,
                    lowScale = safeLowPct,
                    fileNamePattern = patternInput.text.toString().trim().ifBlank { "{name}_{preset}_{codec}" }
                )
                CompressionPrefs.save(this@CompressionSettingsActivity, cfg)
                val q1 = (t1Input.text.toString().toIntOrNull() ?: 10).coerceIn(1, 500)
                val q2 = (t2Input.text.toString().toIntOrNull() ?: 16).coerceIn(1, 500)
                val q3 = (t3Input.text.toString().toIntOrNull() ?: 25).coerceIn(1, 500)
                CompressionPrefs.saveQuickTargetsMb(this@CompressionSettingsActivity, listOf(q1, q2, q3))
                Toast.makeText(this@CompressionSettingsActivity, getString(R.string.compress_settings_saved), Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        content.addView(saveBtn)

        scroll.addView(content)
        cardContainer.addView(scroll)
        outerBg.addView(cardContainer)
        setContentView(outerBg)
    }
}
