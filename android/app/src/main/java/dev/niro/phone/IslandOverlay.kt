// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Choreographer
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Chronometer
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** A button. [open] is the activity it starts, for the system's island (which cannot run [run]); [type] says what [open] is. */
internal class IslandButton(
    val label: String, val color: Int, val icon: Int = 0,
    val open: PendingIntent? = null, val type: Int = if (open != null) HyperIsland.ACTIVITY else HyperIsland.BROADCAST,
    val run: () -> Unit,
)

/** A song or a video as its app tells it, in milliseconds; [seek] is null when the app cannot be moved. */
internal class IslandPlayer(val playing: Boolean, val position: Long, val duration: Long, val seek: ((Long) -> Unit)?)

/** One thing to show: [key] says whether it is the same thing again (updated in place) or another (faded in). */
internal class IslandCard(
    val key: String, val icon: Drawable?, val title: String, val sub: String = "", val since: Long = 0,
    val buttons: List<IslandButton> = emptyList(), val tap: (() -> Unit)? = null,
    /** Only the picture, for the system's own island. */
    val compact: Boolean = false,
    /** What opening it goes to, for the system's own island (it cannot run a lambda of ours). */
    val open: PendingIntent? = null,
    /** A song with its progress, for the system's island; [player] is the same for ours. */
    val music: HyperIsland.Music? = null, val player: IslandPlayer? = null,
    val kind: HyperIsland.Kind = HyperIsland.Kind.TEXT,
    /** A download: how far (0..100, or -1 when not known) and whether it is done. */
    val percent: Int = -1, val finished: Boolean = false,
    /** A timer counting down to this time; [since] is one counting up from it. */
    val until: Long = 0,
    /** A route: the next turn's distance and when you arrive. */
    val distance: String = "", val eta: String = "",
    /** Stays for as long as its source does. */
    val persistent: Boolean = false,
    /** The colour of its progress, and how far that is (0..1, or less than 0 for none) round the island's edge. */
    val accent: Int = Color.WHITE, val fraction: Float = -1f,
    /** Sends a reply to the conversation, when its notification takes one. */
    val reply: ((String) -> Unit)? = null,
    /** A call that rings: open until it is answered. */
    val ringing: Boolean = false,
    /** Where it came from and when, for a notification's card ("WhatsApp · 2 min"). */
    val app: String = "", val time: Long = 0,
    /** The battery's level, for a card about the battery: its large figure. */
    val level: Int = -1,
    /** An order's stages, drawn as points on a line: [fraction] is (the stage it is at + 1) / [stages]. */
    val stages: Int = 0,
    /** What the closed pill's right end says, the first of these that fits (a speed, long and short); empty: [IslandOverlay.short] picks. */
    val pill: List<String> = emptyList(),
) {
    /** Set when others wait behind it ("+2 more"). */
    var more: String = ""
}

/**
 * The island Niro draws itself: a black pill around the camera with what is going on at its two ends, a
 * second thing in a bubble beside it, and a card below the status bar (never over its icons) when opened.
 * One shape does all of it, moved on the desktop island's spring (shell/island/src/spring.ts: k 155, c 18),
 * and at once when the system's animations are off. The window only changes size before and after a move,
 * never during one, so the move is drawn and nothing is laid out. Main thread only.
 */
@SuppressLint("ClickableViewAccessibility") // every gesture has a button or a tap that does the same
internal class IslandOverlay(private val context: Context, private val events: Events) {
    interface Events {
        fun tap()
        fun tapSecond()
        fun expand()
        fun collapse()
        /** A touch elsewhere on the screen. */
        fun outside()
        fun doubleTap()
        fun swipe(step: Int)
        /** A finger is on it: it stays open a while longer. */
        fun touched()
        /** The status bar went away (an app went full screen) or came back, settled for [SETTLE_MS]. */
        fun fullscreen(full: Boolean)
    }

    private companion object {
        const val SPRING_K = 155f
        const val SPRING_C = 20f // damping ratio 0.8: about 1.5% past the target, no bounce
        /** About the camera's size: what it grows from and goes back to. */
        const val SEED_W = 60
        const val GAP = 6
        /** Left free on each side of the camera, so nothing crowds it. */
        const val CLEAR = 8
        const val SETTLE_MS = 150L
        /** How much of its square a normalized symbol fills: the status bar's icons show about 45 of 55 px. */
        const val VISIBLE = 0.82f
        const val SOFT = IslandTokens.TEXT_2
        const val GREY = IslandTokens.ELEVATED
        /** The full-screen dot's radius. */
        const val DOT = 3
    }

    /** Position and velocity of one size, moved by [step] toward [target]. */
    private class Spring(var value: Float = 0f) {
        var target = value
        private var velocity = 0f

        /** Whether it still moves. shortcut: explicit Euler, steady only for frames under 1/30 s (the caller caps them). */
        fun step(dt: Float): Boolean {
            velocity += (SPRING_K * (target - value) - SPRING_C * velocity) * dt
            value += velocity * dt
            if (abs(target - value) < 0.5f && abs(velocity) < 5f) snap()
            return value != target
        }

        fun snap() { value = target; velocity = 0f }
        fun set(to: Float) { target = to; snap() }
    }

    /** How far something is, as a thin line under an open card (the closed pill shows it round its edge instead). */
    private inner class Meter : View(context) {
        var fraction = -1f
        var color = Color.WHITE
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            paint.color = IslandTokens.ELEVATED; canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            paint.color = color; canvas.drawRoundRect(0f, 0f, maxOf(height.toFloat(), width * fraction.coerceIn(0f, 1f)), height.toFloat(), r, r, paint)
        }
    }

    /** An order's stages as points on a line, those it has passed filled in the card's colour. */
    private inner class Stages : View(context) {
        var count = 0
        var done = 0
        var color = Color.WHITE
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            if (count < 2) return
            val r = dpf(4f); val y = height / 2f
            val step = (width - 2 * r) / (count - 1)
            paint.strokeWidth = dpf(2f)
            for (i in 0 until count - 1) {
                paint.color = if (i < done) color else IslandTokens.ELEVATED
                canvas.drawLine(r + i * step, y, r + (i + 1) * step, y, paint)
            }
            for (i in 0 until count) { paint.color = if (i <= done) color else IslandTokens.ELEVATED; canvas.drawCircle(r + i * step, y, r, paint) }
        }
    }

    /** Five bars, symmetric about the middle line, that move while something plays. Decoration: it hears nothing. */
    private inner class Bars : View(context) {
        var color = Color.WHITE
        var playing = false
            set(value) { if (field != value) { field = value; invalidate() } }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val power = context.getSystemService(PowerManager::class.java)

        override fun onDraw(canvas: Canvas) {
            paint.color = color
            val w = width / 9f
            val t = SystemClock.uptimeMillis() / 1000f
            for (i in 0..4) {
                val tall = if (playing && !still) 0.35f + 0.6f * abs(sin(t * (3.1f + i * 1.3f) + i)) else 0.25f
                val h = height * tall
                canvas.drawRoundRect(i * 2 * w, (height - h) / 2, i * 2 * w + w, (height + h) / 2, w / 2, w / 2, paint)
            }
            // 4 a second: bars need no more, and every frame wakes the screen's compositor. Still when off, saving power or hidden.
            if (playing && !still && isShown && power.isInteractive && !power.isPowerSaveMode) postInvalidateDelayed(250)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    /** The window manager the window is put through: the one of [IslandOnTop] while that is on. */
    private var wm = context.getSystemService(WindowManager::class.java)
    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).roundToInt()
    private fun dpf(v: Float) = v * context.resources.displayMetrics.density

    /** The person's corrections to place and size; read when the window is made. */
    var tune = dev.niro.phone.bridge.Calibration()
    /** The closed pill's words and pictures, at the status bar's scale; applied when the window is made. */
    var look = dev.niro.phone.bridge.Look()
    var haptics = true
    private fun tall() = dp(tune.height)
    private fun half(v: Int) = dpf(v / 2f)
    /** A picture's size in the closed pill: a drawn symbol (a torch, an arrow) at the status icons' size, a cover or an app's icon at its own. */
    private fun iconPx(glyph: Boolean) = if (!look.match) dp(22) else half(if (glyph) look.icon else look.picture).roundToInt()
    private fun padPx() = if (look.match) half(look.pad).roundToInt() else dp(6)
    private fun clearPx() = if (look.match) half(look.clear).roundToInt() else dp(CLEAR)
    private fun feel(view: View, what: Int) { if (haptics) view.performHapticFeedback(what) }

    /** The system's animations are off: it changes shape at once. */
    private val still get() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    // MARK: Views

    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(context).also { style(it, size, color, bold) }
    private fun style(view: TextView, size: Float, color: Int, bold: Boolean) = view.run {
        setTextColor(color); textSize = size; setSingleLine(); ellipsize = TextUtils.TruncateAt.END
        fontFeatureSettings = "tnum" // figures of one width: a countdown does not wobble
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun picture(round: Float) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, view.width * round)
        }
    }

    // Closed: a picture at one end, and at the other the one figure that matters.
    private val endIcon = picture(0.3f)
    // Sized by [applyLook]: the status bar's clock's size when matching it, else 11 dp.
    private val endText = Chronometer(context).also { style(it, 11f, Color.WHITE, true); it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f) }
    private val endBars = Bars()
    /** In the status bar a bubble would cover the bar's own icons: the second thing is a small picture beside the first, never on it. */
    private val badge = picture(0.5f).apply { setBackgroundColor(Color.BLACK); setPadding(dp(1), dp(1), dp(1), dp(1)) }
    // Three zones: the picture (and the second thing's beside it) centred in the left one, the camera's in the middle,
    // the figure or the bars centred in the right one; both ends as wide as the wider's content ([layout]).
    private val leftGroup = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(endIcon, LinearLayout.LayoutParams(dp(22), dp(22)))
        addView(badge, LinearLayout.LayoutParams(dp(12), dp(12)))
    }
    private val leftEnd = FrameLayout(context).apply { addView(leftGroup, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)) }
    private val rightEnd = FrameLayout(context).apply {
        addView(endText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        addView(endBars, FrameLayout.LayoutParams(dp(20), dp(16), Gravity.CENTER))
    }
    private val closed = LinearLayout(context).apply { addView(leftEnd); addView(View(context)); addView(rightEnd) }

    // Open: the picture, the words, and what can be done.
    private val icon = picture(0.3f)
    private val title = label(15f, Color.WHITE, bold = true)
    private val sub = Chronometer(context).also { style(it, 13f, SOFT, false); it.maxLines = 2; it.isSingleLine = false }
    private val inline = LinearLayout(context)
    private val extra = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    /** Where a notification came from and when ("WhatsApp · 2 min. ago"), over its title. */
    private val source = label(12f, IslandTokens.TEXT_3)
    /** A card's one large figure (the battery's level, a download's share, a route's distance, a timer's time), in figures all as wide. */
    private val figure = Chronometer(context).also { style(it, 28f, Color.WHITE, true); it.fontFeatureSettings = "tnum"; it.includeFontPadding = false }
    private val meter = Meter()
    // The other thing going on, under an open card: a tap brings it to the front.
    private val nextIcon = ImageView(context)
    private val nextTitle = label(13f, SOFT)
    private val nextFigure = Chronometer(context).also { style(it, 13f, Color.WHITE, true); it.fontFeatureSettings = "tnum" }
    private val next = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, 0)
        addView(nextIcon, LinearLayout.LayoutParams(dp(20), dp(20)))
        addView(nextTitle, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        addView(nextFigure, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
    }
    private val stages = Stages()
    private val opened = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(source); addView(title); addView(sub) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
            addView(figure, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
            addView(inline)
        })
        addView(meter, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(14) })
        addView(stages, LinearLayout.LayoutParams(-1, dp(24)).apply { topMargin = dp(12) })
        addView(extra)
        addView(next)
    }
    private var bar: SeekBar? = null
    private var elapsed: TextView? = null
    private var total: TextView? = null
    private var dragging = false

    private val body = FrameLayout(context).apply {
        setBackgroundColor(Color.BLACK)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val w = shape()
                val x = (view.width - w) / 2
                val y = pillY.value.roundToInt()
                val h = pillH.value.roundToInt().coerceAtMost(view.height - y)
                outline.setRoundRect(x, y, x + w, y + h, radius(h.toFloat()))
            }
        }
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(opened); addView(closed)
    }
    private fun shape(): Int = pillW.value.roundToInt().coerceAtMost(root.width)
    private fun radius(h: Float) = minOf(h / 2, dpf(30f))

    private val bubbleIcon = picture(0.5f)
    private var bubbleCard: IslandCard? = null
    private val bubble = object : FrameLayout(context) {
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val card = bubbleCard ?: return
            if (card.fraction < 0) return
            stroke.color = card.accent
            val i = dpf(1.5f)
            canvas.drawArc(i, i, width - i, height - i, -90f, 360 * card.fraction.coerceIn(0f, 1f), false, stroke)
        }
    }.apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.BLACK) }
        addView(bubbleIcon, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        setOnClickListener { events.tapSecond() }
        alpha = 0f; scaleX = 0f; scaleY = 0f
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = dpf(2f) }
    private val edge = Path()
    private val part = Path()
    private val measure = PathMeasure()

    /**
     * Debug builds: lines over the pill to check its geometry against the camera (red: the cutout, green: the pill,
     * blue: what is drawn at each end, yellow: the figures' baseline, cyan: the camera's centre lines, orange: the
     * outer padding and the camera's room), and the figures behind them in the log ("island geometry").
     */
    var guides = false
        set(value) { field = value; root.invalidate() }
    private val guide = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f }
    private fun drawGuides(canvas: Canvas) {
        val at = IntArray(2).also { root.getLocationOnScreen(it) }
        fun box(v: View): android.graphics.RectF {
            val p = IntArray(2).also { v.getLocationOnScreen(it) }
            return android.graphics.RectF((p[0] - at[0]).toFloat(), (p[1] - at[1]).toFloat(), (p[0] - at[0] + v.width).toFloat(), (p[1] - at[1] + v.height).toFloat())
        }
        fun line(color: Int, r: android.graphics.RectF) { guide.color = color; canvas.drawRect(r, guide) }
        cutRect?.let { line(Color.RED, android.graphics.RectF(it).apply { offset(-at[0].toFloat(), -at[1].toFloat()) }) }
        val pill = android.graphics.RectF((root.width - shape()) / 2f, pillY.value, (root.width + shape()) / 2f, pillY.value + pillH.value)
        line(Color.GREEN, pill)
        guide.color = Color.CYAN
        canvas.drawLine((anchorX - at[0]).toFloat(), 0f, (anchorX - at[0]).toFloat(), root.height.toFloat(), guide)
        canvas.drawLine(0f, pill.centerY(), root.width.toFloat(), pill.centerY(), guide)
        if (open) return
        val l = box(leftEnd); val r = box(rightEnd)
        line(0xFFFF9500.toInt(), android.graphics.RectF(l.left + leftEnd.paddingLeft, l.top, l.right, l.bottom))
        line(0xFFFF9500.toInt(), android.graphics.RectF(r.left, r.top, r.right - rightEnd.paddingRight, r.bottom))
        val icon = box(endIcon) // on screen: with its translation
        val words = box(if (endText.visibility == View.VISIBLE) endText else endBars)
        line(Color.BLUE, icon); line(Color.BLUE, words)
        if (endText.visibility == View.VISIBLE) {
            guide.color = Color.YELLOW
            val base = words.top + endText.baseline
            canvas.drawLine(words.left, base, words.right, base, guide)
        }
    }

    /** The geometry as numbers, for the log while [guides] is on. */
    private fun logGeometry() {
        val at = IntArray(2).also { root.getLocationOnScreen(it) }
        fun mid(v: View) = IntArray(2).also { v.getLocationOnScreen(it) }.let { "${it[0] + v.width / 2},${it[1] + v.height / 2}" }
        val pillX = at[0] + (root.width - shape()) / 2f
        android.util.Log.d("Niro", "island geometry: camera ${cutRect?.centerX()},${cutRect?.centerY()} anchor $anchorX,$anchorY " +
            "pill x ${pillX.roundToInt()}..${(pillX + shape()).roundToInt()} centre ${(pillX + shape() / 2).roundToInt()},${(at[1] + pillY.value + pillH.value / 2).roundToInt()} h ${pillH.value.roundToInt()} " +
            "zones ${leftEnd.width - leftEnd.paddingLeft}/${rightEnd.width - rightEnd.paddingRight} pad ${leftEnd.paddingLeft}/${rightEnd.paddingRight} " +
            "icon ${mid(endIcon)} text ${if (endText.visibility == View.VISIBLE) mid(endText) else mid(endBars)} text '${endText.text}'")
    }

    private val root: FrameLayout = object : FrameLayout(context) {
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (guides && BuildConfig.DEBUG) drawGuides(canvas)
            dotColor?.let { dotPaint.color = it; canvas.drawCircle(width / 2f + camera / 2f + clearPx() + dpf(DOT.toFloat()), pillY.value + pillH.value / 2, dpf(DOT.toFloat()), dotPaint) }
            val card = shown ?: return
            if (card.fraction < 0 || open) return // open, the card's own line shows it
            // The progress runs round the pill from the top middle.
            val i = dpf(1f)
            val x = (width - shape()) / 2 + i
            val y = pillY.value + i
            val r = width - x
            val b = minOf(pillY.value + pillH.value, height.toFloat()) - i
            val c = radius(pillH.value) - i
            edge.rewind()
            edge.moveTo(width / 2f, y); edge.lineTo(r - c, y)
            edge.arcTo(r - 2 * c, y, r, y + 2 * c, -90f, 90f, false)
            edge.arcTo(r - 2 * c, b - 2 * c, r, b, 0f, 90f, false)
            edge.arcTo(x, b - 2 * c, x + 2 * c, b, 90f, 90f, false)
            edge.arcTo(x, y, x + 2 * c, y + 2 * c, 180f, 90f, false)
            edge.lineTo(width / 2f, y)
            measure.setPath(edge, false)
            part.rewind()
            measure.getSegment(0f, measure.length * card.fraction.coerceIn(0f, 1f), part, true)
            stroke.color = card.accent
            canvas.drawPath(part, stroke)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { if (composing) closeReply() else if (open) events.outside(); return true }
            events.touched()
            return super.dispatchTouchEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (composing && event.keyCode == KeyEvent.KEYCODE_BACK) { if (event.action == KeyEvent.ACTION_UP) closeReply(); return true }
            return super.dispatchKeyEvent(event)
        }
    }.apply { addView(body, FrameLayout.LayoutParams(-1, -1)); addView(bubble, FrameLayout.LayoutParams(tall(), tall())) }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { events.tap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { events.doubleTap(); return true }
        override fun onLongPress(e: MotionEvent) { feel(body, android.view.HapticFeedbackConstants.LONG_PRESS); events.expand() }
        override fun onFling(from: MotionEvent?, to: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vx) > abs(vy)) { feel(body, android.view.HapticFeedbackConstants.CLOCK_TICK); events.swipe(if (vx < 0) 1 else -1) } else if (vy < 0) events.collapse() else events.expand()
            return true
        }
    })

    init {
        body.setOnTouchListener { _, event -> gestures.onTouchEvent(event) }
        body.setOnClickListener { events.tap() } // a screen reader's press: a finger's goes to the gestures
    }

    // MARK: State

    private val params = WindowManager.LayoutParams(
        1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = "Niro island"
    }
    private val pillW = Spring()
    private val pillH = Spring()
    private val pillY = Spring()
    private var attached = false
    private var hiding = false
    private var open = false
    private var shown: IslandCard? = null
    private var bound = ""
    /** The camera's width at the top middle (0 without one there), and how far under the pill's top a card starts. */
    private var camera = 0
    private var drop = 0
    private var lastFrame = 0L
    /** Frames to let pass after the window grew, so the pill does not outrun it. */
    private var wait = 0
    private val frame = Choreographer.FrameCallback { now -> step(now) }

    /** A reply is being written: nothing may change under the keyboard. */
    var composing = false
        private set

    /** Puts the pill under the status bar, where it takes taps: the bar keeps those on its own line. */
    var below = false

    fun show(card: IslandCard, second: IslandCard?, opened: Boolean): Boolean {
        if (composing) return true
        if (!attached && !attach()) return false
        undot()
        hiding = false
        val another = card.key != shown?.key || opened != open
        shown = card
        open = opened
        bindEnds(card)
        bindCard(card)
        next.visibility = if (opened && second != null) View.VISIBLE else View.GONE
        if (opened && second != null) {
            nextIcon.setImageDrawable(second.icon); nextTitle.text = second.title
            clock(nextFigure, second, short(second)); nextFigure.setTextColor(second.accent)
            next.contentDescription = second.title
            next.setOnClickListener { events.tapSecond() }
        }
        bubbleCard = second?.takeIf { !opened && below }
        badge.setImageDrawable(second?.icon)
        badge.visibility = if (second != null && !below) View.VISIBLE else View.GONE
        body.contentDescription = listOf(card.title, card.sub, card.more).filter { it.isNotBlank() }.joinToString(". ")
        layout(another)
        return true
    }

    /** Nothing to show: the window goes, or with [idle] stays as a small empty pill round the camera. */
    fun hide(idle: Boolean = false) {
        if (composing || (!attached && (!idle || !attach()))) return
        if (dotColor != null && !idle) return detach() // the dot just goes: no pill to shrink into the camera
        undot()
        shown = null; open = false; hiding = !idle; bubbleCard = null
        listOf(this.opened, closed).forEach { it.animate().cancel(); it.animate().alpha(0f).setStartDelay(0).setDuration(100).start() }
        moveBubble()
        target(if (idle) idleWidth() else dp(SEED_W), tall(), 0)
    }

    /** Full screen with "A dot only": no pill, a dot of [color] beside the camera; null while there is none. */
    private var dotColor: Int? = null
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The dot of [color] beside the camera, and no pill. It takes no touch: the full-screen app under it keeps them. */
    fun dot(color: Int) {
        if (composing || (!attached && !attach())) return
        shown = null; open = false; hiding = false; bubbleCard = null
        moveBubble()
        dotColor = color
        body.visibility = View.INVISIBLE
        touchable(false)
        target(camera + 2 * (clearPx() + dp(2 * DOT)), tall(), 0)
        pillW.snap(); pillH.snap(); pillY.snap() // nothing of the pill shows to move
    }

    private fun undot() {
        dotColor = null
        body.visibility = View.VISIBLE
        touchable(true)
    }

    /**
     * Off only for the dot. An overlay that takes no touch is drawn at 80%: fine for a dot that stays put, not for the
     * pill, whose every move would flicker ([fit]).
     */
    private fun touchable(on: Boolean) {
        val flags = if (on) params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() else params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (flags == params.flags) return
        params.flags = flags
        if (attached) runCatching { wm.updateViewLayout(root, params) }
    }

    /** As wide as a pill with something in it, so it does not jump when something comes. */
    private fun idleWidth() = 2 * dp(tune.side) + if (camera > 0) camera + 2 * clearPx() else dp(16)

    // MARK: Full screen

    /**
     * A window of nothing: 1 px, see-through (alpha 0, so it never blocks a touch under it), never touchable or
     * focusable, drawing nothing. Android tells an app's own overlay whether the status bar shows, which it does not
     * tell the accessibility layer's window, so this one says when an app goes full screen, whichever window the
     * island is in. Without "Display over other apps" there is none, and the island cannot tell.
     */
    private var probe: View? = null
    private var barsHidden = false
    private val settle = Runnable { events.fullscreen(barsHidden) }

    fun watchBars(on: Boolean) {
        val plain = context.getSystemService(WindowManager::class.java)
        if (!on) { probe?.let { runCatching { plain.removeViewImmediate(it) } }; probe = null; main.removeCallbacks(settle); return }
        if (probe != null || !Settings.canDrawOverlays(context)) return
        val view = View(context).apply {
            setOnApplyWindowInsetsListener { _, insets ->
                val hidden = !insets.isVisible(WindowInsets.Type.statusBars())
                // A swipe that shows the bars for a moment, or a video's controls going on and off, is not said twice.
                if (hidden != barsHidden) { barsHidden = hidden; main.removeCallbacks(settle); main.postDelayed(settle, SETTLE_MS) }
                insets
            }
        }
        val p = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM or Gravity.START; alpha = 0f; title = "Niro island bars" }
        if (runCatching { plain.addView(view, p) }.onFailure { android.util.Log.w("Niro", "island: can't watch the status bar: $it") }.isSuccess) probe = view
    }

    fun detach() {
        Choreographer.getInstance().removeFrameCallback(frame)
        if (attached) runCatching { wm.removeViewImmediate(root) }
        attached = false; hiding = false; composing = false; shown = null; open = false; bound = ""
    }

    private fun attach(): Boolean {
        val top = IslandOnTop.instance
        wm = (top ?: context).getSystemService(WindowManager::class.java)
        params.type = if (top != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        params.token = null // the last window's, when it was of the other kind
        // The system slides a window whose frame changed from its old place: here that is the pill sweeping in from the side.
        if (Build.VERSION.SDK_INT >= 34) params.setCanPlayMoveAnimation(false)
        place()
        pillW.set(dp(SEED_W).toFloat()); pillH.set(tall().toFloat()); pillY.set(0f)
        params.width = dp(SEED_W); params.height = tall()
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        attached = runCatching { wm.addView(root, params) }.onFailure { android.util.Log.w("Niro", "island: can't add its window: $it") }.isSuccess
        root.visibility = View.VISIBLE
        return attached
    }

    /** The place, size or look were set (the settings' sliders): the window moves where it is, and the pill grows or shrinks from what it was. */
    fun retune() {
        if (!attached) return
        place()
        runCatching { wm.updateViewLayout(root, params) }
    }

    /** The camera as the system gives it and the centre the pill is put round, in screen pixels: for [guides]. */
    private var cutRect: android.graphics.Rect? = null
    private var anchorX = 0
    private var anchorY = 0

    /**
     * Round the camera, with the person's calibration and the status bar's look. The camera's centre is the anchor:
     * the pill's middle is put on it and grows the same to both sides. Across, that is the cutout's middle. Up and
     * down too, unless the cutout is as tall as the whole status bar (POCO X8 Pro: 0 to 156 px), when it only says
     * where across: then the bar's middle, and on HyperOS 2.75 dp below it, the line its clock (70 to 102 px) and its
     * own island (33 to 142 px) are centred on there.
     */
    private fun place() {
        val metrics = wm.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val cut = metrics.windowInsets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty && abs(it.centerX() - metrics.bounds.centerX()) < dp(24) }
        camera = if (below || cut == null) 0 else if (tune.camera > 0) dp(tune.camera) else cut.width()
        cutRect = cut
        anchorX = (cut?.centerX() ?: metrics.bounds.centerX()) + dp(tune.x)
        anchorY = when {
            below || cut == null -> 0
            cut.top <= 0 && cut.height() >= bars - 1 -> (bars / 2f + if (HyperIsland.supported()) dpf(2.75f) else 0f).roundToInt()
            else -> cut.centerY()
        } + dp(tune.y)
        params.x = anchorX - metrics.bounds.centerX() // the window is centred across: this puts its middle on the camera's
        params.y = if (below) bars + dp(4) + dp(tune.y) else if (cut != null) (anchorY - tall() / 2).coerceAtLeast(dp(2)) else dp(6) + dp(tune.y)
        drop = if (below) 0 else (bars + dp(6) - params.y).coerceAtLeast(0)
        applyLook()
        bubble.layoutParams = FrameLayout.LayoutParams(tall(), tall())
    }

    /**
     * The closed pill's words in the system's font at the size and weight of the status bar's clock, its pictures and
     * bars at its icons' size. All of it is centred on one line, the pill's middle: the figures by their own outline
     * (not the font's box, which has room for accents and descenders), the symbols by what is drawn of them. The
     * person's offsets move everything of a kind alike. Sizes in sp follow the person's font size; [NotificationMirror]
     * makes the window again when that changes.
     */
    private fun applyLook() {
        val l = look
        endText.includeFontPadding = false
        endText.fontFeatureSettings = "tnum" // figures all as wide: a clock or a percentage that ticks never shifts
        if (l.match) {
            endText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, l.text / 2f)
            endText.typeface = Typeface.create(Typeface.DEFAULT, l.weight, false)
        } else {
            endText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f)
            endText.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        endText.translationY = glyphShift(endText) + if (l.match) half(l.textY) else 0f
        listOf(endIcon, badge, endBars).forEach { it.translationY = if (l.match) half(l.iconY) else 0f }
        val bars = if (l.match) half(l.bars).roundToInt() else dp(16)
        endBars.layoutParams = FrameLayout.LayoutParams(bars * 5 / 4, bars, Gravity.CENTER)
        val b = iconPx(glyph = false)
        badge.layoutParams = LinearLayout.LayoutParams(if (l.match) b else dp(12), if (l.match) b else dp(12)).apply { marginStart = dp(4) }
    }

    /** How far down a figure's outline is from the middle of its line: added, the figures' middle is the view's. */
    private fun glyphShift(view: TextView): Float {
        val fm = view.paint.fontMetrics
        val r = android.graphics.Rect()
        view.paint.getTextBounds("0", 0, 1, r)
        return (fm.ascent + fm.descent) / 2 - (r.top + r.bottom) / 2f
    }

    /** The widest a figure of this form gets ("100%", "00:00"), so a change of digits never moves or clips it. */
    private fun steadyWidth(text: CharSequence): Int {
        val digits = text.toString().replace(Regex("[0-9]"), "0")
        val widest = if (digits.endsWith("%") && digits.length < 4) "100%" else digits
        return endText.paint.measureText(widest).roundToInt() + endText.paddingLeft + endText.paddingRight
    }

    /**
     * A symbol drawn so what shows of it fills [VISIBLE] of a [box] px square, centred: vectors come with their own
     * margins (a 24 dp torch, a 48 dp bolt in a disc), and the same box would show them at different sizes. Drawn
     * once per symbol and size, at the size shown, so it stays sharp.
     */
    private val normal = HashMap<Pair<Any, Int>, android.graphics.Bitmap>()
    private fun normalized(d: Drawable, box: Int): Drawable {
        if (d !is android.graphics.drawable.VectorDrawable || box <= 0) return d
        val key = (d.constantState ?: d) to box
        val done = normal.getOrPut(key) {
            val probe = box * 2
            val ink = android.graphics.Bitmap.createBitmap(probe, probe, android.graphics.Bitmap.Config.ALPHA_8)
            val copy = d.constantState?.newDrawable()?.mutate() ?: d
            copy.setBounds(0, 0, probe, probe); copy.draw(Canvas(ink))
            var x0 = probe; var y0 = probe; var x1 = -1; var y1 = -1
            for (y in 0 until probe) for (x in 0 until probe) if (ink.getPixel(x, y) ushr 24 > 24) {
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
            }
            ink.recycle()
            val out = android.graphics.Bitmap.createBitmap(box, box, android.graphics.Bitmap.Config.ARGB_8888)
            if (x1 >= 0) {
                val scale = box * VISIBLE / maxOf(x1 - x0 + 1, y1 - y0 + 1)
                Canvas(out).apply {
                    translate(box / 2f, box / 2f); scale(scale, scale); translate(-(x0 + x1 + 1) / 2f, -(y0 + y1 + 1) / 2f)
                    copy.setBounds(0, 0, probe, probe); copy.draw(this)
                }
            }
            out
        }
        return android.graphics.drawable.BitmapDrawable(context.resources, done)
    }

    // MARK: Filling it in

    /** [view] as a clock when the card has one (up from [IslandCard.since] or down to [IslandCard.until]), else as [words]. */
    private fun clock(view: Chronometer, card: IslandCard, words: String, timed: Boolean = true) {
        view.stop()
        view.isCountDown = card.until > 0
        if (timed && (card.until > 0 || card.since > 0)) {
            view.base = SystemClock.elapsedRealtime() + (if (card.until > 0) card.until else card.since) - System.currentTimeMillis()
            view.start()
        } else view.text = words
    }

    private fun bindEnds(card: IslandCard) {
        val glyph = card.icon is android.graphics.drawable.VectorDrawable
        val size = iconPx(glyph || card.kind == HyperIsland.Kind.NAV)
        endIcon.setImageDrawable(card.icon?.let { if (look.match) normalized(it, size) else it })
        if (endIcon.layoutParams?.width != size) endIcon.layoutParams = LinearLayout.LayoutParams(size, size)
        val player = card.player
        endBars.visibility = if (player != null) View.VISIBLE else View.GONE
        endText.visibility = if (player == null) View.VISIBLE else View.GONE
        endBars.color = card.accent
        endBars.playing = player?.playing == true
        clock(endText, card, short(card))
        endText.setTextColor(if (card.accent == Color.WHITE) Color.WHITE else card.accent)
    }

    /** The one short thing the closed pill's right end says: a figure, or a first name; never a sentence cut short. */
    private fun short(card: IslandCard): String = when {
        card.pill.isNotEmpty() -> card.pill.first()
        card.finished -> "✓"
        card.level >= 0 -> "${card.level}%"
        card.percent >= 0 && card.distance.isEmpty() -> "${card.percent}%"
        card.distance.isNotEmpty() -> card.distance
        card.eta.isNotEmpty() -> card.eta
        card.sub.isNotBlank() && card.sub.length <= 10 -> card.sub
        card.title.length <= 10 -> card.title
        else -> card.title.substringBefore(' ').takeIf { it.length in 3..10 }.orEmpty()
    }

    private fun bindCard(card: IslandCard) {
        icon.setImageDrawable(card.icon)
        title.text = card.title
        source.text = if (card.app.isEmpty()) "" else card.app + if (card.time > 0) " · " + android.text.format.DateUtils.getRelativeTimeSpanString(
            card.time, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS, android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE) else ""
        source.visibility = if (card.app.isEmpty()) View.GONE else View.VISIBLE
        stages.visibility = if (card.stages > 1) View.VISIBLE else View.GONE
        stages.count = card.stages; stages.color = card.accent
        stages.done = (card.stages * card.fraction.coerceIn(0f, 1f)).roundToInt() - 1; stages.invalidate()
        val timed = card.since > 0 || card.until > 0
        // One large figure at the right of each kind's card: how full, how much, how far, or the time running.
        val nav = card.kind == HyperIsland.Kind.NAV
        val bigClock = timed && card.kind == HyperIsland.Kind.TIMER
        val big = when {
            card.level >= 0 -> "${card.level}%"
            card.finished -> ""
            nav -> card.distance
            card.kind == HyperIsland.Kind.PROGRESS && card.percent >= 0 && card.stages <= 1 -> "${card.percent}%"
            else -> ""
        }
        clock(figure, card, big, timed = bigClock)
        figure.setTextColor(card.accent)
        figure.visibility = if (bigClock || big.isNotEmpty()) View.VISIBLE else View.GONE
        clock(sub, card, when {
            card.finished -> "Complete"
            nav -> (listOf(card.eta) + card.sub.split(" • ")).filter { it.isNotBlank() && it != card.distance }.distinct().plus(card.more).filter { it.isNotBlank() }.joinToString(" · ")
            else -> listOf(card.sub, card.more).filter { it.isNotBlank() }.joinToString(" · ")
        }, timed = !bigClock)
        sub.visibility = if ((timed && !bigClock) || sub.text.isNotBlank()) View.VISIBLE else View.GONE
        meter.fraction = if (card.finished || card.stages > 1) -1f else card.fraction
        meter.color = card.accent
        meter.visibility = if (meter.fraction >= 0) View.VISIBLE else View.GONE
        meter.invalidate()
        // The buttons are made again only when they are others: a tick of the song must not take one from under a finger.
        val shape = card.key + card.buttons.joinToString { it.label } + (card.player?.seek != null) + (card.player?.duration ?: 0) + (card.reply != null)
        if (shape != bound) { bound = shape; build(card) } else current = card
        card.player?.let { p ->
            if (!dragging) { bar?.progress = p.position.toInt(); elapsed?.text = time(p.position) }
            total?.text = time(p.duration)
            bar?.progressTintList = ColorStateList.valueOf(card.accent)
        }
    }

    private var current: IslandCard? = null

    private fun build(card: IslandCard) {
        current = card
        inline.removeAllViews(); extra.removeAllViews()
        bar = null; elapsed = null; total = null; dragging = false
        val player = card.player
        // The round buttons of a player carry room of their own.
        opened.setPadding(dp(16), dp(16), dp(16), dp(if (player != null) 8 else 16))
        if (player != null) {
            if (player.duration > 0) extra.addView(times(player), LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(4) })
            extra.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER
                card.buttons.forEachIndexed { i, b ->
                    // Play and pause 30 dp, the others 24: the one used most is the largest.
                    val view = button(b, i).apply { if (b.icon != R.drawable.ic_island_play && b.icon != R.drawable.ic_island_pause) setPadding(dp(14), dp(12), dp(14), dp(12)) }
                    addView(view, LinearLayout.LayoutParams(dp(52), dp(48)).apply { marginStart = dp(10); marginEnd = dp(10) })
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            return
        }
        if (card.key.startsWith("call")) { // beside the caller's name
            // Round, with the handset: answer, decline, hang up.
            card.buttons.forEachIndexed { i, b -> inline.addView(button(b, i), LinearLayout.LayoutParams(if (b.icon != 0) dp(48) else -2, dp(48)).apply { marginStart = dp(8) }) }
            return
        }
        // Four to a line at most, so each stays wide enough to hit.
        val all = card.buttons.mapIndexed { i, b -> b to i } + listOfNotNull(card.reply?.let { IslandButton("Reply", GREY) { writeReply() } to -1 })
        all.chunked(4).forEachIndexed { row, line ->
            extra.addView(LinearLayout(context).apply {
                line.forEach { (b, i) -> addView(button(b, i), LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = if (childCount > 0) dp(8) else 0 }) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (row == 0) 12 else 8) })
        }
    }

    private fun times(player: IslandPlayer) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        elapsed = label(12f, SOFT).also { addView(it) }
        bar = SeekBar(context).apply {
            max = player.duration.toInt()
            setPadding(dp(12), 0, dp(12), 0)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(Color.WHITE)
            contentDescription = "Position"
            isEnabled = player.seek != null
            if (player.seek == null) thumb = null
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, value: Int, user: Boolean) { if (user) elapsed?.text = time(value.toLong()) }
                override fun onStartTrackingTouch(view: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(view: SeekBar) { dragging = false; current?.player?.seek?.invoke(view.progress.toLong()) }
            })
        }.also { addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
        total = label(12f, SOFT).also { addView(it) }
    }

    private fun time(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** [index] finds the button again in the card shown when pressed, whose action is the newest; -1 runs [b] itself. */
    private fun button(b: IslandButton, index: Int): View {
        val view: View = if (b.icon != 0) ImageView(context).apply {
            // A filled one (a quick action) holds a smaller picture than a player's bare one.
            val pad = dp(if (Color.alpha(b.color) > 0) 12 else 9)
            setImageResource(b.icon); setColorFilter(Color.WHITE); setPadding(dp(11), pad, dp(11), pad); contentDescription = b.label
        } else label(14f, Color.WHITE, bold = true).apply { text = b.label; gravity = Gravity.CENTER; setPadding(dp(16), 0, dp(16), 0) }
        fun round(color: Int) = GradientDrawable().apply { cornerRadius = dpf(24f); setColor(color) }
        view.background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), round(b.color), round(Color.WHITE))
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
        view.setOnClickListener { (current?.buttons?.getOrNull(index) ?: b).run() }
        return view
    }

    // MARK: Replying

    private fun writeReply() {
        val card = current ?: return
        composing = true
        extra.removeAllViews()
        val field = object : EditText(context) {
            /** The keyboard comes only for a window that has the focus, which it gets a moment after asking. */
            override fun onWindowFocusChanged(has: Boolean) {
                super.onWindowFocusChanged(has)
                if (has) post { requestFocus(); context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0) }
            }
        }.apply {
            hint = "Reply to ${card.title}"; setHintTextColor(SOFT); setTextColor(Color.WHITE); textSize = 15f; maxLines = 4
            background = GradientDrawable().apply { cornerRadius = dpf(22f); setColor(GREY) }
            setPadding(dp(16), dp(10), dp(16), dp(10))
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) main.post { if (composing) layout(false) } }
        }
        extra.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(field, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button(IslandButton("Send", Color.TRANSPARENT, R.drawable.ic_island_send) {
                val text = field.text.toString().trim()
                if (text.isEmpty() || !composing) return@IslandButton // one press, one message
                closeReply()
                card.reply?.invoke(text)
            }, -1), LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        runCatching { wm.updateViewLayout(root, params) }
        layout(false)
        field.requestFocus()
    }

    /** A call rings: it needs the island more than a half-written reply does. */
    fun cancelReply() = closeReply()

    private fun closeReply() {
        if (!composing) return
        composing = false
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        runCatching { wm.updateViewLayout(root, params) }
        bound = ""
        events.collapse()
    }

    // MARK: Moving

    private fun width() = minOf(dp(372), context.resources.displayMetrics.widthPixels - dp(20))

    /** Where the shape goes for what is in it now, and the fade between the pill's ends and the card. */
    private fun layout(another: Boolean) {
        val w: Int
        val h: Int
        body.setBackgroundColor(if (open) IslandTokens.EXPANDED else IslandTokens.ISLAND)
        if (open) {
            w = width()
            opened.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            h = opened.measuredHeight
            opened.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = drop }
        } else {
            val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            // Kept to the room between the bar's clock and its icons (POCO X8 Pro: the right icons start 238 px from
            // the camera's middle): words that would not fit go, not cut short; clocks always fit (9:59:59).
            endText.maxWidth = dp(if (camera > 0) 42 else 120)
            val ticking = shown?.let { it.until > 0 || it.since > 0 } == true
            if (!ticking && endText.paint.measureText(endText.text.toString()) > endText.maxWidth)
                endText.text = shown?.pill.orEmpty().firstOrNull { endText.paint.measureText(it) <= endText.maxWidth }.orEmpty()
            // Three zones: both ends as wide as the wider's content (a figure at its widest form), each centred in
            // its own, the camera's room between; the same outer padding at both ends.
            leftGroup.measure(any, any)
            val right = maxOf(
                if (endText.visibility == View.VISIBLE) { endText.measure(any, any); maxOf(endText.measuredWidth, steadyWidth(endText.text).coerceAtMost(endText.maxWidth)) } else 0,
                if (endBars.visibility == View.VISIBLE) endBars.layoutParams.width else 0)
            val pad = padPx()
            val side = pad + maxOf(dp(tune.side) - pad, leftGroup.measuredWidth, right)
            val gap = if (camera > 0) camera + 2 * clearPx() else dp(16)
            h = tall()
            w = side * 2 + gap
            leftEnd.setPadding(pad, 0, 0, 0)
            rightEnd.setPadding(0, 0, pad, 0)
            leftEnd.layoutParams = LinearLayout.LayoutParams(side, -1)
            closed.getChildAt(1).layoutParams = LinearLayout.LayoutParams(gap, 1)
            rightEnd.layoutParams = LinearLayout.LayoutParams(side, -1)
            closed.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        }
        if (another) {
            val on = if (open) opened else closed
            val off = if (open) closed else opened
            off.animate().cancel(); off.animate().alpha(0f).setStartDelay(0).setDuration(if (still) 0 else 90).withEndAction { off.visibility = View.GONE }.start()
            on.animate().cancel(); on.visibility = View.VISIBLE
            if (still) { on.alpha = 1f; on.scaleX = 1f; on.scaleY = 1f }
            else if (!open) { // shrinking to a pill or changing pills: no delay and no pulse, or it looks like starting over
                on.scaleX = 1f; on.scaleY = 1f; on.alpha = 0f
                on.animate().alpha(1f).setStartDelay(0).setDuration(120).setInterpolator(DecelerateInterpolator()).withEndAction(null).start()
            } else {
                // Only faded in: the pill's shape grows on its own springs, and its content is never scaled with it.
                on.alpha = 0f; on.scaleX = 1f; on.scaleY = 1f
                on.animate().alpha(1f).setStartDelay(80).setDuration(220).setInterpolator(DecelerateInterpolator()).withEndAction(null).start()
            }
        }
        moveBubble()
        target(w, h, if (open) drop else 0)
        root.invalidate()
    }

    private fun moveBubble() {
        val on = bubbleCard != null
        if (on) bubbleIcon.setImageDrawable(bubbleCard?.icon)
        bubble.contentDescription = bubbleCard?.title
        bubble.isClickable = on
        bubble.invalidate()
        val to = if (on) 1f else 0f
        if (bubble.scaleX != to) { bubble.animate().cancel(); bubble.animate().alpha(to).scaleX(to).scaleY(to).setDuration(if (still) 0 else 240).setInterpolator(DecelerateInterpolator()).start() }
    }

    private fun target(w: Int, h: Int, y: Int) {
        pillW.target = w.toFloat(); pillH.target = h.toFloat(); pillY.target = y.toFloat()
        val beside = if (bubbleCard != null) 2 * (tall() + dp(GAP)) else 0
        val moving = pillW.value != pillW.target || pillH.value != pillH.target || pillY.value != pillY.target
        // The window first, as big as either shape; it shows nothing but the pill.
        if (moving) fit(maxOf(w + beside, params.width), maxOf(h + y, params.height))
        if (still) { pillW.snap(); pillH.snap(); pillY.snap() }
        Choreographer.getInstance().removeFrameCallback(frame)
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /**
     * The window's size; only this changes it, before and after a move and never in a frame of one. It always
     * takes touches: Android draws an overlay that takes none at 80%, and every move would flicker.
     */
    private fun fit(w: Int, h: Int) {
        if (!attached || (w == params.width && h == params.height)) return
        if (w > params.width || h > params.height) wait = 2
        params.width = w; params.height = h
        runCatching { wm.updateViewLayout(root, params) }
    }

    private fun step(now: Long) {
        if (!attached) return
        // Capped: a long gap (the screen was off) would otherwise throw the spring.
        val dt = if (lastFrame == 0L) 1 / 120f else ((now - lastFrame) / 1e9f).coerceAtMost(1 / 30f)
        lastFrame = now
        val moving = if (wait > 0) { wait--; true } else pillW.step(dt) or pillH.step(dt) or pillY.step(dt)
        body.invalidateOutline()
        closed.translationY = pillY.value
        bubble.translationX = (root.width + pillW.value) / 2 + dp(GAP)
        bubble.translationY = 0f
        root.invalidate()
        if (Build.VERSION.SDK_INT >= 35) root.requestedFrameRate = if (moving) View.REQUESTED_FRAME_RATE_CATEGORY_HIGH else View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
        if (moving) return Choreographer.getInstance().postFrameCallback(frame)
        lastFrame = 0L
        if (hiding) return detach()
        fit(pillW.target.roundToInt() + if (bubbleCard != null) 2 * (tall() + dp(GAP)) else 0, (pillH.target + pillY.target).roundToInt())
        if (guides && BuildConfig.DEBUG) root.postDelayed({ logGeometry() }, 100)
        // The window was made smaller round its middle: the bubble's place in it moved.
        root.post { bubble.translationX = (root.width + pillW.value) / 2 + dp(GAP); root.invalidate() }
    }
}
