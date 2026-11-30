package com.elena.kodi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * Bila VR hidup: kandungan (child) diukur separuh lebar, kemudian dilukis dua kali
 * (mata kiri + mata kanan) supaya app boleh dilihat dalam goggle VR.
 */
class VrContainer(ctx: Context) : FrameLayout(ctx) {
    private var vr = false
    private var scale = 1f
    private var sep = 0
    private var vOff = 0

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun configure(vr: Boolean, scale: Float, sep: Int, vOff: Int) {
        val relayout = this.vr != vr
        this.vr = vr
        this.scale = scale.coerceIn(0.3f, 1.2f)
        if (vr) requestLayout()
        this.sep = sep
        this.vOff = vOff
        if (relayout) requestLayout()
        invalidate()
    }

    private var touchEye = 0

    /** In VR mode the UI is drawn twice; map a touch on either eye back to UI coordinates. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!vr) return super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) touchEye = if (ev.x < width / 2f) 0 else 1
        val hw = width / 2f
        val shift = if (touchEye == 0) sep else -sep
        val e = MotionEvent.obtain(ev)
        val m = Matrix()
        m.postTranslate(-(touchEye * hw + shift), -vOff.toFloat())
        m.postScale(1f / scale, 1f / scale)
        e.transform(m)
        val r = super.dispatchTouchEvent(e)
        e.recycle()
        return r
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!vr) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        // Lay out on a larger "virtual" canvas, then shrink it to fill one eye exactly.
        val cw = MeasureSpec.makeMeasureSpec((w / 2f / scale).toInt(), MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec((h / scale).toInt(), MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!vr) {
            super.dispatchDraw(canvas)
            return
        }
        val hw = width / 2f
        for (eye in 0..1) {
            canvas.save()
            canvas.clipRect(eye * hw, 0f, (eye + 1) * hw, height.toFloat())
            val shift = if (eye == 0) sep else -sep
            canvas.translate(eye * hw + shift, vOff.toFloat())
            canvas.scale(scale, scale)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
    }
}
