package com.moyue.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max
import kotlin.math.min

open class ImageZoomView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class FitMode { WIDTH, CENTER }

    private val drawMatrix = Matrix()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var baseScale = 1f
    private var scale = 1f
    private var translateX = 0f
    private var translateY = 0f
    private var minScale = 1f
    private var maxScale = 5f

    var fitMode: FitMode = FitMode.CENTER
        set(value) {
            field = value
            resetTransform()
        }
    var canvasColor: Int = Color.BLACK
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var doubleTapZoomEnabled: Boolean = true
    var onTapOutsideImage: (() -> Unit)? = null
    var onZoomChanged: ((Float) -> Unit)? = null

    fun setBitmapColorFilter(filter: ColorFilter?) {
        bitmapPaint.colorFilter = filter
        invalidate()
    }

    fun currentZoomRatio(): Float = if (minScale > 0f) scale / minScale else 1f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val oldScale = scale
            scale = (scale * detector.scaleFactor).coerceIn(minScale, maxScale)
            val ratio = scale / oldScale
            translateX = detector.focusX - ratio * (detector.focusX - translateX)
            translateY = detector.focusY - ratio * (detector.focusY - translateY)
            clampTranslation()
            invalidate()
            onZoomChanged?.invoke(currentZoomRatio())
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            if (scaleDetector.isInProgress) return false
            translateX -= distanceX
            translateY -= distanceY
            clampTranslation()
            invalidate()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            performLongClick()
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (!isPointInsideImage(e.x, e.y)) {
                onTapOutsideImage?.invoke()
                return true
            }
            return false
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!doubleTapZoomEnabled) return false
            if (scale > minScale * 1.4f) {
                scale = minScale
                centerImage()
            } else {
                val target = (scale * 2.5f).coerceAtMost(maxScale)
                val ratio = target / scale
                translateX = e.x - ratio * (e.x - translateX)
                translateY = e.y - ratio * (e.y - translateY)
                scale = target
            }
            clampTranslation()
            invalidate()
            onZoomChanged?.invoke(currentZoomRatio())
            return true
        }
    })

    fun setImageBitmap(value: Bitmap?) {
        bitmap = value
        if (value == null) {
            scale = 1f
            invalidate()
            return
        }
        resetTransform()
        invalidate()
    }

    /**
     * 在保持当前缩放倍数与平移视口完全不变的前提下替换更高清的同比例 Bitmap（供 PDF 放大高清重绘使用）。
     */
    fun swapBitmapPreservingTransform(newBmp: Bitmap) {
        val old = bitmap
        if (old == null || old.width <= 0 || newBmp.width <= 0) {
            setImageBitmap(newBmp)
            return
        }
        val ratio = old.width.toFloat() / newBmp.width.toFloat()
        bitmap = newBmp
        baseScale *= ratio
        minScale = baseScale
        maxScale = (baseScale * 6f).coerceAtMost(8f).coerceAtLeast(baseScale * 2f)
        scale *= ratio
        clampTranslation()
        invalidate()
    }

    fun currentBitmap(): Bitmap? = bitmap

    fun isZoomed(): Boolean = scale > minScale * 1.05f

    fun clearImage() {
        bitmap = null
        invalidate()
    }

    private fun resetTransform() {
        val bmp = bitmap ?: return
        if (width <= 0 || height <= 0) return
        baseScale = when (fitMode) {
            FitMode.WIDTH -> width.toFloat() / bmp.width
            FitMode.CENTER -> min(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        }
        if (baseScale <= 0f || !baseScale.isFinite()) baseScale = 1f
        minScale = baseScale
        maxScale = (baseScale * 6f).coerceAtMost(8f).coerceAtLeast(baseScale * 2f)
        scale = baseScale
        centerImage()
    }

    private fun isPointInsideImage(x: Float, y: Float): Boolean {
        val bmp = bitmap ?: return false
        val left = translateX
        val top = translateY
        val right = left + bmp.width * scale
        val bottom = top + bmp.height * scale
        return x >= left && x <= right && y >= top && y <= bottom
    }

    private fun centerImage() {
        val bmp = bitmap ?: return
        val scaledW = bmp.width * scale
        val scaledH = bmp.height * scale
        translateX = (width - scaledW) / 2f
        translateY = when (fitMode) {
            FitMode.WIDTH -> if (scaledH <= height) (height - scaledH) / 2f else 0f
            FitMode.CENTER -> (height - scaledH) / 2f
        }
        clampTranslation()
    }

    private fun clampTranslation() {
        val bmp = bitmap ?: return
        val scaledW = bmp.width * scale
        val scaledH = bmp.height * scale
        translateX = if (scaledW <= width) {
            (width - scaledW) / 2f
        } else {
            translateX.coerceIn(width - scaledW, 0f)
        }
        translateY = if (scaledH <= height) {
            (height - scaledH) / 2f
        } else {
            translateY.coerceIn(height - scaledH, 0f)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetTransform()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(canvasColor)
        val bmp = bitmap ?: return
        drawMatrix.reset()
        drawMatrix.setScale(scale, scale)
        drawMatrix.postTranslate(translateX, translateY)
        canvas.drawBitmap(bmp, drawMatrix, bitmapPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }
}
