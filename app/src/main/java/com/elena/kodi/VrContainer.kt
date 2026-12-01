package com.elena.kodi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * The UI is laid out once on a virtual canvas (so text never re-wraps) and then drawn scaled:
 * once (normal) or twice (VR, one per eye). boxW/boxH resize the whole view of each eye,
 * which keeps it out of the blind spots of the goggles. Each eye has its own x/y offset.
 */
class VrContainer(ctx: Context) : FrameLayout(ctx) {
    private var vr = false
    private var scale = 1f
    private var off = intArrayOf(0, 0, 0, 0)
    private var boxW = 1f
    private var boxH = 1f

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun configure(vr: Boolean, scale: Float, off: IntArray, boxW: Float, boxH: Float) {
        val sc = scale.coerceIn(0.3f, 1.6f)
        val relayout = this.vr != vr || this.scale != sc
        this.vr = vr
        this.scale = sc
        this.off = off
        this.boxW = boxW.coerceIn(0.3f, 1f)
        this.boxH = boxH.coerceIn(0.3f, 1f)
        if (relayout) requestLayout()
        invalidate()
    }

    private fun regionW(): Float = if (vr) width / 2f else width.toFloat()

    private fun originX(eye: Int): Float = eye * regionW() + (regionW() - regionW() * boxW) / 2f + off[eye * 2]
    private fun originY(eye: Int): Float = (height - height * boxH) / 2f + off[eye * 2 + 1]

    private var touchEye = 0

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            touchEye = if (vr && ev.x >= width / 2f) 1 else 0
        }
        val e = MotionEvent.obtain(ev)
        val m = Matrix()
        m.postTranslate(-originX(touchEye), -originY(touchEye))
        m.postScale(1f / (scale * boxW), 1f / (scale * boxH))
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
        val cw = MeasureSpec.makeMeasureSpec((rw / scale).toInt().coerceAtLeast(1), MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec((h / scale).toInt().coerceAtLeast(1), MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val rw = regionW()
        val eyes = if (vr) 2 else 1
        for (eye in 0 until eyes) {
            canvas.save()
            canvas.clipRect(eye * rw, 0f, (eye + 1) * rw, height.toFloat())
            canvas.translate(originX(eye), originY(eye))
            canvas.scale(scale * boxW, scale * boxH)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
    }
}
