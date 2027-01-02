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
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator

/**
 * The app's look, in one place. Words lie on plain black; only real things have an edge: the computer, this phone, a
 * key. Light on an edge says that thing is on or at work, and it comes from where Niro is. One white key on a screen is
 * what to do next, and the one colour is the full stop of Niro's logo: what waits for the person ends in it.
 * (The island over other apps has its own, [IslandTokens].)
 */
object Noir {
    const val BLACK = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    /** What only tells, where white can be pressed: 8.8:1 on black. */
    const val GREY = 0xFFA8A8A8.toInt()
    const val EMBER = Brand.BRICK

    // Words, in sp. The display face names things, the larger the more they matter now; the phone's own face says the rest.
    const val NOW = 40f
    const val TITLE = 32f
    const val HEAD = 26f
    const val NAME = 21f
    const val BODY = 16f
    const val SMALL = 14f

    // Steps and corners, in dp: around a page, between things that belong together, a key.
    const val EDGE = 24
    const val GAP = 12
    const val KEY = 12

    // Movement, in ms: a finger's light, a change, Niro's hop, one round of a running light.
    const val TOUCH = 140L
    const val CHANGE = 420L
    const val HOP = 620L
    const val LAP = 1900L
    /** Quick away, long to settle. */
    val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** False when the phone's animations are off: then everything is at once where it ends. */
    val moves get() = ValueAnimator.areAnimatorsEnabled()

    /** [words] with the ember's full stop: they wait for the person. */
    fun due(words: CharSequence): CharSequence = SpannableString("$words.").apply { setSpan(Due(), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
}

/** The full stop of Niro's logo, round, in place of the typeface's square one. */
class Due : ReplacementSpan() {
    /** 0 while a drop of the ember is still on its way to become it. */
    var size = 1f

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, metrics: Paint.FontMetricsInt?) = Math.round(paint.textSize * 0.28f)

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val r = paint.textSize * 0.105f
        val was = paint.color
        paint.color = Noir.EMBER
        canvas.drawCircle(x + paint.textSize * 0.04f + r, y - r, r * size, paint)
        paint.color = was
    }
}

/** How much light is on an edge. */
enum class Light { OFF, REST, ON, RUNNING }

/**
 * An edge that light falls on: around something of a [fill] (null: the NOIR icons' matte black, 0: nothing), or only a
 * line, so many dp above the bottom ([lineDp]). With a [bezelDp] there is a black screen in it. Without a [rim] it is
 * seen only under a finger, whose light gathers there: a background gets its touches from its view.
 */
class Edge(context: Context, radiusDp: Int = Noir.KEY, private val fill: Int? = 0, private val rim: Boolean = true, bezelDp: Int = 0, private val lineDp: Int? = null) : Drawable() {
    private val line = lineDp != null
    private val dp = context.resources.displayMetrics.density
    private val corner = radiusDp * dp
    private val bezel = bezelDp * dp
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val edge = RectF()
    private val inner = RectF()
    private val path = Path()
    private val along = PathMeasure()
    private val part = Path()
    private val at = Matrix()
    private var matte: Shader? = null
    private var rest: Shader? = null
    private val lit by lazy(LazyThreadSafetyMode.NONE) { RadialGradient(0f, 0f, 1f, intArrayOf(0xF5FFFFFF.toInt(), 0x8CFFFFFF.toInt(), 0x40FFFFFF, 0x26FFFFFF), floatArrayOf(0f, 0.25f, 0.6f, 1f), Shader.TileMode.CLAMP) }
    private val spot by lazy(LazyThreadSafetyMode.NONE) { RadialGradient(0f, 0f, SPOT * dp, Noir.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP) }

    /** How far the light has spread, 0 to 1. */
    private var level = 0f
    private var changing: ValueAnimator? = null
    private var touch = 0f
    private var touching: ValueAnimator? = null
    private var pressed = false
    private var focused = false
    private var x = 0f
    private var y = 0f
    private var lap: ValueAnimator? = null
    private val head = FloatArray(2)

    /** Where the light comes from, in px from the left; from the corner when nobody stands there. */
    var from = 0f
        set(value) { field = value; invalidateSelf() }

    /** Called with where the running light is, in px from this edge's top left: for eyes that follow it. */
    var watcher: ((Float, Float) -> Unit)? = null

    var light = Light.REST
        set(value) {
            if (field == value) return
            val first = bounds.isEmpty
            field = value
            val to = if (value == Light.ON) 1f else 0f
            changing?.cancel()
            if (first) level = to else changing = ValueAnimator.ofFloat(level, to).apply {
                duration = Noir.CHANGE * 2; interpolator = Noir.EASE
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
        box.set(bounds)
        edge.set(box); edge.inset(dp / 2, dp / 2); edge.bottom -= (lineDp ?: 0) * dp
        inner.set(box); inner.inset(bezel, bezel)
        if (fill == null) matte = LinearGradient(box.left, box.top, box.left + box.width() * 0.5f, box.bottom,
            intArrayOf(0xFF262626.toInt(), 0xFF161616.toInt(), 0xFF0B0B0B.toInt()), floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
        if (!rim) return
        path.reset()
        if (line) { path.moveTo(edge.left, edge.bottom); path.lineTo(edge.right, edge.bottom) }
        else path.addRoundRect(edge, radius(), radius(), Path.Direction.CW)
        along.setPath(path, !line)
        // As on the icons: bright where the light comes from, gone on the far side, a last glint at the end.
        rest = LinearGradient(box.left, box.top, box.right, box.bottom, intArrayOf(0x7AFFFFFF, 0x33FFFFFF, 0x1FFFFFFF, 0x47FFFFFF), floatArrayOf(0f, 0.38f, 0.7f, 1f), Shader.TileMode.CLAMP)
    }

    private fun radius() = minOf(corner, minOf(edge.width(), edge.height()) / 2)

    override fun draw(canvas: Canvas) {
        val r = minOf(corner, minOf(box.width(), box.height()) / 2)
        if (!line) {
            if (fill == null) surface(canvas, matte, 1f, r)
            else if (fill != 0) { paint.style = Paint.Style.FILL; paint.shader = null; paint.color = fill; canvas.drawRoundRect(box, r, r, paint) }
            if (bezel > 0) {
                paint.style = Paint.Style.FILL; paint.shader = null; paint.color = Noir.BLACK
                canvas.drawRoundRect(inner, r - bezel * 0.9f, r - bezel * 0.9f, paint)
            }
            if (touch > 0) if (fill == Noir.WHITE) { paint.shader = null; paint.color = Noir.BLACK; paint.alpha = (40 * touch).toInt(); canvas.drawRoundRect(box, r, r, paint) }
                else surface(canvas, spot.placed(x, y, 1f), 0.16f * touch, r)
        }
        if (focused) stroke(canvas, null, 1f, 2 * dp)
        if (!rim) return
        stroke(canvas, rest, if (light == Light.OFF) 0.5f else 1f)
        if (level > 0) stroke(canvas, lit.placed(from, if (line) edge.bottom else box.top, maxOf(1f, box.width() * (if (line) 2f else 1.15f) * level)), 1f, 1.5f * dp)
        if (touch > 0 && fill != Noir.WHITE) stroke(canvas, spot.placed(x, y, 1f), touch, 1.5f * dp)
        if (light == Light.RUNNING) running(canvas)
    }

    /** A light with a tail going along the edge; with the phone's animations off, a part of the edge stays lit. */
    private fun running(canvas: Canvas) {
        val length = along.length; val piece = length * TAIL / PIECES
        // By the clock, so lights that run at the same time run together, also on an edge that was just made again.
        val round = if (lap == null) 0.4f else (SystemClock.uptimeMillis() % Noir.LAP).toFloat() / Noir.LAP
        // Off a line it runs with all of its tail before it starts again.
        val now = round * length * if (line) 1 + TAIL else 1f
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 2 * dp; paint.shader = null; paint.color = Noir.WHITE
        for (i in 0 until PIECES) {
            val end = now - i * piece; val start = end - piece
            part.rewind()
            if (start >= 0 || line) along.getSegment(start, end, part, true)
            else { along.getSegment(length + start, length + minOf(end, 0f), part, true); if (end > 0) along.getSegment(0f, end, part, true) }
            val near = 1 - i / PIECES.toFloat()
            paint.alpha = (255 * near * near).toInt()
            canvas.drawPath(part, paint)
        }
        watcher?.let { along.getPosTan(minOf(now, length), head, null); it(head[0] - box.left, head[1] - box.top) }
    }

    private fun surface(canvas: Canvas, shader: Shader?, alpha: Float, r: Float) {
        paint.style = Paint.Style.FILL; paint.shader = shader; paint.color = Noir.BLACK; paint.alpha = (255 * alpha).toInt()
        canvas.drawRoundRect(box, r, r, paint)
    }

    private fun stroke(canvas: Canvas, shader: Shader?, alpha: Float, width: Float = dp) {
        paint.style = Paint.Style.STROKE; paint.strokeWidth = width
        paint.shader = shader; paint.color = Noir.WHITE; paint.alpha = (255 * alpha).toInt()
        if (line) canvas.drawLine(edge.left, edge.bottom, edge.right, edge.bottom, paint)
        else if (fill == 0 && !rim) canvas.drawRoundRect(edge, corner, corner, paint)
        else canvas.drawPath(path, paint)
    }

    private fun Shader.placed(x: Float, y: Float, scale: Float) = apply { at.setScale(scale, scale); at.postTranslate(x, y); setLocalMatrix(at) }

    override fun getOutline(outline: Outline) = outline.setRoundRect(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt(), minOf(corner, box.height() / 2))
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        /** How far a finger's light reaches, in dp. */
        const val SPOT = 130f
        /** The running light's tail: how much of the edge, and of how many pieces, each a little darker. */
        const val TAIL = 0.34f
        const val PIECES = 24
    }
}
