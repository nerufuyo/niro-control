// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.function.Consumer

/** What the app's screens share: the light and dark colours, and the few views they're built of. */
abstract class NiroScreen : Activity() {
    protected val dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val colours get() = if (dark) IslandTokens.DARK else IslandTokens.LIGHT
    protected val pageColor get() = colours.background
    /** Glass: a light veil over the page, so what is behind (the frosted window, or the plain page) shows through. */
    protected val surface get() = if (dark) 0x1FFFFFFF else 0xB3FFFFFF.toInt()
    private val edge get() = if (dark) 0x14FFFFFF else 0x14000000
    protected val ink get() = colours.text
    protected val soft get() = colours.text2
    protected val divider get() = colours.divider

    /** Whether the theme lets what is behind the window show through (a [Theme.Niro.Glass] screen). */
    private val translucent by lazy {
        val styles = theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
        styles.getBoolean(0, false).also { styles.recycle() }
    }

    /** Frosted glass needs Android 12's window blur, and a phone that allows it (battery saver turns it off). */
    private fun blurOn() = Build.VERSION.SDK_INT >= 31 && translucent && windowManager.isCrossWindowBlurEnabled

    private val blurChanged = Consumer<Boolean> { glass() }

    /** The window: blurred and veiled where the phone can blur, the plain page colour where it cannot. */
    private fun glass() {
        if (!translucent) return
        val blur = blurOn()
        if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius(if (blur) dp(48) else 0)
        window.setBackgroundDrawable(ColorDrawable(if (blur) (if (dark) 0xB8101014.toInt() else 0xB8F2F2F4.toInt()) else pageColor))
    }

    /** No title bar, and see-through system bars with icons that show on the page. */
    protected fun dressWindow() {
        actionBar?.hide()
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility = if (dark) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        glass()
        if (Build.VERSION.SDK_INT >= 31 && translucent) windowManager.addCrossWindowBlurEnabledListener(mainExecutor, blurChanged)
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 31 && translucent) windowManager.removeCrossWindowBlurEnabledListener(blurChanged)
        super.onDestroy()
    }

    /** A column no wider than a phone's reading width, centred on a wider screen. */
    private class Capped(context: Context, private val max: Int) : FrameLayout(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val width = MeasureSpec.getSize(widthSpec)
            super.onMeasure(if (width > max) MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY) else widthSpec, heightSpec)
        }
    }

    /** The page: [column] scrolling over the window, clear of the bars, and not stretched across a tablet or a landscape screen. */
    protected fun page(column: View) = ScrollView(this).apply {
        if (!translucent || !blurOn()) setBackgroundColor(pageColor)
        isFillViewport = true
        addView(Capped(context, dp(640)).apply { addView(column) }, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        // Edge to edge: the content stops at the bars, so it never slides under the clock.
        setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    /** [base] that answers a touch with a ripple the shape of [radiusDp]. */
    protected fun ripple(base: Drawable, radiusDp: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(if (dark) 0x33FFFFFF else 0x22000000), base, rounded(Color.WHITE, radiusDp))

    /** A screen's top: back, its [title], and a line under it that is filled in later. */
    protected fun top(title: TextView, under: TextView) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_set_back); imageTintList = ColorStateList.valueOf(ink)
            setPadding(dp(10), dp(10), dp(10), dp(10)); background = ripple(rounded(control, 99), 99)
            contentDescription = getString(R.string.set_back); isClickable = true; isFocusable = true
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
            addView(title); addView(under)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    /** A button's grey. */
    protected val control get() = if (dark) 0x24FFFFFF else 0x14000000

    /** A button: [main] (filled in the words' colour) for the one thing to do, [quiet] (red words) for undoing one. */
    protected fun pill(label: String, main: Boolean = false, quiet: Boolean = false, onClick: () -> Unit) = text(13f, bold = true).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(when { quiet -> if (dark) IslandTokens.ERROR else 0xFFC62828.toInt(); main -> colours.background; else -> ink })
        background = ripple(rounded(if (main) ink else control, 99), 99)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        minHeight = dp(40)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    protected fun text(size: Float, bold: Boolean = false) = TextView(this).apply {
        textSize = size
        setTextColor(ink)
        setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    protected fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (color == surface) setStroke(dp(1), edge) // glass has a fine rim of light
    }

    protected fun block(top: Int = 0) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    protected fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
