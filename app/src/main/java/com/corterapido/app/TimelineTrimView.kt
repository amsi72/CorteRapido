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
    private var removedRanges: List<Pair<Long, Long>> = emptyList()
    private var pendingRemoveStartMs: Long? = null

    var onRangeChanged: ((startMs: Long, endMs: Long, fromUser: Boolean) -> Unit)? = null
    var onHandleScrubbed: ((targetMs: Long) -> Unit)? = null
    var onHandleScrubEnded: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private var trackHeight = 28f * dp
    private var previewBarHeight = 22f * dp
    private var gapBetweenBars = 5f * dp
    private val horizontalPadding = 12f * dp
    private var topPadding = 5f * dp
    private var knobRadius = 5.5f * dp

    fun setCompact(compact: Boolean) {
        if (compact) {
            trackHeight = 20f * dp
            previewBarHeight = 18f * dp
            gapBetweenBars = 3f * dp
            topPadding = 3f * dp
            knobRadius = 4.5f * dp
            textPaint.textSize = 10.5f * dp
        } else {
            trackHeight = 28f * dp
            previewBarHeight = 22f * dp
            gapBetweenBars = 5f * dp
            topPadding = 5f * dp
            knobRadius = 5.5f * dp
            textPaint.textSize = 12f * dp
        }
        requestLayout()
        invalidate()
    }
    private val cornerRadius = 8f * dp

    private val outerTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B")
        style = Paint.Style.FILL
    }
    private val activeTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F1722")
        style = Paint.Style.FILL
    }
    private val keptSegmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1B4978")
        style = Paint.Style.FILL
    }
    private val removedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99EF5350")
        style = Paint.Style.FILL
    }
    private val removedStripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCF44336")
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
    }
    private val removedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EF5350")
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * dp
    }
    private val pendingRemoveFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55EF5350")
        style = Paint.Style.FILL
    }
    private val pendingRemoveLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5252")
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * dp
    }
    private val pendingRemoveDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5252")
        style = Paint.Style.FILL
    }
    private val magnetJointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#42A5F5")
        style = Paint.Style.FILL
    }
    private val magnetLinkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * dp
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * dp
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#42A5F5")
        style = Paint.Style.FILL
        strokeWidth = 2.8f * dp
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#90CAF9")
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
    }
    private val newVideoFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#194B7A")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * dp
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private var draggingMode = 0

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

    fun setRemovedRanges(ranges: List<Pair<Long, Long>>) {
        removedRanges = SegmentRemover.normalizeRemovedRanges(durationMs, ranges)
        invalidate()
    }

    fun getRemovedRanges(): List<Pair<Long, Long>> = removedRanges

    fun setPendingRemoveStart(ms: Long?) {
        pendingRemoveStartMs = ms?.coerceIn(0L, durationMs)
        invalidate()
    }

    fun updatePlayhead(currentMs: Long) {
        playheadMs = currentMs.coerceIn(0L, durationMs)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (topPadding * 2 + trackHeight + gapBetweenBars + previewBarHeight + 4f * dp).toInt()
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

        val trackRect = RectF(left, trackTop, right, trackBottom)
        canvas.drawRoundRect(trackRect, cornerRadius, cornerRadius, outerTrackPaint)

        val activeRect = RectF(startX, trackTop, endX, trackBottom)
        if (removedRanges.isNotEmpty()) {
            canvas.drawRect(activeRect, keptSegmentPaint)
            val stripeSpacing = 7f * dp
            for ((remStart, remEnd) in removedRanges) {
                val rLeft = msToX(remStart)
                val rRight = msToX(remEnd)
                if (rRight <= rLeft + 1f) continue
                val remRect = RectF(rLeft, trackTop, rRight, trackBottom)
                canvas.save()
                canvas.clipRect(remRect)
                canvas.drawRect(remRect, removedFillPaint)
                var sx = rLeft - trackHeight
                while (sx < rRight + trackHeight) {
                    canvas.drawLine(sx, trackBottom, sx + trackHeight, trackTop, removedStripePaint)
                    sx += stripeSpacing
                }
                canvas.restore()
                canvas.drawRect(remRect, removedBorderPaint)

                // Draw compact magnetic joint markers at edges where kept parts rejoin
                val jointR = 4.5f * dp
                val midY = (trackTop + trackBottom) / 2f
                if (rLeft > startX + 2f * dp) {
                    canvas.drawCircle(rLeft, midY, jointR, magnetJointPaint)
                    canvas.drawCircle(rLeft, midY, jointR * 0.48f, magnetLinkPaint)
                }
                if (rRight < endX - 2f * dp) {
                    canvas.drawCircle(rRight, midY, jointR, magnetJointPaint)
                    canvas.drawCircle(rRight, midY, jointR * 0.48f, magnetLinkPaint)
                }
            }
        } else {
            canvas.drawRect(activeRect, activeTrackPaint)
        }

        // Draw live open removal mark preview while waiting for closing mark
        val pendingStart = pendingRemoveStartMs
        if (pendingStart != null) {
            val pX = msToX(pendingStart)
            val playXPreview = msToX(playheadMs)
            if (playXPreview > pX + 1f) {
                canvas.drawRect(RectF(pX, trackTop, playXPreview, trackBottom), pendingRemoveFillPaint)
            }
            canvas.drawLine(pX, trackTop, pX, trackBottom, pendingRemoveLinePaint)
            canvas.drawCircle(pX, trackTop, knobRadius * 0.9f, pendingRemoveDotPaint)
            canvas.drawCircle(pX, trackBottom, knobRadius * 0.9f, pendingRemoveDotPaint)
        }

        canvas.drawRoundRect(trackRect, cornerRadius, cornerRadius, borderPaint)

        val playX = msToX(playheadMs)
        canvas.drawLine(playX, trackTop + 2f * dp, playX, trackBottom - 2f * dp, playheadPaint)

        canvas.drawLine(startX, trackTop, startX, trackBottom, handlePaint)
        canvas.drawCircle(startX, trackTop, knobRadius, handlePaint)
        canvas.drawCircle(startX, trackBottom, knobRadius, handlePaint)

        canvas.drawLine(endX, trackTop, endX, trackBottom, handlePaint)
        canvas.drawCircle(endX, trackTop, knobRadius, handlePaint)
        canvas.drawCircle(endX, trackBottom, knobRadius, handlePaint)

        val previewTop = trackBottom + gapBetweenBars
        val previewBottom = previewTop + previewBarHeight
        val trackSpan = (right - left).coerceAtLeast(1f)
        val effectiveMinW = (80f * dp).coerceAtMost(trackSpan)
        var pLeft = startX
        var pRight = endX
        if (pRight - pLeft < effectiveMinW) {
            val mid = (pLeft + pRight) / 2f
            pLeft = (mid - effectiveMinW / 2f).coerceIn(left, right - effectiveMinW)
            pRight = pLeft + effectiveMinW
        }
        val previewRect = RectF(pLeft, previewTop, pRight, previewBottom)
        canvas.drawRoundRect(previewRect, cornerRadius, cornerRadius, newVideoFillPaint)
        canvas.drawRoundRect(previewRect, cornerRadius, cornerRadius, borderPaint)

        val finalDurationMs = if (removedRanges.isNotEmpty()) {
            SegmentRemover.computeFinalDurationMs(
                durationMs = durationMs,
                removedRanges = removedRanges,
                rangeStartMs = startMs,
                rangeEndMs = endMs
            )
        } else {
            (endMs - startMs).coerceAtLeast(0L)
        }
        val clipSec = finalDurationMs / 1000.0
        val label = if (pRight - pLeft >= 125f * dp) {
            context.getString(R.string.new_video_duration_badge, clipSec)
        } else {
            String.format("%.1fs", clipSec)
        }
        val textY = previewRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label, previewRect.centerX(), textY, textPaint)
    }

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val touchSlopPx = 28f * dp
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                val x = event.x
                val startX = msToX(startMs)
                val endX = msToX(endMs)
                val distStart = abs(x - startX)
                val distEnd = abs(x - endX)
                draggingMode = when {
                    distStart <= touchSlopPx && distStart <= distEnd -> 1
                    distEnd <= touchSlopPx -> 2
                    x < (startX + endX) / 2f -> 1
                    else -> 2
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                handleDrag(x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingMode != 0) {
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        handleDrag(event.getX(idx))
                    }
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                if (event.getPointerId(pointerIndex) == activePointerId) {
                    val newIndex = if (pointerIndex == 0) 1 else 0
                    activePointerId = if (newIndex < event.pointerCount) event.getPointerId(newIndex) else MotionEvent.INVALID_POINTER_ID
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDragging = draggingMode != 0
                draggingMode = 0
                activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false)
                if (wasDragging) onHandleScrubEnded?.invoke()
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
        if (draggingMode == 2) {
            onHandleScrubbed?.invoke(endMs)
        } else if (draggingMode == 1) {
            onHandleScrubbed?.invoke(startMs)
        }
    }
}
