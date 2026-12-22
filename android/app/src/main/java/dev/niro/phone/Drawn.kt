// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.app.Notification
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView

/**
 * The words of a notification that its app draws itself. Grab's running order has no title and no text, only a layout
 * of its own (RemoteViews): it is built here as the notification shade builds it, read once and dropped, never shown.
 */
internal object Drawn {
    /** What is visible in it, top to bottom, each with the name its app gave the view ("" when none); empty when it draws nothing. */
    fun read(context: Context, n: Notification): List<Pair<String, String>> {
        @Suppress("DEPRECATION") val views = n.bigContentView ?: n.contentView ?: return emptyList()
        val root = runCatching { views.apply(context, FrameLayout(context)) }
            .onFailure { android.util.Log.w("Niro", "island: can't read a drawn notification: ${it.javaClass.simpleName}") }.getOrNull() ?: return emptyList()
        return buildList {
            fun walk(v: View) {
                if (v.visibility != View.VISIBLE) return
                if (v is TextView) {
                    val words = v.text?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    if (words.isNotEmpty()) add(runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault("") to words)
                } else if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root)
        }
    }
}
