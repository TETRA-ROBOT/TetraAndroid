package com.hyulimrobot.tetra

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * 원형 가상 조이스틱. 손을 떼면 중앙으로 복귀한다.
 * 출력값 x(오른쪽 +), y(위쪽 +)는 -1.0 ~ 1.0 으로 정규화되며 데드존 안에서는 0 이다.
 */
class JoystickView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    fun interface OnMoveListener {
        fun onMove(x: Float, y: Float, isTouching: Boolean)
    }

    var onMoveListener: OnMoveListener? = null

    var normalizedX = 0f
        private set
    var normalizedY = 0f
        private set
    var isTouching = false
        private set

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = themeColor(com.google.android.material.R.attr.colorOnSurface, 0x26)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2
        color = themeColor(com.google.android.material.R.attr.colorOnSurface, 0x99)
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = themeColor(androidx.appcompat.R.attr.colorPrimary, 0xFF)
    }

    private var centerX = 0f
    private var centerY = 0f
    private var baseRadius = 0f
    private var knobRadius = 0f
    private var knobX = 0f
    private var knobY = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        centerX = w / 2f
        centerY = h / 2f
        val half = min(w, h) / 2f
        knobRadius = half * 0.3f
        baseRadius = half - knobRadius
        resetKnob()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawCircle(centerX, centerY, baseRadius, basePaint)
        canvas.drawCircle(centerX, centerY, baseRadius, ringPaint)
        canvas.drawCircle(centerX, centerY, baseRadius * DEAD_ZONE, ringPaint)
        canvas.drawCircle(knobX, knobY, knobRadius, knobPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isTouching = true
                moveKnob(event.x, event.y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release()
        }
        return true
    }

    /** 손을 떼거나 정지 버튼을 눌렀을 때 중앙 복귀 + 0 값 통지 */
    fun release() {
        isTouching = false
        resetKnob()
        notifyMove()
    }

    private fun moveKnob(x: Float, y: Float) {
        if (baseRadius <= 0f) return
        var dx = x - centerX
        var dy = y - centerY
        val dist = hypot(dx, dy)
        if (dist > baseRadius) {
            dx *= baseRadius / dist
            dy *= baseRadius / dist
        }
        knobX = centerX + dx
        knobY = centerY + dy

        val len = hypot(dx, dy)
        val ratio = (len / baseRadius).coerceIn(0f, 1f)
        if (ratio < DEAD_ZONE) {
            normalizedX = 0f
            normalizedY = 0f
        } else {
            // 데드존 바깥을 0~1 로 다시 매핑해 저속 미세 조작이 가능하게 함
            val scaled = (ratio - DEAD_ZONE) / (1f - DEAD_ZONE)
            normalizedX = dx / len * scaled
            normalizedY = -dy / len * scaled
        }
        invalidate()
        notifyMove()
    }

    private fun resetKnob() {
        knobX = centerX
        knobY = centerY
        normalizedX = 0f
        normalizedY = 0f
        invalidate()
    }

    private fun notifyMove() {
        onMoveListener?.onMove(normalizedX, normalizedY, isTouching)
    }

    private fun themeColor(attr: Int, alpha: Int): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(attr, tv, true)
        return (tv.data and 0x00FFFFFF) or (alpha shl 24)
    }

    companion object {
        private const val DEAD_ZONE = 0.12f
    }
}
