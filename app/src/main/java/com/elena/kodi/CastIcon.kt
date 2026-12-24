package com.elena.kodi

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** The usual "cast" symbol: a screen with three small waves in its bottom-left corner. */
class CastIcon(private val color: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(c: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        p.color = color
        p.strokeWidth = h / 11f
        c.save()
        c.translate(bounds.left.toFloat(), bounds.top.toFloat())
        val m = p.strokeWidth
        // screen outline (open at the bottom-left where the waves are)
        val s = Path()
        s.moveTo(m, h * 0.32f)
        s.lineTo(m, m)
        s.lineTo(w - m, m)
        s.lineTo(w - m, h - m)
        s.lineTo(w * 0.42f, h - m)
        c.drawPath(s, p)
        // three waves
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        c.drawCircle(m + p.strokeWidth * 0.4f, h - m - p.strokeWidth * 0.4f, p.strokeWidth * 0.75f, dot)
        for (k in 1..2) {
            val r = k * h * 0.2f + p.strokeWidth
            val rect = RectF(m - r + p.strokeWidth * 0.4f, h - m - r - p.strokeWidth * 0.4f, m + r + p.strokeWidth * 0.4f, h - m + r - p.strokeWidth * 0.4f)
            c.drawArc(rect, -90f, 90f, false, p)
        }
        c.restore()
    }

    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
