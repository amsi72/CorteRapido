package com.corterapido.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

class JogWheelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onInteractionStart: (() -> Unit)? = null
    var onInteractionEnd: (() -> Unit)? = null
    var onStepFrame: ((deltaFrames: Int) -> Unit)? = null

    private var accentColor: Int = Color.parseColor("#42A5F5")
    private var borderColor: Int = Color.parseColor("#2B4C7E")

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val cornerRadiusPx = 9f * density
    private val tickSpacingPx = 8f * density
    private val stepThresholdPx = 10f * density
    private val clipPath = Path()
    private val boundsRect = RectF()
    private val innerRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.6f * density
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.5f * density
        color = Color.argb(140, 200, 220, 240)
    }
    private val leftFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rightFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val needleGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f * density
    }
    private val chevronPath = Path()

    private var lastTouchX = 0f
    private var downTouchX = 0f
    private var dragAccumPx = 0f
    private var tickOffsetPx = 0f
    private var isDragging = false
    private var isPressedDown = false
    private var activeHoldDir = 0
    private var isHoldingEdge = false
    private val defaultChevronColor = Color.argb(145, 200, 220, 240)

    private val edgeHoldRunnable = object : Runnable {
        override fun run() {
            val dir = activeHoldDir
            if (dir == 0 || !isHoldingEdge) return
            tickOffsetPx += dir * tickSpacingPx
            emitStepEvents(dir)
            invalidate()
            postDelayed(this, HOLD_REPEAT_INTERVAL_MS)
        }
    }

    private val vibrator: Vibrator? by lazy {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Exception) {
            null
        }
    }

    init {
        isClickable = true
        isFocusable = true
        isHapticFeedbackEnabled = true
    }

    fun applyThemeColors(accent: Int, border: Int) {
        accentColor = accent
        borderColor = border
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val halfStroke = borderPaint.strokeWidth / 2f
        boundsRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
        innerRect.set(1f * density, 1f * density, w - 1f * density, h - 1f * density)
        clipPath.reset()
        clipPath.addRoundRect(innerRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)

        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Color.parseColor("#0A0F15"),
                Color.parseColor("#18222E"),
                Color.parseColor("#0A0F15")
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        val fadeW = (w * 0.22f).coerceAtLeast(18f * density)
        leftFadePaint.shader = LinearGradient(
            0f, 0f, fadeW, 0f,
            Color.argb(235, 6, 10, 15),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        rightFadePaint.shader = LinearGradient(
            w - fadeW, 0f, w.toFloat(), 0f,
            Color.TRANSPARENT,
            Color.argb(235, 6, 10, 15),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val centerX = w / 2f
        val centerY = h / 2f

        // Recessed cylindrical trough
        canvas.drawRoundRect(boundsRect, cornerRadiusPx, cornerRadiusPx, bgPaint)

        canvas.save()
        canvas.clipPath(clipPath)

        // Vertical rotating ticks with center emphasis
        val normalizedOffset = ((tickOffsetPx % tickSpacingPx) + tickSpacingPx) % tickSpacingPx
        var x = centerX + normalizedOffset - tickSpacingPx
        while (x > 0f) x -= tickSpacingPx
        val halfSpan = (w / 2f).coerceAtLeast(1f)
        while (x < w) {
            val distRatio = (abs(x - centerX) / halfSpan).coerceIn(0f, 1f)
            val emphasis = 1f - distRatio * 0.72f
            val halfTickH = h * (0.20f + 0.13f * emphasis)
            val alpha = (55 + 150 * emphasis).toInt().coerceIn(40, 210)
            if (abs(x - centerX) < tickSpacingPx * 1.4f && isPressedDown) {
                tickPaint.color = Color.argb(
                    alpha,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
            } else {
                tickPaint.color = Color.argb(alpha, 196, 212, 232)
            }
            canvas.drawLine(x, centerY - halfTickH, x, centerY + halfTickH, tickPaint)
            x += tickSpacingPx
        }

        // Edge vignette gradients for cylindrical depth
        canvas.drawRect(innerRect, leftFadePaint)
        canvas.drawRect(innerRect, rightFadePaint)

        // Subtle left / right directional chevrons inside edges (highlighted when held)
        val chevSize = (h * 0.16f).coerceIn(3.5f * density, 6f * density)
        val chevPad = 9f * density
        chevronPaint.color = if (activeHoldDir == -1 && isHoldingEdge) accentColor else defaultChevronColor
        chevronPath.reset()
        chevronPath.moveTo(chevPad + chevSize * 0.65f, centerY - chevSize)
        chevronPath.lineTo(chevPad, centerY)
        chevronPath.lineTo(chevPad + chevSize * 0.65f, centerY + chevSize)
        canvas.drawPath(chevronPath, chevronPaint)

        chevronPaint.color = if (activeHoldDir == 1 && isHoldingEdge) accentColor else defaultChevronColor
        chevronPath.reset()
        chevronPath.moveTo(w - chevPad - chevSize * 0.65f, centerY - chevSize)
        chevronPath.lineTo(w - chevPad, centerY)
        chevronPath.lineTo(w - chevPad - chevSize * 0.65f, centerY + chevSize)
        canvas.drawPath(chevronPath, chevronPaint)

        // Glowing center indicator needle
        val glowAlpha = if (isPressedDown) 135 else 85
        needleGlowPaint.strokeWidth = (if (isPressedDown) 8.5f else 6f) * density
        needleGlowPaint.color = Color.argb(
            glowAlpha,
            Color.red(accentColor),
            Color.green(accentColor),
            Color.blue(accentColor)
        )
        canvas.drawLine(centerX, 2.5f * density, centerX, h - 2.5f * density, needleGlowPaint)

        needlePaint.color = accentColor
        canvas.drawLine(centerX, 2f * density, centerX, h - 2f * density, needlePaint)

        canvas.restore()

        // Outer border highlight when interacting
        borderPaint.color = if (isPressedDown) accentColor else borderColor
        canvas.drawRoundRect(boundsRect, cornerRadiusPx, cornerRadiusPx, borderPaint)
    }

    private fun edgeZoneWidthPx(): Float {
        return (width * 0.22f).coerceIn(22f * density, 38f * density)
    }

    private fun stopEdgeHold() {
        removeCallbacks(edgeHoldRunnable)
        activeHoldDir = 0
        isHoldingEdge = false
    }

    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    override fun onDetachedFromWindow() {
        val wasPressed = isPressedDown
        stopEdgeHold()
        isPressedDown = false
        isDragging = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        if (wasPressed) onInteractionEnd?.invoke()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                val x = event.x
                downTouchX = x
                lastTouchX = x
                dragAccumPx = 0f
                isDragging = false
                isPressedDown = true
                onInteractionStart?.invoke()

                val edgeDir = resolveEdgeZoneDirection(x, width.toFloat(), edgeZoneWidthPx())
                if (edgeDir != 0) {
                    activeHoldDir = edgeDir
                    isHoldingEdge = true
                    tickOffsetPx += edgeDir * tickSpacingPx
                    emitStepEvents(edgeDir)
                    removeCallbacks(edgeHoldRunnable)
                    postDelayed(edgeHoldRunnable, HOLD_INITIAL_DELAY_MS)
                } else {
                    stopEdgeHold()
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val curX = event.getX(idx)
                val dx = curX - lastTouchX
                lastTouchX = curX
                if (isHoldingEdge) {
                    val zoneW = edgeZoneWidthPx()
                    val zoneDir = resolveEdgeZoneDirection(curX, width.toFloat(), zoneW)
                    val cancelDist = maxOf(zoneW, touchSlop * 3f)
                    if (zoneDir != activeHoldDir || abs(curX - downTouchX) >= cancelDist) {
                        stopEdgeHold()
                        isDragging = true
                        dragAccumPx = 0f
                    } else {
                        return true
                    }
                }
                if (!isDragging && abs(curX - downTouchX) >= touchSlop) {
                    isDragging = true
                }
                tickOffsetPx += dx
                val (steps, remainder) = consumeDragSteps(dragAccumPx + dx, stepThresholdPx)
                dragAccumPx = remainder
                if (steps != 0) {
                    emitStepEvents(steps)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                if (event.getPointerId(pointerIndex) == activePointerId) {
                    val newIndex = if (pointerIndex == 0) 1 else 0
                    if (newIndex < event.pointerCount) {
                        activePointerId = event.getPointerId(newIndex)
                        lastTouchX = event.getX(newIndex)
                    } else {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val wasHoldEdge = isHoldingEdge
                val wasDrag = isDragging
                stopEdgeHold()
                isDragging = false
                isPressedDown = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false)
                if (wasHoldEdge) {
                    performClick()
                } else if (!wasDrag) {
                    val delta = if (event.x < width / 2f) -1 else 1
                    tickOffsetPx += delta * tickSpacingPx
                    emitStepEvents(delta)
                    performClick()
                }
                onInteractionEnd?.invoke()
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                stopEdgeHold()
                isDragging = false
                isPressedDown = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false)
                onInteractionEnd?.invoke()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    private fun emitStepEvents(steps: Int) {
        val delta = steps.coerceIn(-8, 8)
        if (delta == 0) return
        onStepFrame?.invoke(delta)
        emitTickHaptic()
    }

    private fun emitTickHaptic() {
        val performed = try {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        } catch (_: Exception) {
            false
        }
        if (!performed) {
            try {
                val vib = vibrator ?: return
                if (!vib.hasVibrator()) return
                val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                } else {
                    VibrationEffect.createOneShot(10L, 110)
                }
                vib.vibrate(effect)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        internal const val HOLD_INITIAL_DELAY_MS = 220L
        internal const val HOLD_REPEAT_INTERVAL_MS = 50L

        internal fun consumeDragSteps(accumulatedPx: Float, stepThresholdPx: Float): Pair<Int, Float> {
            if (stepThresholdPx <= 0f) return 0 to 0f
            val steps = (accumulatedPx / stepThresholdPx).toInt()
            val remainder = accumulatedPx - (steps * stepThresholdPx)
            return steps to remainder
        }

        internal fun resolveEdgeZoneDirection(x: Float, width: Float, zoneWidthPx: Float): Int {
            if (width <= 0f || zoneWidthPx <= 0f) return 0
            val clampedZone = zoneWidthPx.coerceAtMost(width * 0.45f)
            return when {
                x <= clampedZone -> -1
                x >= width - clampedZone -> 1
                else -> 0
            }
        }
    }
}
