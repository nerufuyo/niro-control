// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.random.Random

/**
 * Niro, the soft drop of its own device (firmware/niro-device/main/face.c), small beside the words: its face says how
 * things are. It draws only to blink and to change its face, so it costs nothing between. [wide] is in dp.
 */
class Drop(context: Context, private val wide: Int = 108) : View(context) {
    enum class Mood { CALM, HAPPY, LOOKING, ASLEEP, SAD }

    private var pose = POSES.getValue(Mood.CALM).copyOf()
    private var posing: ValueAnimator? = null
    var mood = Mood.CALM
        set(value) {
            if (field == value) return
            field = value
            val from = pose.copyOf(); val to = POSES.getValue(value)
            fun set(part: Float) { for (i in pose.indices) pose[i] = from[i] + (to[i] - from[i]) * part; invalidate() }
            posing?.cancel()
            if (Ui.moves && isShown) posing = ValueAnimator.ofFloat(0f, 1f).apply { duration = 260; addUpdateListener { set(it.animatedValue as Float) }; start() }
            else set(1f)
            plan()
        }

    private var blink = 0f
    private var gaze = 0f
    private val next = Runnable {
        ValueAnimator.ofFloat(0f, 1f, 0f).apply { duration = 190; addUpdateListener { blink = it.animatedValue as Float; invalidate() }; start() }
        gaze = if (mood == Mood.LOOKING) Random.nextFloat() * 10 - 5 else 0f
        plan()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val body = Path().apply {
        moveTo(80f, 6f); cubicTo(124f, 6f, 152f, 44f, 152f, 82f); cubicTo(152f, 106f, 128f, 116f, 80f, 116f)
        cubicTo(32f, 116f, 8f, 106f, 8f, 82f); cubicTo(8f, 44f, 36f, 6f, 80f, 6f); close()
    }
    private val line = Path()
    private val skin = LinearGradient(0f, 6f, 0f, 116f, intArrayOf(0xFFFFFDFB.toInt(), 0xFFFFE9DC.toInt(), 0xFFFFB48C.toInt(), 0xFFFF7A45.toInt()), floatArrayOf(0f, 0.5f, 0.78f, 1f), Shader.TileMode.CLAMP)
    /** Darker towards its edge, as round things are. */
    private val round = RadialGradient(0f, 0f, 1f, intArrayOf(SHADE, SHADE, SHADE or 0x38000000), floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP)
        .apply { setLocalMatrix(Matrix().apply { setScale(95f, 72.6f); postTranslate(80f, 45.6f) }) }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO } // the words beside it say the same

    override fun onMeasure(width: Int, height: Int) = (wide * resources.displayMetrics.density).let { setMeasuredDimension(Math.round(it), Math.round(it * HIGH / WIDE)) }

    /** The next blink, while it is seen and its eyes are open. */
    private fun plan() {
        removeCallbacks(next)
        if (isShown && Ui.moves && (mood == Mood.CALM || mood == Mood.LOOKING)) postDelayed(next, 2200L + Random.nextInt(2800))
    }

    override fun onVisibilityAggregated(visible: Boolean) { super.onVisibilityAggregated(visible); if (visible) plan() else removeCallbacks(next) }

    override fun onDraw(canvas: Canvas) {
        canvas.scale(width / WIDE, width / WIDE)
        fill(canvas, 80f, 117f, 64f, 4.5f, SHADE or 0x2E000000)
        paint.style = Paint.Style.FILL; paint.color = INK
        paint.shader = skin; canvas.drawPath(body, paint)
        paint.shader = round; canvas.drawPath(body, paint)
        paint.shader = null
        val arch = pose[ARCH] > 0.5f; val shut = pose[SHUT] > 0.5f
        for (side in SIDES) {
            val x = 80 + side * 26 + gaze
            if (pose[BLUSH] > 0.05f) fill(canvas, 80f + side * 42, 76f, 9f, 5.5f, (pose[BLUSH] * 102).toInt() shl 24 or 0xFF6A4D)
            when {
                arch -> curve(canvas, x, 62f, 9f, -11f, 4.6f)
                shut -> curve(canvas, x, 62f, 9f, 0f, 4.2f)
                else -> {
                    val high = pose[EYE] * (1 - 0.9f * blink)
                    fill(canvas, x, 59f, 7.6f, high, INK)
                    if (blink < 0.5f) fill(canvas, x - 2.4f, 59f - high * 0.41f, 2.6f, 3.2f, -1)
                }
            }
            // Worried brows: up towards the middle.
            if (pose[WORRY] > 0.3f) { line.rewind(); line.moveTo(x - side * 8, 42f - 3 * pose[WORRY]); line.lineTo(x + side * 8, 42f + 3 * pose[WORRY]); stroke(canvas, 4f) }
        }
        curve(canvas, 80f + gaze * 0.4f, pose[MOUTH_Y], pose[MOUTH], pose[SMILE], 4f)
    }

    private fun fill(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int) {
        paint.style = Paint.Style.FILL; paint.color = color; canvas.drawOval(x - w, y - h, x + w, y + h, paint)
    }

    private fun curve(canvas: Canvas, x: Float, y: Float, half: Float, sag: Float, wide: Float) {
        line.rewind(); line.moveTo(x - half, y); line.quadTo(x, y + sag, x + half, y); stroke(canvas, wide)
    }

    private fun stroke(canvas: Canvas, wide: Float) { paint.style = Paint.Style.STROKE; paint.strokeWidth = wide; paint.color = INK; canvas.drawPath(line, paint) }

    private companion object {
        /** The drawing's own units. */
        const val WIDE = 160f
        const val HIGH = 121.6f
        const val INK = 0xFF1C1411.toInt()
        const val SHADE = 0x7A2A12
        val SIDES = intArrayOf(-1, 1)

        // What a face is made of, in the order of [pose]'s numbers.
        const val EYE = 0; const val ARCH = 1; const val SHUT = 2; const val WORRY = 3; const val MOUTH = 4; const val MOUTH_Y = 5; const val SMILE = 6; const val BLUSH = 7
        val POSES = mapOf(
            Mood.CALM to floatArrayOf(11f, 0f, 0f, 0f, 8f, 79f, 7f, 0f),
            Mood.HAPPY to floatArrayOf(11f, 1f, 0f, 0f, 12f, 76f, 13f, 1f),
            Mood.LOOKING to floatArrayOf(11.5f, 0f, 0f, 0f, 5f, 80f, 2f, 0f),
            Mood.ASLEEP to floatArrayOf(4f, 0f, 1f, 0f, 5f, 78f, 0f, 0f),
            Mood.SAD to floatArrayOf(9.5f, 0f, 0f, 1f, 8f, 83f, -8f, 0f),
        )
    }
}
