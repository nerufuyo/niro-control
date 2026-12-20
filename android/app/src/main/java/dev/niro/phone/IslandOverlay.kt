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
    }

    private companion object {
        const val SPRING_K = 155f
        const val SPRING_C = 18f
        const val PILL_H = 34
        /** About the camera's size: what it grows from and goes back to. */
        const val SEED_W = 60
        const val GAP = 6
        /** Left free on each side of the camera, so nothing crowds it. */
        const val CLEAR = 8
        /** What each side of a closed pill holds: a picture or a figure, and its padding. */
        const val IDLE_SIDE = 36
        const val SOFT = 0xFFB4B4BC.toInt()
        const val GREY = 0x26FFFFFF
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

    /** Three bars that move while something plays. Decoration: it hears nothing. */
    private inner class Bars : View(context) {
        var color = Color.WHITE
        var playing = false
            set(value) { if (field != value) { field = value; invalidate() } }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val power = context.getSystemService(PowerManager::class.java)

        override fun onDraw(canvas: Canvas) {
            paint.color = color
            val w = width / 7f
            val t = SystemClock.uptimeMillis() / 1000f
            for (i in 0..3) {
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
    // In dp, not sp: the closed pill has one height, and a larger font would cut its figure.
    private val endText = Chronometer(context).also { style(it, 11f, Color.WHITE, true); it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f) }
    private val endBars = Bars()
    /** In the status bar a bubble would cover the bar's own icons: the second thing is a small picture beside the first, never on it. */
    private val badge = picture(0.5f).apply { setBackgroundColor(Color.BLACK); setPadding(dp(1), dp(1), dp(1), dp(1)) }
    private val leftEnd = FrameLayout(context).apply {
        addView(endIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER_VERTICAL or Gravity.START))
        addView(badge, FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = dp(22 + 3) })
    }
    private val rightEnd = FrameLayout(context).apply {
        addView(endText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END))
        addView(endBars, FrameLayout.LayoutParams(dp(20), dp(16), Gravity.CENTER_VERTICAL or Gravity.END))
    }
    private val closed = LinearLayout(context).apply { addView(leftEnd); addView(View(context)); addView(rightEnd) }

    // Open: the picture, the words, and what can be done.
    private val icon = picture(0.3f)
    private val title = label(15f, Color.WHITE, bold = true)
    private val sub = Chronometer(context).also { style(it, 13f, SOFT, false); it.maxLines = 2; it.isSingleLine = false }
    private val inline = LinearLayout(context)
    private val extra = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val opened = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(sub) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
            addView(inline)
        })
        addView(extra)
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

    private val root: FrameLayout = object : FrameLayout(context) {
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val card = shown ?: return
            if (card.fraction < 0) return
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
    }.apply { addView(body, FrameLayout.LayoutParams(-1, -1)); addView(bubble, FrameLayout.LayoutParams(dp(PILL_H), dp(PILL_H))) }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { events.tap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { events.doubleTap(); return true }
        override fun onLongPress(e: MotionEvent) { body.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); events.expand() }
        override fun onFling(from: MotionEvent?, to: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vx) > abs(vy)) events.swipe(if (vx < 0) 1 else -1) else if (vy < 0) events.collapse() else events.expand()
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
        hiding = false
        val another = card.key != shown?.key || opened != open
        shown = card
        open = opened
        bindEnds(card)
        bindCard(card)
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
        shown = null; open = false; hiding = !idle; bubbleCard = null
        listOf(this.opened, closed).forEach { it.animate().cancel(); it.animate().alpha(0f).setStartDelay(0).setDuration(100).start() }
        moveBubble()
        target(if (idle) idleWidth() else dp(SEED_W), dp(PILL_H), 0)
    }

    /** As wide as a pill with something in it, so it does not jump when something comes. */
    private fun idleWidth() = 2 * dp(IDLE_SIDE) + if (camera > 0) camera + 2 * dp(CLEAR) else dp(16)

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
        val metrics = wm.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val cut = metrics.windowInsets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty && abs(it.centerX() - metrics.bounds.centerX()) < dp(24) }
        camera = if (below || cut == null) 0 else cut.width()
        params.y = if (below) bars + dp(4) else if (cut != null) (cut.centerY() - dp(PILL_H) / 2).coerceAtLeast(dp(2)) else dp(6)
        drop = if (below) 0 else (bars + dp(6) - params.y).coerceAtLeast(0)
        pillW.set(dp(SEED_W).toFloat()); pillH.set(dp(PILL_H).toFloat()); pillY.set(0f)
        params.width = dp(SEED_W); params.height = dp(PILL_H)
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        attached = runCatching { wm.addView(root, params) }.onFailure { android.util.Log.w("Niro", "island: can't add its window: $it") }.isSuccess
        // A video or a game hides the status bar: the island goes with it, but for a call.
        // shortcut: a window of the accessibility layer is never told the bar is there, so it stays over full-screen apps; revisit if that annoys.
        root.setOnApplyWindowInsetsListener(if (top != null) null else View.OnApplyWindowInsetsListener { _, insets ->
            val full = !insets.isVisible(WindowInsets.Type.statusBars())
            root.visibility = if (full && shown?.key?.startsWith("call") != true) View.INVISIBLE else View.VISIBLE
            insets
        })
        root.visibility = View.VISIBLE
        return attached
    }

    // MARK: Filling it in

    /** [view] as a clock when the card has one (up from [IslandCard.since] or down to [IslandCard.until]), else as [words]. */
    private fun clock(view: Chronometer, card: IslandCard, words: String) {
        view.stop()
        view.isCountDown = card.until > 0
        if (card.until > 0 || card.since > 0) {
            view.base = SystemClock.elapsedRealtime() + (if (card.until > 0) card.until else card.since) - System.currentTimeMillis()
            view.start()
        } else view.text = words
    }

    private fun bindEnds(card: IslandCard) {
        endIcon.setImageDrawable(card.icon)
        val player = card.player
        endBars.visibility = if (player != null) View.VISIBLE else View.GONE
        endText.visibility = if (player == null) View.VISIBLE else View.GONE
        endBars.color = card.accent
        endBars.playing = player?.playing == true
        clock(endText, card, when {
            card.finished -> "✓"
            card.percent >= 0 && card.distance.isEmpty() -> "${card.percent}%"
            card.distance.isNotEmpty() -> card.distance
            else -> card.eta.ifEmpty { card.title }
        })
        endText.setTextColor(if (card.accent == Color.WHITE) Color.WHITE else card.accent)
    }

    private fun bindCard(card: IslandCard) {
        icon.setImageDrawable(card.icon)
        title.text = card.title
        val timed = card.since > 0 || card.until > 0
        clock(sub, card, when {
            card.finished -> "Complete"
            card.percent >= 0 && card.distance.isEmpty() -> "${card.percent}%" + if (card.sub.isNotBlank()) " · ${card.sub}" else ""
            else -> listOf(card.sub, card.more).filter { it.isNotBlank() }.joinToString(" · ")
        })
        sub.visibility = if (timed || sub.text.isNotBlank()) View.VISIBLE else View.GONE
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
                card.buttons.forEachIndexed { i, b -> addView(button(b, i), LinearLayout.LayoutParams(dp(52), dp(48)).apply { marginStart = dp(10); marginEnd = dp(10) }) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            return
        }
        val words = card.buttons.withIndex().toList()
        val call = card.key.startsWith("call")
        val lineOf = if (call) inline else LinearLayout(context)
        words.forEach { (i, b) ->
            lineOf.addView(button(b, i), LinearLayout.LayoutParams(if (call) -2 else 0, dp(48), if (call) 0f else 1f).apply { marginStart = if (lineOf.childCount > 0 || call) dp(8) else 0 })
        }
        if (card.reply != null) lineOf.addView(button(IslandButton("Reply", GREY) { writeReply() }, -1),
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = if (lineOf.childCount > 0) dp(8) else 0 })
        if (!call && lineOf.childCount > 0) extra.addView(lineOf, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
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
            setImageResource(b.icon); setColorFilter(Color.WHITE); setPadding(dp(11), dp(9), dp(11), dp(9)); contentDescription = b.label
        } else label(14f, Color.WHITE, bold = true).apply { text = b.label; gravity = Gravity.CENTER; setPadding(dp(16), 0, dp(16), 0) }
        fun round(color: Int) = GradientDrawable().apply { cornerRadius = dpf(24f); setColor(color) }
        view.background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), round(if (b.icon != 0) Color.TRANSPARENT else b.color), round(Color.WHITE))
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
            addView(button(IslandButton("Send", card.accent, R.drawable.ic_island_send) {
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
        if (open) {
            w = width()
            opened.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            h = opened.measuredHeight
            opened.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = drop }
        } else {
            val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            endText.maxWidth = dp(if (camera > 0) 64 else 120)
            rightEnd.setPadding(0, 0, 0, 0)
            rightEnd.measure(any, any)
            // The picture (and the small one beside it, 3 dp off) after the 6 dp of padding; 6 dp after the figure.
            val side = maxOf(dp(IDLE_SIDE), dp(if (badge.visibility == View.VISIBLE) 6 + 22 + 3 + 12 else 22 + 6), rightEnd.measuredWidth + dp(6))
            val gap = if (camera > 0) camera + 2 * dp(CLEAR) else dp(16)
            h = dp(PILL_H)
            w = side * 2 + gap
            leftEnd.setPadding(dp(6), 0, 0, 0)
            rightEnd.setPadding(0, 0, dp(6), 0)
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
                on.alpha = 0f; on.scaleX = 0.94f; on.scaleY = 0.94f
                on.pivotX = w / 2f; on.pivotY = 0f
                on.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(80).setDuration(220).setInterpolator(DecelerateInterpolator()).withEndAction(null).start()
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
        val beside = if (bubbleCard != null) 2 * dp(PILL_H + GAP) else 0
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
        fit(pillW.target.roundToInt() + if (bubbleCard != null) 2 * dp(PILL_H + GAP) else 0, (pillH.target + pillY.target).roundToInt())
        // The window was made smaller round its middle: the bubble's place in it moved.
        root.post { bubble.translationX = (root.width + pillW.value) / 2 + dp(GAP); root.invalidate() }
    }
}
