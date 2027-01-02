// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** What the phone has to let Niro do, as far as an app can read it: each with what it is for and the phone's own page for it. */
enum class Access(val label: Int, val why: Int, val picture: Int) {
    LISTENER(R.string.perm_listener, R.string.perm_listener_sub, R.drawable.pic_bell),
    OVERLAY(R.string.perm_overlay, R.string.perm_overlay_sub, R.drawable.pic_island),
    BACKGROUND(R.string.perm_background, R.string.perm_background_sub, R.drawable.pic_battery),
    LINKS(R.string.perm_links, R.string.perm_links_sub, R.drawable.pic_key),
    NOTICES(R.string.perm_notices, R.string.perm_notices_sub, R.drawable.pic_bell);

    /** Older phones have no such thing to ask. */
    val there get() = this != LINKS || Build.VERSION.SDK_INT >= 31

    fun given(context: Context): Boolean = when (this) {
        LISTENER -> NotificationMirror.allowed(context)
        // Xiaomi's own island needs no window of Niro's.
        OVERLAY -> Settings.canDrawOverlays(context) || NotificationMirror.instance != null && Island.mode(context) != Island.Mode.OFF
        BACKGROUND -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        LINKS -> Build.VERSION.SDK_INT < 31 || hosts(context).values.any { it != DOMAIN_STATE_NONE }
        NOTICES -> context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    }

    fun page(context: Context): Intent {
        val app = Uri.parse("package:${context.packageName}")
        return when (this) {
            LISTENER -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app)
            BACKGROUND -> @SuppressLint("BatteryLife") Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app)
            LINKS -> if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, app) else app(context)
            NOTICES -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
    }

    companion object {
        /** A scanned code is a link to Niro's website: Android opens it in Niro only once the person ticked this name. */
        fun host(context: Context) = (if (Build.VERSION.SDK_INT >= 31) hosts(context).keys.firstOrNull() else null) ?: "nerufuyo.github.io"

        private fun hosts(context: Context): Map<String, Int> = if (Build.VERSION.SDK_INT < 31) emptyMap() else
            context.getSystemService(DomainVerificationManager::class.java).getDomainVerificationUserState(context.packageName)?.hostToStateMap.orEmpty()

        /** What the phone's own page calls it, in the phone's words. */
        fun name(context: Context, permission: String): CharSequence = context.packageManager.getPermissionGroupInfo(when (permission) {
            Manifest.permission.BLUETOOTH_CONNECT -> Manifest.permission_group.NEARBY_DEVICES
            Manifest.permission.ACCESS_COARSE_LOCATION -> Manifest.permission_group.LOCATION
            Manifest.permission.READ_CALENDAR -> Manifest.permission_group.CALENDAR
            else -> if (Build.VERSION.SDK_INT >= 33) Manifest.permission_group.READ_MEDIA_VISUAL else Manifest.permission_group.STORAGE
        }, 0).loadLabel(context.packageManager)

        fun app(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }
}

/**
 * Xiaomi's "Background autostart", off for most new apps: without it the phone starts Niro neither after a reboot nor after
 * an update. Android has no way to read it, so the person is asked to look, and says when it is done.
 */
object Autostart {
    /** Redmi and POCO phones say Xiaomi here too. */
    fun applies(manufacturer: String) = manufacturer.equals("Xiaomi", ignoreCase = true)

    /** Its page was opened from here: whether the switch is on now, only the person knows. */
    var looked = false
        private set

    fun asks(context: Context) = applies(Build.MANUFACTURER) && !prefs(context).getBoolean(SEEN, false)
    /** The person looked, or does not want to be asked. */
    fun settle(context: Context) = prefs(context).edit().putBoolean(SEEN, true).apply()

    /** Xiaomi's list of apps that may start by themselves. */
    private val list get() = Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
    fun hasList(context: Context) = context.packageManager.resolveActivity(list, 0) != null

    /** That list, or the app's own page where there is none. */
    fun open(context: Context) {
        looked = true
        runCatching { context.startActivity(list) }.onFailure { context.startActivity(Access.app(context)) }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    private const val SEEN = "autostart-seen"
}
