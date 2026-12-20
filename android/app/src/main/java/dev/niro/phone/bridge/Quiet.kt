// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import dev.niro.phone.bridge.IslandSettings.Feature

/**
 * While the island shows what arrives, the phone's own floating banner says it a second time. That is a
 * system setting only a granted WRITE_SECURE_SETTINGS may change (once, from a computer:
 * `adb shell pm grant <app> android.permission.WRITE_SECURE_SETTINGS`). It is put back as the person had
 * it when the island stops or the switch goes off.
 *
 * Not done: fewer status bar icons. Xiaomi's `status_bar_show_notification_icon` is a key of its own, and
 * its settings provider refuses an app writing it even with that permission (only adb's shell may).
 */
object Quiet {
    private const val HEADS_UP = "heads_up_notifications_enabled"

    fun allowed(context: Context) = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Puts the banner as the island wants it when [on], and as the person had it when not. */
    fun apply(context: Context, on: Boolean) {
        if (!allowed(context)) return
        val resolver = context.contentResolver
        val kept = context.getSharedPreferences("island-quiet", Context.MODE_PRIVATE)
        val want = on && IslandSettings(context).on(Feature.BANNERS)
        runCatching {
            val before = if (kept.contains(KEY)) kept.getInt(KEY, 1) else null
            if (want) {
                if (before == null) kept.edit().putInt(KEY, Settings.Global.getInt(resolver, HEADS_UP, 1)).apply() // theirs, to put back
                Settings.Global.putInt(resolver, HEADS_UP, 0)
            } else if (before != null) {
                if (Settings.Global.getInt(resolver, HEADS_UP, 1) == 0) Settings.Global.putInt(resolver, HEADS_UP, before) // not if they changed it since
                kept.edit().remove(KEY).apply()
            }
        }.onFailure { android.util.Log.w("Niro", "quiet banners: $it") }
    }

    private const val KEY = "banners"
}
