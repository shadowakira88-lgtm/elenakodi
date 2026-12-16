package com.elena.kodi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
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
    private var fl = 0f
    private var ft = 0f
    private var fw = 1f
    private var fh = 1f
    private var guide = false
    private val guidePaint = Paint().apply {
        style = Paint.Style.STROKE
        color = Color.YELLOW
        isAntiAlias = true
    }

    init {
        clipChildren = false
        clipToPadding = false
    }

    /** frame = [left, top, right, bottom] as fractions of one eye's region. */
    fun configure(vr: Boolean, scale: Float, off: IntArray, frame: FloatArray, guide: Boolean = false) {
        val sc = scale.coerceIn(0.3f, 1.6f)
        val relayout = this.vr != vr || this.scale != sc
        this.vr = vr
        this.scale = sc
        this.off = off
        this.fl = frame[0].coerceIn(0f, 0.9f)
        this.ft = frame[1].coerceIn(0f, 0.9f)
        this.fw = (frame[2] - frame[0]).coerceIn(0.2f, 1f)
        this.fh = (frame[3] - frame[1]).coerceIn(0.2f, 1f)
        this.guide = guide && vr
        if (relayout) requestLayout()
        invalidate()
    }

    private fun regionW(): Float = if (vr) width / 2f else width.toFloat()

    private fun originX(eye: Int): Float = eye * regionW() + regionW() * fl + off[eye * 2]
    private fun originY(eye: Int): Float = height * ft + off[eye * 2 + 1]

    private var touchEye = 0

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            touchEye = if (vr && ev.x >= width / 2f) 1 else 0
        }
        val e = MotionEvent.obtain(ev)
        val m = Matrix()
        m.postTranslate(-originX(touchEye), -originY(touchEye))
        m.postScale(1f / (scale * fw), 1f / (scale * fh))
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
            canvas.scale(scale * fw, scale * fh)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
        if (guide) drawGuide(canvas, rw, eyes)
    }

    /** Outline of the frame of each eye (+ a centre cross) to match against the goggles' lens frame. */
    private fun drawGuide(canvas: Canvas, rw: Float, eyes: Int) {
        val d = resources.displayMetrics.density
        guidePaint.strokeWidth = 2f * d
        for (eye in 0 until eyes) {
            val x0 = originX(eye)
            val y0 = originY(eye)
            val x1 = x0 + rw * fw
            val y1 = y0 + height * fh
            canvas.save()
            canvas.clipRect(eye * rw, 0f, (eye + 1) * rw, height.toFloat())
            canvas.drawRect(x0, y0, x1, y1, guidePaint)
            val cx = (x0 + x1) / 2f
            val cy = (y0 + y1) / 2f
            canvas.drawLine(cx - 12f * d, cy, cx + 12f * d, cy, guidePaint)
            canvas.drawLine(cx, cy - 12f * d, cx, cy + 12f * d, guidePaint)
            canvas.restore()
        }
    }
}
