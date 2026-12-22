// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.annotation.TargetApi
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams

/**
 * The frosted glass behind an open card: an empty window under the island's own, whose background the system blurs
 * (public since Android 12, but for a window's whole background only, so the card's own window cannot have it while it
 * is larger than the card). The pane is moved and scaled with the card, never laid out in a frame of a move. Added
 * before the island's window, or it would blur that too.
 */
@TargetApi(31)
internal class IslandGlass(context: Context, params: LayoutParams, blur: Int) {
    private val shape = GradientDrawable() // see-through: only its corners are used, for the blur's
    private val dialog = Dialog(context, android.R.style.Theme_Translucent_NoTitleBar)
    private val pane: View = dialog.window!!.decorView
    private var x = 0f
    private var y = 0f
    private var w = 0f
    private var h = 0f

    init {
        dialog.window!!.run { setBackgroundDrawable(shape); setBackgroundBlurRadius(blur) }
        pane.pivotX = 0f; pane.pivotY = 0f
        pane.visibility = View.GONE
        pane.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        fit(params)
        dialog.show()
    }

    /** As large as the island's window, and where it is. */
    fun fit(params: LayoutParams) {
        dialog.window!!.attributes = LayoutParams().apply {
            copyFrom(params)
            flags = (flags or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_NOT_FOCUSABLE) and LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH.inv()
            title = "Niro island glass"
        }
    }

    /** The glass of a card [w] by [h], [y] under the window's top and in its middle; none while not [on]. */
    fun move(on: Boolean, y: Float, w: Float, h: Float, corner: Float) {
        val show = if (on) View.VISIBLE else View.GONE
        if (pane.visibility != show) pane.visibility = show
        if (!on) return
        this.y = y; this.w = w; this.h = h
        shape.cornerRadius = corner
        place()
    }

    private fun place() {
        if (pane.width == 0 || pane.height == 0) return
        x = (pane.width - w) / 2
        pane.translationX = x; pane.translationY = y
        pane.scaleX = w / pane.width; pane.scaleY = h / pane.height
    }

    fun close() { runCatching { dialog.dismiss() } }

    companion object {
        /** Whether the system blurs now: not on every phone, and not while it saves power. */
        fun works(wm: WindowManager) = wm.isCrossWindowBlurEnabled
    }
}
