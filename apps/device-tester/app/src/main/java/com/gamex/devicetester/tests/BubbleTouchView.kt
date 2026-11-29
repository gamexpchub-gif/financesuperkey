package com.gamex.devicetester.tests

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Touch-panel test: a straight grid (row by row) of glossy single-colour 3D bubbles. No
 * animations — the whole field is pre-rendered into one bitmap, and touching a bubble only
 * repaints that one cell, so each frame is a single bitmap blit (smooth at 120 Hz).
 * Bubble density comes from the phone's performance tier.
 */
class BubbleTouchView(
    ctx: Context,
    private val cols: Int,
    private val tierName: String,
    private val hz: Int,
    private val onProgress: (Int, Int) -> Unit,
    private val onComplete: () -> Unit,
) : View(ctx) {

    private val density = ctx.resources.displayMetrics.density
    private val base = Color.rgb(59, 130, 246) // single bubble colour
    private var rows = 0
    private var cellW = 0f
    private var cellH = 0f
    private var cells = BooleanArray(0)
    private var blocked = BooleanArray(0)
    private var active = 0
    private var count = 0
    private var completed = false
    private var field: Bitmap? = null
    private var fieldCanvas: Canvas? = null
    private var bubble: Bitmap? = null
    private var popped: Bitmap? = null
    private val bgPaint = Paint()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hud = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private var lastHaptic = 0L

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        // Whole rows only: cells stretch slightly so the last row ends exactly at the screen edge.
        cellW = w.toFloat() / cols
        rows = max(1, (h / cellW).toInt())
        cellH = h.toFloat() / rows
        cells = BooleanArray(rows * cols)
        blocked = computeBlocked(w, h)
        active = blocked.count { !it }
        count = 0
        completed = false
        bgPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.rgb(6, 10, 26), Color.rgb(10, 16, 42)), null, Shader.TileMode.CLAMP)
        buildSprites()
        field?.recycle()
        val f = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val fc = Canvas(f)
        fc.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
        val b = bubble!!
        for (r in 0 until rows) for (c in 0 until cols) {
            if (!blocked[r * cols + c]) fc.drawBitmap(b, c * cellW, r * cellH, null)
        }
        field = f
        fieldCanvas = fc
        onProgress(0, active)
    }

    /** One glossy sphere sprite (shadow, body gradient, rim, highlight) that fits inside a cell. */
    private fun buildSprites() {
        bubble?.recycle()
        popped?.recycle()
        val bw = max(4, ceil(cellW).toInt())
        val bh = max(4, ceil(cellH).toInt())
        val cx0 = bw / 2f
        val cy0 = bh / 2f
        val r = min(cellW, cellH) * 0.40f

        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val c = 0f
        cv.translate(cx0, cy0)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG)
        sp.shader = RadialGradient(c + r * 0.08f, c + r * 0.14f, r * 1.12f, Color.argb(110, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        cv.drawCircle(c + r * 0.08f, c + r * 0.14f, r * 1.12f, sp)
        sp.shader = RadialGradient(c - r * 0.35f, c - r * 0.4f, r * 1.45f,
            intArrayOf(lighten(base, 0.6f), base, darken(base, 0.45f), darken(base, 0.72f)),
            floatArrayOf(0f, 0.35f, 0.8f, 1f), Shader.TileMode.CLAMP)
        cv.drawCircle(c, c, r, sp)
        sp.shader = null
        sp.style = Paint.Style.STROKE
        sp.strokeWidth = r * 0.06f
        sp.color = Color.argb(100, 255, 255, 255)
        cv.drawCircle(c, c, r * 0.97f, sp)
        sp.style = Paint.Style.FILL
        sp.shader = RadialGradient(c - r * 0.38f, c - r * 0.45f, r * 0.42f, Color.argb(230, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        cv.drawOval(RectF(c - r * 0.78f, c - r * 0.82f, c + r * 0.02f, c - r * 0.1f), sp)
        sp.shader = null
        sp.color = Color.argb(240, 255, 255, 255)
        cv.drawCircle(c - r * 0.42f, c - r * 0.5f, r * 0.09f, sp)
        bubble = bmp

        val pb = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val pc = Canvas(pb)
        pc.translate(cx0, cy0)
        val pp = Paint(Paint.ANTI_ALIAS_FLAG)
        pp.style = Paint.Style.STROKE
        pp.strokeWidth = r * 0.08f
        pp.color = Color.argb(150, 74, 222, 128)
        pc.drawCircle(c, c, r * 0.3f, pp)
        popped = pb
    }

    /**
     * Cells hidden by the screen's rounded corners or the camera cut-out (punch-hole / notch).
     * They are not drawn and not required, so every visible bubble can actually be reached.
     */
    private fun computeBlocked(w: Int, h: Int): BooleanArray {
        val out = BooleanArray(rows * cols)
        val ins = rootWindowInsets
        // corner centre x, centre y, radius
        val corners = ArrayList<FloatArray>()
        if (Build.VERSION.SDK_INT >= 31 && ins != null) {
            for (pos in intArrayOf(
                android.view.RoundedCorner.POSITION_TOP_LEFT, android.view.RoundedCorner.POSITION_TOP_RIGHT,
                android.view.RoundedCorner.POSITION_BOTTOM_RIGHT, android.view.RoundedCorner.POSITION_BOTTOM_LEFT,
            )) {
                ins.getRoundedCorner(pos)?.let {
                    if (it.radius > 0) corners += floatArrayOf(it.center.x.toFloat(), it.center.y.toFloat(), it.radius.toFloat())
                }
            }
        }
        if (corners.isEmpty()) {
            // Older Android does not report corner shape: assume a typical rounded display.
            val rr = w * 0.07f
            corners += floatArrayOf(rr, rr, rr)
            corners += floatArrayOf(w - rr, rr, rr)
            corners += floatArrayOf(w - rr, h - rr, rr)
            corners += floatArrayOf(rr, h - rr, rr)
        }
        val cutouts = ArrayList<RectF>()
        if (Build.VERSION.SDK_INT >= 28) {
            ins?.displayCutout?.boundingRects?.forEach { rc ->
                cutouts += RectF(rc).apply { inset(-4f * density, -4f * density) }
            }
        }
        val br = min(cellW, cellH) * 0.40f
        for (r in 0 until rows) for (c in 0 until cols) {
            val x = (c + 0.5f) * cellW
            val y = (r + 0.5f) * cellH
            var hide = false
            for (k in corners) {
                val outX = if (k[0] < w / 2f) x < k[0] else x > k[0]
                val outY = if (k[1] < h / 2f) y < k[1] else y > k[1]
                if (outX && outY) {
                    val d = kotlin.math.hypot(x - k[0], y - k[1])
                    if (d + br * 0.55f > k[2]) hide = true
                }
            }
            if (!hide) {
                val cellRect = RectF(c * cellW + br * 0.3f, r * cellH + br * 0.3f, (c + 1) * cellW - br * 0.3f, (r + 1) * cellH - br * 0.3f)
                if (cutouts.any { RectF.intersects(it, cellRect) }) hide = true
            }
            out[r * cols + c] = hide
        }
        return out
    }

    private fun lighten(c: Int, f: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt(),
    )

    private fun darken(c: Int, f: Float) = Color.rgb(
        (Color.red(c) * (1 - f)).toInt(), (Color.green(c) * (1 - f)).toInt(), (Color.blue(c) * (1 - f)).toInt(),
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val f = field ?: return
        canvas.drawBitmap(f, 0f, 0f, null)
        drawHud(canvas)
    }

    private fun drawHud(canvas: Canvas) {
        val total = active
        val pct = if (total == 0) 0 else count * 100 / total
        val w = width.toFloat()
        val top = 34f * density
        val boxW = min(w * 0.86f, 330f * density)
        val boxH = 58f * density
        val l = (w - boxW) / 2
        val rect = RectF(l, top, l + boxW, top + boxH)
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = Color.argb(200, 8, 12, 32)
        canvas.drawRoundRect(rect, boxH / 2, boxH / 2, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.5f * density
        p.color = Color.argb(170, 59, 130, 246)
        canvas.drawRoundRect(rect, boxH / 2, boxH / 2, p)
        val inner = RectF(rect.left + 14 * density, rect.bottom - 13 * density, rect.right - 14 * density, rect.bottom - 8 * density)
        p.style = Paint.Style.FILL
        p.color = Color.argb(60, 255, 255, 255)
        canvas.drawRoundRect(inner, 4 * density, 4 * density, p)
        p.color = Color.rgb(34, 197, 94)
        canvas.drawRoundRect(RectF(inner.left, inner.top, inner.left + inner.width() * count / max(1, total), inner.bottom), 4 * density, 4 * density, p)
        hud.textSize = 16f * density
        hud.color = Color.WHITE
        canvas.drawText("◉ $count / $total popped  •  $pct%", w / 2, top + 25 * density, hud)
        hud.textSize = 10.5f * density
        hud.color = Color.argb(200, 148, 163, 184)
        canvas.drawText("⚡ $tierName • $cols×$rows • $hz Hz", w / 2, top + 39 * density, hud)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && Build.VERSION.SDK_INT >= 30) {
            requestUnbufferedDispatch(e) // lowest-latency touch delivery
        }
        var changed = false
        for (i in 0 until e.pointerCount) {
            for (h in 0 until e.historySize) if (mark(e.getHistoricalX(i, h), e.getHistoricalY(i, h))) changed = true
            if (mark(e.getX(i), e.getY(i))) changed = true
        }
        if (changed) invalidate()
        return true
    }

    private fun mark(x: Float, y: Float): Boolean {
        if (cells.isEmpty() || completed) return false
        val r = (y / cellH).toInt().coerceIn(0, rows - 1)
        val c = (x / cellW).toInt().coerceIn(0, cols - 1)
        val idx = r * cols + c
        if (cells[idx] || blocked[idx]) return false
        cells[idx] = true
        count++
        // Repaint only this cell in the cached field.
        val fc = fieldCanvas
        if (fc != null) {
            val l = c * cellW
            val t = r * cellH
            fc.save()
            fc.clipRect(l, t, l + cellW, t + cellH)
            fc.drawRect(l, t, l + cellW, t + cellH, bgPaint)
            fc.restore()
            popped?.let { fc.drawBitmap(it, l, t, null) }
        }
        val ms = SystemClock.uptimeMillis()
        if (ms - lastHaptic > 45) {
            lastHaptic = ms
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        onProgress(count, active)
        if (count >= active) {
            completed = true
            onComplete()
        }
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        field?.recycle()
        field = null
        fieldCanvas = null
        bubble?.recycle()
        bubble = null
        popped?.recycle()
        popped = null
    }
}
