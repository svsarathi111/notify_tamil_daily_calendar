package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/**
 * Lightweight pinch-to-zoom, pan, and double-tap ImageView with crisp matrix bounds clamping.
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    var onSingleTapListener: (() -> Unit)? = null

    private val matrixValues = FloatArray(9)
    private val imageMatrixState = Matrix()
    private val lastTouch = PointF()

    private var currentScale = 1f
    private var minScale = 1f
    private var maxScale = 5f
    private var fitScale = 1f
    private var isDragging = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val nextScale = (currentScale * factor).coerceIn(minScale, maxScale)
                val appliedFactor = nextScale / currentScale
                currentScale = nextScale
                imageMatrixState.postScale(appliedFactor, appliedFactor, detector.focusX, detector.focusY)
                clampTranslation()
                imageMatrix = imageMatrixState
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onSingleTapListener?.invoke()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > 1.25f) {
                    resetZoom()
                } else {
                    val targetScale = 2.5f.coerceAtMost(maxScale)
                    val factor = targetScale / currentScale
                    currentScale = targetScale
                    imageMatrixState.postScale(factor, factor, e.x, e.y)
                    clampTranslation()
                    imageMatrix = imageMatrixState
                }
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        post { fitImageToView() }
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        post { fitImageToView() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            fitImageToView()
        }
    }

    fun resetZoom() {
        fitImageToView()
    }

    private fun fitImageToView() {
        val d = drawable ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val imgW = d.intrinsicWidth.toFloat()
        val imgH = d.intrinsicHeight.toFloat()
        if (viewW <= 0f || viewH <= 0f || imgW <= 0f || imgH <= 0f) return

        val scaleX = viewW / imgW
        val scaleY = viewH / imgH
        fitScale = minOf(scaleX, scaleY)
        currentScale = 1f

        imageMatrixState.reset()
        imageMatrixState.postScale(fitScale, fitScale)
        val dx = (viewW - imgW * fitScale) / 2f
        val dy = (viewH - imgH * fitScale) / 2f
        imageMatrixState.postTranslate(dx, dy)
        imageMatrix = imageMatrixState
    }

    private fun clampTranslation() {
        val d = drawable ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val scaledW = d.intrinsicWidth * fitScale * currentScale
        val scaledH = d.intrinsicHeight * fitScale * currentScale

        imageMatrixState.getValues(matrixValues)
        var tx = matrixValues[Matrix.MTRANS_X]
        var ty = matrixValues[Matrix.MTRANS_Y]

        tx = if (scaledW <= viewW) {
            (viewW - scaledW) / 2f
        } else {
            tx.coerceIn(viewW - scaledW, 0f)
        }

        ty = if (scaledH <= viewH) {
            (viewH - scaledH) / 2f
        } else {
            ty.coerceIn(viewH - scaledH, 0f)
        }

        matrixValues[Matrix.MTRANS_X] = tx
        matrixValues[Matrix.MTRANS_Y] = ty
        imageMatrixState.setValues(matrixValues)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouch.set(event.x, event.y)
                isDragging = true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress && currentScale > 1.01f) {
                    val dx = event.x - lastTouch.x
                    val dy = event.y - lastTouch.y
                    imageMatrixState.postTranslate(dx, dy)
                    clampTranslation()
                    imageMatrix = imageMatrixState
                    lastTouch.set(event.x, event.y)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> {
                isDragging = false
            }
        }
        return true
    }
}
