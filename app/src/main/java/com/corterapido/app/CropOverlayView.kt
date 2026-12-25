package com.corterapido.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

class CropOverlayView(context: Context) : View(context) {

    var leftFrac: Float = 0.05f
        private set
    var topFrac: Float = 0.05f
        private set
    var rightFrac: Float = 0.95f
        private set
    var bottomFrac: Float = 0.95f
        private set

    var onCropRectChanged: ((leftPct: Float, topPct: Float, rightPct: Float, bottomPct: Float) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val minSizeFrac = 0.12f

    private val scrimPaint = Paint().apply {
        color = Color.parseColor("#99000000")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#42A5F5")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * dp
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64B5F6")
        style = Paint.Style.FILL
    }

    private enum class DragHandle {
        NONE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
        LEFT, RIGHT, TOP, BOTTOM, MOVE
    }

    private var activeHandle = DragHandle.NONE
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    fun setRectPercent(left: Float, top: Float, right: Float, bottom: Float) {
        leftFrac = (left / 100f).coerceIn(0f, 1f - minSizeFrac)
        topFrac = (top / 100f).coerceIn(0f, 1f - minSizeFrac)
        rightFrac = (right / 100f).coerceIn(leftFrac + minSizeFrac, 1f)
        bottomFrac = (bottom / 100f).coerceIn(topFrac + minSizeFrac, 1f)
        invalidate()
    }

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID

    fun applyPresetRatio(targetRatio: Float?, contentRatio: Float? = null) {
        if (targetRatio == null || !targetRatio.isFinite() || targetRatio <= 0f) {
            setRectPercent(0f, 0f, 100f, 100f)
            return
        }
        val viewRatio = when {
            contentRatio != null && contentRatio.isFinite() && contentRatio > 0.05f -> contentRatio
            width > 0 && height > 0 -> width.toFloat() / height.toFloat()
            else -> {
                setRectPercent(0f, 0f, 100f, 100f)
                return
            }
        }
        if (viewRatio > targetRatio) {
            val fracW = (targetRatio / viewRatio).coerceIn(minSizeFrac, 1f)
            val margin = (1f - fracW) / 2f
            leftFrac = margin
            rightFrac = 1f - margin
            topFrac = 0f
            bottomFrac = 1f
        } else {
            val fracH = (viewRatio / targetRatio).coerceIn(minSizeFrac, 1f)
            val margin = (1f - fracH) / 2f
            leftFrac = 0f
            rightFrac = 1f
            topFrac = margin
            bottomFrac = 1f - margin
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val l = leftFrac * width
        val t = topFrac * height
        val r = rightFrac * width
        val b = bottomFrac * height

        // Dimmed outside regions
        canvas.drawRect(0f, 0f, width.toFloat(), t, scrimPaint)
        canvas.drawRect(0f, b, width.toFloat(), height.toFloat(), scrimPaint)
        canvas.drawRect(0f, t, l, b, scrimPaint)
        canvas.drawRect(r, t, width.toFloat(), b, scrimPaint)

        // Rule of thirds grid
        val thirdW = (r - l) / 3f
        val thirdH = (b - t) / 3f
        canvas.drawLine(l + thirdW, t, l + thirdW, b, gridPaint)
        canvas.drawLine(l + thirdW * 2f, t, l + thirdW * 2f, b, gridPaint)
        canvas.drawLine(l, t + thirdH, r, t + thirdH, gridPaint)
        canvas.drawLine(l, t + thirdH * 2f, r, t + thirdH * 2f, gridPaint)

        // Border
        canvas.drawRect(l, t, r, b, borderPaint)

        // Corner handles
        val radius = 7f * dp
        canvas.drawCircle(l, t, radius, cornerPaint)
        canvas.drawCircle(r, t, radius, cornerPaint)
        canvas.drawCircle(l, b, radius, cornerPaint)
        canvas.drawCircle(r, b, radius, cornerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0 || height <= 0) return false
        val l = leftFrac * width
        val t = topFrac * height
        val r = rightFrac * width
        val b = bottomFrac * height
        val slop = 26f * dp

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                val x = event.x
                val y = event.y
                lastTouchX = x
                lastTouchY = y
                val corners = listOf(
                    DragHandle.TOP_LEFT to Pair(abs(x - l), abs(y - t)),
                    DragHandle.TOP_RIGHT to Pair(abs(x - r), abs(y - t)),
                    DragHandle.BOTTOM_LEFT to Pair(abs(x - l), abs(y - b)),
                    DragHandle.BOTTOM_RIGHT to Pair(abs(x - r), abs(y - b))
                ).filter { (_, d) -> d.first <= slop && d.second <= slop }
                activeHandle = if (corners.isNotEmpty()) {
                    corners.minByOrNull { (_, d) -> d.first * d.first + d.second * d.second }!!.first
                } else when {
                    abs(x - l) <= slop && y in t..b -> DragHandle.LEFT
                    abs(x - r) <= slop && y in t..b -> DragHandle.RIGHT
                    abs(y - t) <= slop && x in l..r -> DragHandle.TOP
                    abs(y - b) <= slop && x in l..r -> DragHandle.BOTTOM
                    x in l..r && y in t..b -> DragHandle.MOVE
                    else -> DragHandle.NONE
                }
                if (activeHandle != DragHandle.NONE) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeHandle == DragHandle.NONE) return false
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val curX = event.getX(idx)
                val curY = event.getY(idx)
                val dx = (curX - lastTouchX) / width
                val dy = (curY - lastTouchY) / height
                lastTouchX = curX
                lastTouchY = curY

                when (activeHandle) {
                    DragHandle.TOP_LEFT -> {
                        leftFrac = (leftFrac + dx).coerceIn(0f, rightFrac - minSizeFrac)
                        topFrac = (topFrac + dy).coerceIn(0f, bottomFrac - minSizeFrac)
                    }
                    DragHandle.TOP_RIGHT -> {
                        rightFrac = (rightFrac + dx).coerceIn(leftFrac + minSizeFrac, 1f)
                        topFrac = (topFrac + dy).coerceIn(0f, bottomFrac - minSizeFrac)
                    }
                    DragHandle.BOTTOM_LEFT -> {
                        leftFrac = (leftFrac + dx).coerceIn(0f, rightFrac - minSizeFrac)
                        bottomFrac = (bottomFrac + dy).coerceIn(topFrac + minSizeFrac, 1f)
                    }
                    DragHandle.BOTTOM_RIGHT -> {
                        rightFrac = (rightFrac + dx).coerceIn(leftFrac + minSizeFrac, 1f)
                        bottomFrac = (bottomFrac + dy).coerceIn(topFrac + minSizeFrac, 1f)
                    }
                    DragHandle.LEFT -> leftFrac = (leftFrac + dx).coerceIn(0f, rightFrac - minSizeFrac)
                    DragHandle.RIGHT -> rightFrac = (rightFrac + dx).coerceIn(leftFrac + minSizeFrac, 1f)
                    DragHandle.TOP -> topFrac = (topFrac + dy).coerceIn(0f, bottomFrac - minSizeFrac)
                    DragHandle.BOTTOM -> bottomFrac = (bottomFrac + dy).coerceIn(topFrac + minSizeFrac, 1f)
                    DragHandle.MOVE -> {
                        val w = rightFrac - leftFrac
                        val h = bottomFrac - topFrac
                        val newL = (leftFrac + dx).coerceIn(0f, 1f - w)
                        val newT = (topFrac + dy).coerceIn(0f, 1f - h)
                        leftFrac = newL
                        rightFrac = newL + w
                        topFrac = newT
                        bottomFrac = newT + h
                    }
                    DragHandle.NONE -> Unit
                }
                invalidate()
                onCropRectChanged?.invoke(
                    leftFrac * 100f,
                    topFrac * 100f,
                    rightFrac * 100f,
                    bottomFrac * 100f
                )
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                if (event.getPointerId(pointerIndex) == activePointerId) {
                    val newIndex = if (pointerIndex == 0) 1 else 0
                    if (newIndex < event.pointerCount) {
                        activePointerId = event.getPointerId(newIndex)
                        lastTouchX = event.getX(newIndex)
                        lastTouchY = event.getY(newIndex)
                    } else {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeHandle = DragHandle.NONE
                activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
