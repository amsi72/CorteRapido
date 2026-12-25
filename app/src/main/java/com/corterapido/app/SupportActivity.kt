package com.corterapido.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class SupportActivity : AppCompatActivity() {

    companion object {
        private const val PIX_KEY = "a21d6cf3-78a3-4f8c-9244-1500319cc4fa"
        private const val MERCADO_PAGO_URL = "https://link.mercadopago.com.br/calcfloat"
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private var resetCopyRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val theme = AppThemeManager.current(this)
        AppThemeManager.applyWindowBars(this, theme)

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
            text = getString(R.string.support_title)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            background = null
            setPadding(10.dp(), 6.dp(), 10.dp(), 6.dp())
            contentDescription = getString(R.string.support_title)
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
            setPadding(20.dp(), 20.dp(), 20.dp(), 24.dp())
        }

        content.addView(TextView(this).apply {
            text = getString(R.string.support_description)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14.5f
            setLineSpacing(4f, 1.05f)
            setPadding(0, 0, 0, 20.dp())
        })

        fun makeOptionCard(): LinearLayout {
            val bg = GradientDrawable().apply {
                setColor(theme.bar)
                cornerRadius = 16.dp().toFloat()
                setStroke(1.dp(), theme.border)
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg
                setPadding(16.dp(), 16.dp(), 16.dp(), 16.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 14.dp() }
            }
        }

        // Option 1: Pix
        val pixCard = makeOptionCard()
        val pixHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 12.dp())
        }
        pixHeader.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_pix)
            layoutParams = LinearLayout.LayoutParams(28.dp(), 28.dp()).apply {
                marginEnd = 12.dp()
            }
        })
        val pixTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        pixTitleCol.addView(TextView(this).apply {
            text = getString(R.string.support_pix_title)
            setTextColor(Color.WHITE)
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
        })
        pixTitleCol.addView(TextView(this).apply {
            text = getString(R.string.support_pix_type)
            setTextColor(theme.accentLight)
            textSize = 12.5f
        })
        pixHeader.addView(pixTitleCol)
        pixCard.addView(pixHeader)

        val keyBoxBg = GradientDrawable().apply {
            setColor(theme.bg)
            cornerRadius = 10.dp().toFloat()
            setStroke(1.dp(), theme.borderAccent)
        }
        val pixKeyView = TextView(this).apply {
            text = PIX_KEY
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            background = keyBoxBg
            setTextIsSelectable(true)
            setPadding(10.dp(), 10.dp(), 10.dp(), 10.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12.dp() }
        }
        pixCard.addView(pixKeyView)

        val copyBtnBgNormal = GradientDrawable().apply {
            setColor(theme.primary)
            cornerRadius = 14.dp().toFloat()
        }
        val copyBtnBgDone = GradientDrawable().apply {
            setColor(Color.parseColor("#2E7D32"))
            cornerRadius = 14.dp().toFloat()
        }
        val copyPixBtn = TextView(this).apply {
            text = getString(R.string.support_pix_copy)
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            background = copyBtnBgNormal
            setPadding(14.dp(), 11.dp(), 14.dp(), 11.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        copyPixBtn.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard != null && runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("Pix", PIX_KEY)) }.isSuccess) {
                Toast.makeText(this, getString(R.string.support_pix_copied), Toast.LENGTH_SHORT).show()
                copyPixBtn.text = getString(R.string.support_pix_copied)
                copyPixBtn.background = copyBtnBgDone
                resetCopyRunnable?.let { uiHandler.removeCallbacks(it) }
                resetCopyRunnable = Runnable {
                    copyPixBtn.text = getString(R.string.support_pix_copy)
                    copyPixBtn.background = copyBtnBgNormal
                }
                uiHandler.postDelayed(resetCopyRunnable!!, 2500L)
            }
        }
        pixCard.addView(copyPixBtn)
        content.addView(pixCard)

        // Option 2: Mercado Pago
        val mpCard = makeOptionCard()
        val mpHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 12.dp())
        }
        mpHeader.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_mercado_pago)
            layoutParams = LinearLayout.LayoutParams(28.dp(), 28.dp()).apply {
                marginEnd = 12.dp()
            }
        })
        val mpTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        mpTitleCol.addView(TextView(this).apply {
            text = getString(R.string.support_mp_title)
            setTextColor(Color.WHITE)
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
        })
        mpTitleCol.addView(TextView(this).apply {
            text = getString(R.string.support_mp_desc)
            setTextColor(theme.accentLight)
            textSize = 12.5f
        })
        mpHeader.addView(mpTitleCol)
        mpCard.addView(mpHeader)

        val mpBtnBg = GradientDrawable().apply {
            setColor(theme.primary)
            cornerRadius = 14.dp().toFloat()
        }
        val mpBtn = TextView(this).apply {
            text = getString(R.string.support_mp_open)
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            background = mpBtnBg
            setPadding(14.dp(), 11.dp(), 14.dp(), 11.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(MERCADO_PAGO_URL)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(this@SupportActivity, MERCADO_PAGO_URL, Toast.LENGTH_LONG).show()
                }
            }
        }
        mpCard.addView(mpBtn)
        content.addView(mpCard)

        scrollView.addView(content)
        cardContainer.addView(scrollView)
        outerBg.addView(cardContainer)
        setContentView(outerBg)
    }

    override fun onDestroy() {
        resetCopyRunnable?.let { uiHandler.removeCallbacks(it) }
        super.onDestroy()
    }
}
