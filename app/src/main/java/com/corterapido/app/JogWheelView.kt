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
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

class JogWheelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onInteractionStart: (() -> Unit)? = null
    var onInteractionEnd: (() -> Unit)? = null
    var onStepSingleFrame: ((direction: Int) -> Unit)? = null
    var onStepFrame: ((deltaFrames: Int) -> Unit)? = null

    private var accentColor: Int = Color.parseColor("#42A5F5")
    private var borderColor: Int = Color.parseColor("#2B4C7E")

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val cornerRadiusPx = 9f * density
    private val tickSpacingPx = 7.5f * density
    private val stepThresholdPx = 7.5f * density
    private val clipPath = Path()
    private val boundsRect = RectF()
    private val innerRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgeBtnActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(70, 148, 163, 184)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.5f * density
    }
    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.1f * density
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.8f * density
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
    private var lastMoveUptimeMs = 0L
    private var smoothedPxPerMs = 0f
    private var downTouchX = 0f
    private var dragAccumPx = 0f
    private var tickOffsetPx = 0f
    private var isDragging = false
    private var isPressedDown = false
    private var pendingEdgeDir = 0
    private var isHoldingEdge = false
    private var holdStepCount = 0
    private var lastHapticUptimeMs = 0L
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private val defaultChevronColor = Color.argb(185, 210, 226, 245)

    private val edgeHoldRunnable = object : Runnable {
        override fun run() {
            val dir = pendingEdgeDir
            if (dir == 0 || !isPressedDown || isDragging) return
            isHoldingEdge = true
            val frames = computeHoldFramesPerStep(holdStepCount)
            holdStepCount++
            tickOffsetPx += dir * tickSpacingPx * frames.coerceAtMost(3)
            emitMultiFrameStep(dir * frames)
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

    fun cancelInteraction() {
        val wasPressed = isPressedDown
        stopEdgeHold()
        isPressedDown = false
        isDragging = false
        dragAccumPx = 0f
        smoothedPxPerMs = 0f
        activePointerId = MotionEvent.INVALID_POINTER_ID
        if (wasPressed) {
            onInteractionEnd?.invoke()
            invalidate()
        }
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

        val zoneW = edgeZoneWidthPx(w.toFloat())
        val fadeW = (w * 0.18f).coerceAtLeast(zoneW + 6f * density)
        leftFadePaint.shader = LinearGradient(
            zoneW, 0f, fadeW, 0f,
            Color.argb(210, 6, 10, 15),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        rightFadePaint.shader = LinearGradient(
            w - fadeW, 0f, w - zoneW, 0f,
            Color.TRANSPARENT,
            Color.argb(210, 6, 10, 15),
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
        val zoneW = edgeZoneWidthPx(w)

        // Recessed cylindrical trough
        canvas.drawRoundRect(boundsRect, cornerRadiusPx, cornerRadiusPx, bgPaint)

        canvas.save()
        canvas.clipPath(clipPath)

        // Wheel ticks inside [zoneW .. w - zoneW] with distinct major ticks every 4th slot
        canvas.save()
        canvas.clipRect(zoneW, 0f, (w - zoneW).coerceAtLeast(zoneW), h)

        val firstIndex = floor(((zoneW - centerX - tickOffsetPx) / tickSpacingPx).toDouble()).toInt() - 1
        val lastIndex = floor((((w - zoneW) - centerX - tickOffsetPx) / tickSpacingPx).toDouble()).toInt() + 1
        val halfSpan = ((w - 2f * zoneW) / 2f).coerceAtLeast(1f)

        for (idx in firstIndex..lastIndex) {
            val x = centerX + tickOffsetPx + idx * tickSpacingPx
            if (x < zoneW - 2f || x > w - zoneW + 2f) continue
            val distRatio = (abs(x - centerX) / halfSpan).coerceIn(0f, 1f)
            val emphasis = 1f - distRatio * 0.68f
            val isMajor = ((idx % 4) + 4) % 4 == 0
            val halfTickH = if (isMajor) {
                h * (0.27f + 0.13f * emphasis)
            } else {
                h * (0.17f + 0.11f * emphasis)
            }
            val baseAlpha = if (isMajor) (95 + 145 * emphasis).toInt() else (50 + 130 * emphasis).toInt()
            val alpha = baseAlpha.coerceIn(35, 240)
            val paint = if (isMajor) majorTickPaint else tickPaint
            if (isMajor || (abs(x - centerX) < tickSpacingPx * 1.3f && isPressedDown)) {
                paint.color = Color.argb(
                    alpha,
                    (Color.red(accentColor) * 0.55f + 220 * 0.45f).roundToInt().coerceIn(0, 255),
                    (Color.green(accentColor) * 0.55f + 230 * 0.45f).roundToInt().coerceIn(0, 255),
                    (Color.blue(accentColor) * 0.55f + 248 * 0.45f).roundToInt().coerceIn(0, 255)
                )
            } else {
                paint.color = Color.argb(alpha, 190, 208, 230)
            }
            canvas.drawLine(x, centerY - halfTickH, x, centerY + halfTickH, paint)
        }

        // Cylindrical edge vignette inside wheel area
        canvas.drawRect(zoneW, 0f, w - zoneW, h, leftFadePaint)
        canvas.drawRect(zoneW, 0f, w - zoneW, h, rightFadePaint)
        canvas.restore()

        // Left & right button caps highlight when pressed/held
        edgeBtnActivePaint.color = Color.argb(
            65,
            Color.red(accentColor),
            Color.green(accentColor),
            Color.blue(accentColor)
        )
        if (pendingEdgeDir == -1 && isPressedDown) {
            canvas.drawRect(0f, 0f, zoneW, h, edgeBtnActivePaint)
        } else if (pendingEdgeDir == 1 && isPressedDown) {
            canvas.drawRect(w - zoneW, 0f, w, h, edgeBtnActivePaint)
        }

        // Subtle dividers separating < and > buttons from the rotatable wheel
        canvas.drawLine(zoneW, 4f * density, zoneW, h - 4f * density, dividerPaint)
        canvas.drawLine(w - zoneW, 4f * density, w - zoneW, h - 4f * density, dividerPaint)

        // Left / right directional chevrons centered in end-caps
        val chevSize = (h * 0.17f).coerceIn(4f * density, 6.5f * density)
        val leftCenterX = zoneW / 2f
        chevronPaint.color = if (pendingEdgeDir == -1 && isPressedDown) accentColor else defaultChevronColor
        chevronPath.reset()
        chevronPath.moveTo(leftCenterX + chevSize * 0.45f, centerY - chevSize)
        chevronPath.lineTo(leftCenterX - chevSize * 0.35f, centerY)
        chevronPath.lineTo(leftCenterX + chevSize * 0.45f, centerY + chevSize)
        canvas.drawPath(chevronPath, chevronPaint)

        val rightCenterX = w - zoneW / 2f
        chevronPaint.color = if (pendingEdgeDir == 1 && isPressedDown) accentColor else defaultChevronColor
        chevronPath.reset()
        chevronPath.moveTo(rightCenterX - chevSize * 0.45f, centerY - chevSize)
        chevronPath.lineTo(rightCenterX + chevSize * 0.35f, centerY)
        chevronPath.lineTo(rightCenterX - chevSize * 0.45f, centerY + chevSize)
        canvas.drawPath(chevronPath, chevronPaint)

        // Glowing center indicator needle
        val glowAlpha = if (isPressedDown && pendingEdgeDir == 0) 145 else 85
        needleGlowPaint.strokeWidth = (if (isPressedDown && pendingEdgeDir == 0) 8.5f else 6f) * density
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

    private fun edgeZoneWidthPx(w: Float = width.toFloat()): Float {
        if (w <= 0f) return 28f * density
        return (28f * density).coerceAtMost(w * 0.24f)
    }

    private fun stopEdgeHold() {
        removeCallbacks(edgeHoldRunnable)
        pendingEdgeDir = 0
        isHoldingEdge = false
        holdStepCount = 0
    }

    override fun onDetachedFromWindow() {
        cancelInteraction()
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
                lastMoveUptimeMs = event.eventTime
                smoothedPxPerMs = 0f
                dragAccumPx = 0f
                isDragging = false
                isPressedDown = true
                onInteractionStart?.invoke()

                val edgeDir = resolveEdgeZoneDirection(x, width.toFloat(), edgeZoneWidthPx())
                stopEdgeHold()
                if (edgeDir != 0) {
                    pendingEdgeDir = edgeDir
                    postDelayed(edgeHoldRunnable, HOLD_INITIAL_DELAY_MS)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val curX = event.getX(idx)
                val nowMs = event.eventTime
                val dt = (nowMs - lastMoveUptimeMs).coerceAtLeast(1L)
                val dx = curX - lastTouchX
                lastTouchX = curX
                lastMoveUptimeMs = nowMs

                if (pendingEdgeDir != 0) {
                    val zoneW = edgeZoneWidthPx()
                    val currentZone = resolveEdgeZoneDirection(curX, width.toFloat(), zoneW)
                    val dragThreshold = if (isHoldingEdge) maxOf(zoneW * 1.15f, touchSlop * 2.2f) else touchSlop
                    if (currentZone != pendingEdgeDir && abs(curX - downTouchX) >= dragThreshold) {
                        // User slid out of the arrow button onto the wheel -> switch cleanly to wheel drag
                        stopEdgeHold()
                        isDragging = true
                        dragAccumPx = 0f
                    } else if (!isHoldingEdge && abs(curX - downTouchX) >= touchSlop * 1.4f &&
                        ((pendingEdgeDir == -1 && curX - downTouchX > 0f) || (pendingEdgeDir == 1 && curX - downTouchX < 0f))
                    ) {
                        // Started near edge intending to drag inward across wheel before hold timer fired
                        stopEdgeHold()
                        isDragging = true
                        dragAccumPx = curX - downTouchX
                    } else {
                        return true
                    }
                }

                if (!isDragging && abs(curX - downTouchX) >= touchSlop * 0.5f) {
                    isDragging = true
                }

                val instSpeed = abs(dx) / dt.toFloat()
                smoothedPxPerMs = if (smoothedPxPerMs <= 0f) instSpeed else (smoothedPxPerMs * 0.6f + instSpeed * 0.4f)

                tickOffsetPx += dx
                val (rawSteps, remainder) = consumeDragSteps(dragAccumPx + dx, stepThresholdPx)
                dragAccumPx = remainder
                if (rawSteps != 0) {
                    isDragging = true
                    val mult = computeDragFrameMultiplier(smoothedPxPerMs, density)
                    if (abs(rawSteps) == 1 && mult == 1) {
                        emitSingleFrameStep(if (rawSteps > 0) 1 else -1)
                    } else {
                        emitMultiFrameStep(rawSteps * mult)
                    }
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
                        lastMoveUptimeMs = event.eventTime
                    } else {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val tapEdgeDir = if (pendingEdgeDir != 0 && !isHoldingEdge && !isDragging) pendingEdgeDir else 0
                val wasHoldEdge = isHoldingEdge
                stopEdgeHold()
                isDragging = false
                isPressedDown = false
                smoothedPxPerMs = 0f
                activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false)

                if (tapEdgeDir != 0) {
                    // Clean tap on < or > arrow button: exact 1-frame step
                    tickOffsetPx += tapEdgeDir * tickSpacingPx
                    emitSingleFrameStep(tapEdgeDir)
                    performClick()
                } else if (wasHoldEdge) {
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
                smoothedPxPerMs = 0f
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

    private fun emitSingleFrameStep(direction: Int) {
        val dir = if (direction >= 0) 1 else -1
        val singleHandler = onStepSingleFrame
        if (singleHandler != null) {
            singleHandler.invoke(dir)
        } else {
            onStepFrame?.invoke(dir)
        }
        emitTickHaptic()
    }

    private fun emitMultiFrameStep(steps: Int) {
        val delta = steps.coerceIn(-32, 32)
        if (delta == 0) return
        onStepFrame?.invoke(delta)
        emitTickHaptic()
    }

    private fun emitTickHaptic() {
        val now = SystemClock.uptimeMillis()
        if (now - lastHapticUptimeMs < MIN_HAPTIC_INTERVAL_MS) return
        lastHapticUptimeMs = now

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
        internal const val HOLD_INITIAL_DELAY_MS = 180L
        internal const val HOLD_REPEAT_INTERVAL_MS = 50L
        private const val MIN_HAPTIC_INTERVAL_MS = 42L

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

        internal fun computeHoldFramesPerStep(holdStepIndex: Int): Int {
            return when {
                holdStepIndex < 10 -> 1
                holdStepIndex < 25 -> 2
                holdStepIndex < 45 -> 4
                else -> 8
            }
        }

        internal fun computeDragFrameMultiplier(pxPerMs: Float, density: Float): Int {
            val safeDensity = if (density > 0f) density else 1f
            val dpPerMs = abs(pxPerMs) / safeDensity
            return when {
                dpPerMs < 0.65f -> 1
                dpPerMs < 1.45f -> 2
                else -> 4
            }
        }
    }
}
