package com.corterapido.app

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

object FloatingBridge {
    var onTogglePlay: (() -> Unit)? = null
    var onMarkStart: (() -> Unit)? = null
    var onMarkEnd: (() -> Unit)? = null
    var onCloseApp: (() -> Unit)? = null
    var getStatusSummary: (() -> String)? = null
}

class FloatingWindowService : Service() {

    companion object {
        const val ACTION_SHOW_OVERLAY = "com.corterapido.app.ACTION_SHOW_OVERLAY"
        const val ACTION_SHOW_LEAVE_PROMPT = "com.corterapido.app.ACTION_SHOW_LEAVE_PROMPT"
        const val ACTION_DISMISS_LEAVE_PROMPT = "com.corterapido.app.ACTION_DISMISS_LEAVE_PROMPT"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isPromptShowing: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private var floatingView: View? = null
    private var promptView: View? = null
    private var statusLabel: TextView? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    private val refreshRunnable = object : Runnable {
        override fun run() {
            val status = if (VideoProcessingService.isRunning && VideoProcessingService.lastStatus.isNotBlank()) {
                VideoProcessingService.lastStatus
            } else {
                FloatingBridge.getStatusSummary?.invoke() ?: getString(R.string.floating_ready)
            }
            statusLabel?.text = status
            uiHandler.postDelayed(this, 300L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISMISS_LEAVE_PROMPT -> {
                removePromptView()
                if (!isRunning) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHOW_LEAVE_PROMPT -> {
                if (!Settings.canDrawOverlays(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (isRunning || VideoProcessingService.isRunning) {
                    if (!isRunning) stopSelf()
                    return START_NOT_STICKY
                }
                showLeavePrompt()
                return START_NOT_STICKY
            }
            else -> {
                if (!Settings.canDrawOverlays(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                removePromptView()
                if (!isRunning) {
                    showOverlay()
                }
                return START_NOT_STICKY
            }
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun showLeavePrompt() {
        removePromptView()
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val cardBg = GradientDrawable().apply {
            setColor(Color.parseColor("#F5141E2B"))
            cornerRadius = 18.dp().toFloat()
            setStroke((1.5f * dp).toInt(), Color.parseColor("#42A5F5"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(16.dp(), 14.dp(), 16.dp(), 14.dp())
        }

        root.addView(TextView(this).apply {
            text = getString(R.string.leave_prompt_title)
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })

        root.addView(TextView(this).apply {
            text = getString(R.string.leave_prompt_message)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 6.dp(), 0, 12.dp())
        })

        val buttonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makePromptBtn(label: String, bgHex: String, onClick: () -> Unit): TextView {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 12.dp().toFloat()
            }
            return TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                background = bg
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(10.dp(), 9.dp(), 10.dp(), 9.dp())
                setOnClickListener { onClick() }
            }
        }

        buttonsRow.addView(makePromptBtn(getString(R.string.leave_prompt_keep_floating), "#1E88E5") {
            removePromptView()
            if (!isRunning) {
                showOverlay()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 8.dp()
            }
        })

        buttonsRow.addView(makePromptBtn(getString(R.string.leave_prompt_close), "#37474F") {
            removePromptView()
            removeFloatingView()
            FloatingBridge.onCloseApp?.invoke()
            stopSelf()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        root.addView(buttonsRow)

        val maxWidth = (resources.displayMetrics.widthPixels * 0.86f).toInt().coerceAtMost(320.dp())
        val params = WindowManager.LayoutParams(
            maxWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        try {
            promptView = root
            windowManager.addView(root, params)
            isPromptShowing = true
        } catch (_: Exception) {
            promptView = null
            isPromptShowing = false
            stopSelf()
        }
    }

    private fun showOverlay() {
        removeFloatingView()
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val cardBg = GradientDrawable().apply {
            setColor(Color.parseColor("#EE141E2B"))
            cornerRadius = 16.dp().toFloat()
            setStroke((1.5f * dp).toInt(), Color.parseColor("#42A5F5"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.parseColor("#90CAF9"))
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        fun makeMiniBtn(label: String, bgHex: String, onClick: () -> Unit): TextView {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 10.dp().toFloat()
            }
            return TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                background = bg
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(8.dp(), 5.dp(), 8.dp(), 5.dp())
                setOnClickListener { onClick() }
            }
        }

        header.addView(makeMiniBtn(getString(R.string.floating_open_app), "#1E88E5") {
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(openIntent)
            stopSelf()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 6.dp() }
        })

        header.addView(makeMiniBtn("✕", "#37474F") {
            stopSelf()
        })
        root.addView(header)

        statusLabel = TextView(this).apply {
            text = getString(R.string.floating_ready)
            setTextColor(Color.WHITE)
            textSize = 12f
            maxLines = 2
            setPadding(0, 6.dp(), 0, 8.dp())
        }
        root.addView(statusLabel)

        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        controlsRow.addView(makeMiniBtn("▶ / ⏸", "#1565C0") {
            FloatingBridge.onTogglePlay?.invoke()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 5.dp()
            }
        })
        controlsRow.addView(makeMiniBtn(getString(R.string.trim_start_label), "#1E3A5F") {
            FloatingBridge.onMarkStart?.invoke()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 5.dp()
            }
        })
        controlsRow.addView(makeMiniBtn(getString(R.string.trim_end_label), "#1E3A5F") {
            FloatingBridge.onMarkEnd?.invoke()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(controlsRow)

        val params = WindowManager.LayoutParams(
            236.dp(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24.dp()
            y = 140.dp()
        }

        header.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - touchX).toInt()
                        params.y = initialY + (event.rawY - touchY).toInt()
                        try {
                            windowManager.updateViewLayout(root, params)
                        } catch (_: Exception) {
                        }
                        return true
                    }
                }
                return false
            }
        })

        try {
            floatingView = root
            windowManager.addView(root, params)
            isRunning = true
            uiHandler.post(refreshRunnable)
        } catch (_: Exception) {
            floatingView = null
            isRunning = false
            stopSelf()
        }
    }

    private fun removePromptView() {
        promptView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        promptView = null
        isPromptShowing = false
    }

    private fun removeFloatingView() {
        uiHandler.removeCallbacks(refreshRunnable)
        floatingView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        floatingView = null
        statusLabel = null
        isRunning = false
    }

    override fun onDestroy() {
        removePromptView()
        removeFloatingView()
        super.onDestroy()
    }
}
