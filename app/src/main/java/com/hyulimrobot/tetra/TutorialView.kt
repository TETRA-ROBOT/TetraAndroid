package com.hyulimrobot.tetra

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View

class TutorialView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val backgroundPaint = Paint().apply {
        color = Color.parseColor("#B3000000") // 70% transparent black
    }

    private val transparentPaint = Paint().apply {
        color = Color.TRANSPARENT
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private var targetRect: RectF? = null

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun setTarget(view: View?) {
        if (view == null) {
            targetRect = null
        } else {
            // Get target view's location in window
            val location = IntArray(2)
            view.getLocationInWindow(location)
            
            // Get TutorialView's own location in window to calculate relative offset
            val myLocation = IntArray(2)
            getLocationInWindow(myLocation)
            
            val relativeX = location[0] - myLocation[0]
            val relativeY = location[1] - myLocation[1]
            
            targetRect = RectF(
                relativeX.toFloat() - 10,
                relativeY.toFloat() - 10,
                (relativeX + view.width).toFloat() + 10,
                (relativeY + view.height).toFloat() + 10
            )
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
        
        targetRect?.let {
            canvas.drawRoundRect(it, 20f, 20f, transparentPaint)
        }
    }
}