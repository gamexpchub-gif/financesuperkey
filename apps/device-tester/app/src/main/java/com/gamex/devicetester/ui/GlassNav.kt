package com.gamex.devicetester.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating "liquid glass" bottom navigation: translucent frosted pill with a light rim and sheen,
 * plus a glass lens that slides under the selected tab.
 */
class GlassNav(
    ctx: Context,
    private val tabs: List<Pair<Int, String>>,
    private val onSelect: (Int) -> Unit,
) : FrameLayout(ctx) {

    private val icons = ArrayList<ImageView>()
    private val labels = ArrayList<TextView>()
    private var lensPos = 0f
    private var selected = 0
    private var anim: ValueAnimator? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val clip = Path()

    init {
        setWillNotDraw(false)
        val pad = ctx.dp(6)
        setPadding(pad, pad, pad, pad)
        elevation = ctx.dpf(16f)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                outline.alpha = 0.35f
            }
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        tabs.forEachIndexed { i, (icon, name) ->
            val item = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener {
                    icons[i].animate().scaleX(0.8f).scaleY(0.8f).setDuration(80).withEndAction {
                        icons[i].animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(4f)).setDuration(260).start()
                    }.start()
                    onSelect(i)
                }
            }
            val iv = ImageView(ctx).apply { setImageResource(icon) }
            item.addView(iv, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)))
            val tv = ctx.label(name, 11f, Palette.MUTED, true).apply { gravity = Gravity.CENTER }
            item.addView(tv, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = ctx.dp(2) })
            row.addView(item, LinearLayout.LayoutParams(0, MATCH, 1f))
            icons += iv
            labels += tv
        }
        addView(row, LayoutParams(MATCH, MATCH))
        applyColors()
    }

    fun select(i: Int, animate: Boolean = true) {
        selected = i
        applyColors()
        anim?.cancel()
        if (!animate || width == 0) {
            lensPos = i.toFloat()
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(lensPos, i.toFloat()).apply {
            duration = 420
            interpolator = OvershootInterpolator(1.4f)
            addUpdateListener {
                lensPos = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun applyColors() {
        for (k in icons.indices) {
            val on = k == selected
            icons[k].imageTintList = ColorStateList.valueOf(if (on) Palette.ACCENT else Palette.MUTED)
            labels[k].setTextColor(if (on) Palette.TEXT else Palette.MUTED)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        clip.reset()
        clip.addRoundRect(rect, r, r, Path.Direction.CW)

        // Frosted glass body
        fill.shader = LinearGradient(0f, 0f, 0f, h,
            if (Palette.dark) intArrayOf(Color.argb(175, 30, 40, 78), Color.argb(200, 12, 16, 38))
            else intArrayOf(Color.argb(215, 255, 255, 255), Color.argb(190, 236, 241, 255)),
            null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, r, r, fill)

        canvas.save()
        canvas.clipPath(clip)
        // Diagonal sheen across the upper half
        fill.shader = LinearGradient(0f, 0f, w * 0.6f, h,
            intArrayOf(Color.argb(if (Palette.dark) 38 else 90, 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h * 0.55f, fill)

        // Sliding glass lens under the selected tab
        val inner = w - paddingLeft - paddingRight
        val itemW = inner / tabs.size
        val lx = paddingLeft + lensPos * itemW + dp(3)
        val lr = RectF(lx, paddingTop.toFloat(), lx + itemW - dp(6), h - paddingBottom)
        val lrr = lr.height() / 2f
        fill.shader = LinearGradient(lr.left, lr.top, lr.right, lr.bottom,
            intArrayOf(Palette.alpha(Palette.ACCENT, if (Palette.dark) 80 else 45), Palette.alpha(Palette.PURPLE, if (Palette.dark) 70 else 35)),
            null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(lr, lrr, lrr, fill)
        fill.shader = LinearGradient(0f, lr.top, 0f, lr.centerY(),
            intArrayOf(Color.argb(if (Palette.dark) 60 else 110, 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(RectF(lr.left + dp(2), lr.top + dp(1), lr.right - dp(2), lr.centerY()), lrr, lrr, fill)
        line.shader = null
        line.strokeWidth = context.dpf(1f)
        line.color = Color.argb(if (Palette.dark) 90 else 160, 255, 255, 255)
        canvas.drawRoundRect(lr, lrr, lrr, line)
        canvas.restore()

        // Glass rim: bright top edge fading down
        fill.shader = null
        line.strokeWidth = context.dpf(1.2f)
        line.shader = LinearGradient(0f, 0f, 0f, h,
            intArrayOf(Color.argb(if (Palette.dark) 140 else 230, 255, 255, 255), Color.argb(if (Palette.dark) 30 else 80, 255, 255, 255)),
            null, Shader.TileMode.CLAMP)
        rect.inset(context.dpf(0.6f), context.dpf(0.6f))
        canvas.drawRoundRect(rect, r, r, line)
        line.shader = null
        super.onDraw(canvas)
    }

    private fun dp(v: Int) = context.dp(v).toFloat()
}
