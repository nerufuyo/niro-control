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
        CHARGING("charging", "Charging", "A card when the charger goes in (how full, how fast, how warm) and when it comes out (what the charge gave).", default = false),
        DEVICES("devices", "Device events", "Low battery, Bluetooth devices, Do Not Disturb, the ringer, and the internet going and coming back."),
        TORCH("torch", "Flashlight", "While the flashlight is on, with a button that turns it off."),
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

    /** A small tap felt on a long press, a swipe to another activity, and a finished timer. */
    var haptics: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(value) = prefs.edit().putBoolean("haptics", value).apply()

    /** How much of a notification shows: everything, who sent it, or only the app's name. */
    enum class Preview(val title: String) { FULL("Everything"), SENDER("Who it is from"), APP("Only the app") }

    var preview: Preview
        get() = Preview.entries.firstOrNull { it.name == prefs.getString("preview", null) } ?: Preview.FULL
        set(value) = prefs.edit().putString("preview", value.name).apply()

    /** Says so once the battery charges to this percentage (0: never). Niro cannot stop the charging itself. */
    var chargeLimit: Int
        get() = prefs.getInt("charge-limit", 0)
        set(value) = prefs.edit().putInt("charge-limit", value).apply()

    /** The person's corrections to where the camera is and how big the pill is, in dp. */
    var calibration: Calibration
        get() = Calibration(prefs.getInt("cal-x", 0), prefs.getInt("cal-y", 0), prefs.getInt("cal-camera", 0), prefs.getInt("cal-height", Calibration.HEIGHT), prefs.getInt("cal-side", Calibration.SIDE))
        set(c) = prefs.edit().putInt("cal-x", c.x).putInt("cal-y", c.y).putInt("cal-camera", c.camera).putInt("cal-height", c.height).putInt("cal-side", c.side).apply()

    /** What the island does while an app hides the status bar (a video, a game, a reader). */
    enum class Fullscreen(val title: String) { URGENT("Calls and alarms only"), HIDE("Nothing"), SHOW("Everything") }

    var fullscreen: Fullscreen
        get() = Fullscreen.entries.firstOrNull { it.name == prefs.getString("fullscreen", null) } ?: Fullscreen.URGENT
        set(value) = prefs.edit().putString("fullscreen", value.name).apply()

    /** Keeps out of the way while an app uses a camera (a camera app, a scanner, a video call), as in full screen. */
    var hideForCamera: Boolean
        get() = prefs.getBoolean("hide-camera", true)
        set(value) = prefs.edit().putBoolean("hide-camera", value).apply()

    /** Keeps out of the way whenever the screen is turned sideways, full screen or not. */
    var hideLandscape: Boolean
        get() = prefs.getBoolean("hide-landscape", true) // sideways the camera is at a side, never where the pill goes
        set(value) = prefs.edit().putBoolean("hide-landscape", value).apply()

    /** How the closed pill's words and pictures sit beside the status bar's own. */
    var look: Look
        get() = Look(prefs.getBoolean("look-match", true), prefs.getInt("look-text", Look.TEXT), prefs.getInt("look-weight", Look.WEIGHT),
            prefs.getInt("look-icon", Look.ICON), prefs.getInt("look-picture", Look.PICTURE), prefs.getInt("look-text-y", Look.TEXT_Y),
            prefs.getInt("look-icon-y", Look.ICON_Y), prefs.getInt("look-pad", Look.PAD), prefs.getInt("look-bars", Look.BARS), prefs.getInt("look-clear", Look.CLEAR))
        set(l) = prefs.edit().putBoolean("look-match", l.match).putInt("look-text", l.text).putInt("look-weight", l.weight).putInt("look-icon", l.icon)
            .putInt("look-picture", l.picture).putInt("look-text-y", l.textY).putInt("look-icon-y", l.iconY).putInt("look-pad", l.pad)
            .putInt("look-bars", l.bars).putInt("look-clear", l.clear).apply()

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

/**
 * Where the pill sits and how big it is, in dp, over what the screen's cutout says: [x] and [y] move it, [camera]
 * is the room left for the camera (0: as wide as the cutout), [height] the closed pill's, [side] each end's.
 */
data class Calibration(val x: Int = 0, val y: Int = 0, val camera: Int = 0, val height: Int = HEIGHT, val side: Int = SIDE) {
    companion object {
        const val HEIGHT = 34
        const val SIDE = 36
        val X = -60..60
        val Y = -20..20
        val CAMERA = 0..80
        val HEIGHTS = 26..44
        val SIDES = 28..60
    }

    /** Within the ranges the settings offer: a value written by an older or broken build does not throw the pill off screen. */
    fun safe() = Calibration(x.coerceIn(X), y.coerceIn(Y), camera.coerceIn(CAMERA), height.coerceIn(HEIGHTS), side.coerceIn(SIDES))
}

/**
 * The closed pill's words and pictures at the status bar's own scale. Sizes are in halves (of sp for [text], of dp
 * for the rest), so a slider moves by 0.5. [weight] is a font weight (400 regular .. 700 bold). With [match] off
 * the pill looks as it did before (11 dp words, 22 dp pictures, centred on the camera).
 *
 * The defaults were measured on a POCO X8 Pro (HyperOS 3, 520 dpi): its clock's figures are 33 px tall and centred
 * 13 px (4 dp) below the camera, its icons 33 to 47 px tall. Android tells an app neither, so other phones may need
 * the sliders.
 */
data class Look(
    val match: Boolean = true, val text: Int = TEXT, val weight: Int = WEIGHT, val icon: Int = ICON, val picture: Int = PICTURE,
    val textY: Int = TEXT_Y, val iconY: Int = ICON_Y, val pad: Int = PAD, val bars: Int = BARS, val clear: Int = CLEAR,
) {
    companion object {
        const val TEXT = 28; const val WEIGHT = 500; const val ICON = 34; const val PICTURE = 36
        const val TEXT_Y = 0; const val ICON_Y = 0; const val PAD = 14; const val BARS = 28; const val CLEAR = 16
        val TEXTS = 18..36
        val WEIGHTS = listOf(400, 500, 600, 700)
        val ICONS = 20..48
        val OFFSETS = -16..16
        val PADS = 4..32
        val CLEARS = 0..32
    }

    fun safe() = Look(match, text.coerceIn(TEXTS), weight.takeIf { it in WEIGHTS } ?: WEIGHT, icon.coerceIn(ICONS), picture.coerceIn(ICONS),
        textY.coerceIn(OFFSETS), iconY.coerceIn(OFFSETS), pad.coerceIn(PADS), bars.coerceIn(ICONS), clear.coerceIn(CLEARS))
}
