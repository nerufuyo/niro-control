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

/** Told to a screen reader as a button. */
private object AsButton : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        info.className = android.widget.Button::class.java.name
    }
}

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
    /** Sends a reply to the conversation, when its notification takes one; false when it did not go. */
    val reply: ((String) -> Boolean)? = null,
    /** Ready answers, sent with one press: the shortest beside the reply's field, all of them over it. */
    val replies: List<String> = emptyList(),
    /** A call that rings: open until it is answered. */
    val ringing: Boolean = false,
    /** Where it came from and when, for a notification's card ("WhatsApp · 2 min"). */
    val app: String = "", val time: Long = 0,
    /** The battery's level, for a card about the battery: its large figure. */
    val level: Int = -1,
    /** An order's stages, drawn as steps of a line: [fraction] is (the stage it is at + 1) / [stages]. */
    val stages: Int = 0,
    /** What marks where it is on its line (an order's stage, a download's own symbol); null: a knob. */
    val glyph: Drawable? = null,
    /** Its one large figure ("80%", "1.2 MB/s"), where its kind has none of its own (a level, a share, a time). */
    val figure: String = "",
    /** When a countdown to [until] began: how far that is now is its progress. */
    val from: Long = 0,
    /** [icon] is a symbol of ours, shown in the card's colour, not an app's picture. */
    val symbol: Boolean = icon is android.graphics.drawable.VectorDrawable,
    /** What the closed pill's right end says, the first of these that fits (a speed, long and short); empty: [IslandOverlay.short] picks. */
    val pill: List<String> = emptyList(),
    /** All a notification says, for its card opened whole; empty: [sub] is all of it. */
    val full: String = "",
) {
    /** Set when others wait behind it ("+2"). */
    var more: String = ""
    /** Set on a message that waits on the closed pill: how many chats do. */
    var chats: Int = 1

    /** How far it is now, 0..1, or less than 0 when nothing says. */
    fun part(): Float = if (from in 1 until until) ((System.currentTimeMillis() - from).toFloat() / (until - from)).coerceIn(0f, 1f) else fraction
}

/**
 * The island Niro draws itself: a black pill around the camera with what is going on at its two ends, a
 * second thing in a bubble at its left (a tap swaps the two), and a card below the status bar (never over its icons) when opened.
 * One shape does all of it, moved on one spring ([SPRING_K]), and at once when the system's animations are off.
 * The window only changes size before and after a move, never during one, so the move is drawn and nothing is
 * laid out. Main thread only.
 */
@SuppressLint("ClickableViewAccessibility") // every gesture has a button or a tap that does the same
internal class IslandOverlay(private val context: Context, private val events: Events) {
    interface Events {
        fun tap()
        /** The circle: its thing takes the pill, and the pill's goes into the circle. */
        fun tapSecond()
        fun expand()
        /** A long press. */
        fun hold()
        fun collapse()
        /** A reply was left unsent: its message waits. */
        fun later()
        /** The reply to [card] went out. */
        fun sent(card: IslandCard)
        /** A touch elsewhere on the screen. */
        fun outside()
        /** Whether a song is on the pill, which two quick taps pause; if not, one tap need not wait for a second. */
        fun song(): Boolean
        fun doubleTap()
        fun swipe(step: Int)
        /** A finger is on it: it stays open a while longer. */
        fun touched()
        /** The status bar went away (an app went full screen) or came back, settled for [SETTLE_MS]. */
        fun fullscreen(full: Boolean)
    }

    private companion object {
        const val SPRING_K = 400f // nine tenths of the way in 1/6 s, at rest in 1/2 s
        const val SPRING_C = 34f // damping ratio 0.85: under 1% past the target, no bounce
        /** A card just opened takes no touch this long: it was meant for what was there before it, and one press can send an answer. */
        const val ARMED_MS = 400L
        /** About the camera's size: what it grows from and goes back to. */
        const val SEED_W = 60
        const val GAP = 4
        /** The second thing's circle, and the room round it that takes touches but is not drawn. */
        const val BUBBLE = 28
        const val REACH = 10
        /** Left free on each side of the camera, so nothing crowds it. */
        const val CLEAR = 8
        const val SETTLE_MS = 150L
        /** How much of its square a normalized symbol fills: the status bar's icons show about 45 of 55 px. */
        const val VISIBLE = 0.82f
        /** How much of its disc a symbol's square takes. */
        const val IN_DISC = 0.75f
        const val SOFT = IslandTokens.GLASS_TEXT_2
        /** Room above and under a button's words, and all round one's picture, that takes touches but is not drawn. */
        const val INSET = 6
        const val INSET_PICTURE = 4
        /** How far the glass blurs what is behind an open card. */
        const val BLUR = 28
        const val GREY = IslandTokens.ELEVATED
        /** The full-screen dot's radius. */
        const val DOT = 3
    }

    /** Position and velocity of one size, moved by [step] toward [target]. */
    private class Spring(var value: Float = 0f) {
        var target = value
        private var velocity = 0f

        /** Whether it still moves. In quarters of a frame, so that 60 and 120 Hz give the same path. */
        fun step(dt: Float): Boolean {
            val h = dt / 4
            repeat(4) {
                velocity += (SPRING_K * (target - value) - SPRING_C * velocity) * h
                value += velocity * h
            }
            if (abs(target - value) < 0.5f && abs(velocity) < 5f) snap()
            return value != target
        }

        fun snap() { value = target; velocity = 0f }
        fun set(to: Float) { target = to; snap() }
    }

    /**
     * How far something is, as a line under an open card (the closed pill shows it round its edge instead): filled in
     * the card's colour up to where it is, marked there by [glyph] or a plain knob; in [steps] parts for an order's stages.
     */
    private inner class Track : View(context) {
        var steps = 0
        var fraction = 0f
        var color = Color.WHITE
        var glyph: Drawable? = null
            set(value) { if (field !== value) { field = value; picture = value?.constantState?.newDrawable(resources)?.mutate() ?: value; picture?.setTint(IslandTokens.EXPANDED) } }
        private var picture: Drawable? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        /** Its height: room for the picture, or for the knob. */
        val tall get() = dp(if (glyph != null) 32 else 16)

        override fun onDraw(canvas: Canvas) {
            val y = height / 2f; val gap = dpf(4f); val half = dpf(2f)
            val n = steps.coerceAtLeast(1)
            val step = (width - gap * (n - 1)) / n
            val ring = dpf(if (glyph != null) 3f else 2f)
            val r = if (glyph != null) y else dpf(8f)
            val at = n * fraction.coerceIn(0f, 1f) - 1
            // In the middle of the step it is at (between two while it moves on), or as far along an unbroken line.
            val x = (if (n > 1) at * (step + gap) + step / 2 else width * fraction.coerceIn(0f, 1f)).coerceIn(r - ring, width - r + ring)
            val full = if (n > 1) x + (width - x) * (at - (n - 2)).coerceIn(0f, 1f) else x // the last step is whole
            fun part(from: Float, to: Float) { if (to - from >= half) canvas.drawRoundRect(from, y - half, to, y + half, half, half, paint) }
            // Nothing where the marker is: the glass shows round it.
            fun line(from: Float, to: Float, c: Int) { paint.color = c; part(from, minOf(to, x - r)); part(maxOf(from, x + r), to) }
            for (i in 0 until n) {
                val a = i * (step + gap)
                if (full < a + step) line(maxOf(a, minOf(full, a + step)), a + step, IslandTokens.TRACK)
                if (full > a) line(a, minOf(a + step, full), color)
            }
            paint.color = color; canvas.drawCircle(x, y, r - ring, paint)
            picture?.let { val b = dpf(8f); it.setBounds((x - b).toInt(), (y - b).toInt(), (x + b).toInt(), (y + b).toInt()); it.draw(canvas) }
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
            // 10 a second, not each frame: a song plays for hours, and every frame wakes the screen's compositor. Still when off, saving power or hidden.
            if (playing && !still && isShown && power.isInteractive && !power.isPowerSaveMode) postInvalidateDelayed(100)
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
    /** The person's choice of no movement, whatever the phone's own setting says. */
    var calm = false
    private val still get() = calm || Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    // MARK: Views

    /** The phone's words are set far larger than usual: a line holds half as many. */
    private val largeWords get() = context.resources.configuration.fontScale > 1.3f

    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(context).also { style(it, size, color, bold) }
    private fun style(view: TextView, size: Float, color: Int, bold: Boolean) = view.run {
        setTextColor(color); textSize = size; setSingleLine(); ellipsize = TextUtils.TruncateAt.END
        fontFeatureSettings = "tnum" // figures of one width: a countdown does not wobble
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun picture(round: Float): ImageView = object : ImageView(context) {
        /** In [ghost]'s picture the outline does not cut the corners. */
        override fun draw(canvas: Canvas) {
            if (!canvas.isHardwareAccelerated) canvas.clipPath(Path().apply { addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), width * round, width * round, Path.Direction.CW) })
            super.draw(canvas)
        }
    }.apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, view.width * round)
        }
    }

    // Closed: a picture at one end, and at the other the one figure that matters.
    private val endIcon = picture(0.3f)
    /** How far down the closed pill's pictures are moved, to be level with the status bar's. */
    private var lift = 0f
    // Sized by [applyLook]: the status bar's clock's size when matching it, else 11 dp.
    private val endText = Chronometer(context).also { style(it, 11f, Color.WHITE, true); it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f) }
    private val endBars = Bars()
    // Three zones: the picture centred in the left one, the camera's in the middle,
    // the figure or the bars centred in the right one; both ends as wide as the wider's content ([layout]).
    private val leftEnd = FrameLayout(context).apply { addView(endIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)) }
    private val rightEnd = FrameLayout(context).apply {
        addView(endText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        addView(endBars, FrameLayout.LayoutParams(dp(20), dp(16), Gravity.CENTER))
    }
    private val closed = LinearLayout(context).apply {
        // Its picture comes from where the open card had it: only the pill's edge cuts it.
        listOf(this, leftEnd).forEach { it.clipChildren = false; it.clipToPadding = false }
        forceHasOverlappingRendering(false) // or fading it would cut at its bounds too
        addView(leftEnd); addView(View(context)); addView(rightEnd)
    }

    // Open: the picture, the words, and what can be done.
    private val icon = picture(0.3f)
    private val title = label(15f, Color.WHITE, bold = true)
    private val sub = Chronometer(context).also { style(it, 13f, SOFT, false); it.maxLines = 2; it.isSingleLine = false }
    private val inline = LinearLayout(context)
    private val extra = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    /** Where a notification came from and when ("WhatsApp · 2 min. ago"), over its title. */
    private val source = label(12f, IslandTokens.GLASS_TEXT_3)
    /** A card's one large figure (the battery's level, a download's share, a route's distance, a timer's time), in figures all as wide. */
    private val figure = Chronometer(context).also { style(it, 28f, Color.WHITE, true); it.fontFeatureSettings = "tnum"; it.includeFontPadding = false }
    private val track = Track()
    private val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(source); addView(title); addView(sub) }
    private val opened: LinearLayout = object : LinearLayout(context) {
        /** A card on its way out takes no new touch: its buttons are there still, but not seen. */
        override fun dispatchTouchEvent(event: MotionEvent) = (event.actionMasked != MotionEvent.ACTION_DOWN || (open && event.downTime - since >= ARMED_MS)) && super.dispatchTouchEvent(event)
    }.apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false; clipToPadding = false // its parts slide in; only the glass's edge cuts them
        setPadding(dp(16), dp(16), dp(16), dp(16))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; clipChildren = false
            addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(words, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
            addView(figure, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
            addView(inline)
        })
        addView(track, LinearLayout.LayoutParams(-1, dp(32)).apply { topMargin = dp(12) })
        addView(extra)
    }
    /** Where a song is: a bar to move it by, or only a line when its player cannot be moved. */
    private var bar: SeekBar? = null
    private var played: Track? = null
    private var elapsed: TextView? = null
    private var total: TextView? = null
    private var dragging = false

    /**
     * What the pill is made of: the camera's black while closed, frosted glass when open, one turning into the other
     * as it grows. The blur is [IslandGlass]'s; this is the tint on it, the light falling on its top and its bright rim.
     */
    private val surface = object : Drawable() {
        private val fill = Paint()
        private val light = Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, 0f, 1f, 0x16FFFFFF, 0x05FFFFFF, android.graphics.Shader.TileMode.CLAMP) }
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = dpf(1f)
            shader = android.graphics.LinearGradient(0f, 0f, 0f, 1f, 0x52FFFFFF, 0x14FFFFFF, android.graphics.Shader.TileMode.CLAMP)
        }
        private val scale = android.graphics.Matrix()
        override fun draw(canvas: Canvas) {
            val p = mix.value.coerceIn(0f, 1000f) / 1000
            val solid = if (frosted) 1 - (1 - IslandTokens.GLASS) * p else 1f
            fill.color = if (p == 0f) IslandTokens.ISLAND else IslandTokens.EXPANDED
            fill.alpha = (255 * solid).roundToInt()
            canvas.drawRect(bounds, fill)
            if (p == 0f) return
            val w = pillW.value; val h = pillH.value; val x = (bounds.width() - w) / 2; val y = pillY.value; val i = dpf(0.5f)
            scale.setScale(1f, h); scale.postTranslate(0f, y)
            light.shader.setLocalMatrix(scale); rim.shader.setLocalMatrix(scale)
            light.alpha = (255 * p).roundToInt(); rim.alpha = light.alpha
            canvas.drawRect(x, y, x + w, y + h, light)
            canvas.drawRoundRect(x + i, y + i, x + w - i, y + h - i, radius(h) - i, radius(h) - i, rim)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    /** The blurred window under this one; null before Android 12 or when the system refused it. */
    private var glass: IslandGlass? = null
    /** Whether the system blurs behind the island now; the card is solid when it does not. */
    private var frosted = false

    /** What was shown before, as a picture of it, fading out while the next thing fades in. */
    private val ghost = object : View(context) {
        private var was = android.graphics.Picture()
        /** Where the shape's top was then: the picture goes along with it. */
        var top0 = 0f
        fun take(v: View) {
            alpha = if (v.visibility == VISIBLE) v.alpha else 0f
            if (alpha == 0f) return
            was = android.graphics.Picture(); top0 = pillY.value
            val canvas = was.beginRecording(body.width, body.height)
            canvas.translate(v.left.toFloat(), v.top.toFloat()); canvas.concat(v.matrix)
            v.draw(canvas)
            was.endRecording(); invalidate()
        }
        override fun onDraw(canvas: Canvas) { canvas.translate((width - was.width) / 2f, 0f); canvas.drawPicture(was) }
    }.apply { alpha = 0f }

    /** Its buttons fill much of a card: a swipe that starts on one is a swipe of the card, not a press. */
    private val body: FrameLayout = object : FrameLayout(context) {
        private var down: MotionEvent? = null
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) { down?.recycle(); down = MotionEvent.obtain(event) }
            val from = down
            if (event.actionMasked != MotionEvent.ACTION_MOVE || from == null || composing) return false
            val dx = abs(event.rawX - from.rawX); val dy = abs(event.rawY - from.rawY)
            if (maxOf(dx, dy) < slop || (dx > dy && scrolls(from))) return false
            gesture(from) // the gestures saw nothing of it so far
            return true
        }
        /** The ready answers scroll sideways themselves (a song's bar keeps its touches by itself). */
        private fun scrolls(event: MotionEvent) = answers?.let { v -> val at = IntArray(2); v.getLocationOnScreen(at); event.rawY.toInt() in at[1]..at[1] + v.height } == true
    }.apply {
        background = surface
        clipToOutline = true; clipChildren = false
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
        addView(ghost, FrameLayout.LayoutParams(-1, -1)); addView(opened); addView(closed)
    }
    private fun shape(): Int = pillW.value.roundToInt().coerceAtMost(root.width)
    private fun radius(h: Float) = minOf(h / 2, dpf(30f))

    private val bubbleIcon = picture(0.5f)
    private var bubbleCard: IslandCard? = null
    private val bubble = object : FrameLayout(context) {
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val card = bubbleCard ?: return
            val far = card.part()
            if (far < 0) return
            stroke.color = card.accent
            val i = dpf(1.5f + REACH)
            canvas.drawArc(i, i, width - i, height - i, -90f, 360 * far.coerceAtMost(1f), false, stroke)
        }
    }.apply {
        background = android.graphics.drawable.InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.BLACK); setStroke(dp(1), IslandTokens.CONTROL) }, dp(REACH))
        addView(bubbleIcon, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        setOnClickListener { feel(this, android.view.HapticFeedbackConstants.CLOCK_TICK); events.tapSecond() }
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
            val seen = 1 - 3 * mix.value / 1000 // open, the card's own line shows it
            if (card.part() < 0 || seen <= 0) return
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
            measure.getSegment(0f, measure.length * (far.value / 1000).coerceIn(0f, 1f), part, true)
            stroke.color = card.accent; stroke.alpha = (255 * seen.coerceAtMost(1f)).roundToInt()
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
    }.apply { addView(body, FrameLayout.LayoutParams(-1, -1)); addView(bubble, FrameLayout.LayoutParams(dp(BUBBLE + 2 * REACH), dp(BUBBLE + 2 * REACH))) }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        /** A second tap would pause the song. Asked at the first, which opens the card at once: it waits for no second. */
        private var twice = false
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (!on(e)) { events.outside(); return true }
            twice = !open && events.song()
            if (!(open && e.downTime - since < ARMED_MS)) events.tap()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { if (twice) events.doubleTap(); return true }
        override fun onLongPress(e: MotionEvent) { if (!on(e)) return; feel(body, android.view.HapticFeedbackConstants.LONG_PRESS); events.hold() }
        override fun onFling(from: MotionEvent?, to: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vx) > abs(vy)) { feel(body, android.view.HapticFeedbackConstants.CLOCK_TICK); events.swipe(if (vx < 0) 1 else -1) } else if (vy < 0) events.collapse() else if (open || below || !shade(from ?: to)) events.expand()
            return true
        }
    })

    /** Whether a touch is on the shape, not on the empty room the window has beside it for the circle. */
    private fun on(e: MotionEvent): Boolean {
        val at = IntArray(2).also { root.getLocationOnScreen(it) }
        return abs(e.rawX - at[0] - root.width / 2f) <= shape() / 2f + dp(8) && e.rawY - at[1] <= pillY.value + pillH.value + dp(8)
    }

    /** What a swipe down there opens on the status bar, which lies under the window: the notifications, or at the right the quick settings. */
    private fun shade(e: MotionEvent) = IslandOnTop.instance?.performGlobalAction(if (!on(e) && e.rawX > anchorX) android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
        else android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) == true

    /** By the place on the screen: the window grows between the two taps of a double one. */
    private fun gesture(event: MotionEvent) = MotionEvent.obtain(event).run { setLocation(event.rawX, event.rawY); gestures.onTouchEvent(this).also { recycle() } }

    init {
        body.setOnTouchListener { _, event -> gesture(event) }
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
    // The same spring for all that moves with the shape, in thousandths: from closed to open, from the last thing
    // shown to this one, and how far along its line this one is. Stopped halfway, each turns back from where it is.
    private val mix = Spring()
    private val fresh = Spring()
    private val far = Spring()
    /** The second thing's circle: 0 gone, 1000 there. */
    private val pop = Spring()
    /** What the open card's views hold: the card shown, but for one that is closing onto something else. */
    private var held = ""
    private var attached = false
    private var hiding = false
    private var open = false
    /** The open card says all it has, not its first lines. */
    private var whole = false
    /** When the open card came. */
    private var since = 0L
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

    fun show(card: IslandCard, second: IslandCard?, opened: Boolean, whole: Boolean = false): Boolean {
        if (composing) return true
        if (!attached && !attach()) return false
        undot()
        hiding = false
        val another = card.key != shown?.key
        if (another) {
            if (shown != null && !still) { if (mix.value < 300) ghost.take(closed) else if (opened) ghost.take(this.opened) }
            fresh.set(0f); far.set(0f)
        }
        fresh.target = 1000f; far.target = card.part().coerceAtLeast(0f) * 1000; mix.target = if (opened) 1000f else 0f
        if (opened && (another || !open)) since = SystemClock.uptimeMillis()
        shown = card
        open = opened
        this.whole = whole
        frosted = Build.VERSION.SDK_INT >= 31 && glass != null && IslandGlass.works(wm)
        bindEnds(card)
        // Closing onto something else, the card goes as it was: its words do not change on the way out.
        if (opened || held == card.key || mix.value <= 0f) { bindCard(card, held == card.key && mix.value > 500); held = card.key }
        // Another thing in the circle, there already: it springs up as the new one.
        if (second != null && second.key != bubbleCard?.key && pop.value > 500f) pop.value = 500f
        bubbleCard = second
        body.contentDescription = listOf(card.app, card.title, card.figure, card.sub, card.more).filter { it.isNotBlank() }.joinToString(". ")
        layout()
        return true
    }

    /** Nothing to show: the window goes, or with [idle] stays as a small empty pill round the camera. */
    fun hide(idle: Boolean = false) {
        if (composing || (!attached && (!idle || !attach()))) return
        if (dotColor != null && !idle) return detach() // the dot just goes: no pill to shrink into the camera
        undot()
        shown = null; open = false; hiding = !idle; bubbleCard = null
        fresh.target = 0f; mix.target = 0f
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
        mix.set(0f); fresh.set(0f)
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
        if (Build.VERSION.SDK_INT >= 31) glass?.close()
        glass = null; mix.set(0f); fresh.set(0f); pop.set(0f); held = ""; ghost.alpha = 0f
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
        if (Build.VERSION.SDK_INT >= 31) glass = runCatching { IslandGlass(top ?: context, params, dp(BLUR)) }.onFailure { android.util.Log.w("Niro", "island: no glass: $it") }.getOrNull()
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
        Island.foot = params.y + tall()
        applyLook()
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
            // As large as the clock, but no larger than the pill holds: it cannot grow between the clock and the bar's icons.
            val size = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, l.text / 2f, context.resources.displayMetrics)
            endText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size.coerceAtMost(l.text / 2f * 1.15f * context.resources.displayMetrics.density))
            endText.typeface = Typeface.create(Typeface.DEFAULT, l.weight, false)
        } else {
            endText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f)
            endText.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        endText.translationY = glyphShift(endText) + if (l.match) half(l.textY) else 0f
        lift = if (l.match) half(l.iconY) else 0f
        listOf(endIcon, endBars).forEach { it.translationY = lift }
        val bars = if (l.match) half(l.bars).roundToInt() else dp(16)
        endBars.layoutParams = FrameLayout.LayoutParams(bars * 5 / 4, bars, Gravity.CENTER)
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

    /** What a card shows in the closed pill, [size] px wide: a symbol of ours dark on a disc of the card's colour, an app's picture as it is. */
    private fun face(card: IslandCard, size: Int): Drawable? {
        val d = card.icon ?: return null
        if (!card.symbol) return if (look.match) normalized(d, size) else d
        val box = (size * IN_DISC).roundToInt()
        val symbol = normalized(d, box).let { it.constantState?.newDrawable(context.resources)?.mutate() ?: it }.apply { setTint(IslandTokens.ISLAND) }
        val disc = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(card.accent) }
        return android.graphics.drawable.LayerDrawable(arrayOf(disc, android.graphics.drawable.InsetDrawable(symbol, (size - box) / 2)))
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
        val size = iconPx(!card.symbol && card.kind == HyperIsland.Kind.NAV)
        endIcon.setImageDrawable(face(card, size))
        if (endIcon.layoutParams?.width != size) endIcon.layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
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
        card.chats > 1 -> "${card.chats}"
        card.pill.isNotEmpty() -> card.pill.first()
        card.finished -> "✓"
        card.figure.length in 1..8 -> card.figure
        card.level >= 0 -> "${card.level}%"
        card.kind == HyperIsland.Kind.PROGRESS && card.eta.isNotEmpty() -> card.eta
        card.stages > 1 -> "${(card.stages * card.fraction).roundToInt()}/${card.stages}" // a stage is no share of the way
        card.percent >= 0 && card.distance.isEmpty() -> "${card.percent}%"
        card.distance.isNotEmpty() -> card.distance
        card.eta.isNotEmpty() -> card.eta
        card.sub.isNotBlank() && card.sub.length <= 10 -> card.sub
        card.title.length <= 10 -> card.title
        else -> card.title.substringBefore(' ').takeIf { it.length in 3..10 }.orEmpty()
    }

    /** [words] in [view]; when they change in front of the person ([seen]) the new ones rise into place. */
    private fun say(view: TextView, words: String, seen: Boolean) {
        if (view.text.toString() == words) return
        view.text = words
        if (!seen || still) return
        view.animate().cancel()
        view.alpha = 0f; view.translationY = dpf(6f)
        view.animate().alpha(1f).translationY(0f).setDuration(160).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun bindCard(card: IslandCard, seen: Boolean) {
        icon.setImageDrawable(card.icon)
        // An app's picture fills its square; a symbol of ours stands in one of its card's colour.
        icon.imageTintList = if (card.symbol) ColorStateList.valueOf(card.accent) else null
        icon.setBackgroundColor(if (card.symbol) faint(card.accent) else Color.TRANSPARENT)
        dp(if (card.symbol) 10 else 0).let { icon.setPadding(it, it, it, it) }
        say(title, card.title, seen)
        // An order's status and a turn are sentences: two lines, not cut short. A file's name keeps both its ends.
        val file = card.kind == HyperIsland.Kind.PROGRESS && card.stages <= 1 && card.percent >= 0
        val long = !file && (whole || largeWords || card.kind == HyperIsland.Kind.PROGRESS || card.kind == HyperIsland.Kind.NAV)
        if (long == title.isSingleLine) { title.isSingleLine = !long; if (long) title.maxLines = if (largeWords) 3 else 2 }
        if (largeWords == source.isSingleLine) { source.isSingleLine = !largeWords; if (largeWords) source.maxLines = 2 }
        title.ellipsize = if (file) TextUtils.TruncateAt.MIDDLE else TextUtils.TruncateAt.END
        sub.maxLines = if (whole) 12 else if (card.kind == HyperIsland.Kind.MESSAGE) 3 else 2
        val now = System.currentTimeMillis()
        val ago = if (card.app.isEmpty() || card.time <= 0) "" else if (now - card.time < 60_000) context.getString(R.string.isl_now) else android.text.format.DateUtils.getRelativeTimeSpanString(
            card.time, now, android.text.format.DateUtils.MINUTE_IN_MILLIS, android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        source.text = listOf(card.app, ago, card.more).filter { it.isNotEmpty() }.joinToString(" · ")
        source.visibility = if (source.text.isEmpty()) View.GONE else View.VISIBLE
        track.visibility = if (card.part() >= 0 && card.player == null) View.VISIBLE else View.GONE
        track.steps = card.stages; track.color = card.accent; track.glyph = if (card.finished) check else card.glyph
        track.contentDescription = if (card.stages > 1) "Step ${(card.stages * card.fraction).roundToInt()} of ${card.stages}" else null
        if (track.layoutParams.height != track.tall) { track.layoutParams.height = track.tall; track.requestLayout() }
        track.invalidate()
        val timed = card.since > 0 || card.until > 0
        // One large figure at the right of each kind's card: how full, how much, how far, or the time running.
        val nav = card.kind == HyperIsland.Kind.NAV
        val bigClock = timed && card.kind == HyperIsland.Kind.TIMER
        val big = when {
            card.figure.isNotEmpty() -> card.figure
            card.level >= 0 -> "${card.level}%"
            card.finished -> ""
            nav -> card.distance
            card.kind == HyperIsland.Kind.PROGRESS && card.eta.isNotEmpty() -> card.eta
            card.kind == HyperIsland.Kind.PROGRESS && card.percent >= 0 && card.stages <= 1 -> "${card.percent}%"
            else -> ""
        }
        clock(figure, card, big, timed = bigClock)
        figure.textSize = if (big.length > 6 && !bigClock) 20f else 28f // "12.4 MB/s" leaves room for its title
        figure.setTextColor(card.accent)
        figure.visibility = if (bigClock || big.isNotEmpty()) View.VISIBLE else View.GONE
        clock(sub, card, when {
            card.finished -> "Complete"
            nav -> (listOf(card.eta) + card.sub.split(" • ")).filter { it.isNotBlank() && it != card.distance }.distinct().joinToString(" · ")
            whole && card.full.isNotEmpty() -> card.full
            else -> card.sub
        }, timed = !bigClock)
        sub.visibility = if ((timed && !bigClock) || sub.text.isNotBlank()) View.VISIBLE else View.GONE
        // The buttons are made again only when they are others: a tick of the song must not take one from under a finger.
        val shape = card.key + card.accent + card.buttons.joinToString { it.label } + (card.player?.seek != null) + (card.player?.duration ?: 0) + (card.reply != null) + card.replies + whole
        if (shape != bound) { bound = shape; build(card) } else current = card
        card.player?.let { p ->
            if (!dragging) { bar?.progress = p.position.toInt(); elapsed?.text = time(p.position) }
            total?.text = time(p.duration)
            played?.run { fraction = p.position.toFloat() / p.duration.coerceAtLeast(1); invalidate() }
        }
    }

    private var current: IslandCard? = null
    private val check = context.getDrawable(R.drawable.ic_set_check)
    /** [color] as the ground of a symbol or a button in that colour. */
    private fun faint(color: Int) = color and 0xFFFFFF or 0x38000000

    private fun build(card: IslandCard) {
        current = card
        inline.removeAllViews(); extra.removeAllViews(); answers = null
        bar = null; played = null; elapsed = null; total = null; dragging = false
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
        // With a reply its pictures stand beside the field; else four to a line at most, so each stays wide enough to hit.
        val (beside, all) = card.buttons.mapIndexed { i, b -> b to i }.partition { card.reply != null && it.first.icon != 0 }
        val pictures = all.isNotEmpty() && all[0].first.icon != 0
        val inset = if (pictures) INSET_PICTURE else INSET
        all.chunked(4).forEachIndexed { row, line ->
            extra.addView(LinearLayout(context).apply {
                // Even columns from edge to edge, as the line above them: the main one at the right, by the thumb.
                (if (pictures) line else line.reversed()).forEach { (b, i) ->
                    val view = button(b, i, main = b === all[0].first && card.reply == null, round = pictures).let { if (pictures) named(it, b.label.substringBefore(",")) else it }
                    addView(view, LinearLayout.LayoutParams(0, if (pictures) -2 else dp(48), 1f).apply { marginStart = if (childCount > 0 && !pictures) dp(8) else 0 })
                }
                if (pictures && row > 0) repeat(4 - line.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
            }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(if (row == 0) 12 - inset else 4); bottomMargin = if (row == all.lastIndex / 4 && !pictures) -dp(inset) else 0
            })
        }
        if (card.reply == null) return
        if (whole) addAnswers(card)
        extra.addView(LinearLayout(context).apply {
            addView(label(15f, if (card.key in drafts) Color.WHITE else SOFT).apply {
                text = drafts[card.key] ?: context.getString(R.string.isl_reply); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0)
                background = android.graphics.drawable.InsetDrawable(RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), pill(IslandTokens.CONTROL), pill(Color.WHITE)), 0, dp(INSET_PICTURE), 0, dp(INSET_PICTURE))
                setPadding(dp(16), 0, dp(16), 0) // an inset background sets its own
                contentDescription = "Reply to ${card.title}"
                accessibilityDelegate = AsButton
                setOnClickListener { writeReply() }
            }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
            // One press answers: the two shortest, where the whole card has all of them.
            if (!whole) card.replies.filter { it.length <= 3 }.take(2).forEach { words -> addView(button(IslandButton(words, GREY) { send(card, words) }, -1, round = true), LinearLayout.LayoutParams(dp(48), dp(48))) }
            beside.forEach { (b, i) -> addView(button(b, i, round = true), LinearLayout.LayoutParams(dp(48), dp(48))) }
            // The last circle's drawn edge, not its room, stands on the card's padding.
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12 - INSET_PICTURE); bottomMargin = -dp(INSET_PICTURE); marginEnd = -dp(INSET_PICTURE) })
    }

    private fun pill(color: Int) = GradientDrawable().apply { cornerRadius = dpf(24f); setColor(color) }

    private var answers: View? = null
    /** All the ready answers in one line that scrolls. */
    private fun addAnswers(card: IslandCard) {
        if (card.replies.isNotEmpty()) extra.addView(android.widget.HorizontalScrollView(context).apply {
            answers = this
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24)) // more of them than fit fade out, not cut off
            addView(LinearLayout(context).apply {
                card.replies.forEach { words -> addView(button(IslandButton(words, GREY) { send(card, words) }, -1), LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) }) }
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12 - INSET); bottomMargin = -dp(INSET) })
    }

    /** A picture's button with its name under it, which presses it too. */
    private fun named(button: View, name: String) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(button, LinearLayout.LayoutParams(dp(56), dp(56)))
        addView(label(11f, IslandTokens.GLASS_TEXT_2).apply { text = name; gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-1, -2))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // the button says it
        getChildAt(1).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setOnClickListener { button.performClick() }
    }

    private fun times(player: IslandPlayer) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        elapsed = label(12f, SOFT).also { addView(it) }
        val color = current?.accent ?: Color.WHITE
        if (player.seek == null) played = Track().also { it.color = color; addView(it, LinearLayout.LayoutParams(0, dp(16), 1f).apply { marginStart = dp(12); marginEnd = dp(12) }) }
        else bar = SeekBar(context).apply {
            max = player.duration.toInt()
            setPadding(dp(12), 0, dp(12), 0)
            // The same line and knob as [Track].
            fun line(c: Int) = GradientDrawable().apply { cornerRadius = dpf(2f); setColor(c) }
            progressDrawable = android.graphics.drawable.LayerDrawable(arrayOf(line(IslandTokens.TRACK), android.graphics.drawable.ClipDrawable(line(color), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)))
                .apply { setId(0, android.R.id.background); setId(1, android.R.id.progress) }
            maxHeight = dp(4)
            thumb = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color); setSize(dp(12), dp(12)) }
            contentDescription = "Position"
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
    /** [main]: the one most likely meant, in the card's colour. [round]: a circle, for a picture or an answer of a sign or two. */
    private fun button(b: IslandButton, index: Int, main: Boolean = false, round: Boolean = false): View {
        val tinted = main && b.icon == 0 && b.color == GREY
        val accent = current?.accent ?: Color.WHITE
        val view: View = if (b.icon != 0) ImageView(context).apply {
            // A filled one (a quick action) holds a smaller picture than a player's bare one.
            val pad = dp(if (Color.alpha(b.color) > 0) 12 else 9)
            setImageResource(b.icon); setColorFilter(Color.WHITE); setPadding(dp(11), pad, dp(11), pad); contentDescription = b.label
        } else label(if (round) 15f else 13f, if (tinted) accent else Color.WHITE, bold = true).apply { text = b.label; gravity = Gravity.CENTER; minWidth = dp(if (round) 0 else 48); (if (round) 0 else dp(12)).let { setPadding(it, 0, it, 0) } }
        // Drawn smaller than the 48 dp a finger needs: 36 dp for words, 40 for a picture.
        val shape = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), pill(if (tinted) faint(accent) else if (b.color == GREY) IslandTokens.CONTROL else b.color), pill(Color.WHITE))
        val (x, y) = view.paddingLeft to view.paddingTop
        view.background = if (b.icon != 0 || round) android.graphics.drawable.InsetDrawable(shape, dp(INSET_PICTURE)) else android.graphics.drawable.InsetDrawable(shape, 0, dp(INSET), 0, dp(INSET))
        view.setPadding(x, y, x, y) // an inset background sets its own
        fun size(to: Float, ms: Long) = android.animation.ObjectAnimator.ofPropertyValuesHolder(view, android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, to),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, to)).apply { duration = ms; interpolator = DecelerateInterpolator() }
        view.stateListAnimator = android.animation.StateListAnimator().apply { addState(intArrayOf(android.R.attr.state_pressed), size(0.93f, 90)); addState(intArrayOf(), size(1f, 150)) }
        view.accessibilityDelegate = AsButton
        view.setOnClickListener { (current?.buttons?.getOrNull(index) ?: b).run() }
        return view
    }

    // MARK: Replying

    /** What was typed and not sent, by its card: there again when the reply is. */
    private val drafts = HashMap<String, String>()

    private fun send(card: IslandCard, text: String) {
        if (text.isEmpty() || card.reply?.invoke(text) != true) return // not sent: it stays as typed
        feel(body, android.view.HapticFeedbackConstants.CONFIRM)
        endReply()
        drafts.remove(card.key)
        events.sent(card)
    }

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
            hint = "Reply to ${card.title}"; setHintTextColor(SOFT); setTextColor(Color.WHITE); textSize = 15f
            background = GradientDrawable().apply { cornerRadius = dpf(20f); setColor(IslandTokens.CONTROL) }
            setPadding(dp(16), dp(9), dp(16), dp(9)); minHeight = dp(40)
            // Said to be one line, so the keyboard has Send by the thumb and not Enter; it still wraps to four.
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT
            setHorizontallyScrolling(false); maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setOnEditorActionListener { _, _, event -> if (event == null || event.action == KeyEvent.ACTION_DOWN) send(card, text.toString().trim()); true }
            setText(drafts[card.key].orEmpty()); setSelection(text.length)
            addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) main.post { if (composing) layout() } }
        }
        writing = card.key to field
        addAnswers(card)
        extra.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(field, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
            addView(button(IslandButton("Send", card.accent.takeIf { it != Color.WHITE } ?: IslandTokens.ACCENT, R.drawable.ic_island_send) { send(card, field.text.toString().trim()) }, -1, round = true), LinearLayout.LayoutParams(dp(48), dp(48)))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12 - INSET_PICTURE); bottomMargin = -dp(INSET_PICTURE); marginEnd = -dp(INSET_PICTURE) })
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        runCatching { wm.updateViewLayout(root, params) }
        layout()
        field.requestFocus()
    }
    private var writing: Pair<String, EditText>? = null

    /** A call rings: it needs the island more than a half-written reply does. */
    fun cancelReply() = closeReply()

    /** Left without sending: what was typed is kept, and its message waits. */
    private fun closeReply() {
        if (!composing) return
        writing?.let { (key, field) -> field.text.toString().trim().let { if (it.isEmpty()) drafts.remove(key) else drafts[key] = it } }
        endReply()
        events.later()
    }

    private fun endReply() {
        if (!composing) return
        composing = false; writing = null
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        runCatching { wm.updateViewLayout(root, params) }
        bound = ""
    }

    // MARK: Moving

    private fun width() = minOf(dp(372), context.resources.displayMetrics.widthPixels - dp(20))

    /** Where the shape goes for what is in it now, and the fade between the pill's ends and the card. */
    private fun layout() {
        // The closed pill even when it opens at once: the open card's picture comes from where the pill has it.
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        // Kept to the room between the bar's clock and its icons (POCO X8 Pro: the right icons start 238 px from
        // the camera's middle): words that would not fit go, not cut short; clocks always fit (9:59:59).
        endText.maxWidth = dp(if (camera > 0 || largeWords) 42 else 120)
        val ticking = shown?.let { it.until > 0 || it.since > 0 } == true
        if (!ticking && endText.paint.measureText(endText.text.toString()) > endText.maxWidth)
            endText.text = shown?.pill.orEmpty().firstOrNull { endText.paint.measureText(it) <= endText.maxWidth }.orEmpty()
        // Three zones: both ends as wide as the wider's content (a figure at its widest form), each centred in
        // its own, the camera's room between; the same outer padding at both ends.
        val right = maxOf(
            if (endText.visibility == View.VISIBLE) { endText.measure(any, any); maxOf(endText.measuredWidth, steadyWidth(endText.text).coerceAtMost(endText.maxWidth)) } else 0,
            if (endBars.visibility == View.VISIBLE) endBars.layoutParams.width else 0)
        val pad = if (bubbleCard == null || open) padPx() else minOf(padPx(), dp(4)) // with the circle beside it, both keep off the bar's own icons
        val side = pad + maxOf(dp(tune.side) - pad, endIcon.layoutParams.width, right)
        val gap = if (camera > 0) camera + 2 * clearPx() else dp(16)
        var h = tall()
        var w = side * 2 + gap
        leftEnd.setPadding(pad, 0, 0, 0)
        rightEnd.setPadding(0, 0, pad, 0)
        leftEnd.layoutParams = LinearLayout.LayoutParams(side, -1)
        closed.getChildAt(1).layoutParams = LinearLayout.LayoutParams(gap, 1)
        rightEnd.layoutParams = LinearLayout.LayoutParams(side, -1)
        closed.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        if (open) {
            w = width()
            opened.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            h = opened.measuredHeight
            opened.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = drop }
        }
        moveBubble()
        target(w, h, if (open) drop else 0)
        root.invalidate()
    }

    private fun moveBubble() {
        val on = bubbleCard != null
        bubbleCard?.let { bubbleIcon.setImageDrawable(it.icon); bubbleIcon.imageTintList = if (it.symbol) ColorStateList.valueOf(it.accent) else null }
        bubble.contentDescription = bubbleCard?.let { "Switch to ${it.title}" }
        bubble.isClickable = on
        bubble.invalidate()
        pop.target = if (on) 1000f else 0f
    }

    /** The room the second thing's circle takes: at the pill's side (the window is even round the camera), under an open card. */
    private fun beside() = if (bubbleCard != null && !open) 2 * dp(BUBBLE + GAP + REACH) else 0
    private fun under() = if (bubbleCard != null && open) dp(BUBBLE + 2 * GAP + REACH) else 0

    /** The circle goes with the shape: from the pill's left, where the status bar has more room than among its icons, to the middle under the card, and back. */
    private fun placeBubble() {
        val p = (mix.value / 1000).coerceIn(0f, 1f)
        val size = dp(BUBBLE + 2 * REACH)
        val side = (root.width - pillW.value) / 2 - dp(GAP) - size + dp(REACH)
        val level = (tall() - size) / 2f // on the pill's middle line
        bubble.translationX = side + ((root.width - size) / 2f - side) * p
        bubble.translationY = level + (pillY.value + pillH.value + 2 * dp(GAP) - dp(REACH) - level) * p
        val s = pop.value / 1000
        bubble.scaleX = s; bubble.scaleY = s; bubble.alpha = s.coerceIn(0f, 1f)
    }

    private fun target(w: Int, h: Int, y: Int) {
        pillW.target = w.toFloat(); pillH.target = h.toFloat(); pillY.target = y.toFloat()
        val moving = pillW.value != pillW.target || pillH.value != pillH.target || pillY.value != pillY.target || pop.value != pop.target
        // The window first, as big as either shape; it shows nothing but the pill.
        if (moving) fit(maxOf(w + beside(), params.width), maxOf(h + y + under(), params.height))
        if (still) springs.forEach { it.snap() }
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
        if (Build.VERSION.SDK_INT >= 31) glass?.fit(params)
        runCatching { wm.updateViewLayout(root, params) }
    }

    private val springs = listOf(pillW, pillH, pillY, mix, fresh, far, pop)
    /** The open card's parts in the order they come in, each a little after the one before. */
    private val parts = listOf(words to 0, figure to 0, inline to 0, track to 1, extra to 2)

    /** The middle of [v] as it is laid out in the window, whatever moves it now. */
    private fun middle(v: View): Pair<Float, Float> {
        var x = v.width / 2f; var y = v.height / 2f; var at = v
        while (at !== body) { x += at.left; y += at.top; at = at.parent as? View ?: break }
        return x to y
    }

    /** Everything where the springs have it now. */
    private fun pose() {
        val p = mix.value / 1000
        val f = ((fresh.value - 150) / 500).coerceIn(0f, 1f) // the next thing is there before the shape has settled
        ghost.translationY = pillY.value - ghost.top0
        ghost.alpha = minOf(ghost.alpha, (1 - fresh.value / 450).coerceIn(0f, 1f))
        body.invalidateOutline(); surface.invalidateSelf()
        closed.translationY = pillY.value
        closed.alpha = (1 - 3 * p).coerceIn(0f, 1f) * f
        closed.visibility = if (closed.alpha > 0f) View.VISIBLE else View.INVISIBLE
        // Leaving for something else it keeps its own words, and goes with the shape alone.
        val same = held == shown?.key
        opened.visibility = if (p > 0.01f) View.VISIBLE else View.INVISIBLE
        val here = if (same || shown == null) f else 1f
        for ((v, i) in parts) {
            val a = ((p - 0.5f - 0.05f * i) / 0.3f).coerceIn(0f, 1f)
            v.alpha = a * here
            v.translationY = (1 - a) * dpf(12f) + (1 - here) * dpf(6f)
        }
        // All of it is as wide as the glass, whatever width that has now.
        val s = if (opened.width > 0) (pillW.value / opened.width).coerceIn(0.05f, 1f) else 1f
        opened.pivotX = opened.width / 2f; opened.pivotY = 0f; opened.scaleX = s; opened.scaleY = s
        // The picture grows out of the closed pill's own, and shrinks back into it.
        val small = endIcon.layoutParams.width * (if (shown?.symbol == true) IN_DISC else 1f)
        val (x0, yc) = middle(endIcon); val y0 = yc + lift; val (x1, y1) = middle(icon)
        val cx = opened.left + opened.width / 2f; val top = opened.top
        icon.translationX = cx + (x0 + (x1 - x0) * p - cx) / s - x1
        icon.translationY = top + (y0 + (y1 - y0) * p - top) / s - y1
        val k = small / (icon.layoutParams.width - 2 * icon.paddingLeft)
        icon.scaleX = (k + (1 - k) * p) / s; icon.scaleY = icon.scaleX
        // The pill's own goes the same way, so that one fades into the other and never two are seen.
        val along = if (same) p else 0f
        endIcon.translationX = (x1 - x0) * along; endIcon.translationY = lift + if (same) (y1 - y0) * p - pillY.value else 0f
        endIcon.scaleX = 1 + (1 / k - 1) * along; endIcon.scaleY = endIcon.scaleX
        icon.background?.alpha = (255 * p.coerceIn(0f, 1f)).roundToInt()
        icon.alpha = (if (same) 4 * p else (p - 0.3f) * 2).coerceIn(0f, 1f) * here
        if (track.fraction != far.value / 1000) { track.fraction = far.value / 1000; track.invalidate() }
        if (Build.VERSION.SDK_INT >= 31) glass?.move(frosted && p > 0.01f && attached, pillY.value, pillW.value, pillH.value, radius(pillH.value))
    }

    private fun step(now: Long) {
        if (!attached) return
        // Capped: a long gap (the screen was off) would otherwise throw the spring.
        val dt = if (lastFrame == 0L) 1 / 120f else ((now - lastFrame) / 1e9f).coerceAtMost(1 / 30f)
        lastFrame = now
        val moving = if (wait > 0) { wait--; true } else springs.fold(false) { any, it -> it.step(dt) or any }
        pose()
        placeBubble()
        root.invalidate()
        if (Build.VERSION.SDK_INT >= 35) root.requestedFrameRate = if (moving) View.REQUESTED_FRAME_RATE_CATEGORY_HIGH else View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
        if (moving) return Choreographer.getInstance().postFrameCallback(frame)
        lastFrame = 0L
        if (hiding) return detach()
        fit(pillW.target.roundToInt() + beside(), (pillH.target + pillY.target).roundToInt() + under())
        if (guides && BuildConfig.DEBUG) root.postDelayed({ logGeometry() }, 100)
        // The window was made smaller round its middle: the bubble's place in it moved.
        root.post { placeBubble(); root.invalidate() }
    }
}
