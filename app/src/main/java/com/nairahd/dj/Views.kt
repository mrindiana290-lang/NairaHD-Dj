package com.nairahd.dj

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.*

private fun brush() = Paint(Paint.ANTI_ALIAS_FLAG)

object Marks {
    val hot = Array(2) { FloatArray(8) { -1f } } // frames
    val cue = FloatArray(2)
    val colors = intArrayOf(0xFFE5484D.toInt(), 0xFFF76B15.toInt(), 0xFFE2B808.toInt(), 0xFF30A46C.toInt(),
        0xFF12A594.toInt(), 0xFF3E63DD.toInt(), 0xFF8E4EC6.toInt(), 0xFFD6409F.toInt())

    /** Loop, hot cues, CUE and SET 1 drawn over a waveform. x maps seconds to pixels. */
    fun draw(c: Canvas, p: Paint, d: Int, height: Float, x: (Double) -> Float) {
        val g = Native.grid(d)
        if (g[2] <= 0) return
        val sr = Native.length(d) / g[2]
        val loop = Native.loopRange(d)
        p.style = Paint.Style.FILL
        if (loop[0] >= 0) { p.color = 0x5530E070; c.drawRect(x(loop[0] / sr), 0f, x(loop[1] / sr), height, p) }
        val size = height * 0.42f
        fun flag(sec: Double, color: Int, name: String, low: Boolean) {
            val at = x(sec); val top = if (low) height - size else 0f
            p.color = color; c.drawRect(at - 1.5f, 0f, at + 1.5f, height, p)
            c.drawRect(at, top, at + size, top + size, p)
            p.color = Color.WHITE; p.textSize = size * 0.8f; c.drawText(name, at + size * 0.25f, top + size * 0.8f, p)
        }
        if (g[4] > 0) flag(g[4], 0xFFB000B0.toInt(), "S", true)
        if (cue[d] > 0) flag(cue[d] / sr, 0xFF8A6D00.toInt(), "C", true)
        for (i in 0..7) if (hot[d][i] >= 0) flag(hot[d][i] / sr, colors[i], "${i + 1}", false)
    }
}
private fun View.grab() = parent.requestDisallowInterceptTouchEvent(true)

/** Drag up or down; double-tap returns to the start value. */
class Knob(c: Context, private val name: String, private val start: Float, private val color: Int,
           private val change: (Float) -> Unit) : View(c) {
    private var v = start
    private var lastY = 0f
    private var tapped = 0L
    private val p = brush()
    override fun onDraw(c: Canvas) {
        val r = min(width / 2f, height * 0.36f) - 4
        val cx = width / 2f; val cy = r + 3
        p.style = Paint.Style.FILL; p.color = 0xFF2A2A30.toInt(); c.drawCircle(cx, cy, r, p)
        p.color = color; p.strokeWidth = r * 0.16f
        val a = Math.toRadians(135 + v * 270.0)
        c.drawLine(cx, cy, cx + (r * cos(a)).toFloat(), cy + (r * sin(a)).toFloat(), p)
        p.color = Color.LTGRAY; p.textAlign = Paint.Align.CENTER; p.textSize = minOf(height * 0.2f, width * 0.17f, 11f * resources.displayMetrics.density)
        c.drawText(name, cx, height - 4f, p)
    }
    private fun set(x: Float) { v = x.coerceIn(0f, 1f); change(v); invalidate() }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            grab()
            if (e.eventTime - tapped < 300) set(start)
            tapped = e.eventTime
        } else if (e.actionMasked == MotionEvent.ACTION_MOVE) set(v + (lastY - e.y) / 250f)
        lastY = e.y
        return true
    }
}

/** Relative fader, 0..1: it never jumps when touched. */
class Fader(c: Context, private val vertical: Boolean, start: Float, private val color: Int,
            private val change: (Float) -> Unit) : View(c) {
    var v = start
        set(x) { field = x.coerceIn(0f, 1f); invalidate() }
    private var last = 0f
    private val p = brush()
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cap = 30f
        p.color = 0xFF2A2A30.toInt()
        if (vertical) c.drawRoundRect(w / 2 - 5, 0f, w / 2 + 5, h, 5f, 5f, p)
        else c.drawRoundRect(0f, h / 2 - 5, w, h / 2 + 5, 5f, 5f, p)
        p.color = 0xFF777780.toInt()
        if (vertical) c.drawRect(w * 0.2f, h / 2 - 1, w * 0.8f, h / 2 + 1, p) else c.drawRect(w / 2 - 1, h * 0.2f, w / 2 + 1, h * 0.8f, p)
        p.color = 0xFFD8D8DE.toInt()
        val at = v * ((if (vertical) h else w) - cap)
        val box = if (vertical) RectF(w * 0.1f, at, w * 0.9f, at + cap) else RectF(at, h * 0.1f, at + cap, h * 0.9f)
        c.drawRoundRect(box, 6f, 6f, p)
        p.color = color
        if (vertical) c.drawRect(box.left, at + 13, box.right, at + 17, p) else c.drawRect(at + 13, box.top, at + 17, box.bottom, p)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = if (vertical) e.y else e.x
        if (e.actionMasked == MotionEvent.ACTION_DOWN) grab()
        else if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            v += (now - last) / ((if (vertical) height else width) - 30f)
            change(v)
        }
        last = now
        return true
    }
}

class Wave(c: Context, private val d: Int, private val color: Int) : View(c) {
    var peaks = FloatArray(0)
    var length = 0.0
    private val p = brush()
    private fun clock(s: Double) = "%d:%02d".format(s.toInt() / 60, s.toInt() % 60)
    override fun onDraw(c: Canvas) {
        c.drawColor(0xFF17171B.toInt())
        val w = width.toFloat() / maxOf(1, peaks.size)
        p.color = color
        peaks.forEachIndexed { i, v -> c.drawRect(i * w, height / 2 * (1 - v), (i + 0.8f) * w, height / 2 * (1 + v), p) }
        if (length > 0) {
            p.color = Color.WHITE
            val x = (Native.shown(d) / length).toFloat() * width
            c.drawRect(x - 2, 0f, x + 2, height.toFloat(), p)
            Marks.draw(c, p, d, height.toFloat()) { s -> (s / Native.grid(d)[2] * width).toFloat() }
            val at = Native.position(d); val t = Native.seconds(d)
            if (at > 0 && t > 0) { p.color = Color.WHITE; p.textSize = height * 0.35f; c.drawText("-" + clock(length * t / at - t), 6f, height * 0.38f, p) }
        }
        postInvalidateDelayed(33)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (length > 0 && !Native.playing(d)) Native.set(d, 8, (e.x / width).coerceIn(0f, 1f) * length.toFloat())
        return true
    }
}

/** Centre scratches in vinyl mode; the outer ring bends tempo (or searches when paused). */
class Jog(c: Context, private val d: Int, private val color: Int) : View(c) {
    var vinyl = true
    private var last = 0f
    private var scratching = false
    private val p = brush()
    private fun radius() = min(width, height) / 2f - 4
    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = height / 2f; val r = radius()
        p.style = Paint.Style.FILL; p.color = 0xFF35353C.toInt(); c.drawCircle(x, y, r, p)
        p.color = 0xFF111114.toInt(); c.drawCircle(x, y, r * 0.84f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = 0xFF2C2C33.toInt()
        for (i in 4..7) c.drawCircle(x, y, r * i / 10f, p)
        p.color = color; p.strokeWidth = if (scratching) 10f else 4f; c.drawCircle(x, y, r * 0.84f, p)
        p.style = Paint.Style.FILL; c.drawCircle(x, y, r * 0.3f, p)
        val t = Native.seconds(d) - if (Native.playing(d)) Native.delayMs / 1000.0 else 0.0
        val a = t / 1.8 * 2 * PI - PI / 2
        p.color = Color.WHITE; p.strokeWidth = 8f
        c.drawLine(x + (r * 0.34 * cos(a)).toFloat(), y + (r * 0.34 * sin(a)).toFloat(),
            x + (r * 0.8 * cos(a)).toFloat(), y + (r * 0.8 * sin(a)).toFloat(), p)
        postInvalidateDelayed(16)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val dx = e.x - width / 2f; val dy = e.y - height / 2f
        val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                grab()
                scratching = vinyl && hypot(dx, dy) < radius() * 0.84f
                if (scratching) Native.set(d, 14, 1f)
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            }
            MotionEvent.ACTION_MOVE -> {
                val turn = ((angle - last + 540) % 360) - 180
                if (scratching) Native.set(d, 15, turn / 360f * 1.8f)
                else if (Native.playing(d)) Native.set(d, 13, (turn / 80f).coerceIn(-0.1f, 0.1f))
                else { // fine search while paused
                    Native.set(d, 14, 1f); Native.set(d, 15, turn / 360f * 0.5f) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { Native.set(d, 14, 0f); scratching = false }
        }
        last = angle
        return true
    }
}

/** Six seconds around the playhead with beat lines; matched tempos give matched spacing. */
class Scroll(c: Context, private val d: Int, private val color: Int) : View(c) {
    var peaks = FloatArray(0)
    var onDrag: () -> Unit = {}
    private var lastX = 0f
    private val p = brush()
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) grab()
        else if (e.actionMasked == MotionEvent.ACTION_MOVE && peaks.isNotEmpty() && e.x != lastX) {
            onDrag()
            Native.set(d, 27, (lastX - e.x) / width * 6f * Native.rate(d))
        }
        lastX = e.x
        return true
    }
    override fun onDraw(c: Canvas) {
        c.drawColor(0xFF141418.toInt())
        postInvalidateDelayed(16)
        if (peaks.isEmpty()) return
        val g = Native.grid(d)
        val t = Native.seconds(d) - if (Native.playing(d)) Native.delayMs / 1000.0 else 0.0
        val span = 6.0 * Native.rate(d)
        val scale = width / span
        fun x(s: Double) = (width / 2 + (s - t) * scale).toFloat()
        p.color = color
        val mid = height / 2f
        for (i in max(0, ((t - span / 2) * 100).toInt())..min(peaks.size - 1, ((t + span / 2) * 100).toInt())) {
            val h = peaks[i] * mid
            c.drawRect(x(i / 100.0), mid - h, x(i / 100.0) + (scale / 100).toFloat() + 1, mid + h, p)
        }
        if (g[0] > 0) {
            val beat = 60 / g[0]
            var k = ceil((t - span / 2 - g[1]) / beat).toInt()
            while (g[1] + k * beat < t + span / 2) {
                val one = k.mod(4) == 0
                p.color = if (one) Color.WHITE else 0x88FFFFFF.toInt()
                val at = x(g[1] + k * beat)
                c.drawRect(at, 0f, at + if (one) 5f else 2f, height.toFloat(), p)
                k++
            }
        }
        Marks.draw(c, p, d, height.toFloat()) { x(it) }
        p.color = Color.RED
        c.drawRect(width / 2f - 2, 0f, width / 2f + 2, height.toFloat(), p)
    }
}
