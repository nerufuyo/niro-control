// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * Niro the drop, the computer's own (shell/island/src/slimeDraw.ts) as a mark of the NOIR icons: solid white, two dark
 * eyes, which say how the link is. It draws only while an eye moves, so it costs nothing in between.
 */
class Drop(context: Context) : View(context) {
    enum class Mood { CURIOUS, WATCHING, AWAKE, HAPPY, ASLEEP }

    var mood = Mood.AWAKE
        set(value) {
            if (field == value) return
            field = value
            if (value != Mood.WATCHING) look(0f, if (value == Mood.CURIOUS) 0.7f else 0f)
            hop(if (value == Mood.HAPPY) 2 else 0)
            plan()
            invalidate()
        }

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val body = Path().apply {
        // slimeDraw.ts's dome: 92 to each side of its middle and 83 up and down, here standing on y = 0.
        fun x(v: Float) = v * 44 / 92
        fun y(v: Float) = -(83 - v) * 80 / 166
        moveTo(x(0f), y(-83f))
        cubicTo(x(52f), y(-83f), x(92f), y(-37f), x(92f), y(27f))
        cubicTo(x(92f), y(65f), x(54f), y(83f), x(0f), y(83f))
        cubicTo(x(-54f), y(83f), x(-92f), y(65f), x(-92f), y(27f))
        cubicTo(x(-92f), y(-37f), x(-52f), y(-83f), x(0f), y(-83f))
        close()
    }
    /** How shut the eyes are, where they look (-1 to 1 each way), and how high it is in a hop. */
    private var shut = 0f
    private var gazeX = 0f
    private var gazeY = 0f
    private var up = 0f
    private val next = Runnable { blink() }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** It follows a light with its eyes. */
    fun follow(x: Float, y: Float) { if (mood == Mood.WATCHING) { gazeX = x; gazeY = y; invalidate() } }

    private fun look(x: Float, y: Float) {
        val fromX = gazeX; val fromY = gazeY
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Noir.CHANGE; interpolator = Noir.EASE
            addUpdateListener { val t = it.animatedValue as Float; gazeX = fromX + (x - fromX) * t; gazeY = fromY + (y - fromY) * t; invalidate() }; start()
        }
    }

    private fun blink() {
        ValueAnimator.ofFloat(0f, 1f, 0f).apply { duration = 190; addUpdateListener { shut = it.animatedValue as Float; invalidate() }; start() }
        if (mood == Mood.CURIOUS) look(Random.nextFloat() * 1.4f - 0.7f, if (gazeY > 0) -0.7f else 0.7f)
        plan()
    }

    private fun hop(times: Int) {
        if (times == 0 || !Noir.moves) return
        ValueAnimator.ofFloat(0f, times.toFloat()).apply {
            duration = 460L * times; interpolator = null
            addUpdateListener { up = abs(sin(PI * (it.animatedValue as Float))).toFloat(); invalidate() }; start()
        }
    }

    /** The next blink, while it is seen and awake. */
    private fun plan() {
        removeCallbacks(next)
        if (isShown && mood != Mood.ASLEEP && mood != Mood.HAPPY && Noir.moves) postDelayed(next, 2200L + Random.nextInt(2800))
    }

    override fun onVisibilityAggregated(visible: Boolean) { super.onVisibilityAggregated(visible); if (visible) plan() else removeCallbacks(next) }

    override fun onDraw(canvas: Canvas) {
        val unit = minOf(width, height) / 100f
        canvas.save()
        canvas.translate(width / 2f, height - 6 * unit - up * 10 * unit)
        // It stretches as it leaves the ground and is a little flat on it.
        canvas.scale(unit * (1 - up * 0.04f), unit * (1 + up * 0.05f))
        ink.style = Paint.Style.FILL; ink.color = Noir.WHITE
        canvas.drawPath(body, ink)
        ink.color = Noir.BLACK
        for (side in intArrayOf(-1, 1)) {
            val x = side * 12.5f + gazeX * 5; val y = -35f + gazeY * 5
            when (mood) {
                Mood.ASLEEP -> { ink.style = Paint.Style.STROKE; ink.strokeWidth = 2.8f; canvas.drawLine(x - 5, -31f, x + 5, -31f, ink) }
                Mood.HAPPY -> { ink.style = Paint.Style.STROKE; ink.strokeWidth = 3f; canvas.drawArc(x - 5.5f, y - 5, x + 5.5f, y + 7, 200f, 140f, false, ink) }
                else -> { val tall = 7f * (1 - 0.9f * shut); canvas.drawOval(x - 4.8f, y - tall, x + 4.8f, y + tall, ink) }
            }
        }
        canvas.restore()
    }
}
