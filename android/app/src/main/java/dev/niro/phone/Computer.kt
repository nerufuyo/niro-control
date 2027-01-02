// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.Gravity
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.PI
import kotlin.math.sin

/**
 * The computer, of the same matte black as the NOIR icons, its [screen] plain black. Where Niro is says how the link is:
 * on the computer while that is connected, and its edge is lit from there; else on the ground beside its foot.
 */
class Computer(context: Context) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private fun px(v: Int) = Math.round(v * dp)

    val niro = Drop(context)
    val screen = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val edge = Edge(context, CORNER, null, bezelDp = BEZEL)
    private val panel = FrameLayout(context).apply {
        background = edge
        setPadding(px(BEZEL + PAD), px(BEZEL + PAD), px(BEZEL + PAD), px(BEZEL + PAD))
        addView(screen)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val neck = Path()
    private var matte: Shader? = null

    /** 0 beside the foot, 1 on the computer. */
    private var up = 0f
    private var hop: ValueAnimator? = null
    val hops get() = hop != null
    private var on = false

    init {
        setWillNotDraw(false); clipChildren = false; clipToPadding = false
        addView(panel, LayoutParams(-1, -2).apply { topMargin = px(HEAD); bottomMargin = px(STAND) })
        addView(niro, LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        edge.watcher = { x, y -> niro.follow((x - niro.x - niro.width / 2f) / (width * 0.4f), (y + panel.top - niro.y - niro.feet) / (height * 0.5f)) }
    }

    /** How much light is on it, and how Niro takes it. Connected ([Light.ON]) it hops up, and the light spreads from where it lands. */
    fun show(light: Light, mood: Drop.Mood) {
        niro.mood = mood
        val there = light == Light.ON
        if (there == on) { if (hop == null || !there) edge.light = light; return }
        on = there
        if (!there) edge.light = light
        hop?.cancel()
        if (!Noir.moves || !isShown || width == 0) { up = if (there) 1f else 0f; edge.light = light; return place() }
        val from = up; val to = if (there) 1f else 0f
        hop = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Noir.HOP; interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                // It gathers itself, flies in an arc, and gives a little where it lands.
                val fly = ((t - GATHER) / (LAND - GATHER)).coerceIn(0f, 1f)
                up = from + (to - from) * fly
                place(sin(PI * fly).toFloat() * px(if (there) 64 else 30))
                niro.squash = when { t < GATHER -> 0.16f * sin(PI * t / GATHER).toFloat(); t < LAND -> -0.1f * sin(PI * fly).toFloat(); else -> 0.14f * sin(PI * (t - LAND) / (1 - LAND)).toFloat() }
                if (there && t >= LAND) edge.light = Light.ON
            }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(animation: Animator) { hop = null; niro.squash = 0f; place() } })
            start()
        }
    }

    private fun place(arc: Float = 0f) {
        // On the ground it sits a little in front of the computer, clear of the words on its screen.
        val x0 = width - px(FLOOR) - niro.width / 2f; val x1 = width - px(PERCH) - niro.width / 2f
        val y0 = height - px(4) - niro.feet; val y1 = panel.top + dp - niro.feet
        niro.translationX = x0 + (x1 - x0) * up; niro.translationY = y0 + (y1 - y0) * up - arc
        edge.from = width - px(PERCH).toFloat()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val middle = width / 2f; val top = panel.bottom - dp; val foot = height - px(4) - px(FOOT)
        neck.reset(); neck.moveTo(middle - px(25), top); neck.lineTo(middle + px(25), top); neck.lineTo(middle + px(31), foot + dp); neck.lineTo(middle - px(31), foot + dp); neck.close()
        matte = LinearGradient(0f, top, 0f, height.toFloat(), 0xFF090909.toInt(), 0xFF222222.toInt(), Shader.TileMode.CLAMP)
        place()
    }

    override fun onDraw(canvas: Canvas) {
        val middle = width / 2f; val foot = height - px(4) - px(FOOT).toFloat(); val r = px(FOOT) / 2f
        paint.style = Paint.Style.FILL; paint.color = Noir.BLACK; paint.shader = matte
        canvas.drawPath(neck, paint)
        canvas.drawRoundRect(middle - px(62), foot, middle + px(62), foot + px(FOOT), r, r, paint)
        paint.style = Paint.Style.STROKE; paint.shader = null; paint.strokeWidth = dp; paint.color = 0x2EFFFFFF
        canvas.drawRoundRect(middle - px(62), foot, middle + px(62), foot + px(FOOT), r, r, paint)
    }

    private companion object {
        // In dp: its corner, the matte around the screen and the room inside that, Niro's room above it, the stand below
        // it with its foot, and how far from the right Niro is up there and on the ground.
        const val CORNER = 20
        const val BEZEL = 9
        const val PAD = 18
        const val HEAD = 92
        const val STAND = 36
        const val FOOT = 7
        const val PERCH = 76
        const val FLOOR = 58
        /** Parts of a hop: until it leaves, and when it is there. */
        const val GATHER = 0.16f
        const val LAND = 0.74f
    }
}
