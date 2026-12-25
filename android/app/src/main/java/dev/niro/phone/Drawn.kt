// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.app.Notification
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView

/**
 * The words of a notification that its app draws itself. Grab's running order has no title and no text, only a layout
 * of its own (RemoteViews): it is built here as the notification shade builds it, read once and dropped, never shown.
 */
internal object Drawn {
    /**
     * What is visible in it, top to bottom, each with the name its app gave the view ("" when none); empty when it draws
     * nothing. The open form first, then what only the closed one says: Grab may give the time in either.
     */
    @Suppress("DEPRECATION")
    fun read(context: Context, n: Notification): List<Pair<String, String>> = listOfNotNull(n.bigContentView, n.contentView).flatMap { read(context, it) }.distinct()

    private fun read(context: Context, views: RemoteViews): List<Pair<String, String>> {
        val root = runCatching { views.apply(context, FrameLayout(context)) }
            .onFailure { android.util.Log.w("Niro", "island: can't read a drawn notification: ${it.javaClass.simpleName}") }.getOrNull() ?: return emptyList()
        return buildList {
            fun walk(v: View) {
                if (v.visibility != View.VISIBLE) return
                if (v is Chronometer) {
                    // Its "08:00" is eight minutes to go, not a time of day; one counting up says nothing of when.
                    if (v.isCountDown) add(name(v) to "${((v.base - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 59_999) / 60_000} min")
                } else if (v is TextView) {
                    val words = v.text?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    if (words.isNotEmpty()) add(name(v) to words)
                } else if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root)
        }
    }

    private fun name(v: View) = runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault("")
}
