package com.corterapido.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class TimelineTrimView(context: Context) : View(context) {

    var durationMs: Long = 30_000L
        private set
    var startMs: Long = 0L
        private set
    var endMs: Long = 30_000L
        private set
    private var playheadMs: Long = 0L

    var onRangeChanged: ((startMs: Long, endMs: Long, fromUser: Boolean) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val trackHeight = 46f * dp
    private val previewBarHeight = 36f * dp
    private val gapBetweenBars = 12f * dp
    private val horizontalPadding = 16f * dp
    private val topPadding = 10f * dp
    private val knobRadius = 6.5f * dp
    private val cornerRadius = 10f * dp

    private val outerTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8A8F99")
        style = Paint.Style.FILL
    }
    private val activeTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#13171C")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00BCD4")
        style = Paint.Style.FILL
        strokeWidth = 3f * dp
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFB300")
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
    }
    private val newVideoFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E6166")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13.5f * dp
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private var draggingMode = 0 // 0 = none, 1 = start, 2 = end

    fun setDurationAndRange(totalMs: Long, start: Long, end: Long, notify: Boolean = false) {
        durationMs = max(1000L, totalMs)
        startMs = start.coerceIn(0L, durationMs - 100L)
        endMs = end.coerceIn(startMs + 100L, durationMs)
        invalidate()
        if (notify) {
            onRangeChanged?.invoke(startMs, endMs, false)
        }
    }

    fun updateRange(start: Long, end: Long, notify: Boolean = false) {
        val safeStart = start.coerceIn(0L, max(0L, durationMs - 100L))
        val safeEnd = end.coerceIn(min(durationMs, safeStart + 100L), durationMs)
        startMs = safeStart
        endMs = safeEnd
        invalidate()
        if (notify) {
            onRangeChanged?.invoke(startMs, endMs, false)
        }
    }

    fun updatePlayhead(currentMs: Long) {
        playheadMs = currentMs.coerceIn(0L, durationMs)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (topPadding * 2 + trackHeight + gapBetweenBars + previewBarHeight + 8f * dp).toInt()
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, resolveSize(desiredHeight, heightMeasureSpec))
    }

    private fun usableLeft() = horizontalPadding
    private fun usableRight() = (width - horizontalPadding).coerceAtLeast(usableLeft() + 1f)
    private fun usableWidth() = usableRight() - usableLeft()

    private fun msToX(ms: Long): Float {
        val frac = (ms.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        return usableLeft() + frac * usableWidth()
    }

    private fun xToMs(x: Float): Long {
        val frac = ((x - usableLeft()) / usableWidth()).coerceIn(0f, 1f)
        return (frac * durationMs).toLong()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = usableLeft()
        val right = usableRight()
        val trackTop = topPadding
        val trackBottom = trackTop + trackHeight
        val startX = msToX(startMs)
        val endX = msToX(endMs)

        // Full bar background (dimmed outside regions)
        val trackRect = RectF(left, trackTop, right, trackBottom)
        canvas.drawRoundRect(trackRect, cornerRadius, cornerRadius, outerTrackPaint)

        // Active middle region
        val activeRect = RectF(startX, trackTop, endX, trackBottom)
        canvas.drawRect(activeRect, activeTrackPaint)

        // Outer border
        canvas.drawRoundRect(trackRect, cornerRadius, cornerRadius, borderPaint)

        // Playhead indicator
        val playX = msToX(playheadMs)
        canvas.drawLine(playX, trackTop + 2f * dp, playX, trackBottom - 2f * dp, playheadPaint)

        // Start handle (cyan line + top & bottom knobs)
        canvas.drawLine(startX, trackTop, startX, trackBottom, handlePaint)
        canvas.drawCircle(startX, trackTop, knobRadius, handlePaint)
        canvas.drawCircle(startX, trackBottom, knobRadius, handlePaint)

        // End handle (cyan line + top & bottom knobs)
        canvas.drawLine(endX, trackTop, endX, trackBottom, handlePaint)
        canvas.drawCircle(endX, trackTop, knobRadius, handlePaint)
        canvas.drawCircle(endX, trackBottom, knobRadius, handlePaint)

        // Bottom "Novo vídeo!" preview bar aligned with [startX..endX]
        val previewTop = trackBottom + gapBetweenBars
        val previewBottom = previewTop + previewBarHeight
        val minPreviewW = 84f * dp
        var pLeft = startX
        var pRight = endX
        if (pRight - pLeft < minPreviewW) {
            val mid = (pLeft + pRight) / 2f
            pLeft = (mid - minPreviewW / 2f).coerceIn(left, right - minPreviewW)
            pRight = pLeft + minPreviewW
        }
        val previewRect = RectF(pLeft, previewTop, pRight, previewBottom)
        canvas.drawRoundRect(previewRect, cornerRadius, cornerRadius, newVideoFillPaint)
        canvas.drawRoundRect(previewRect, cornerRadius, cornerRadius, borderPaint)

        val clipSec = (endMs - startMs) / 1000.0
        val label = if (pRight - pLeft >= 135f * dp) {
            String.format("Novo vídeo! (%.1fs)", clipSec)
        } else {
            String.format("%.1fs", clipSec)
        }
        val textY = previewRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label, previewRect.centerX(), textY, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val touchSlopPx = 28f * dp
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val startX = msToX(startMs)
                val endX = msToX(endMs)
                val distStart = abs(event.x - startX)
                val distEnd = abs(event.x - endX)
                draggingMode = when {
                    distStart <= touchSlopPx && distStart <= distEnd -> 1
                    distEnd <= touchSlopPx -> 2
                    event.x < (startX + endX) / 2f -> 1
                    else -> 2
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                handleDrag(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingMode != 0) {
                    handleDrag(event.x)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingMode = 0
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleDrag(x: Float) {
        val targetMs = xToMs(x)
        val minGapMs = 100L
        if (draggingMode == 1) {
            startMs = targetMs.coerceIn(0L, max(0L, endMs - minGapMs))
        } else if (draggingMode == 2) {
            endMs = targetMs.coerceIn(min(durationMs, startMs + minGapMs), durationMs)
        }
        invalidate()
        onRangeChanged?.invoke(startMs, endMs, true)
    }
}
