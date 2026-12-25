package com.corterapido.app

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch

class AboutActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "corte_rapido_prefs"
        const val KEY_AUTO_CHECK = "auto_check_updates"
        private const val GITHUB_URL = "https://github.com/amsi72/CorteRapido"
        private const val PRIVACY_URL = "https://github.com/amsi72/CorteRapido/blob/main/PRIVACY.md"
        private const val SUPPORT_EMAIL = "amsi72@111072.xyz"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val theme = AppThemeManager.current(this)
        AppThemeManager.applyWindowBars(this, theme)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val outerBg = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
        }

        ViewCompat.setOnApplyWindowInsetsListener(outerBg) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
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

        val titleView = TextView(this).apply {
            text = getString(R.string.about_title)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            background = null
            setPadding(10.dp(), 6.dp(), 10.dp(), 6.dp())
            contentDescription = getString(R.string.about_title)
            setOnClickListener { finish() }
        }

        topBar.addView(titleView)
        topBar.addView(closeBtn)
        cardContainer.addView(topBar)

        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22.dp(), 24.dp(), 22.dp(), 28.dp())
        }

        val appIcon = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher_round)
            layoutParams = LinearLayout.LayoutParams(80.dp(), 80.dp()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }

        val appName = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 14.dp(), 0, 4.dp())
        }

        val appVersion = TextView(this).apply {
            text = getString(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
            setTextColor(theme.accentLight)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 26.dp())
        }

        content.addView(appIcon)
        content.addView(appName)
        content.addView(appVersion)

        fun buildActionRow(iconRes: Int, label: String, onClick: () -> Unit): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(4.dp(), 14.dp(), 4.dp(), 14.dp())
                setOnClickListener { onClick() }

                val icon = ImageView(this@AboutActivity).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(theme.accent)
                    layoutParams = LinearLayout.LayoutParams(24.dp(), 24.dp()).apply {
                        marginEnd = 18.dp()
                    }
                }
                val text = TextView(this@AboutActivity).apply {
                    this.text = label
                    setTextColor(Color.WHITE)
                    textSize = 16f
                }
                addView(icon)
                addView(text)
            }
        }

        content.addView(buildActionRow(R.drawable.ic_github, getString(R.string.about_github)) {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_URL)))
            }
        })

        content.addView(buildActionRow(R.drawable.ic_mail, getString(R.string.about_feedback)) {
            val mailIntent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:$SUPPORT_EMAIL?subject=${Uri.encode("Corte Rápido - Sugestão ou Erro")}")
            }
            try {
                startActivity(mailIntent)
            } catch (_: Exception) {
                Toast.makeText(this, SUPPORT_EMAIL, Toast.LENGTH_LONG).show()
            }
        })

        content.addView(buildActionRow(R.drawable.ic_privacy, getString(R.string.about_privacy)) {
            AlertDialog.Builder(this)
                .setTitle(R.string.about_privacy)
                .setMessage(R.string.about_privacy_text)
                .setPositiveButton(R.string.ok, null)
                .setNeutralButton(R.string.about_privacy_full) { _, _ ->
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL)))
                    }
                }
                .show()
        })

        val autoCheckRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4.dp(), 14.dp(), 4.dp(), 14.dp())
        }
        val autoCheckLabel = TextView(this).apply {
            text = getString(R.string.about_auto_check)
            setTextColor(Color.WHITE)
            textSize = 16f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val autoCheckSwitch = MaterialSwitch(this).apply {
            isChecked = prefs.getBoolean(KEY_AUTO_CHECK, true)
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(theme.primary, Color.parseColor("#3B4D63"))
            )
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setOnCheckedChangeListener { _, isChecked ->
                prefs.edit().putBoolean(KEY_AUTO_CHECK, isChecked).apply()
            }
        }
        autoCheckRow.addView(autoCheckLabel)
        autoCheckRow.addView(autoCheckSwitch)
        content.addView(autoCheckRow)

        content.addView(buildActionRow(R.drawable.ic_update, getString(R.string.about_check_update)) {
            checkUpdatesNow()
        })

        content.addView(View(this).apply {
            setBackgroundColor(theme.border)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1.dp()).apply {
                topMargin = 10.dp()
                bottomMargin = 10.dp()
            }
        })

        val changelogText = TextView(this).apply {
            text = getString(R.string.about_changelog)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            visibility = View.GONE
            setPadding(8.dp(), 4.dp(), 8.dp(), 12.dp())
        }

        val chevron = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            imageTintList = ColorStateList.valueOf(theme.accent)
            layoutParams = LinearLayout.LayoutParams(24.dp(), 24.dp())
        }

        val historyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4.dp(), 12.dp(), 4.dp(), 12.dp())
            setOnClickListener {
                val expanded = changelogText.visibility == View.VISIBLE
                changelogText.visibility = if (expanded) View.GONE else View.VISIBLE
                chevron.rotation = if (expanded) 0f else 180f
            }
        }
        historyRow.addView(TextView(this).apply {
            text = getString(R.string.about_version_history)
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        historyRow.addView(chevron)
        content.addView(historyRow)
        content.addView(changelogText)

        content.addView(View(this).apply {
            setBackgroundColor(theme.border)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1.dp()).apply {
                topMargin = 10.dp()
                bottomMargin = 16.dp()
            }
        })

        content.addView(TextView(this).apply {
            text = getString(R.string.about_other_apps_title)
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(4.dp(), 0, 4.dp(), 12.dp())
        })

        data class OtherAppItem(
            val name: String,
            val descRes: Int,
            val iconRes: Int,
            val downloadUrl: String
        )

        val otherApps = listOf(
            OtherAppItem(
                name = "CalcFloat",
                descRes = R.string.other_app_calcfloat_desc,
                iconRes = R.drawable.ic_other_app_calcfloat,
                downloadUrl = "https://github.com/amsi72/CalcFloat/releases/latest"
            ),
            OtherAppItem(
                name = "ClipFloat",
                descRes = R.string.other_app_clipfloat_desc,
                iconRes = R.drawable.ic_other_app_clipfloat,
                downloadUrl = "https://github.com/amsi72/ClipFloat/releases/latest"
            ),
            OtherAppItem(
                name = "WiFiDB",
                descRes = R.string.other_app_wifidb_desc,
                iconRes = R.drawable.ic_other_app_wifidb,
                downloadUrl = "https://github.com/amsi72/WiFiDB/releases/latest"
            ),
            OtherAppItem(
                name = "NotchKey",
                descRes = R.string.other_app_notchkey_desc,
                iconRes = R.drawable.ic_other_app_notchkey,
                downloadUrl = "https://github.com/amsi72/NotchKey/releases/latest"
            ),
            OtherAppItem(
                name = "TraceX",
                descRes = R.string.other_app_tracex_desc,
                iconRes = R.drawable.ic_other_app_tracex,
                downloadUrl = "https://github.com/amsi72/TraceX/releases/latest"
            )
        )

        otherApps.forEach { app ->
            val openDownload: () -> Unit = {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(app.downloadUrl)))
                }
            }
            val itemBg = GradientDrawable().apply {
                setColor(theme.bar)
                cornerRadius = 14.dp().toFloat()
                setStroke(1.dp(), theme.border)
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = itemBg
                setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 10.dp() }
                setOnClickListener { openDownload() }
            }

            val iconView = ImageView(this).apply {
                setImageResource(app.iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = app.name
                layoutParams = LinearLayout.LayoutParams(42.dp(), 42.dp()).apply {
                    marginEnd = 12.dp()
                }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 10.dp()
                }
            }
            textCol.addView(TextView(this).apply {
                text = app.name
                setTextColor(Color.WHITE)
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
            })
            textCol.addView(TextView(this).apply {
                text = getString(app.descRes)
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12f
                setPadding(0, 2.dp(), 0, 0)
            })

            val dlBtnBg = GradientDrawable().apply {
                setColor(theme.primary)
                cornerRadius = 999.dp().toFloat()
            }
            val dlBtn = TextView(this).apply {
                text = getString(R.string.about_other_apps_download)
                setTextColor(Color.WHITE)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = dlBtnBg
                setPadding(12.dp(), 7.dp(), 12.dp(), 7.dp())
                setOnClickListener { openDownload() }
            }

            card.addView(iconView)
            card.addView(textCol)
            card.addView(dlBtn)
            content.addView(card)
        }

        val logo72 = ImageView(this).apply {
            setImageResource(R.drawable.logo_amsi72)
            layoutParams = LinearLayout.LayoutParams(74.dp(), 74.dp()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = 24.dp()
                bottomMargin = 12.dp()
            }
        }
        content.addView(logo72)

        content.addView(TextView(this).apply {
            text = getString(R.string.about_made_with)
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 14f
            gravity = Gravity.CENTER
        })

        content.addView(TextView(this).apply {
            text = getString(R.string.about_author)
            setTextColor(Color.WHITE)
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 6.dp(), 0, 10.dp())
        })

        content.addView(View(this).apply {
            setBackgroundColor(theme.border)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1.dp()).apply {
                marginStart = 20.dp()
                marginEnd = 20.dp()
                bottomMargin = 12.dp()
            }
        })

        content.addView(TextView(this).apply {
            text = getString(R.string.about_copyright)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            gravity = Gravity.CENTER
        })

        content.addView(TextView(this).apply {
            text = getString(R.string.about_rights)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 6.dp(), 0, 0)
        })

        scrollView.addView(content)
        cardContainer.addView(scrollView)
        outerBg.addView(cardContainer)
        setContentView(outerBg)
    }

    private var isCheckingUpdates = false
    private var activeUpdateDialog: AlertDialog? = null

    override fun onDestroy() {
        activeUpdateDialog?.dismiss()
        activeUpdateDialog = null
        super.onDestroy()
    }

    private fun checkUpdatesNow() {
        if (isCheckingUpdates) return
        isCheckingUpdates = true
        Toast.makeText(this, getString(R.string.update_checking), Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                val result = UpdateChecker.checkForUpdates(BuildConfig.VERSION_NAME)
                if (isFinishing || isDestroyed) return@launch
                when (result) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        val actionLabelRes = if (result.apkUrl != null) {
                            R.string.update_install_now
                        } else {
                            R.string.update_download
                        }
                        activeUpdateDialog?.dismiss()
                        activeUpdateDialog = AlertDialog.Builder(this@AboutActivity)
                            .setTitle(getString(R.string.update_available_title, result.latestVersion))
                            .setMessage(getString(R.string.update_available_message, result.latestVersion))
                            .setPositiveButton(actionLabelRes) { _, _ ->
                                lifecycleScope.launch {
                                    UpdateChecker.downloadAndInstallUpdate(
                                        context = this@AboutActivity,
                                        apkUrl = result.apkUrl,
                                        releaseUrl = result.releaseUrl
                                    ) { msg ->
                                        if (!isFinishing && !isDestroyed) {
                                            Toast.makeText(this@AboutActivity, msg, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                            .setNegativeButton(R.string.update_later, null)
                            .show()
                    }
                    is UpdateCheckResult.UpToDate -> {
                        Toast.makeText(
                            this@AboutActivity,
                            getString(R.string.update_up_to_date, result.currentVersion),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    is UpdateCheckResult.Error -> {
                        Toast.makeText(
                            this@AboutActivity,
                            getString(R.string.update_error, result.message),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } finally {
                isCheckingUpdates = false
            }
        }
    }
}
