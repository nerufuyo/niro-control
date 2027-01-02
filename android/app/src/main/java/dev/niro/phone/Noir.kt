// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator

/**
 * The app's look, in one place. Everything is the same matte-black tile on plain black, as the NOIR icons are, and is
 * seen by the light on its edge. The light says something: dim is off, full is on, running is at work. One white thing
 * on a screen is what to do next, and the one colour is the full stop of Niro's logo: what needs the person now.
 * (The island over other apps has its own, [IslandTokens].)
 */
object Noir {
    const val BLACK = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    /** Second words: over 7:1 on a tile. */
    const val GREY = 0xFFA8A8A8.toInt()
    const val LINE = 0x17FFFFFF
    const val EMBER = Brand.BRICK

    // Words, in sp: a page or the computer, a tile, what is read, what is beside it.
    const val TITLE = 24f
    const val NAME = 17f
    const val BODY = 15f
    const val SMALL = 13f

    // Steps and corners, in dp. Between tiles [GAP], around and inside them [EDGE].
    const val GAP = 12
    const val EDGE = 16
    const val RADIUS = 28

    // Movement, in ms: a finger's light, a change of light, the light that passes over a page, one round of a running light.
    const val TOUCH = 140L
    const val CHANGE = 420L
    const val PASS = 900L
    const val LAP = 1900L
    /** Quick away, long to settle. */
    val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** False when the phone's animations are off: then everything is at once where it ends. */
    val moves get() = ValueAnimator.areAnimatorsEnabled()
}

/** How much light is on an edge. */
enum class Light { OFF, REST, ON, RUNNING }

/**
 * The one surface. [fill] is its colour, null for the matte black; without a [rim] it is a row of a tile, seen only under
 * a finger. Under a finger the light gathers there, as on a polished edge: a background gets its touches from its view.
 */
class Tile(context: Context, radiusDp: Int = Noir.RADIUS, private val fill: Int? = null, private val rim: Boolean = true, insetDp: Int = 0) : Drawable() {
    private val dp = context.resources.displayMetrics.density
    private val corner = radiusDp * dp
    private val inset = insetDp * dp
    private val line = dp
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val edge = RectF()
    private val path = Path()
    private val along = PathMeasure()
    private val part = Path()
    private val at = Matrix()
    private var matte: Shader? = null
    private var rest: Shader? = null
    private var lit: Shader? = null
    private val band by lazy(LazyThreadSafetyMode.NONE) { LinearGradient(0f, -BAND * dp, 0f, BAND * dp, intArrayOf(0, Noir.WHITE, 0), null, Shader.TileMode.CLAMP) }
    private val spot by lazy(LazyThreadSafetyMode.NONE) { RadialGradient(0f, 0f, SPOT * dp, Noir.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP) }

    /** From dim (0) over resting (0.5) to on (1). */
    private var level = 0.5f
    private var changing: ValueAnimator? = null
    private var touch = 0f
    private var touching: ValueAnimator? = null
    private var pressed = false
    private var focused = false
    private var x = 0f
    private var y = 0f
    private var lap: ValueAnimator? = null
    private val head = FloatArray(2)

    /** Called with where the running light is, from the middle of the tile in parts of its half size: for eyes that follow it. */
    var watcher: ((Float, Float) -> Unit)? = null

    /** Where a passing light is, from this tile's top in px; NaN when none passes. */
    var pass = Float.NaN
        set(value) { field = value; invalidateSelf() }

    var light = Light.REST
        set(value) {
            if (field == value) return
            val first = bounds.isEmpty
            field = value
            val to = when (value) { Light.OFF, Light.RUNNING -> 0f; Light.REST -> 0.5f; Light.ON -> 1f }
            changing?.cancel()
            if (first) level = to else changing = ValueAnimator.ofFloat(level, to).apply {
                duration = Noir.CHANGE; interpolator = Noir.EASE
                addUpdateListener { level = it.animatedValue as Float; invalidateSelf() }; start()
            }
            run()
            invalidateSelf()
        }

    /** The running light runs only while it is seen. */
    private fun run() {
        lap?.cancel(); lap = null
        if (light != Light.RUNNING || !isVisible || !Noir.moves) return
        lap = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Noir.LAP; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener { invalidateSelf() }; start()
        }
    }

    override fun setVisible(visible: Boolean, restart: Boolean) = super.setVisible(visible, restart).also { if (it) run() }

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val focus = android.R.attr.state_focused in state
        val press = android.R.attr.state_pressed in state
        if (focus == focused && press == pressed) return false
        focused = focus
        if (press != pressed) {
            pressed = press
            touching?.cancel()
            touching = ValueAnimator.ofFloat(touch, if (press) 1f else 0f).apply {
                duration = if (press) Noir.TOUCH else Noir.CHANGE
                addUpdateListener { touch = it.animatedValue as Float; invalidateSelf() }; start()
            }
        }
        invalidateSelf()
        return true
    }

    override fun setHotspot(x: Float, y: Float) { this.x = x; this.y = y; if (pressed) invalidateSelf() }

    override fun onBoundsChange(bounds: Rect) {
        box.set(bounds); box.inset(0f, inset)
        edge.set(box); edge.inset(line / 2, line / 2)
        val l = box.left; val t = box.top; val r = box.right; val b = box.bottom
        if (fill == null) matte = LinearGradient(l, t, l + box.width() * 0.5f, b, intArrayOf(0xFF1D1D1D.toInt(), 0xFF131313.toInt(), 0xFF0B0B0B.toInt()), floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
        if (!rim) return
        path.reset(); path.addRoundRect(edge, radius(), radius(), Path.Direction.CW)
        along.setPath(path, true)
        // As on the icons: bright where the light comes from, gone on the far side, a last glint at the end.
        rest = LinearGradient(l, t, r, b, intArrayOf(0x7AFFFFFF, 0x26FFFFFF, 0x12FFFFFF, 0x3BFFFFFF), floatArrayOf(0f, 0.38f, 0.7f, 1f), Shader.TileMode.CLAMP)
        lit = LinearGradient(l, t, l, b, intArrayOf(0xF2FFFFFF.toInt(), 0x99FFFFFF.toInt(), 0xCCFFFFFF.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }

    private fun radius() = minOf(corner, minOf(edge.width(), edge.height()) / 2)

    override fun draw(canvas: Canvas) {
        val r = minOf(corner, minOf(box.width(), box.height()) / 2)
        paint.style = Paint.Style.FILL
        if (fill == null) surface(canvas, matte, 1f, r)
        else if (fill != 0) { paint.shader = null; paint.color = fill; canvas.drawRoundRect(box, r, r, paint) }
        if (fill != Noir.WHITE) {
            if (!pass.isNaN()) surface(canvas, band.moved(0f, pass), 0.05f, r)
            if (touch > 0) surface(canvas, spot.moved(x, y), 0.14f * touch, r)
        } else if (touch > 0) { paint.shader = null; paint.color = Noir.BLACK; paint.alpha = (40 * touch).toInt(); canvas.drawRoundRect(box, r, r, paint) }
        if (focused) { stroke(canvas, null, 1f, 2 * line) }
        if (!rim) return
        if (level < 1f) stroke(canvas, rest, if (level < 0.5f) 0.35f + 1.3f * level else 2 * (1 - level))
        if (level > 0.5f) stroke(canvas, lit, 2 * level - 1)
        if (!pass.isNaN()) stroke(canvas, band.moved(0f, pass), 0.9f)
        if (touch > 0) stroke(canvas, spot.moved(x, y), touch, 1.5f * line)
        if (light == Light.RUNNING) running(canvas)
    }

    /** A light with a tail going round the edge; with the phone's animations off, half the edge stays lit. */
    private fun running(canvas: Canvas) {
        val length = along.length
        // By the clock, so lights that run at the same time run together, also on a tile that was just made again.
        val at = (if (lap == null) 0.25f else (SystemClock.uptimeMillis() % Noir.LAP).toFloat() / Noir.LAP) * length
        for ((tail, alpha) in TAIL) {
            part.rewind()
            val from = at - tail * length
            if (from < 0) { along.getSegment(length + from, length, part, true); along.getSegment(0f, at, part, true) } else along.getSegment(from, at, part, true)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.5f * line; paint.strokeCap = Paint.Cap.ROUND
            paint.shader = null; paint.color = Noir.WHITE; paint.alpha = (255 * alpha).toInt()
            canvas.drawPath(part, paint)
        }
        watcher?.let { along.getPosTan(at, head, null); it((head[0] - box.centerX()) / (box.width() / 2), (head[1] - box.centerY()) / (box.height() / 2)) }
    }

    private fun surface(canvas: Canvas, shader: Shader?, alpha: Float, r: Float) {
        paint.shader = shader; paint.color = Noir.BLACK; paint.alpha = (255 * alpha).toInt()
        canvas.drawRoundRect(box, r, r, paint)
    }

    private fun stroke(canvas: Canvas, shader: Shader?, alpha: Float, width: Float = line) {
        paint.style = Paint.Style.STROKE; paint.strokeWidth = width
        paint.shader = shader; paint.color = Noir.WHITE; paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        canvas.drawRoundRect(edge, radius(), radius(), paint)
    }

    private fun Shader.moved(x: Float, y: Float) = apply { at.setTranslate(x, y); setLocalMatrix(at) }

    override fun getOutline(outline: Outline) = outline.setRoundRect(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt(), minOf(corner, box.height() / 2))
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        /** Half the height of the passing light, and how far a finger's light reaches, in dp. */
        const val BAND = 110f
        const val SPOT = 130f
        /** The running light: how long each part of its tail is, of the whole edge, and how bright. */
        val TAIL = listOf(0.3f to 0.12f, 0.23f to 0.18f, 0.16f to 0.26f, 0.1f to 0.4f, 0.05f to 0.7f)
    }
}
