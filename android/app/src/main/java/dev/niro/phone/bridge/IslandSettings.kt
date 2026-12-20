// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import android.content.Context

/** What the island shows, and for which apps: kept on the phone, read each time something arrives. */
class IslandSettings(context: Context) {
    private val prefs = context.getSharedPreferences("island-settings", Context.MODE_PRIVATE)

    enum class Feature(val key: String, val title: String, val about: String, val default: Boolean = true) {
        ALERTS("alerts", "Notifications", "Each new notification, for a few seconds."),
        CALLS("calls", "Calls", "Incoming and ongoing calls, with Answer and Hang up."),
        MUSIC("music", "Music", "What's playing, with previous, play and next."),
        PROGRESS("progress", "Downloads and progress", "Downloads, uploads and updates, with how far they are."),
        TIMERS("timers", "Timers and stopwatches", "A running timer or stopwatch."),
        NAVIGATION("navigation", "Navigation", "The next turn and when you arrive."),
        CHARGING("charging", "Charging", "A card when the charger is plugged in.", default = false),
        DEVICES("devices", "Device events", "Low battery, a Bluetooth device connecting, and the ringer going silent or back."),
        DELIVERY("delivery", "Orders", "Food and parcel orders from delivery apps, stage by stage."),
        PROMOS("promos", "Promos from delivery apps", "Offers and discounts: off unless you want them.", default = false),
        OTP("otp", "Copy codes", "A button that copies the code of a verification message."),
        LINKS("links", "Open links", "A button for a link in a notification."),
        PHONES("phones", "Call numbers", "A button for a phone number in a notification."),
        TRACKING("tracking", "Track parcels", "A button for a parcel's tracking number."),
        DIRECTIONS("directions", "Directions", "A button for an address or a map link."),
        BANNERS("banners", "Hide the phone's banners", "The phone's own floating banner says the same thing again."),
    }

    var profile: Profile
        get() = Profile.named(prefs.getString("profile", null))
        set(value) = prefs.edit().putString("profile", value.name).apply()

    fun on(feature: Feature) = feature !in profile.off && prefs.getBoolean(feature.key, feature.default)
    fun set(feature: Feature, value: Boolean) = prefs.edit().putBoolean(feature.key, value).apply()

    /** The phone's own island (Xiaomi) draws it instead of Niro. */
    var system: Boolean
        get() = prefs.getBoolean("system-island", false)
        set(value) = prefs.edit().putBoolean("system-island", value).apply()

    /** An empty pill stays round the camera when nothing happens, as on an iPhone: on until turned off. */
    var always: Boolean
        get() = prefs.getBoolean("always", true)
        set(value) = prefs.edit().putBoolean("always", value).apply()

    /** Whether the empty pill stays now: the person's switch, and the profile. */
    fun idle() = always && profile.idle

    /** Whether sign-in codes are masked now. */
    fun masksCodes() = hideCode || profile.hideContent

    /** Niro's pill sits under the status bar instead of in it. */
    var below: Boolean
        get() = prefs.getBoolean("below", false)
        set(value) = prefs.edit().putBoolean("below", value).apply()

    /** Keeps sign-in codes off the island, in the text and on the button ("Copy code"): on until turned off. */
    var hideCode: Boolean
        get() = prefs.getBoolean("hide-code", true)
        set(value) = prefs.edit().putBoolean("hide-code", value).apply()

    /** Apps whose notifications never reach the island. */
    var excluded: Set<String>
        get() = prefs.getStringSet("excluded", emptySet()).orEmpty()
        set(value) = prefs.edit().putStringSet("excluded", value).apply()

    /** Banks and wallets the person let onto the island. */
    private var finance: Set<String>
        get() = prefs.getStringSet("finance", emptySet()).orEmpty()
        set(value) = prefs.edit().putStringSet("finance", value).apply()

    fun allows(pkg: String) = if (Sensitive.finance(pkg)) pkg in finance else pkg !in excluded

    fun allow(pkg: String, on: Boolean) {
        if (Sensitive.finance(pkg)) finance = if (on) finance + pkg else finance - pkg
        else excluded = if (on) excluded - pkg else excluded + pkg
    }

    fun smart() = SmartActionsConfig(
        enabled = true,
        otp = on(Feature.OTP), url = on(Feature.LINKS), phone = on(Feature.PHONES),
        tracking = on(Feature.TRACKING), navigation = on(Feature.DIRECTIONS),
    )
}
