// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.ValueAnimator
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
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** What the app's screens share: plain black, and the few views they are built of ([Noir] says how those look). */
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

    /** A name: of a page, the computer, a tile. */
    protected fun name(words: CharSequence, size: Float = Noir.NAME) = text(size).apply {
        text = words; typeface = resources.getFont(R.font.niro_display); setLineSpacing(0f, 1.05f)
    }

    /** What is under it belongs to it, for a screen reader too. */
    protected fun section(title: String) = name(title).apply { isAccessibilityHeading = true; setPadding(dp(Noir.EDGE), dp(28), dp(Noir.EDGE), dp(Noir.GAP)) }

    protected fun note(words: CharSequence) = text(Noir.SMALL, Noir.GREY).apply { text = words; setPadding(dp(Noir.EDGE), dp(10), dp(Noir.EDGE), 0) }

    protected fun icon(id: Int, color: Int = Noir.WHITE) = ImageView(this).apply { setImageResource(id); imageTintList = ColorStateList.valueOf(color) }

    /** A full stop: white for on or fine, half for nearly full, a ring for off, and the logo's ember for what needs the person. */
    protected fun stop(state: Stop) = View(this).apply {
        val line = Math.round(1.5f * resources.displayMetrics.density)
        val ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(line, if (state == Stop.OFF) Noir.GREY else Noir.WHITE) }
        background = when (state) {
            Stop.OFF -> ring
            Stop.HALF -> LayerDrawable(arrayOf(GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Noir.WHITE, Noir.WHITE, 0, 0))
                .apply { shape = GradientDrawable.OVAL; if (Build.VERSION.SDK_INT >= 29) setColors(intArrayOf(Noir.WHITE, Noir.WHITE, 0, 0), floatArrayOf(0f, 0.5f, 0.5f, 1f)) }, ring))
            else -> GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (state == Stop.NOW) Noir.EMBER else Noir.WHITE) }
        }
        layoutParams = LinearLayout.LayoutParams(dp(10), dp(10))
    }

    protected enum class Stop { ON, HALF, OFF, NOW }

    // MARK: Places

    protected fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    protected fun line() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    protected fun wide(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    protected fun rest() = LinearLayout.LayoutParams(0, -2, 1f)

    /** A column no wider than a phone's reading width, centred on a wider screen. */
    private class Capped(context: Context, private val max: Int) : FrameLayout(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val width = MeasureSpec.getSize(widthSpec)
            super.onMeasure(if (width > max) MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY) else widthSpec, heightSpec)
        }
    }

    protected fun capped(view: View): View = Capped(this, dp(640)).apply { addView(view) }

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
    protected fun frame(top: View, middle: View, under: View? = null): View = FrameLayout(this).apply {
        setBackgroundColor(Noir.BLACK)
        addView(capped(column().apply {
            addView(top)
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

    /** Niro on a tile, watching its running light; what it has to say goes under it. */
    protected fun niro(drop: Drop, size: Int) = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(24), dp(28), dp(24), dp(20))
        background = Tile(context).also { it.watcher = drop::follow }
        addView(drop, LinearLayout.LayoutParams(dp(size), dp(size)).apply { bottomMargin = dp(20) })
    }

    /** Where there is nothing else to show: Niro and a sentence. The edge and the eyes say which: looking, away, or just nothing there. */
    protected inner class Notice : FrameLayout(this@NiroScreen) {
        private val drop = Drop(context)
        private val words = text(color = Noir.GREY).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(8)) }
        private val tile = niro(drop, 72).apply { addView(words) }
        init { addView(tile, LayoutParams(-1, -2)) }

        fun say(what: CharSequence, light: Light, mood: Drop.Mood) {
            if (words.text.toString() != what.toString()) words.text = what
            (tile.background as Tile).light = light; drop.mood = mood
            visibility = View.VISIBLE
        }
    }

    /** A screen's top: the way back, its name, and a line under it that is filled in later. */
    protected fun top(title: TextView, under: View? = null, back: () -> Unit = { finish() }) = line().apply {
        minimumHeight = dp(64)
        setPadding(dp(4), dp(8), dp(Noir.EDGE), dp(8))
        addView(icon(R.drawable.ic_set_back).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12)); background = Tile(context, 99, 0, rim = false)
            contentDescription = s(R.string.set_back); isClickable = true; isFocusable = true
            setOnClickListener { back() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(column().apply {
            setPadding(dp(4), 0, 0, 0)
            addView(title.apply { isAccessibilityHeading = true })
            if (under != null) addView(under)
        }, rest())
    }

    /** Rows on one tile under their name; a missing row (null) is left out. */
    protected fun group(title: String?, vararg rows: View?): View = column().apply {
        if (title != null) addView(section(title)) else addView(View(context), LinearLayout.LayoutParams(1, dp(Noir.GAP)))
        addView(rows(*rows))
    }

    protected fun rows(vararg rows: View?) = column().apply {
        background = Tile(context)
        outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
        rows.forEach { if (it != null) addRow(it) }
    }

    /** One more row, with a fine line over it. */
    protected fun LinearLayout.addRow(row: View) {
        if (childCount > 0) addView(View(context).apply { setBackgroundColor(Noir.LINE) },
            LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(if (row.getTag(R.id.island_row_icon) == true) 56 else Noir.EDGE); marginEnd = dp(Noir.EDGE) })
        addView(row)
    }

    /** Something to read and copy, on a tile (its parent) under a small name; [fill] shows it once there is something in it. */
    protected fun card(title: String, size: Float = Noir.BODY) = text(size).also { words ->
        words.setTextIsSelectable(true); words.setLineSpacing(0f, 1.3f)
        column().apply {
            background = Tile(context); setPadding(dp(20), dp(Noir.EDGE), dp(20), dp(18)); visibility = View.GONE
            addView(text(Noir.SMALL, Noir.GREY).apply { text = title; isAccessibilityHeading = true; setPadding(0, 0, 0, dp(6)) })
            addView(words)
        }
    }

    /** Set only when it changed, so text being selected stays selected. */
    protected fun fill(card: TextView, words: String) {
        (card.parent as View).visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
        if (card.text.toString() != words) card.text = words
    }

    /** A row: an icon or a picture, the words with an optional short line under them, and [end] at the right. */
    protected fun row(iconId: Int?, title: String, sub: String? = null, end: View? = null, picture: Drawable? = null, lead: View? = null) = line().apply {
        minimumHeight = dp(56)
        setPadding(dp(Noir.EDGE), dp(10), dp(Noir.EDGE), dp(10))
        if (iconId != null || picture != null) {
            setTag(R.id.island_row_icon, true)
            addView(if (picture != null) ImageView(context).apply { setImageDrawable(picture) } else icon(iconId!!),
                LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(Noir.EDGE) })
        }
        if (lead != null) addView(lead, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(14) })
        addView(column().apply {
            addView(text().apply { text = title })
            if (!sub.isNullOrBlank()) addView(text(Noir.SMALL, Noir.GREY).apply { text = sub; setPadding(0, dp(2), 0, 0) })
        }, rest())
        if (end != null) addView(end)
    }

    /** [this] does [go] when tapped, and the finger's light shows where. */
    protected fun <T : View> T.taps(spoken: String? = null, surface: Drawable? = Tile(context, 0, 0, rim = false), go: (View) -> Unit): T = apply {
        if (surface != null) background = surface
        isClickable = true; isFocusable = true
        if (spoken != null) contentDescription = spoken
        setOnClickListener { go(it) }
    }

    /** What else a tile says when it is a button: TalkBack names it one. */
    protected fun <T : View> T.button(): T = apply {
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = android.widget.Button::class.java.name
            }
        }
    }

    /** A tile goes down a little under the finger and comes back with a small bounce. */
    protected fun <T : View> T.sinks(): T = apply {
        fun to(scale: Float, ms: Long, bounce: Boolean) = AnimatorSet().apply {
            playTogether(ObjectAnimator.ofFloat(this@sinks, View.SCALE_X, scale), ObjectAnimator.ofFloat(this@sinks, View.SCALE_Y, scale))
            duration = ms; interpolator = if (bounce) OvershootInterpolator(3f) else Noir.EASE
        }
        stateListAnimator = StateListAnimator().apply { addState(intArrayOf(android.R.attr.state_pressed), to(0.975f, Noir.TOUCH, false)); addState(intArrayOf(), to(1f, Noir.CHANGE, true)) }
    }

    protected fun nav(iconId: Int?, title: String, value: String? = null, sub: String? = null, chevron: Boolean = true, picture: Drawable? = null, lead: View? = null, go: (View) -> Unit): View {
        val under = !value.isNullOrBlank() && large
        val end = line().apply {
            if (!under && !value.isNullOrBlank()) addView(text(Noir.SMALL, Noir.GREY).apply { text = value; maxWidth = dp(150); gravity = Gravity.END; setPadding(dp(12), 0, dp(4), 0) })
            if (chevron) addView(icon(R.drawable.ic_set_chevron, Noir.GREY), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = -dp(6) }) // the arrow itself at the edge, not its box
        }
        return row(iconId, title, if (under) listOfNotNull(value, sub).joinToString("\n") else sub, end, picture, lead)
            .taps(listOfNotNull(title, value, sub).joinToString(". "), go = go).button()
    }

    // MARK: Things to press

    /** A button: [main] is the one white thing on a screen, any other an edge around its word. 48 dp to touch, 40 to see. */
    protected fun button(label: String, main: Boolean = false, go: (View) -> Unit) = text(Noir.BODY, if (main) Noir.BLACK else Noir.WHITE, strong = true).apply {
        text = label; gravity = Gravity.CENTER
        minHeight = dp(48); minWidth = dp(64); setPadding(dp(18), dp(10), dp(18), dp(10))
        taps(surface = Tile(context, 99, if (main) Noir.WHITE else 0, insetDp = 4), go = go).button()
    }

    /** A word to press, for what is done seldom. */
    protected fun word(label: String, color: Int = Noir.GREY, go: (View) -> Unit) = button(label, go = go).apply { setTextColor(color); background = Tile(context, 99, 0, rim = false, insetDp = 4) }

    /** A short choice beside others, white when it is the chosen one. */
    protected fun chip(title: String, on: Boolean, go: (View) -> Unit) = button(title, go = go).apply { dress(this, on) }

    protected fun dress(chip: TextView, on: Boolean) {
        chip.setTextColor(if (on) Noir.BLACK else Noir.WHITE)
        chip.background = Tile(this, 99, if (on) Noir.WHITE else 0, insetDp = 4)
        chip.isSelected = on
    }

    /** A line to write in. */
    protected fun field(hint: String? = null) = EditText(this).apply {
        textSize = Noir.BODY; setTextColor(Noir.WHITE); setHintTextColor(Noir.GREY); this.hint = hint
        background = Tile(context, 24, 0); minHeight = dp(48); setPadding(dp(18), dp(12), dp(18), dp(12))
    }

    /** Two or three short choices beside each other. */
    protected fun <T> segment(options: List<Pair<T, String>>, now: T, pick: (T) -> Unit) = line().apply {
        background = Tile(context, 99, 0, insetDp = 4)
        options.forEach { (value, name) -> addView(chip(name, value == now) { if (value != now) pick(value) }.apply { if (value != now) background = Tile(context, 99, 0, rim = false, insetDp = 4) }) }
    }

    /** A switch row: the whole row turns it, and it reads as one switch to TalkBack. */
    protected fun toggle(iconId: Int?, title: String, sub: String?, on: Boolean, picture: Drawable? = null, change: (Boolean) -> Unit): View {
        val sw = switch(on, change)
        return row(iconId, title, sub, sw, picture).taps(listOfNotNull(title, sub).joinToString(". ")) { sw.isChecked = !sw.isChecked }.apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name; info.isCheckable = true; info.isChecked = sw.isChecked
                }
            }
        }
    }

    /** On is a light: white all over. Off is only its edge. */
    private fun switch(on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = on
        isClickable = false; isFocusable = false // the row turns it
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val checked = intArrayOf(android.R.attr.state_checked)
        trackDrawable = StateListDrawable().apply {
            setEnterFadeDuration(Noir.TOUCH.toInt()); setExitFadeDuration(Noir.TOUCH.toInt())
            addState(checked, GradientDrawable().apply { setColor(Noir.WHITE); cornerRadius = dp(99).toFloat(); setSize(dp(44), dp(24)) })
            addState(intArrayOf(), GradientDrawable().apply { setColor(0); setStroke(dp(1), 0x73FFFFFF); cornerRadius = dp(99).toFloat(); setSize(dp(44), dp(24)) })
        }
        // Its knob stays inside the track, so on or off the switch ends at the same edge. (Not an InsetDrawable: Switch takes its insets off the track.)
        fun knob(color: Int) = LayerDrawable(arrayOf(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color); setSize(dp(16), dp(16)) })).apply { setLayerInset(0, dp(4), dp(4), dp(4), dp(4)) }
        thumbDrawable = StateListDrawable().apply { addState(checked, knob(Noir.BLACK)); addState(intArrayOf(), knob(Noir.GREY)) }
        thumbTextPadding = 0; switchMinWidth = dp(44)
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
            background = Tile(context).apply { light = Light.ON }
            outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
            setPadding(0, dp(20), 0, dp(Noir.RADIUS + 12))
            addView(name(title, Noir.TITLE).apply { isAccessibilityHeading = true; setPadding(dp(20), 0, dp(20), dp(if (note == null) 8 else 0)) })
            if (note != null) addView(text(Noir.BODY, Noir.GREY).apply { text = note; setPadding(dp(20), dp(6), dp(20), dp(10)) })
            fill(dialog)
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(capped(list), FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL).apply { bottomMargin = -dp(Noir.RADIUS) })
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(0, dp(24), 0, 0)
                list.setPadding(0, dp(20), 0, dp(Noir.RADIUS + 12) + bars.bottom)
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
            addView(row(null, name(option), about(option), if (chosen) icon(R.drawable.ic_set_check).apply { layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)) } else null)
                .taps(listOfNotNull(name(option), about(option), if (chosen) s(R.string.set_selected) else null).joinToString(". ")) { pick(option); dialog.dismiss() }
                .button().apply { setPadding(dp(20), dp(10), dp(20), dp(10)) })
        }
    }

    /** A question with one thing to do and the way out. */
    protected fun ask(title: String, words: CharSequence, yes: String, no: String? = s(R.string.set_cancel), go: () -> Unit) = over(title, words) { answers(it, yes, no, go) }

    /** What can be said to a question: the way out (left out when [no] is null), and [yes], which is given back. */
    protected fun LinearLayout.answers(dialog: Dialog, yes: String, no: String? = s(R.string.set_cancel), go: () -> Unit): View {
        val sure = button(yes, main = true) { dialog.dismiss(); go() }
        addView(line().apply {
            gravity = Gravity.END; setPadding(dp(20), dp(Noir.EDGE), dp(20), 0)
            if (no != null) addView(word(no) { dialog.cancel() })
            addView(sure, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        })
        return sure
    }

    // MARK: Light

    /**
     * A light passes down over the page once and every tile catches it on its edge. Nothing else moves, so what is
     * written can be read from the first moment.
     */
    protected fun pass(root: ViewGroup) {
        if (!Noir.moves) return
        root.post {
            val place = IntArray(2)
            root.getLocationInWindow(place)
            val top = place[1]
            val tiles = ArrayList<Pair<Tile, Int>>()
            fun find(view: View) {
                if (!view.isShown) return
                (view.background as? Tile)?.let { view.getLocationInWindow(place); if (place[1] < top + root.height) tiles += it to place[1] - top }
                if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))
            }
            find(root)
            val band = dp(110).toFloat()
            ValueAnimator.ofFloat(-band, root.height + band).apply {
                duration = Noir.PASS; interpolator = Noir.EASE
                addUpdateListener { a -> tiles.forEach { (tile, y) -> tile.pass = if (a.animatedFraction < 1f) a.animatedValue as Float - y else Float.NaN } }
                start()
            }
        }
    }

    /** Another of the app's screens, opening out of the tile that was tapped. */
    protected fun go(from: View, to: Class<*>, fill: Intent.() -> Unit = {}) =
        startActivity(Intent(this, to).apply(fill), if (Noir.moves) ActivityOptions.makeClipRevealAnimation(from, 0, 0, from.width, from.height).toBundle() else null)
}
