// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.random.Random

/**
 * Niro, a drop of milky glass with an ember in it, as on its own device (firmware/niro-device/main/face.c: the poses and
 * their numbers are from there). Its face says how things are. It draws only while it moves, so it costs nothing between.
 * [scale] 1 is 164 dp wide.
 */
class Drop(context: Context, private val scale: Float = 0.56f) : View(context) {
    enum class Mood { CALM, HAPPY, LISTENING, THINKING, NEEDED, LOOKING, CURIOUS, ASLEEP, SAD }

    private val unit = scale * resources.displayMetrics.density
    /** Where its feet are in the view, in px from the top, and how much is [below] them: its light on the ground. */
    val feet = GROUND * unit
    val below = Math.round((HIGH - GROUND) * unit)

    private var pose = POSES.getValue(Mood.CALM).copyOf()
    private var posing: ValueAnimator? = null
    var mood = Mood.CALM
        set(value) {
            if (field == value) return
            field = value
            val from = pose.copyOf(); val to = POSES.getValue(value)
            posing?.cancel()
            fun set(part: Float) { for (i in pose.indices) pose[i] = from[i] + (to[i] - from[i]) * part; invalidate() }
            if (Noir.moves && isShown) posing = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = Noir.CHANGE; interpolator = Noir.EASE; addUpdateListener { set(it.animatedValue as Float) }; start()
            } else set(1f)
            if (value != Mood.LOOKING) look(0f, 0f)
            plan()
        }

    /** Flatter (over 0) as it lands, taller (under 0) as it flies. */
    var squash = 0f
        set(value) { field = value; invalidate() }

    private var gazeX = 0f
    private var gazeY = 0f
    private var blink = 0f
    private var gazing: ValueAnimator? = null
    private val next = Runnable { blink() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val dome = Path()
    private val line = Path()
    private var glass: Shader? = null
    private var glassOf = 0f
    private val ground = RadialGradient(0f, 0f, 1f, Noir.EMBER, Noir.EMBER and 0xFFFFFF, Shader.TileMode.CLAMP)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(width: Int, height: Int) = setMeasuredDimension(Math.round(WIDE * unit), Math.round(HIGH * unit))

    /** It looks there, each way from -1 to 1. */
    fun look(x: Float, y: Float) {
        val fromX = gazeX; val fromY = gazeY
        gazing?.cancel()
        if (!Noir.moves || !isShown) { gazeX = x; gazeY = y; return invalidate() }
        gazing = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Noir.CHANGE; interpolator = Noir.EASE
            addUpdateListener { val t = it.animatedValue as Float; gazeX = fromX + (x - fromX) * t; gazeY = fromY + (y - fromY) * t; invalidate() }; start()
        }
    }

    /** Its eyes are on something that moves. */
    fun follow(x: Float, y: Float) { if (mood == Mood.LOOKING) { gazing?.cancel(); gazeX = x.coerceIn(-1f, 1f); gazeY = y.coerceIn(-1f, 1f); invalidate() } }

    private fun blink() {
        ValueAnimator.ofFloat(0f, 1f, 0f).apply { duration = 190; addUpdateListener { blink = it.animatedValue as Float; invalidate() }; start() }
        if (mood == Mood.CURIOUS || mood == Mood.THINKING) look(Random.nextFloat() * 1.6f - 0.8f, Random.nextFloat() - 0.6f)
        plan()
    }

    /** The next blink, while it is seen and its eyes are open. */
    private fun plan() {
        removeCallbacks(next)
        if (isShown && Noir.moves && POSES.getValue(mood).let { it[ARCH] == 0f && it[SHUT] == 0f }) postDelayed(next, 2200L + Random.nextInt(2800))
    }

    override fun onVisibilityAggregated(visible: Boolean) { super.onVisibilityAggregated(visible); if (visible) plan() else removeCallbacks(next) }

    override fun onDraw(canvas: Canvas) {
        val flat = pose[FLAT] + squash
        val half = 82 * (1 + flat); val tall = 58 / (1 + flat * 0.85f)
        val high = 2 * tall + 8 + 12 * pose[TIP]
        val lean = pose[LEAN]; val dim = pose[DIM].coerceIn(0f, 1f)
        canvas.save()
        canvas.translate(width / 2f, GROUND * unit); canvas.scale(unit, unit)

        // Its light on what it stands on.
        canvas.save(); canvas.translate(0f, 2f); canvas.scale(half + 34, 13f)
        paint.style = Paint.Style.FILL; paint.shader = ground; paint.alpha = (135 * (1 - dim)).toInt()
        canvas.drawCircle(0f, 0f, 1f, paint)
        canvas.restore()

        // slimeDraw.ts's dome: 92 to each side of its middle and 83 up and down, here standing on y = 0.
        fun x(u: Float, v: Float) = u / 92 * half + lean * (83 - v) / 166
        fun y(v: Float) = -(83 - v) / 166 * high
        fun curve(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) = dome.cubicTo(x(a, b), y(b), x(c, d), y(d), x(e, f), y(f))
        dome.rewind(); dome.moveTo(x(0f, -83f), y(-83f))
        curve(52f, -83f, 92f, -37f, 92f, 27f); curve(92f, 65f, 54f, 83f, 0f, 83f)
        curve(-54f, 83f, -92f, 65f, -92f, 27f); curve(-92f, -37f, -52f, -83f, 0f, -83f)
        dome.close()
        val key = high * 1000 + pose[LEVEL] * 100 + dim
        if (glass == null || key != glassOf) { glassOf = key; glass = glass(high, pose[LEVEL], dim) }
        paint.shader = glass; paint.alpha = 255
        canvas.drawPath(dome, paint)
        // Glass is darker where it is thicker to look through, at its edge.
        canvas.save(); canvas.clipPath(dome)
        paint.shader = null; paint.style = Paint.Style.STROKE
        paint.color = Noir.BLACK; paint.alpha = 7
        for (wide in 2..26 step 2) { paint.strokeWidth = wide.toFloat(); canvas.drawPath(dome, paint) }
        canvas.restore()

        val sx = half / 82; val sy = tall / 58
        val middle = -tall + pose[EYE_Y] * sy
        val eyeW = pose[EYE_W] * (1 + (sx - 1) * 0.4f); val eyeH = pose[EYE_H] * sy * (1 - 0.92f * blink)
        for (side in SIDES) {
            val ex = lean * 0.55f + side * 30 * sx + gazeX * 5; val ey = middle + gazeY * 5
            if (pose[BLUSH] > 0.02f) fill(canvas, ex + side * 15, ey + eyeH + 9, 10.5f, 6.2f, 0xFF786E, pose[BLUSH] * 0.5f)
            when {
                pose[ARCH] > 0.5f -> arc(canvas, ex, ey + eyeH * 0.45f, eyeW * 1.05f, -eyeW * 0.95f, 5.2f)
                pose[SHUT] > 0.5f -> arc(canvas, ex, ey + 2, eyeW, 2f, 4.6f)
                else -> {
                    fill(canvas, ex, ey, eyeW, eyeH, INK, 1f)
                    fill(canvas, ex - eyeW * 0.32f, ey - eyeH * 0.38f, eyeW * 0.34f, eyeH * 0.2f, 0xFFFFFF, 0.95f)
                    fill(canvas, ex + eyeW * 0.35f, ey + eyeH * 0.38f, eyeW * 0.13f, minOf(eyeW * 0.13f, eyeH * 0.2f), 0xFFFFFF, 0.6f)
                }
            }
            val brow = if (side < 0) pose[BROW_LEFT] else pose[BROW_RIGHT]
            val worry = pose[WORRY]
            if (brow > 0.1f) stroke(canvas, ex - eyeW * 1.1f, ey - pose[EYE_H] * 1.45f - 3 * brow, ex + eyeW * 1.1f, ey - pose[EYE_H] * 1.45f - 7 * brow)
            else if (worry > 0.1f) stroke(canvas, ex - side * eyeW * 1.25f, ey - pose[EYE_H] * sy * 1.3f - worry * 7, ex + side * eyeW * 1.25f, ey - pose[EYE_H] * sy * 1.3f + worry * 7)
        }
        val mx = lean * 0.55f + gazeX * 2; val my = middle + (pose[MOUTH_Y] + 4) * sy + gazeY * 2
        if (pose[OPEN] > 0.05f) fill(canvas, mx, my + 2, 5 + pose[MOUTH_W] * 0.25f, 3.5f + pose[OPEN] * 12, INK, 1f)
        else arc(canvas, mx, my, pose[MOUTH_W], pose[CURVE] * pose[MOUTH_W] * 0.7f, 3.6f)
        canvas.restore()
    }

    /** Milk down to the ember's surface, lit by it from below; from there to the ground the ember, purer the deeper. */
    private fun glass(high: Float, level: Float, dim: Float): Shader {
        val surface = -high * level
        val colors = IntArray(STOPS); val at = FloatArray(STOPS) { it / (STOPS - 1f) }
        for (i in 0 until STOPS) {
            val y = -high * (1 - at[i]); val under = y - surface
            val lit = (1 + under / (high * 0.5f)).coerceIn(0f, 1f)
            val milk = mix(mix(0xFFFCF8, 0xE4DCD8, at[i]), Noir.EMBER, 0.34f * lit * lit)
            val ember = mix(Noir.EMBER, 0xFFFFFF, 0.42f - 0.5f * under / (high * level + 1))
            colors[i] = mix(mix(milk, ember, under / 10 + 0.5f), 0, dim)
        }
        return LinearGradient(0f, -high, 0f, 0f, colors, at, Shader.TileMode.CLAMP)
    }

    private fun mix(a: Int, b: Int, part: Float): Int {
        val t = part.coerceIn(0f, 1f)
        fun one(shift: Int) = Math.round((a shr shift and 255) * (1 - t) + (b shr shift and 255) * t)
        return Color.rgb(one(16), one(8), one(0))
    }

    private fun fill(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int, alpha: Float) {
        paint.shader = null; paint.style = Paint.Style.FILL; paint.color = color; paint.alpha = (255 * alpha).toInt()
        canvas.drawOval(x - w, y - h, x + w, y + h, paint)
    }

    private fun stroke(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float) {
        paint.shader = null; paint.style = Paint.Style.STROKE; paint.strokeWidth = 4.2f; paint.color = INK or Color.BLACK
        canvas.drawLine(x0, y0, x1, y1, paint)
    }

    private fun arc(canvas: Canvas, x: Float, y: Float, half: Float, sag: Float, wide: Float) {
        line.rewind(); line.moveTo(x - half, y); line.cubicTo(x - half / 2, y + sag * 1.333f, x + half / 2, y + sag * 1.333f, x + half, y)
        paint.shader = null; paint.style = Paint.Style.STROKE; paint.strokeWidth = wide; paint.color = INK or Color.BLACK
        canvas.drawPath(line, paint)
    }

    private companion object {
        /** The view, in the drawing's units, and how far down it the ground is. */
        const val WIDE = 236f
        const val HIGH = 172f
        const val GROUND = 160f
        const val INK = 0x15161B
        const val STOPS = 20
        val SIDES = intArrayOf(-1, 1)

        // What a pose is made of, in the order of [pose]'s numbers.
        const val FLAT = 0; const val TIP = 1; const val LEAN = 2; const val EYE_Y = 3; const val EYE_W = 4; const val EYE_H = 5; const val ARCH = 6; const val SHUT = 7
        const val WORRY = 8; const val BROW_LEFT = 9; const val BROW_RIGHT = 10; const val MOUTH_W = 11; const val MOUTH_Y = 12; const val CURVE = 13; const val OPEN = 14
        const val BLUSH = 15; const val LEVEL = 16; const val DIM = 17
        fun pose(vararg set: Pair<Int, Float>) = floatArrayOf(0f, 0.75f, 0f, -4f, 9.5f, 13.5f, 0f, 0f, 0f, 0f, 0f, 8f, 24f, 0.55f, 0f, 0f, 0.3f, 0f).also { p -> set.forEach { (i, v) -> p[i] = v } }
        val POSES = mapOf(
            Mood.CALM to pose(),
            Mood.HAPPY to pose(FLAT to 0.05f, ARCH to 1f, EYE_W to 11f, MOUTH_W to 19f, CURVE to 1.1f, BLUSH to 1f, MOUTH_Y to 23f, TIP to 1f, LEVEL to 0.42f),
            Mood.LISTENING to pose(FLAT to -0.1f, EYE_W to 11.5f, EYE_H to 17f, EYE_Y to -6f, MOUTH_W to 6f, OPEN to 0.45f, MOUTH_Y to 26f, TIP to 1f),
            Mood.THINKING to pose(EYE_H to 12f, MOUTH_W to 7f, CURVE to -0.1f, BROW_LEFT to 0.8f, LEAN to 9f, MOUTH_Y to 25f),
            Mood.NEEDED to pose(FLAT to -0.16f, EYE_W to 12f, EYE_H to 18f, EYE_Y to -8f, WORRY to 0.4f, MOUTH_W to 11f, OPEN to 0.25f, MOUTH_Y to 28f, LEVEL to 0.7f, TIP to 1f),
            Mood.LOOKING to pose(EYE_H to 12.5f, MOUTH_W to 6f, CURVE to -0.15f, TIP to 0.6f, MOUTH_Y to 25f, DIM to 0.1f, LEVEL to 0.16f),
            Mood.CURIOUS to pose(LEAN to -10f, BROW_RIGHT to 0.9f, MOUTH_W to 7f, CURVE to 0.5f, EYE_H to 14.5f, TIP to 1f),
            Mood.ASLEEP to pose(FLAT to 0.06f, SHUT to 1f, MOUTH_W to 5f, CURVE to 0f, TIP to 0.5f, DIM to 0.38f, EYE_Y to 1f, LEVEL to 0.14f),
            Mood.SAD to pose(FLAT to 0.04f, EYE_H to 12.5f, WORRY to 0.85f, MOUTH_W to 9f, CURVE to -0.6f, MOUTH_Y to 26f, TIP to 0.5f, LEAN to -3f, DIM to 0.22f, EYE_Y to 1f, LEVEL to 0.08f),
        )
    }
}
