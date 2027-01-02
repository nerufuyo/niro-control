// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.niro.phone.bridge.IslandSettings
import dev.niro.phone.direct.DirectAgents
import dev.niro.phone.direct.DirectRelay

/** What the app's screens are built of: words, pictures, rows on cards, keys, sheets from the foot, and the bar with its four places. */
abstract class NiroScreen : Activity() {
    /** The places of the bar at the foot, each a screen of its own. */
    protected enum class Tab(val screen: Class<*>, val glyph: Int, val label: Int) {
        HOME(MainActivity::class.java, R.drawable.ph_house, R.string.tab_home),
        ICONS(IconsActivity::class.java, R.drawable.ph_squares_four, R.string.tab_icons),
        WORK(WorkActivity::class.java, R.drawable.ph_receipt, R.string.tab_work),
        ISLAND(IslandSettingsActivity::class.java, R.drawable.ph_island, R.string.tab_island),
    }

    private val night get() = resources.configuration.isNightModeActive
    /** Words so large that two things no longer fit beside each other. */
    protected val large get() = resources.configuration.fontScale > 1.3f
    /** A screen narrower than most phones'. */
    protected val narrow get() = resources.configuration.screenWidthDp < 360

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        under(window)
    }

    override fun onResume() { super.onResume(); mark() }

    /** Draws under the phone's own bars. [white]: the clock's words, over a coloured top. */
    protected fun under(window: Window, white: Boolean = night) {
        window.setDecorFitsSystemWindows(false)
        @Suppress("DEPRECATION") // from Android 15 they are clear anyway
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        val clock = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS; val foot = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.decorView.windowInsetsController?.setSystemBarsAppearance((if (white) 0 else clock) or (if (night) 0 else foot), clock or foot)
    }

    protected fun s(id: Int, vararg with: Any) = if (with.isEmpty()) getString(id) else getString(id, *with)
    protected fun many(id: Int, count: Int) = resources.getQuantityString(id, count, count)
    protected fun dp(value: Int) = Math.round(value * resources.displayMetrics.density)

    // MARK: Words and pictures

    protected fun face(weight: Int) = faces.getOrPut(weight) { Typeface.create(resources.getFont(R.font.hanken), weight, false) }

    protected fun text(size: Float = Ui.BODY, color: Int = R.color.ink, weight: Int = 400) = TextView(this).apply {
        textSize = size; setTextColor(getColor(color)); typeface = face(weight); includeFontPadding = false
        if (weight > 600) setLineSpacing(0f, 0.95f)
    }

    protected fun words(what: CharSequence, size: Float = Ui.BODY, color: Int = R.color.ink, weight: Int = 400) = text(size, color, weight).apply { text = what }

    /** Says [what] from now on. */
    protected fun TextView.say(what: CharSequence) { if (text.toString() != what.toString()) text = what }

    /** The same, with all that goes with it in [view]'s parent: nothing to say, nothing to see. */
    protected fun fill(view: TextView, what: String) { view.say(what); (view.parent as View).visibility = if (what.isEmpty()) View.GONE else View.VISIBLE }

    /** What is under it belongs to it, for a screen reader too. */
    protected fun TextView.heading() = apply { isAccessibilityHeading = true }

    /** A small picture of one colour. */
    protected fun glyph(id: Int, color: Int = R.color.ink_2) = ImageView(this).apply { setImageResource(id); imageTintList = ColorStateList.valueOf(getColor(color)) }
    protected fun picture(id: Int) = ImageView(this).apply { setImageResource(id) }

    /** A picture on its own pale ground. */
    protected fun tile(picture: Int, ground: Int, size: Int, inside: Int, corner: Int = Ui.CORNER) = picture(picture).apply {
        background = box(ground, corner); val edge = dp((size - inside) / 2); setPadding(edge, edge, edge, edge)
    }

    protected fun box(fill: Int, corner: Int = Ui.CORNER, edge: Int = 0) = GradientDrawable().apply {
        setColor(if (fill == 0) 0 else getColor(fill)); cornerRadius = dp(corner).toFloat()
        if (edge != 0) setStroke(dp(1), getColor(edge))
    }

    /** [what] is drawn [up] in from above and below, and [side] from the sides; the rest is for the finger. (An InsetDrawable would take the view's padding away.) */
    protected fun within(what: Drawable, up: Int, side: Int = 0): Drawable = LayerDrawable(arrayOf(what)).apply { setLayerInset(0, dp(side), dp(up), dp(side), dp(up)) }

    // MARK: Places

    protected fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    protected fun line() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    protected fun square(size: Int) = LinearLayout.LayoutParams(dp(size), dp(size))
    protected fun wide(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    /** As wide as the page's words. */
    protected fun inset(top: Int = 0) = wide(top).apply { marginStart = dp(Ui.EDGE); marginEnd = dp(Ui.EDGE) }
    protected fun rest() = LinearLayout.LayoutParams(0, -2, 1f)
    protected fun View.pad(side: Int, top: Int, bottom: Int = top) { setPadding(dp(side), dp(top), dp(side), dp(bottom)) }

    /** No wider than is good to read, nor higher than [high] px. */
    private class Capped(context: Context, private val wide: Int, private val high: Int) : FrameLayout(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            fun cap(spec: Int, max: Int) = if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED || MeasureSpec.getSize(spec) <= max) spec else MeasureSpec.makeMeasureSpec(max, MeasureSpec.getMode(spec))
            super.onMeasure(cap(widthSpec, wide), cap(heightSpec, high))
        }
    }

    /** [view] no wider than a large phone, in the middle of a wider screen. */
    protected fun capped(view: View, high: Int = Int.MAX_VALUE): View = FrameLayout(this).apply {
        clipChildren = false
        addView(Capped(context, dp(640), high).apply { clipChildren = false; addView(view) }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL))
    }

    protected fun scroll(content: View) = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false; isFillViewport = true; clipToPadding = false; addView(content, FrameLayout.LayoutParams(-1, -2))
        defaultFocusHighlightEnabled = false // with a keyboard the whole page would go grey
    }

    /** Things beside each other that run on past the edge of the page. */
    protected fun sideways(content: View) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false; clipToPadding = false; pad(Ui.EDGE, 0); addView(content)
    }

    /**
     * A screen: [top] stays, [middle] fills the rest, [foot] stays in reach, and under it the bar when this is one of its
     * places. Without a [top] the page runs on under the clock: [clock] hears how high that is.
     */
    protected fun frame(top: View?, middle: View, foot: View? = null, tab: Tab? = null, ground: Int = R.color.page, clock: (Int) -> Unit = {}): View {
        val bar = tab?.let(::bar)
        // The last of them stands clear of the gesture bar, or runs on under it.
        val last = bar ?: foot ?: middle as? ScrollView ?: (middle as ViewGroup).getChildAt(0)
        val below = last.paddingBottom
        // As wide as the page's words; its colour goes on to the edges.
        val over = top?.let { capped(it).apply { background = it.background; it.background = null } }
        return column().apply {
            setBackgroundColor(getColor(ground))
            if (over != null) addView(over, wide())
            addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
            if (foot != null) addView(foot, wide())
            if (bar != null) addView(bar, wide())
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
                // Under the clock, and under Niro's own pill where that is lower.
                room = pill()
                val high = maxOf(bars.top, room)
                view.setPadding(bars.left, 0, bars.right, keyboard)
                if (over != null) over.setPadding(0, high, 0, 0) else clock(high)
                last.setPadding(last.paddingLeft, last.paddingTop, last.paddingRight, below + if (keyboard > 0) 0 else bars.bottom)
                if (bar != null) for (view in listOfNotNull(foot, bar)) view.visibility = if (keyboard > 0) View.GONE else View.VISIBLE // what is written in needs the room
                insets
            }
        }
    }

    // MARK: The bar at the foot

    private var dot: View? = null

    private fun bar(on: Tab) = FrameLayout(this).apply {
        background = LayerDrawable(arrayOf(box(R.color.edge, 0), box(R.color.card, 0))).apply { setLayerInsetTop(1, 1) }
        elevation = dp(10).toFloat()
        addView(capped(line().apply { Tab.entries.forEach { addView(place(it, it == on), rest().apply { marginStart = dp(8); marginEnd = dp(8) }) } }))
    }

    private fun place(tab: Tab, on: Boolean) = FrameLayout(this).apply {
        minimumHeight = dp(64)
        if (on) background = LayerDrawable(arrayOf(
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(getColor(R.color.accent_pale), getColor(R.color.card), getColor(R.color.card))),
            GradientDrawable().apply { setColor(getColor(R.color.accent)); val r = dp(4).toFloat(); cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) },
        )).apply { setLayerHeight(1, dp(4)); setLayerGravity(1, Gravity.TOP or Gravity.FILL_HORIZONTAL) }
        addView(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(13), 0, dp(6))
            addView(glyph(tab.glyph, if (on) R.color.accent else R.color.ink_2), square(23))
            addView(words(s(tab.label), color = if (on) R.color.ink else R.color.ink_2, weight = if (on) 700 else 500).apply {
                // Four words side by side: they grow with the phone's text only as far as they fit.
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f * resources.configuration.fontScale.coerceAtMost(1.3f)); maxLines = 1
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        }, FrameLayout.LayoutParams(-1, -2))
        if (tab == Tab.WORK && !on) addView(View(context).apply { background = box(R.color.bad, 7).apply { setStroke(dp(2), getColor(R.color.card)) }; dot = this; visibility = View.GONE },
            FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(8); marginStart = dp(12) })
        taps(s(tab.label), 12) { if (on) again() else open(tab) }
        isSelected = on
    }

    /** Where Niro's own pill ends; 0 while it is not there. */
    private fun pill() = if (Island.mode(this) != Island.Mode.OVERLAY ||
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && IslandSettings(this).hideLandscape) 0 else Island.foot

    /** What the page last left free for it. */
    private var room = 0

    /** An agent waits for the person: a dot on Activity says so wherever they are. And the page makes room for the pill, if that came or moved since. */
    protected fun mark() {
        if (room != pill()) window.decorView.requestApplyInsets()
        val dot = dot ?: return
        val waits = DirectAgents.waiting(this)
        dot.visibility = if (waits > 0) View.VISIBLE else View.GONE
        (dot.parent as View).contentDescription = listOfNotNull(s(R.string.tab_work), if (waits > 0) many(R.plurals.sub_asks, waits) else null).joinToString(". ")
    }

    /** The bar's own place pressed while on it: back to the top. */
    protected open fun again() {}

    /** Home lies under the other three, so Back leads to it from each. */
    protected fun open(tab: Tab) {
        if (isFinishing) return
        if (tab != Tab.HOME || isTaskRoot) startActivity(Intent(this, tab.screen).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        if (this !is MainActivity) finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    // MARK: A page's top

    /** The name of one of the bar's places, with [ends] at its other end. */
    protected fun title(name: String, vararg ends: View): View = line().apply {
        setPadding(dp(Ui.EDGE), dp(8), dp(Ui.EDGE - 12), dp(6))
        addView(words(name, Ui.TITLE, weight = 800).heading().apply { minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL }, rest())
        ends.forEach { addView(it, square(48)) }
    }

    /** A page over another: the way back, and its name. */
    protected fun top(name: String, back: () -> Unit = ::finish): View = line().apply {
        setPadding(dp(3), dp(4), dp(Ui.EDGE), dp(4))
        addView(key(R.drawable.ph_back, s(R.string.set_back), R.color.ink) { back() }, square(48))
        addView(words(name, 19f, weight = 700).heading().apply { setPadding(dp(1), 0, 0, 0) }, rest())
    }

    /** A picture to press. */
    protected fun key(glyph: Int, spoken: String, color: Int = R.color.ink_2, go: (View) -> Unit) = glyph(glyph, color).apply { pad(13, 13); taps(spoken, 24, go = go) }

    /** What the next part of a page is, and the way to all of it. */
    protected fun section(name: String, more: String? = null, go: (View) -> Unit = {}) = line().apply {
        setPadding(dp(Ui.EDGE), 0, dp(Ui.EDGE), 0); minimumHeight = dp(48)
        addView(words(name, Ui.HEAD, weight = 700).heading(), rest())
        if (more != null) addView(words(more, 14f, R.color.link, 700).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END; minHeight = dp(48); setPadding(dp(8), 0, 0, 0); taps("$more. $name", 8, go = go) })
    }

    protected fun note(what: CharSequence) = words(what, Ui.SMALL, R.color.grey).apply { setPadding(dp(Ui.EDGE), dp(Ui.GAP), dp(Ui.EDGE), 0) }

    /** What the person should see to: cream, with its picture, and [key] to do something about it. */
    protected fun notice(picture: Int, name: String, line: String?, key: View) = (if (large) column() else line()).apply {
        background = box(R.color.note, Ui.CORNER, R.color.note_edge); minimumHeight = dp(72); pad(14, 10)
        addView(line().apply {
            addView(picture(picture), square(40).apply { marginEnd = dp(Ui.GAP) })
            addView(column().apply {
                addView(words(name, 15f, weight = 700))
                if (!line.isNullOrBlank()) addView(words(line, 13.5f, R.color.ink_2).apply { maxLines = if (large) 4 else 2; ellipsize = TextUtils.TruncateAt.END }, wide(2))
            }, rest())
        }, if (large) wide() else rest())
        addView(key, LinearLayout.LayoutParams(-2, -2).apply { if (large) gravity = Gravity.END else marginStart = dp(Ui.GAP) })
    }

    /** How far something is, of 100. */
    protected fun progress() = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100; minimumHeight = 0
        progressDrawable = LayerDrawable(arrayOf(box(R.color.round, 3), ClipDrawable(box(R.color.accent, 3), Gravity.START, ClipDrawable.HORIZONTAL))).apply { setId(0, android.R.id.background); setId(1, android.R.id.progress) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // its words say it
    }

    // MARK: Rows on cards

    protected fun card() = column().apply { background = box(R.color.card, 16); clipToOutline = true }

    /** One more row on a [card], a hairline between it and the last that starts where the words do. */
    protected fun LinearLayout.add(row: View) {
        val first = (row as? ViewGroup)?.getChildAt(0)
        if (childCount > 0) addView(View(context).apply { setBackgroundColor(getColor(R.color.edge)) }, LinearLayout.LayoutParams(-1, 1).apply {
            marginStart = dp(Ui.EDGE) + if (first is ImageView) first.layoutParams.width + dp(14) else 0; marginEnd = dp(Ui.EDGE)
        })
        addView(row)
    }

    /** Rows under their name, on one card; a missing row (null) is left out. */
    protected fun group(name: String?, vararg rows: View?): View = column().apply {
        if (name != null) addView(words(name, 14f, R.color.grey, 600).heading().apply { setPadding(dp(Ui.EDGE + 2), dp(18), dp(Ui.EDGE), dp(9)) })
        addView(card().apply { rows.forEach { if (it != null) add(it) } }, inset(if (name == null) Ui.GAP else 0))
    }

    /** A row: its words with an optional short line under them, a picture before and [end] after them. */
    protected fun row(name: String, sub: String? = null, end: View? = null, picture: Drawable? = null, glyph: Int = 0) = line().apply {
        minimumHeight = dp(60); pad(Ui.EDGE, 10)
        if (glyph != 0) addView(glyph(glyph), square(22).apply { marginEnd = dp(14) })
        if (picture != null) addView(ImageView(context).apply { setImageDrawable(picture) }, square(34).apply { marginEnd = dp(14) })
        addView(column().apply {
            addView(words(name, Ui.NAME, weight = 600))
            if (!sub.isNullOrBlank()) addView(words(sub, Ui.SMALL, R.color.grey).apply { setPadding(0, dp(2), 0, 0) })
        }, rest())
        if (end != null) addView(end, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(Ui.GAP) })
    }

    /** What something is set to, or how it is. */
    protected fun value(what: String, color: Int = R.color.grey) = words(what, 14f, color, 500).apply { maxWidth = dp(170); gravity = Gravity.END }

    /** A small word in the main colour: what is new, or how many wait. */
    protected fun badge(what: String) = words(what, 11.5f, R.color.on_main, 800).apply { background = box(R.color.main, 12); pad(9, 4) }

    /** A row that leads somewhere, with what is set there: [value], or a [badge]. */
    protected fun nav(name: String, value: String? = null, sub: String? = null, picture: Drawable? = null, glyph: Int = 0, badge: String? = null, go: (View) -> Unit): View {
        // Beside the name while both fit, else under it.
        val under = !value.isNullOrBlank() && (large || value.length > 22)
        val end = line().apply {
            if (badge != null) addView(badge(badge))
            if (!value.isNullOrBlank() && !under) addView(value(value))
            addView(glyph(R.drawable.ph_right), square(16).apply { marginStart = dp(10) })
        }
        return row(name, listOfNotNull(if (under) value else null, sub).joinToString("\n"), end, picture, glyph)
            .taps(listOfNotNull(name, value, badge, sub).filter { it.isNotBlank() }.joinToString(". "), go = go)
    }

    /** [this] does [go] when tapped; it reads as a button. Touches show in its corners, [inset] in from what is only there for the finger. */
    protected fun <T : View> T.taps(spoken: String? = null, corner: Int = 0, inset: Int = 0, go: (View) -> Unit): T = apply {
        foreground = RippleDrawable(ColorStateList.valueOf(getColor(R.color.touch)), null, InsetDrawable(box(R.color.ink, corner), 0, dp(inset), 0, dp(inset)))
        isClickable = true; isFocusable = true
        if (spoken != null) contentDescription = spoken
        accessibilityDelegate = BUTTON
        setOnClickListener { go(it) }
    }

    // MARK: Things to press

    /** A key: the [main] one is filled, any other pale. It is 38 dp high, and 48 to the finger. */
    protected fun button(label: String, main: Boolean = false, go: (View) -> Unit) = words(label, weight = 700).apply {
        gravity = Gravity.CENTER; minHeight = dp(48); minWidth = dp(64); main(main); pad(20, 9); taps(null, 24, 5, go)
    }

    protected fun TextView.main(on: Boolean) {
        setTextColor(getColor(if (on) R.color.on_main else R.color.link))
        background = within(box(if (on) R.color.main else R.color.soft, 24), 5)
    }

    /** What a page or a sheet is for, as wide as it is; [other] before it, or under it when the words are large. */
    protected fun keys(main: View?, other: View? = null) = (if (large) column() else line()).apply {
        val keys = (if (large) listOf(main, other) else listOf(other, main)).filterNotNull()
        for (key in keys) {
            (key as? TextView)?.textSize = Ui.NAME
            // The room between them goes with the first one, when that is put away.
            addView(key, if (large) wide() else LinearLayout.LayoutParams(0, -2, 1f).apply { if (key !== keys.last()) marginEnd = dp(10) })
        }
    }

    /** A line to write in. */
    protected fun field(hint: String? = null) = EditText(this).apply {
        textSize = 15f; setTextColor(getColor(R.color.ink)); setHintTextColor(getColor(R.color.grey)); typeface = face(400); this.hint = hint
        background = box(R.color.pale, 24, R.color.edge); minimumHeight = dp(48); pad(18, 12)
    }

    /** Words to choose one of; the chosen one is red. [chosen] moves that, for choices that stay on the page. */
    protected fun <T> choice(options: List<Pair<T, String>>, now: T, pick: (T) -> Unit) = line().apply {
        options.forEachIndexed { i, (value, label) ->
            addView(chip(label) { pick(value) }.apply { tag = value }, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = dp(10) })
        }
        chosen(now)
    }

    protected fun chip(label: String, go: (View) -> Unit) = words(label, 14f, weight = 600).apply {
        gravity = Gravity.CENTER; minHeight = dp(48); pad(15, 6); taps(null, 18, 6, go); chosen(false)
    }

    protected fun View.chosen(on: Boolean) {
        isSelected = on
        background = within(if (on) box(R.color.soft, 18, R.color.accent) else box(R.color.pale, 18, R.color.edge), 6)
        (this as? TextView)?.setTextColor(getColor(if (on) R.color.link else R.color.ink))
    }

    protected fun LinearLayout.chosen(now: Any?) { for (i in 0 until childCount) getChildAt(i).let { it.chosen(it.tag == now) } }

    /** A switch row: the whole row turns it, and it reads as one switch to TalkBack. */
    protected fun toggle(name: String, sub: String?, on: Boolean, picture: Drawable? = null, change: (Boolean) -> Unit): View {
        val switch = switch(on, change)
        return row(name, sub, switch, picture).taps(listOfNotNull(name, sub).joinToString(". ")) { switch.isChecked = !switch.isChecked }.apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name; info.isCheckable = true; info.isChecked = switch.isChecked
                }
            }
        }
    }

    private fun switch(on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = on
        isClickable = false; isFocusable = false // the row turns it
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val checked = intArrayOf(android.R.attr.state_checked)
        fun states(on: Drawable, off: Drawable) = StateListDrawable().apply { addState(checked, on); addState(intArrayOf(), off) }
        trackDrawable = states(box(R.color.main, 14).apply { setSize(dp(46), dp(28)) }, box(R.color.round, 14, R.color.grey).apply { setSize(dp(46), dp(28)) })
        // Its knob stays inside the track, so on or off the switch ends at the same edge. (Not an InsetDrawable: Switch takes its insets off the track.)
        fun knob(color: Int) = LayerDrawable(arrayOf(box(color, 10).apply { setSize(dp(20), dp(20)) })).apply { setLayerInset(0, dp(4), dp(4), dp(4), dp(4)) }
        thumbDrawable = states(knob(R.color.on_main), knob(R.color.grey))
        thumbTextPadding = 0; switchMinWidth = dp(46)
        setOnCheckedChangeListener { _, value -> change(value) }
    }

    /** Niro where there is nothing to show yet: what is so, and what can be done about it. */
    protected inner class Empty : LinearLayout(this@NiroScreen) {
        private val niro = Drop(context, 104)
        private val what = text(Ui.HEAD, weight = 700).apply { gravity = Gravity.CENTER }
        private val more = text(color = R.color.grey).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.08f) }
        private val key = button("", main = true) { go() }
        private var go = {}
        init {
            orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; pad(36, 44, 36)
            addView(niro); addView(what, wide(20).apply { gravity = Gravity.CENTER }); addView(more, wide(6)); addView(key, LayoutParams(-2, -2).apply { topMargin = dp(14) })
            visibility = GONE
        }

        fun say(what: String, more: String = "", mood: Drop.Mood = Drop.Mood.CALM, key: String? = null, go: () -> Unit = {}) {
            this.what.say(what); this.more.say(more)
            this.more.visibility = if (more.isEmpty()) GONE else VISIBLE
            this.key.text = key; this.key.visibility = if (key == null) GONE else VISIBLE
            niro.mood = mood; this.go = go
            visibility = VISIBLE
        }
    }

    // MARK: Over the page

    /** Something from the foot of the screen: [fill] puts in what it holds. A screen reader hears its [name] first. */
    protected fun over(name: String, note: CharSequence? = null, picture: Drawable? = null, fill: LinearLayout.(Dialog) -> Unit): Dialog {
        val dialog = Dialog(this, R.style.Theme_Niro_Sheet)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setTitle(name)
        val sheet = column().apply {
            addView(View(context).apply { background = box(R.color.edge, 2) }, LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10) })
            if (picture != null) addView(ImageView(context).apply { setImageDrawable(picture) }, square(76).apply { marginStart = dp(Ui.EDGE); topMargin = dp(18) })
            addView(words(name, Ui.HEAD, weight = 700).heading(), inset(16))
            if (note != null) addView(words(note, color = R.color.grey).apply { setLineSpacing(0f, 1.08f) }, inset(6))
            fill(dialog)
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; clipToPadding = false; addView(sheet)
            background = GradientDrawable().apply { setColor(getColor(R.color.card)); val r = dp(20).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
            clipToOutline = true
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(0, 0, 0, dp(Ui.EDGE) + insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom); insets
            }
        }
        // The page stays to be seen above it, and a tap there closes it.
        dialog.setContentView(capped(scroll, resources.displayMetrics.heightPixels - dp(72)))
        dialog.window?.apply {
            under(this)
            setGravity(Gravity.BOTTOM); setLayout(-1, -2)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); setDimAmount(0.5f)
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        return dialog
    }

    /** A short choice: the chosen one has the mark; picking one closes it and saves. */
    protected fun <T> sheet(name: String, note: String?, options: List<T>, now: T, label: (T) -> String, about: (T) -> String? = { null }, pick: (T) -> Unit) = over(name, note) { dialog ->
        addView(View(context), LinearLayout.LayoutParams(1, dp(6)))
        options.forEach { option ->
            val chosen = option == now
            add(row(label(option), about(option), if (chosen) glyph(R.drawable.ph_check_circle, R.color.accent).apply { layoutParams = square(22) } else null)
                .taps(listOfNotNull(label(option), about(option), if (chosen) s(R.string.set_selected) else null).joinToString(". ")) { pick(option); dialog.dismiss() })
        }
    }

    /** A question or a word of advice, with one thing to do ([yes]) and the way out. */
    protected fun ask(name: String, words: CharSequence, yes: String, no: String? = s(R.string.set_cancel), go: () -> Unit = {}) = over(name, words) { dialog ->
        addView(keys(button(yes, main = true) { dialog.dismiss(); go() }, no?.let { button(it) { dialog.cancel() } }), inset(16))
    }

    // MARK: What the phone has to let Niro do

    protected fun start(page: Intent) { runCatching { startActivity(page) }.onFailure { runCatching { startActivity(Access.app(this)) } } }

    /** The phone's page for it; where what to do there is not plain, that is said first: once there, Niro's words are gone. */
    protected fun allow(what: Access) { if (what == Access.LINKS) ask(s(what.label), s(R.string.step_links_how, Access.host(this)), s(R.string.step_open)) { start(what.page(this)) } else start(what.page(this)) }

    /** [what] was not allowed. Turned down twice, Android asks no more: then only the app's own page can allow it. */
    protected fun denied(what: String, permission: String) {
        if (!shouldShowRequestPermissionRationale(permission)) ask(what, s(R.string.denied_how, Access.name(this, permission)), s(R.string.step_open)) { startActivity(Access.app(this)) }
    }

    protected fun autostart() { ask(s(R.string.autostart_title), if (Autostart.hasList(this)) s(R.string.autostart_how, applicationInfo.loadLabel(packageManager)) else s(R.string.autostart_other), s(R.string.step_open)) { Autostart.open(this) } }

    /** When a computer that is away comes back. */
    protected fun joins() = s(if (DirectRelay.relay(this) != null) R.string.pc_joins_far else R.string.pc_joins)

    protected fun web(link: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) } }

    /** What others made that is in the app: each with its licence, to read in full. */
    protected fun credits(name: String, note: String, of: List<Triple<String, String, String>>, more: LinearLayout.() -> Unit = {}) = over(name, note) {
        addView(View(context), LinearLayout.LayoutParams(1, dp(6)))
        for ((what, licence, file) in of) add(nav(what, licence) {
            over("$what, $licence") { addView(words(assets.open(file).bufferedReader().use { it.readText() }, Ui.SMALL, R.color.grey), inset(Ui.GAP)) }
        })
        more()
    }

    protected companion object {
        private val faces = HashMap<Int, Typeface>()

        /** What can be pressed: TalkBack names it a button. */
        private val BUTTON = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = android.widget.Button::class.java.name
            }
        }
    }
}

/** Round hills behind the top of a page, [high] px of it. */
class Hills(private val context: Context) : Drawable() {
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var high = 0
        set(value) { field = value; invalidateSelf() }

    override fun draw(canvas: Canvas) {
        val wide = bounds.width() / dp
        fun filled(color: Int) = paint.apply { this.color = context.getColor(color) }
        canvas.save()
        canvas.clipRect(bounds.left, bounds.top, bounds.right, bounds.top + high)
        canvas.drawColor(context.getColor(R.color.hill_sky))
        // As far from the foot of it on every phone, whose clocks differ in height.
        canvas.translate(0f, high - 232 * dp); canvas.scale(dp, dp)
        canvas.drawCircle(wide - 33, 328f, 210f, filled(R.color.hill_2)); canvas.drawCircle(wide - 33, 330f, 192f, filled(R.color.hill_3))
        canvas.drawRoundRect(-90f, 172f, 240f, 372f, 160f, 100f, filled(R.color.hill_1))
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** What someone says, over a picture: a box whose lower left corner points at it. */
class Say(context: Context, color: Int) : Drawable() {
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds; val r = 6 * dp; val foot = b.bottom - TAIL * dp
        path.rewind()
        path.addRoundRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), foot, floatArrayOf(r, r, r, r, r, r, 0f, 0f), Path.Direction.CW)
        path.moveTo(b.left.toFloat(), foot - 1); path.lineTo(b.left + 8 * dp, foot - 1); path.lineTo(b.left.toFloat(), b.bottom.toFloat()); path.close()
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object { const val TAIL = 5 }
}
