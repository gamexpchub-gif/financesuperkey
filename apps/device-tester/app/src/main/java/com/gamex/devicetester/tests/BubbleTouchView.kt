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
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-screen field of glossy 3D bubbles in a honeycomb layout. Every bubble must be popped by
 * touch, which proves every zone of the touch panel (edges included) responds. Bubble density
 * comes from the phone's performance tier.
 */
class BubbleTouchView(
    ctx: Context,
    private val cols: Int,
    private val tierName: String,
    private val onProgress: (Int, Int) -> Unit,
    private val onComplete: () -> Unit,
) : View(ctx) {

    private class Pop(val x: Float, val y: Float, val t: Float, val color: Int)

    private val density = ctx.resources.displayMetrics.density
    private var rows = 0
    private var colW = 0f
    private var rowH = 0f
    private var radius = 0f
    private var cells = BooleanArray(0)
    private var count = 0
    private var completed = false
    private val sprites = ArrayList<Bitmap>()
    private var popped: Bitmap? = null
    private val palette = intArrayOf(
        Color.rgb(34, 211, 238), Color.rgb(59, 130, 246), Color.rgb(99, 102, 241), Color.rgb(168, 85, 247),
    )
    private val pops = ArrayList<Pop>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hud = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        color = Color.WHITE
    }
    private var bgShader: Shader? = null
    private var start = 0f
    private var lastHaptic = 0L

    private fun now() = SystemClock.uptimeMillis() / 1000f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        colW = w.toFloat() / cols
        rowH = colW * 0.866f
        rows = ceil(h / rowH).toInt()
        radius = colW * 0.46f
        cells = BooleanArray(rows * cols)
        count = 0
        buildSprites()
        bgShader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(Color.rgb(5, 8, 22), Color.rgb(10, 14, 44), Color.rgb(20, 8, 40)), null, Shader.TileMode.CLAMP)
        start = now()
        onProgress(0, cells.size)
    }

    /** Pre-renders one glossy sphere per colour so hundreds of bubbles draw at full frame rate. */
    private fun buildSprites() {
        sprites.forEach { it.recycle() }
        sprites.clear()
        val r = radius
        val size = (r * 2.5f).toInt().coerceAtLeast(4)
        val c = size / 2f
        for (base in palette) {
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            val sp = Paint(Paint.ANTI_ALIAS_FLAG)
            // soft drop shadow
            sp.shader = RadialGradient(c + r * 0.12f, c + r * 0.22f, r * 1.12f, Color.argb(120, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            cv.drawCircle(c + r * 0.12f, c + r * 0.22f, r * 1.12f, sp)
            // outer glow
            sp.shader = RadialGradient(c, c, r * 1.22f, intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, alpha(base, 90), Color.TRANSPARENT),
                floatArrayOf(0f, 0.7f, 0.82f, 1f), Shader.TileMode.CLAMP)
            cv.drawCircle(c, c, r * 1.22f, sp)
            // sphere body: light from top-left
            sp.shader = RadialGradient(c - r * 0.35f, c - r * 0.4f, r * 1.45f,
                intArrayOf(lighten(base, 0.65f), base, darken(base, 0.45f), darken(base, 0.75f)),
                floatArrayOf(0f, 0.35f, 0.8f, 1f), Shader.TileMode.CLAMP)
            cv.drawCircle(c, c, r, sp)
            // glass rim
            sp.shader = null
            sp.style = Paint.Style.STROKE
            sp.strokeWidth = r * 0.06f
            sp.color = Color.argb(110, 255, 255, 255)
            cv.drawCircle(c, c, r * 0.97f, sp)
            sp.style = Paint.Style.FILL
            // main specular highlight
            sp.shader = RadialGradient(c - r * 0.38f, c - r * 0.45f, r * 0.42f, Color.argb(235, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            cv.drawOval(RectF(c - r * 0.78f, c - r * 0.82f, c + r * 0.02f, c - r * 0.1f), sp)
            // small sharp glint
            sp.shader = null
            sp.color = Color.argb(240, 255, 255, 255)
            cv.drawCircle(c - r * 0.42f, c - r * 0.5f, r * 0.09f, sp)
            // bottom-right reflected light
            sp.shader = RadialGradient(c + r * 0.45f, c + r * 0.5f, r * 0.35f, alpha(lighten(base, 0.5f), 150), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            cv.drawCircle(c + r * 0.45f, c + r * 0.5f, r * 0.35f, sp)
            sprites += bmp
        }
        popped?.recycle()
        val pb = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val pc = Canvas(pb)
        val pp = Paint(Paint.ANTI_ALIAS_FLAG)
        pp.shader = RadialGradient(c, c, r * 0.55f, Color.argb(90, 34, 197, 94), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        pc.drawCircle(c, c, r * 0.55f, pp)
        pp.shader = null
        pp.style = Paint.Style.STROKE
        pp.strokeWidth = r * 0.07f
        pp.color = Color.argb(120, 74, 222, 128)
        pc.drawCircle(c, c, r * 0.32f, pp)
        popped = pb
    }

    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    private fun lighten(c: Int, f: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt(),
    )
    private fun darken(c: Int, f: Float) = Color.rgb(
        (Color.red(c) * (1 - f)).toInt(), (Color.green(c) * (1 - f)).toInt(), (Color.blue(c) * (1 - f)).toInt(),
    )

    private fun cx(r: Int, c: Int) = (c + 0.5f + if (r % 2 == 1) 0.5f else 0f) * colW
    private fun cy(r: Int) = (r + 0.5f) * rowH

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cells.isEmpty()) return
        val t = now()
        p.shader = bgShader
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        p.shader = null

        val half = sprites.firstOrNull()?.width?.div(2f) ?: return
        val intro = t - start
        val maxD = hypot(width.toFloat(), height.toFloat()) / 2
        for (r in 0 until rows) {
            val band = min(palette.size - 1, r * palette.size / rows)
            for (c in 0 until cols) {
                val x = cx(r, c)
                val y = cy(r)
                if (cells[r * cols + c]) {
                    popped?.let { canvas.drawBitmap(it, x - half, y - half, null) }
                    continue
                }
                val bob = sin(t * 2.2f + r * 0.7f + c * 0.45f) * radius * 0.04f
                if (intro < 1.2f) {
                    val delay = hypot(x - width / 2f, y - height / 2f) / maxD * 0.7f
                    val k = ((intro - delay) / 0.35f).coerceIn(0f, 1f)
                    if (k <= 0f) continue
                    val s = if (k < 1f) k * (1.15f - 0.15f * k) else 1f
                    canvas.save()
                    canvas.scale(s, s, x, y)
                    canvas.drawBitmap(sprites[band], x - half, y - half + bob, null)
                    canvas.restore()
                } else {
                    canvas.drawBitmap(sprites[band], x - half, y - half + bob, null)
                }
            }
        }

        // pop bursts: shockwave ring + sparks
        val iter = pops.iterator()
        while (iter.hasNext()) {
            val pop = iter.next()
            val age = (t - pop.t) / 0.38f
            if (age >= 1f) {
                iter.remove()
                continue
            }
            p.style = Paint.Style.STROKE
            p.strokeWidth = radius * 0.18f * (1 - age)
            p.color = alpha(pop.color, ((1 - age) * 230).toInt())
            canvas.drawCircle(pop.x, pop.y, radius * (0.8f + age * 1.1f), p)
            p.style = Paint.Style.FILL
            for (k in 0 until 7) {
                val a = k * 0.8976f + pop.x * 0.01f
                val d = radius * (0.6f + age * 1.6f)
                p.color = alpha(Color.WHITE, ((1 - age) * 255).toInt())
                canvas.drawCircle(pop.x + cos(a) * d, pop.y + sin(a) * d, radius * 0.1f * (1 - age), p)
            }
        }

        drawHud(canvas, t)
        postInvalidateOnAnimation() // gentle bobbing keeps the field alive
    }

    private fun drawHud(canvas: Canvas, t: Float) {
        val total = cells.size
        val pct = if (total == 0) 0 else count * 100 / total
        val w = width.toFloat()
        val top = 34f * density
        val boxW = min(w * 0.86f, 330f * density)
        val boxH = 58f * density
        val l = (w - boxW) / 2
        val rect = RectF(l, top, l + boxW, top + boxH)
        p.style = Paint.Style.FILL
        p.color = Color.argb(185, 8, 12, 32)
        canvas.drawRoundRect(rect, boxH / 2, boxH / 2, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.5f * density
        p.color = Color.argb(170, 34, 211, 238)
        canvas.drawRoundRect(rect, boxH / 2, boxH / 2, p)
        // progress fill
        val inner = RectF(rect.left + 14 * density, rect.bottom - 13 * density, rect.right - 14 * density, rect.bottom - 8 * density)
        p.style = Paint.Style.FILL
        p.color = Color.argb(60, 255, 255, 255)
        canvas.drawRoundRect(inner, 4 * density, 4 * density, p)
        val fillR = inner.left + inner.width() * count / max(1, total)
        p.shader = LinearGradient(inner.left, 0f, inner.right, 0f, intArrayOf(Color.rgb(34, 211, 238), Color.rgb(168, 85, 247)), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(RectF(inner.left, inner.top, fillR, inner.bottom), 4 * density, 4 * density, p)
        p.shader = null
        hud.textSize = 16f * density
        hud.color = Color.WHITE
        canvas.drawText("◉ $count / $total popped  •  $pct%", w / 2, top + 25 * density, hud)
        hud.textSize = 10.5f * density
        hud.color = Color.argb(200, 148, 163, 184)
        canvas.drawText("⚡ $tierName tier • $cols×$rows bubbles", w / 2, top + 39 * density, hud)
        if (t - start < 3.2f && count == 0) {
            hud.textSize = 18f * density
            hud.color = Color.argb(((1f - (t - start) / 3.2f) * 255).toInt().coerceIn(0, 255), 255, 255, 255)
            canvas.drawText("Swipe to pop every bubble", w / 2, height / 2f, hud)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        for (i in 0 until e.pointerCount) {
            for (h in 0 until e.historySize) mark(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
            mark(e.getX(i), e.getY(i))
        }
        invalidate()
        return true
    }

    private fun mark(x: Float, y: Float) {
        if (cells.isEmpty() || completed) return
        val r = (y / rowH).toInt().coerceIn(0, rows - 1)
        val shift = if (r % 2 == 1) 0.5f else 0f
        val c = (x / colW - shift).toInt().coerceIn(0, cols - 1)
        val idx = r * cols + c
        if (cells[idx]) return
        cells[idx] = true
        count++
        val band = min(palette.size - 1, r * palette.size / rows)
        pops += Pop(cx(r, c), cy(r), now(), palette[band])
        val ms = SystemClock.uptimeMillis()
        if (ms - lastHaptic > 45) {
            lastHaptic = ms
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        onProgress(count, cells.size)
        if (count == cells.size) {
            completed = true
            onComplete()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        sprites.forEach { it.recycle() }
        sprites.clear()
        popped?.recycle()
        popped = null
    }
}
