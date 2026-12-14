// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** What the app's screens share: the light and dark colours, and the few views they're built of. */
abstract class NiroScreen : Activity() {
    protected val dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    protected val pageColor get() = if (dark) 0xFF121214.toInt() else 0xFFF2F2F4.toInt()
    protected val surface get() = if (dark) 0xFF1E1E22.toInt() else Color.WHITE
    protected val ink get() = if (dark) 0xFFF2F2F4.toInt() else 0xFF1C1C1F.toInt()
    protected val soft get() = if (dark) 0xFF9E9EA6.toInt() else 0xFF5D5F66.toInt()
    protected val divider get() = if (dark) 0xFF2E2E34.toInt() else 0xFFE4E5E8.toInt()

    /** No title bar, and see-through system bars with icons that show on the page. */
    protected fun dressWindow() {
        actionBar?.hide()
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility = if (dark) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    /** A button: [brick] for the main thing to do, [quiet] (an outline in red) for undoing one. */
    protected fun pill(label: String, brick: Boolean = false, quiet: Boolean = false, onClick: () -> Unit) = text(14f, bold = true).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(when { quiet -> 0xFFE5484D.toInt(); brick || !dark -> Color.WHITE; else -> 0xFF141417.toInt() })
        background = when {
            quiet -> rounded(Color.TRANSPARENT, 99).apply { setStroke(dp(1), divider) }
            brick -> rounded(Brand.BRICK, 99)
            else -> rounded(if (dark) 0xFFF2F2F4.toInt() else 0xFF1C1C1F.toInt(), 99)
        }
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
    }

    protected fun block(top: Int = 0) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    protected fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
