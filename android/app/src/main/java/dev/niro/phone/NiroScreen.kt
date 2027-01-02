// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.Activity
import android.app.ActivityOptions
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.text.LineBreaker
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** What the app's screens share: words on plain black, and the few things they are built of ([Noir] says how those look). */
abstract class NiroScreen : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        @Suppress("DEPRECATION") // from Android 15 they are clear anyway
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION") // white clock and icons, whatever the phone's theme
        window.decorView.systemUiVisibility = 0
    }

    protected fun s(id: Int, vararg with: Any) = if (with.isEmpty()) getString(id) else getString(id, *with)
    protected fun dp(value: Int) = Math.round(value * resources.displayMetrics.density)
    /** Words so large that two things no longer fit beside each other. */
    protected val large get() = resources.configuration.fontScale > 1.4f

    // MARK: Words and pictures

    protected fun text(size: Float = Noir.BODY, color: Int = Noir.WHITE, strong: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f)
        if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** The name of a thing or a place, in the display face. */
    protected fun name(words: CharSequence, size: Float = Noir.NAME) = text(size).apply {
        text = words; typeface = resources.getFont(R.font.niro_display); setLineSpacing(0f, 1f)
        letterSpacing = if (size > Noir.NAME) -0.015f else 0f
        breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
    }

    /** What is under it belongs to it, for a screen reader too. */
    protected fun section(title: String) = name(title).apply { isAccessibilityHeading = true; setPadding(dp(Noir.EDGE), dp(32), dp(Noir.EDGE), dp(4)) }

    protected fun note(words: CharSequence) = text(Noir.SMALL, Noir.GREY).apply { text = words; setPadding(dp(Noir.EDGE), dp(8), dp(Noir.EDGE), dp(4)) }

    protected fun icon(id: Int, color: Int = Noir.WHITE) = ImageView(this).apply { setImageResource(id); imageTintList = ColorStateList.valueOf(color) }

    /** A light that goes along a line, or lies on it: what is over it is at work, or chosen. */
    protected fun beam(state: Light) = View(this).apply { background = Edge(context, lineDp = 0).apply { light = state } }

    // MARK: Places

    protected fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    protected fun line() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    protected fun wide(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    /** As wide as the page, in from its edges as its words are. */
    protected fun inset(top: Int = 0) = wide(top).apply { marginStart = dp(Noir.EDGE); marginEnd = dp(Noir.EDGE) }
    protected fun rest() = LinearLayout.LayoutParams(0, -2, 1f)

    /** A column no wider than a phone's reading width, centred on a wider screen. */
    private class Capped(context: Context, private val max: Int) : FrameLayout(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val width = MeasureSpec.getSize(widthSpec)
            super.onMeasure(if (width > max) MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY) else widthSpec, heightSpec)
        }
    }

    protected fun capped(view: View): View = Capped(this, dp(640)).apply { clipChildren = false; addView(view) }

    /** The page: [column] scrolling on black. It stops at the clock and the camera, and runs on under the gesture bar. */
    protected fun page(column: View) = ScrollView(this).apply {
        setBackgroundColor(Noir.BLACK)
        isFillViewport = true; isVerticalScrollBarEnabled = false
        val body = capped(column)
        addView(body, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL))
        setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, 0)
            body.setPadding(0, 0, 0, bars.bottom)
            insets
        }
    }

    /** A screen whose [top] stays, [middle] filling the rest, and [under] it what has to stay in reach. */
    protected fun frame(top: View?, middle: View, under: View? = null): View = FrameLayout(this).apply {
        setBackgroundColor(Noir.BLACK)
        addView(capped(column().apply {
            clipChildren = false
            if (top != null) addView(top)
            // What scrolls in it ends at its own edges, though Niro may stand over those of its place.
            middle.outlineProvider = ViewOutlineProvider.BOUNDS; middle.clipToOutline = true
            addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
            if (under != null) addView(under)
        }), FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL))
        // The last of them stands clear of the gesture bar and the keyboard.
        val last = under ?: middle
        val foot = last.paddingBottom
        setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, 0)
            last.setPadding(last.paddingLeft, last.paddingTop, last.paddingRight, foot + bars.bottom)
            insets
        }
    }

    /**
     * Niro on a line, where the page has nothing else to show or something is going on: the light on the line and its
     * face say how it is, [words] say what.
     */
    protected inner class Notice : LinearLayout(this@NiroScreen) {
        private val drop = Drop(context, 0.5f)
        private val line = beam(Light.REST)
        private val words = name("").apply { setLineSpacing(0f, 1.1f); setPadding(dp(Noir.EDGE), dp(18), dp(Noir.EDGE), dp(8)) }
        init {
            orientation = VERTICAL
            addView(drop, LayoutParams(-2, -2).apply { marginStart = dp(Noir.EDGE - 16); topMargin = dp(32) })
            addView(line, LayoutParams(-1, dp(2)).apply { topMargin = -drop.below; marginStart = dp(Noir.EDGE); marginEnd = dp(Noir.EDGE) })
            addView(words)
            (line.background as Edge).watcher = { x, _ -> drop.follow((x - dp(44)) / dp(120), 0.5f) }
        }

        fun say(what: CharSequence, light: Light, mood: Drop.Mood) {
            if (words.text.toString() != what.toString()) words.text = what
            (line.background as Edge).apply { from = dp(44).toFloat(); this.light = light }
            drop.mood = mood
            visibility = View.VISIBLE
        }
    }

    /** The way back, its arrow over the page's words. */
    protected fun back(go: () -> Unit = { finish() }) = icon(R.drawable.ic_set_back).apply {
        setPadding(dp(12), dp(12), dp(12), dp(12))
        taps(s(R.string.set_back), Edge(context, rim = false)) { go() }.button()
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(Noir.EDGE - 14); topMargin = dp(4) }
    }

    /** A screen's top: the way back, its name, and a line under it that is filled in later. */
    protected fun top(title: TextView, under: View? = null, back: () -> Unit = { finish() }) = column().apply {
        addView(back(back))
        addView(title.apply { isAccessibilityHeading = true; setPadding(dp(Noir.EDGE), dp(6), dp(Noir.EDGE), 0) })
        if (under != null) addView(under, inset(top = 6))
    }

    /** Rows under their name; a missing row (null) is left out. */
    protected fun group(title: String?, vararg rows: View?): View = column().apply {
        if (title != null) addView(section(title)) else setPadding(0, dp(Noir.EDGE), 0, 0)
        rows.forEach { if (it != null) addView(it) }
    }

    /** Something to read and copy under a small name (both in its parent); [fill] shows it once there is something in it. */
    protected fun reading(title: String, size: Float = Noir.BODY) = text(size).also { words ->
        words.setTextIsSelectable(true); words.setLineSpacing(0f, 1.3f)
        column().apply {
            visibility = View.GONE
            addView(text(Noir.SMALL, Noir.GREY).apply { text = title; isAccessibilityHeading = true; setPadding(0, 0, 0, dp(4)) })
            addView(words)
        }
    }

    /** Set only when it changed, so text being selected stays selected. */
    protected fun fill(reading: TextView, words: String) {
        (reading.parent as View).visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
        if (reading.text.toString() != words) reading.text = words
    }

    /** A row: its words with an optional short line under them, a [picture] before and [end] after them. White can be pressed; grey only tells. */
    protected fun row(title: View, sub: String? = null, end: View? = null, picture: Drawable? = null) = line().apply {
        minimumHeight = dp(54)
        setPadding(dp(Noir.EDGE), dp(10), dp(Noir.EDGE), dp(10))
        if (picture != null) addView(ImageView(context).apply { setImageDrawable(picture) }, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(16) })
        addView(column().apply {
            addView(title)
            if (!sub.isNullOrBlank()) addView(text(Noir.SMALL, Noir.GREY).apply { text = sub; setPadding(0, dp(2), 0, 0) })
        }, rest())
        if (end != null) addView(end, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
    }

    protected fun row(title: String, sub: String? = null, end: View? = null, picture: Drawable? = null) = row(text().apply { text = title }, sub, end, picture)

    /** What something is set to, or how it is. */
    protected fun value(words: String) = text(Noir.BODY, Noir.GREY).apply { text = words; maxWidth = dp(170); gravity = Gravity.END }

    /** [this] does [go] when tapped, and the finger's light shows where. */
    protected fun <T : View> T.taps(spoken: String? = null, surface: Drawable? = Edge(context, 0, rim = false), go: (View) -> Unit): T = apply {
        if (surface != null) background = surface
        isClickable = true; isFocusable = true
        if (spoken != null) contentDescription = spoken
        setOnClickListener { go(it) }
    }

    /** What else can be pressed: TalkBack names it a button. */
    protected fun <T : View> T.button(): T = apply {
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = android.widget.Button::class.java.name
            }
        }
    }

    /** A row that leads somewhere, with what is set there. */
    protected fun nav(title: String, value: String? = null, sub: String? = null, picture: Drawable? = null, go: (View) -> Unit) = pressed(text().apply { text = title }, title, value, sub, picture, go)

    /** A thing of its own name and how it is; what it says under that is read before the rest when it [waits] for the person. */
    protected fun thing(title: String, value: String? = null, sub: String? = null, waits: Boolean = false, go: ((View) -> Unit)?) =
        pressed(name(if (waits) Noir.due(title) else title), if (waits) "$title. ${s(R.string.agents_needs)}" else title, value, sub, null, go)

    private fun pressed(title: TextView, spoken: String, value: String?, sub: String?, picture: Drawable?, go: ((View) -> Unit)?): View {
        // Beside the name while both fit, else under it.
        val under = !value.isNullOrBlank() && (large || value.length > 24)
        val said = listOfNotNull(spoken, value, sub).filter { it.isNotBlank() }.joinToString(". ")
        return row(title, if (under) listOfNotNull(value, sub).joinToString("\n") else sub, if (under || value.isNullOrBlank()) null else value(value), picture).also {
            if (go != null) it.taps(said, go = go).button() else { it.isScreenReaderFocusable = true; it.contentDescription = said }
        }
    }

    // MARK: Things to press

    /** A key: the [main] one on a screen is white, any other an edge around its word. */
    protected fun button(label: String, main: Boolean = false, go: (View) -> Unit) = text(Noir.BODY, if (main) Noir.BLACK else Noir.WHITE, strong = true).apply {
        text = label; gravity = Gravity.CENTER; setLineSpacing(0f, 1f)
        minHeight = dp(48); minWidth = dp(64); setPadding(dp(20), dp(10), dp(20), dp(10))
        taps(surface = Edge(context, fill = if (main) Noir.WHITE else 0), go = go).button()
    }

    /** A word to press, for the way out and what is done seldom. */
    protected fun word(label: String, go: (View) -> Unit) = button(label, go = go).apply { background = Edge(context, rim = false) }

    /** Keys beside each other from the left, the first one first; under each other when the words are large. */
    protected fun keys(vararg keys: View?) = (if (large) column() else line()).apply {
        keys.filterNotNull().forEachIndexed { i, key -> addView(key, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) if (large) topMargin = dp(8) else marginStart = dp(8) }) }
    }

    /** A line to write in, lit while it is written in. */
    protected fun field(hint: String? = null) = EditText(this).apply {
        textSize = Noir.BODY; setTextColor(Noir.WHITE); setHintTextColor(Noir.GREY); this.hint = hint
        background = Edge(context, lineDp = 0); minHeight = dp(48); setPadding(0, dp(12), 0, dp(12))
    }

    /** Words to choose from: the chosen one is white with light under it. [chosen] moves that, for choices that stay on the page. */
    protected fun <T> choice(options: List<Pair<T, String>>, now: T, size: Float = Noir.BODY, pick: (T) -> Unit) = line().apply {
        options.forEachIndexed { i, (value, label) ->
            addView((if (size > Noir.BODY) name(label, size) else text(size).apply { text = label }).apply {
                tag = value; gravity = Gravity.CENTER; minHeight = dp(48)
                taps(surface = null) { pick(value) }.button()
            }, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = dp(20) })
        }
        chosen(now)
    }

    protected fun LinearLayout.chosen(now: Any?) {
        for (i in 0 until childCount) (getChildAt(i) as TextView).apply {
            isSelected = tag == now
            setTextColor(if (isSelected) Noir.WHITE else Noir.GREY)
            background = if (isSelected) Edge(context, lineDp = 7).apply { light = Light.ON } else Edge(context, rim = false)
        }
    }

    /** A switch row: the whole row turns it, and it reads as one switch to TalkBack. */
    protected fun toggle(title: String, sub: String?, on: Boolean, picture: Drawable? = null, change: (Boolean) -> Unit): View {
        val sw = switch(on, change)
        return row(title, sub, sw, picture).taps(listOfNotNull(title, sub).joinToString(". ")) { sw.isChecked = !sw.isChecked }.apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name; info.isCheckable = true; info.isChecked = sw.isChecked
                }
            }
        }
    }

    /** A key that slides in its bed: white all over when on, only its edge when off. */
    private fun switch(on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = on
        isClickable = false; isFocusable = false // the row turns it
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val checked = intArrayOf(android.R.attr.state_checked)
        fun box(radius: Int, width: Int, height: Int) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setSize(dp(width), dp(height)) }
        trackDrawable = StateListDrawable().apply {
            setEnterFadeDuration(Noir.TOUCH.toInt()); setExitFadeDuration(Noir.TOUCH.toInt())
            addState(checked, box(8, 46, 26).apply { setColor(Noir.WHITE) })
            addState(intArrayOf(), box(8, 46, 26).apply { setColor(0); setStroke(dp(1), 0x80FFFFFF.toInt()) })
        }
        // Its knob stays inside the track, so on or off the switch ends at the same edge. (Not an InsetDrawable: Switch takes its insets off the track.)
        fun knob(color: Int) = LayerDrawable(arrayOf(box(5, 18, 18).apply { setColor(color) })).apply { setLayerInset(0, dp(4), dp(4), dp(4), dp(4)) }
        thumbDrawable = StateListDrawable().apply { addState(checked, knob(Noir.BLACK)); addState(intArrayOf(), knob(Noir.GREY)) }
        thumbTextPadding = 0; switchMinWidth = dp(46)
        setOnCheckedChangeListener { _, value -> change(value) }
    }

    // MARK: Over the page

    /** Something from the bottom of the screen: [fill] puts in what it holds. A screen reader hears its [title] first. */
    protected fun over(title: String, note: CharSequence? = null, fill: LinearLayout.(Dialog) -> Unit): Dialog {
        val dialog = Dialog(this, R.style.Theme_Niro_Over)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setTitle(title)
        val list = column().apply {
            // Its lower corners are under the screen's edge.
            background = Edge(context, CORNER, Noir.BLACK)
            outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
            addView(name(title, Noir.HEAD).apply { isAccessibilityHeading = true; setPadding(dp(Noir.EDGE), 0, dp(Noir.EDGE), dp(4)) })
            if (note != null) addView(text(Noir.BODY, Noir.GREY).apply { text = note; setPadding(dp(Noir.EDGE), dp(4), dp(Noir.EDGE), dp(8)) })
            fill(dialog)
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(capped(list), FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL).apply { bottomMargin = -dp(CORNER) })
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(0, dp(24), 0, 0)
                list.setPadding(0, dp(Noir.EDGE), 0, dp(CORNER + Noir.EDGE) + bars.bottom)
                insets
            }
        }
        dialog.setContentView(scroll)
        dialog.window?.apply {
            setDecorFitsSystemWindows(false)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.7f)
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        if (Noir.moves) scroll.post { scroll.translationY = scroll.height.toFloat(); scroll.animate().translationY(0f).setDuration(Noir.CHANGE).interpolator = Noir.EASE }
        return dialog
    }

    /** A short choice: the chosen one has the mark; picking one closes it and saves. */
    protected fun <T> sheet(title: String, note: String?, options: List<T>, now: T, name: (T) -> String, about: (T) -> String? = { null }, pick: (T) -> Unit) = over(title, note) { dialog ->
        options.forEach { option ->
            val chosen = option == now
            addView(row(name(option), about(option), if (chosen) icon(R.drawable.ic_set_check) else null)
                .taps(listOfNotNull(name(option), about(option), if (chosen) s(R.string.set_selected) else null).joinToString(". ")) { pick(option); dialog.dismiss() }.button())
        }
    }

    /** A question with one thing to do and the way out. */
    protected fun ask(title: String, words: CharSequence, yes: String, no: String? = s(R.string.set_cancel), go: () -> Unit) = over(title, words) { dialog ->
        addView(keys(button(yes, main = true) { dialog.dismiss(); go() }, no?.let { word(it) { dialog.cancel() } }), inset(top = 16))
    }

    /** Another of the app's screens, opening out of what was tapped. */
    protected fun go(from: View, to: Class<*>, fill: Intent.() -> Unit = {}) =
        startActivity(Intent(this, to).apply(fill), if (Noir.moves) ActivityOptions.makeClipRevealAnimation(from, 0, 0, from.width, from.height).toBundle() else null)

    private companion object {
        /** A sheet's corner, in dp: the computer's. */
        const val CORNER = 20
    }
}
