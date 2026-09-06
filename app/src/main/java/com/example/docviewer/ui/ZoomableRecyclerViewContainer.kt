package com.example.docviewer.ui

import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

class ZoomableRecyclerViewContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var scaleFactor = 1.0f
    private val minScale = 1.0f
    private val maxScale = 3.5f

    private var prevX = 0f
    private var prevY = 0f

    var onSingleTapListener: (() -> Unit)? = null

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val oldScale = scaleFactor
            scaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(minScale, maxScale)

            val child = getTargetChild() ?: return true

            // Adjust pivot to gesture focus
            if (oldScale != scaleFactor) {
                child.pivotX = detector.focusX
                child.pivotY = detector.focusY
                child.scaleX = scaleFactor
                child.scaleY = scaleFactor
                clampTranslation()
            }
            return true
        }

        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onSingleTapListener?.invoke()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val child = getTargetChild() ?: return false
            val targetScale = if (scaleFactor > 1.2f) 1.0f else 2.2f

            child.pivotX = e.x
            child.pivotY = e.y

            ValueAnimator.ofFloat(scaleFactor, targetScale).apply {
                duration = 250
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val value = anim.animatedValue as Float
                    scaleFactor = value
                    child.scaleX = value
                    child.scaleY = value
                    if (targetScale == 1.0f) {
                        child.translationX = 0f
                        child.translationY = 0f
                    } else {
                        clampTranslation()
                    }
                }
                start()
            }
            return true
        }
    })

    private fun getTargetChild(): View? {
        return if (childCount > 0) getChildAt(0) else null
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(ev)
        scaleDetector.onTouchEvent(ev)

        val child = getTargetChild()

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                prevX = ev.x
                prevY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (scaleFactor > 1.05f && child != null && !scaleDetector.isInProgress) {
                    val dx = ev.x - prevX
                    val dy = ev.y - prevY

                    child.translationX += dx
                    child.translationY += dy
                    clampTranslation()

                    prevX = ev.x
                    prevY = ev.y

                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                prevX = ev.x
                prevY = ev.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (scaleFactor <= 1.05f) {
                    resetZoomSmoothly()
                }
            }
        }

        return super.dispatchTouchEvent(ev)
    }

    private fun clampTranslation() {
        val child = getTargetChild() ?: return
        val maxTransX = (width * (scaleFactor - 1f)) / 2f
        val maxTransY = (height * (scaleFactor - 1f)) / 2f

        child.translationX = child.translationX.coerceIn(-maxTransX, maxTransX)
        child.translationY = child.translationY.coerceIn(-maxTransY, maxTransY)
    }

    fun resetZoomSmoothly() {
        val child = getTargetChild() ?: return
        if (scaleFactor == 1.0f && child.translationX == 0f && child.translationY == 0f) return

        ValueAnimator.ofFloat(scaleFactor, 1.0f).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                scaleFactor = v
                child.scaleX = v
                child.scaleY = v
                child.translationX *= (v - 1f).coerceAtLeast(0f) / (scaleFactor - 1f).coerceAtLeast(0.01f)
                child.translationY *= (v - 1f).coerceAtLeast(0f) / (scaleFactor - 1f).coerceAtLeast(0.01f)
                if (v == 1.0f) {
                    child.translationX = 0f
                    child.translationY = 0f
                }
            }
            start()
        }
    }
}
