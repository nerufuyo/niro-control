// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Niro the slime, as the island's Niro Devices page shows it (shell/island/src/slimeDraw.ts, its colours
 * and moods), drawn small with a Canvas. It bobs, blinks and wears its mood. It moves only while it is
 * on screen, and not at all when the system's animations are off.
 */
class Slime(context: Context) : View(context) {
    enum class Mood { CURIOUS, LISTENING, IDLE, HAPPY, SAD, LOVE }

    var mood = Mood.IDLE
        set(value) { if (field != value) { field = value; since = SystemClock.uptimeMillis(); invalidate() } }

    private var since = SystemClock.uptimeMillis()
    private val still get() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val body = Path()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val t = if (still) 0f else (SystemClock.uptimeMillis() - since) / 1000f
        val scale = minOf(width, height) / 240f
        canvas.save()
        canvas.translate((width - 240 * scale) / 2, (height - 240 * scale) / 2)
        canvas.scale(scale, scale)
        draw(canvas, t)
        canvas.restore()
        if (!still && windowVisibility == VISIBLE) postInvalidateOnAnimation()
    }

    private fun draw(c: Canvas, t: Float) {
        val beat = when (mood) { Mood.HAPPY, Mood.LOVE -> 0.9f; Mood.SAD -> 2.6f; else -> 1.7f }
        val wave = sin(2 * PI * t / beat).toFloat()
        val hop = if (mood == Mood.HAPPY || mood == Mood.LOVE) abs(wave) * 16 else 0f
        val squish = wave * if (mood == Mood.SAD) 0.025f else 0.045f
        val w = 156f * (1 + squish)
        val h = 118f * (1 - squish) * if (mood == Mood.SAD) 0.94f else 1f
        val cx = 120f + if (mood == Mood.LISTENING) sin(2 * PI * t / 3.2).toFloat() * 4 else 0f
        val ground = 206f
        val bottom = ground - hop
        val top = bottom - h

        // The shadow on the ground, smaller as it hops.
        fill(SHADOW, 0.18f * (1 - hop / 40)); c.drawOval(RectF(cx - w * 0.42f, ground - 6, cx + w * 0.42f, ground + 8), paint)

        // A mound with a soft peak.
        body.reset()
        body.moveTo(cx - w / 2, bottom)
        body.cubicTo(cx - w / 2 - 8, bottom - h * 0.62f, cx - w * 0.2f, top + 6, cx, top - 6)
        body.cubicTo(cx + w * 0.2f, top + 6, cx + w / 2 + 8, bottom - h * 0.62f, cx + w / 2, bottom)
        body.quadTo(cx, bottom + 10, cx - w / 2, bottom)
        body.close()
        paint.shader = LinearGradient(0f, top, 0f, bottom, rgb(LIGHT), rgb(DEEP), Shader.TileMode.CLAMP)
        paint.style = Paint.Style.FILL
        c.drawPath(body, paint)
        paint.shader = null
        stroke(RIM, 3.2f); c.drawPath(body, paint)
        paint.style = Paint.Style.FILL
        fill(WHITE, 0.45f); c.drawOval(RectF(cx - w * 0.33f, top + h * 0.2f, cx - w * 0.16f, top + h * 0.38f), paint)

        val eyeY = bottom - h * 0.46f
        val blink = if (mood != Mood.HAPPY && (t % 4.2f) > 4.05f) 0.12f else 1f
        val look = if (mood == Mood.LISTENING) sin(2 * PI * t / 3.2).toFloat() * 3 else 0f
        for (side in listOf(-1, 1)) {
            val ex = cx + side * 27 + look
            when (mood) {
                Mood.HAPPY -> { stroke(INK, 4.5f); c.drawArc(RectF(ex - 9, eyeY - 6, ex + 9, eyeY + 10), 200f, 140f, false, paint) }
                Mood.LOVE -> heart(c, ex, eyeY - 4, 7f, PINK, 1f)
                else -> {
                    val big = if (mood == Mood.CURIOUS && side == 1) 1.2f else 1f
                    val ry = 13f * blink * big * if (mood == Mood.SAD) 0.85f else 1f
                    fill(INK, 1f); c.drawOval(RectF(ex - 9 * big, eyeY - ry, ex + 9 * big, eyeY + ry), paint)
                    if (blink == 1f) { fill(WHITE, 0.9f); c.drawCircle(ex + 3, eyeY - 5, 3.2f, paint) }
                }
            }
            fill(PINK, 0.32f); c.drawOval(RectF(cx + side * 46 - 10, eyeY + 9, cx + side * 46 + 10, eyeY + 17), paint)
        }

        val mouthY = eyeY + 20
        when (mood) {
            Mood.HAPPY, Mood.LOVE -> {
                fill(MOUTH, 1f); c.drawArc(RectF(cx - 12, mouthY - 8, cx + 12, mouthY + 12), 0f, 180f, true, paint)
                fill(TONGUE, 1f); c.drawOval(RectF(cx - 6, mouthY + 4, cx + 6, mouthY + 11), paint)
            }
            Mood.SAD -> { stroke(MOUTH, 3.5f); c.drawArc(RectF(cx - 9, mouthY, cx + 9, mouthY + 12), 200f, 140f, false, paint) }
            Mood.CURIOUS, Mood.LISTENING -> { fill(MOUTH, 1f); c.drawOval(RectF(cx - 5, mouthY - 1, cx + 5, mouthY + 9), paint) }
            Mood.IDLE -> { stroke(MOUTH, 3.5f); c.drawArc(RectF(cx - 9, mouthY - 8, cx + 9, mouthY + 6), 20f, 140f, false, paint) }
        }

        // What it wears for its mood, floating above.
        val drift = (t % 2.4f) / 2.4f
        when (mood) {
            Mood.CURIOUS -> question(c, cx + 52, top - 4 - wave * 3)
            Mood.LISTENING -> for (i in 0..2) {
                stroke(DEEP, 3f, 1f - ((t * 0.8f + i / 3f) % 1f))
                val r = 10f + ((t * 0.8f + i / 3f) % 1f) * 26
                c.drawArc(RectF(cx + w / 2 - r, eyeY - r, cx + w / 2 + r, eyeY + r), -40f, 80f, false, paint)
            }
            Mood.HAPPY -> for (i in 0..1) sparkle(c, cx + (if (i == 0) -64 else 66), top + 8 - ((drift + i * 0.5f) % 1f) * 30, 7f, 1f - (drift + i * 0.5f) % 1f)
            Mood.LOVE -> heart(c, cx + 58, top - drift * 34, 8f, PINK, 1f - drift)
            Mood.SAD -> { fill(ICE, 0.9f * (1 - drift)); c.drawOval(RectF(cx - 36, eyeY + 10 + drift * 22, cx - 30, eyeY + 20 + drift * 22), paint) }
            Mood.IDLE -> {}
        }
        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    private fun heart(c: Canvas, x: Float, y: Float, s: Float, colour: Int, alpha: Float) {
        fill(colour, alpha)
        val p = Path()
        p.moveTo(x, y + s * 1.1f)
        p.cubicTo(x - s * 1.6f, y - s * 0.1f, x - s * 0.9f, y - s * 1.3f, x, y - s * 0.4f)
        p.cubicTo(x + s * 0.9f, y - s * 1.3f, x + s * 1.6f, y - s * 0.1f, x, y + s * 1.1f)
        c.drawPath(p, paint)
    }

    private fun sparkle(c: Canvas, x: Float, y: Float, s: Float, alpha: Float) {
        stroke(AMBER, s * 0.32f, alpha)
        paint.strokeCap = Paint.Cap.ROUND
        c.drawLine(x, y - s, x, y + s, paint)
        c.drawLine(x - s, y, x + s, y, paint)
    }

    private fun question(c: Canvas, x: Float, y: Float) {
        fill(DEEP, 1f)
        paint.textSize = 34f
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        c.drawText("?", x, y, paint)
    }

    private fun fill(colour: Int, alpha: Float) {
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = colour
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
    }

    private fun stroke(colour: Int, width: Float, alpha: Float = 1f) {
        fill(colour, alpha)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.strokeCap = Paint.Cap.ROUND
    }

    private fun rgb(colour: Int) = colour or 0xFF000000.toInt()

    private companion object {
        // The island's (slimeDraw.ts).
        const val LIGHT = 0xFF96DEFF.toInt()
        const val DEEP = 0xFF3492F0.toInt()
        const val RIM = 0xFF1662CE.toInt()
        const val INK = 0xFF0E182C.toInt()
        const val MOUTH = 0xFF142C68.toInt()
        const val TONGUE = 0xFFFF7896.toInt()
        const val ICE = 0xFFAAD7FF.toInt()
        const val PINK = 0xFFFF6996.toInt()
        const val AMBER = 0xFFFF9F0A.toInt()
        const val SHADOW = 0xFF082860.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
