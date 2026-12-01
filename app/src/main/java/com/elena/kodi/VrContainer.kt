package com.elena.kodi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * The UI is laid out on a virtual canvas and drawn once (normal) or twice (VR, one per eye).
 * Each view has its own x/y offset so every eye can be calibrated independently.
 */
class VrContainer(ctx: Context) : FrameLayout(ctx) {
    private var vr = false
    private var scale = 1f
    private var off = intArrayOf(0, 0, 0, 0)

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun configure(vr: Boolean, scale: Float, off: IntArray) {
        val relayout = this.vr != vr || this.scale != scale.coerceIn(0.3f, 1.6f)
        this.vr = vr
        this.scale = scale.coerceIn(0.3f, 1.6f)
        this.off = off
        if (relayout) requestLayout()
        invalidate()
    }

    private fun regionW(): Float = if (vr) width / 2f else width.toFloat()

    private var touchEye = 0

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            touchEye = if (vr && ev.x >= width / 2f) 1 else 0
        }
        val dx = off[touchEye * 2]
        val dy = off[touchEye * 2 + 1]
        val e = MotionEvent.obtain(ev)
        val m = Matrix()
        m.postTranslate(-(touchEye * regionW() + dx), -dy.toFloat())
        m.postScale(1f / scale, 1f / scale)
        e.transform(m)
        val r = super.dispatchTouchEvent(e)
        e.recycle()
        return r
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val rw = if (vr) w / 2f else w.toFloat()
        val cw = MeasureSpec.makeMeasureSpec((rw / scale).toInt(), MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec((h / scale).toInt(), MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val rw = regionW()
        val eyes = if (vr) 2 else 1
        for (eye in 0 until eyes) {
            canvas.save()
            canvas.clipRect(eye * rw, 0f, (eye + 1) * rw, height.toFloat())
            canvas.translate(eye * rw + off[eye * 2], off[eye * 2 + 1].toFloat())
            canvas.scale(scale, scale)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
    }
}
