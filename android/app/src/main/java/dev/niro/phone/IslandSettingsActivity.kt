// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.health.connect.HealthPermissions
import android.location.Location
import android.location.LocationManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Toast
import dev.niro.phone.bridge.Calibration
import dev.niro.phone.bridge.IslandSettings
import dev.niro.phone.bridge.IslandSettings.Feature
import dev.niro.phone.bridge.Look
import dev.niro.phone.bridge.Prayer
import dev.niro.phone.bridge.Profile
import dev.niro.phone.bridge.Quiet

/**
 * The island: the phone's top with the pill on it, samples drawn by the real island at the real status bar, and its settings:
 * one list of groups, a page for each thing too big for a row, short choices in a sheet. The first time it opens it walks
 * through the permissions and the camera's place, once.
 */
class IslandSettingsActivity : NiroScreen() {
    private val settings by lazy { IslandSettings(this) }
    private val ui by lazy { getSharedPreferences("island-settings-ui", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val manager by lazy { getSystemService(NotificationManager::class.java) }

    /** The main one is one of the bar's places; the others lie over the one they were opened from, which stays where it was scrolled to. */
    private enum class Page(val title: Int) {
        MAIN(R.string.tab_island), PLACE(R.string.set_place), MATCH(R.string.set_matching), SHOWN(R.string.set_shown), BUTTONS(R.string.set_msg_buttons), FOCUS(R.string.set_focus),
        APPS(R.string.set_apps), BANNERS(R.string.set_banners), SAMPLES(R.string.set_samples), STOPS(R.string.set_stops), ACCESS(R.string.set_permissions), WELCOME(R.string.ob1_title),
        FULLSCREEN(R.string.set_fs_apps), PRAYER(R.string.feat_prayer), LOOK(R.string.set_sec_appearance), BEHAVIOR(R.string.set_sec_behavior), WELLNESS(R.string.set_sec_wellness),
        SYSTEM(R.string.set_sec_system), GESTURES(R.string.gest_title)
    }
    private class Shown(val page: Page, val view: View, val scroll: ScrollView, val holder: FrameLayout, val foot: FrameLayout)
    private val stack = ArrayDeque<Shown>()
    private lateinit var root: FrameLayout
    private var openSample = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(replies, IntentFilter(REPLY), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(replies, IntentFilter(REPLY))
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        root = FrameLayout(this)
        setContentView(root)
        fun page(name: String?) = Page.entries.firstOrNull { it.name == name }
        // A language or rotation change makes the screen again: it opens on the same page.
        val pages = savedInstanceState?.getStringArray(PAGES)?.mapNotNull(::page)
        if (!pages.isNullOrEmpty()) pages.forEach(::put) else put(page(intent.getStringExtra(PAGE)) ?: if (ui.getBoolean(DONE, false)) Page.MAIN else Page.WELCOME)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putStringArray(PAGES, stack.map { it.page.name }.toTypedArray())
    }

    /** Every page is drawn again on coming back, so a permission given in the system's settings shows at once. */
    override fun onResume() {
        super.onResume()
        render()
    }

    /** Up to Android 12; later ones call what [onCreate] registers. */
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    private fun back() {
        if (stack.last().page == Page.WELCOME && step > 0) { step--; render(); stack.last().scroll.scrollTo(0, 0); return }
        if (stack.size == 1) return finish()
        val gone = stack.removeLast()
        stack.last().view.visibility = View.VISIBLE
        render() // what was changed above it may be said on it
        slide(gone.view, false) { root.removeView(gone.view) }
    }

    override fun again() = stack.last().scroll.smoothScrollTo(0, 0)

    private fun put(page: Page) {
        stack.lastOrNull()?.view?.visibility = View.INVISIBLE
        val holder = FrameLayout(this); val scroll = scroll(capped(holder)); val foot = FrameLayout(this)
        val top = when (page) { Page.MAIN -> title(s(page.title)); Page.WELCOME -> null; else -> top(s(page.title), ::back) }
        val view = frame(top, scroll, foot.takeIf { page == Page.WELCOME }, Tab.ISLAND.takeIf { page == Page.MAIN }, R.color.ground) { holder.setPadding(0, it, 0, 0) }
        view.accessibilityPaneTitle = s(page.title) // said when it comes up
        stack.addLast(Shown(page, view, scroll, holder, foot)); root.addView(view)
        root.requestApplyInsets() // the page is newer than the last time the screen was told of its bars
    }

    private fun open(page: Page) {
        val under = stack.last().view
        put(page); render()
        under.visibility = View.VISIBLE
        slide(stack.last().view, true) { if (stack.last().view !== under) under.visibility = View.INVISIBLE }
    }

    /** A page comes in from the side over the one it was opened from, and goes back there. */
    private fun slide(page: View, open: Boolean, then: () -> Unit) {
        if (!Ui.moves) return then()
        val off = dp(40).toFloat()
        if (open) { page.alpha = 0f; page.translationX = off }
        page.animate().alpha(if (open) 1f else 0f).translationX(if (open) 0f else off).setDuration(if (open) 200 else 140)
            .setInterpolator(DecelerateInterpolator(1.6f)).withEndAction(then)
    }

    private fun render() {
        val column = column().apply { clipChildren = false; setPadding(0, 0, 0, dp(28)) }
        when (stack.last().page) {
            Page.MAIN -> main(column)
            Page.PLACE -> place(column)
            Page.MATCH -> match(column)
            Page.SHOWN -> shown(column)
            Page.BUTTONS -> buttons(column)
            Page.FOCUS -> focus(column)
            Page.APPS -> apps(column)
            Page.BANNERS -> banners(column)
            Page.SAMPLES -> samples(column)
            Page.STOPS -> stops(column)
            Page.ACCESS -> access(column)
            Page.WELCOME -> welcome(column)
            Page.FULLSCREEN -> fullscreen(column)
            Page.PRAYER -> prayer(column)
            Page.LOOK -> look(column)
            Page.BEHAVIOR -> behavior(column)
            Page.WELLNESS -> column.addView(wellness())
            Page.SYSTEM -> system(column)
            Page.GESTURES -> gestures(column)
        }
        stack.last().holder.apply { removeAllViews(); addView(column) }
    }

    // MARK: Main

    private fun main(c: LinearLayout) {
        // Opened by Health Connect's "privacy policy" link: what Niro does with the steps, first.
        if (intent.action == Intent.ACTION_VIEW_PERMISSION_USAGE) c.addView(note(s(R.string.steps_privacy)))
        if (NotificationMirror.instance == null) c.addView(needed(Access.LISTENER), inset().apply { bottomMargin = dp(Ui.GAP) })
        if (!Settings.canDrawOverlays(this)) c.addView(needed(Access.OVERLAY), inset().apply { bottomMargin = dp(Ui.GAP) })
        c.addView(placeCard(), inset(2))
        samplesStrip(c)

        val apps = settings.excluded.size
        c.addView(group(null,
            nav(s(R.string.set_shown), getString(R.string.set_count, SHOWN_FEATURES.count { settings.on(it) }, SHOWN_FEATURES.size)) { open(Page.SHOWN) },
            nav(s(R.string.set_apps), if (apps == 0) s(R.string.set_apps_all) else getString(R.string.set_apps_off, apps)) { open(Page.APPS) },
            nav(s(R.string.set_sec_appearance)) { open(Page.LOOK) },
            nav(s(R.string.set_sec_behavior), title(settings.profile)) { open(Page.BEHAVIOR) },
            nav(s(R.string.set_sec_wellness)) { open(Page.WELLNESS) },
        ))
        val computer = dev.niro.phone.direct.DirectServer.hasComputers
        c.addView(group(null,
            toggle(s(R.string.set_always), null, settings.always) { settings.always = it; redraw() },
            toggle(s(R.string.set_hide_codes), s(R.string.set_hide_codes_sub), settings.hideCode) { settings.hideCode = it; redraw() },
            toggle(s(R.string.set_nights), s(R.string.set_nights_sub), settings.quietNights) { settings.quietNights = it; redraw() },
            nav(s(R.string.set_movement), calm(settings.calm)) { choose(s(R.string.set_movement), null, listOf(false, true), settings.calm, ::calm) { settings.calm = it; redraw() } },
            row(s(R.string.set_computer), null, value(s(if (computer) R.string.set_computer_on else R.string.set_computer_off))),
        ))
        c.addView(group(null,
            nav(s(R.string.set_samples)) { open(Page.SAMPLES) },
            nav(s(R.string.set_sec_system)) { open(Page.SYSTEM) },
        ))
    }

    private fun look(c: LinearLayout) {
        c.addView(group(null,
            nav(s(R.string.set_place)) { open(Page.PLACE) },
            nav(s(R.string.set_matching), onOff(settings.look.match)) { open(Page.MATCH) },
        ))
        c.addView(group(null,
            if (HyperIsland.supported()) toggle(s(R.string.set_own), s(R.string.set_own_sub), settings.system) { settings.system = it; redraw() } else null,
            toggle(s(R.string.set_below), null, settings.below) { settings.below = it; redraw() },
            nav(s(R.string.set_over), onOff(IslandOnTop.instance != null), s(R.string.set_over_sub)) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            toggle(s(R.string.set_haptics), null, settings.haptics) { settings.haptics = it },
        ))
    }

    private fun behavior(c: LinearLayout) {
        c.addView(group(null,
            nav(s(R.string.set_profile), title(settings.profile)) {
                choose(s(R.string.set_profile), null, Profile.entries, settings.profile, ::title, ::about) { settings.profile = it; redraw() }
            },
            nav(s(R.string.set_focus)) { open(Page.FOCUS) },
        ))
        c.addView(group(null,
            nav(s(R.string.set_fullscreen), name(settings.fullscreen)) {
                choose(s(R.string.set_fullscreen), s(R.string.set_fullscreen_note), IslandSettings.Fullscreen.entries, settings.fullscreen, ::name, ::about) {
                    settings.fullscreen = it; NotificationMirror.instance?.redrawIsland()
                }
            },
            nav(s(R.string.set_fs_apps), when {
                !Island.usageAllowed(this) -> s(R.string.set_not_allowed)
                settings.fullscreenApps().isEmpty() -> s(R.string.fs_same)
                else -> getString(R.string.set_fs_apps_count, settings.fullscreenApps().size)
            }) { open(Page.FULLSCREEN) },
            toggle(s(R.string.set_cameras), null, settings.hideForCamera) { settings.hideForCamera = it; NotificationMirror.instance?.redrawIsland() },
            toggle(s(R.string.set_sideways), null, settings.hideLandscape) { settings.hideLandscape = it; NotificationMirror.instance?.redrawIsland() },
            nav(s(R.string.set_banners), if (Quiet.allowed(this)) onOff(settings.on(Feature.BANNERS)) else s(R.string.set_not_allowed)) { open(Page.BANNERS) },
        ))
    }

    private fun system(c: LinearLayout) {
        val mode = Island.mode(this)
        val stopped = NotificationMirror.instance == null
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
        c.addView(group(null,
            row(s(R.string.set_status), null, value(if (stopped) s(R.string.set_status_stopped) else name(mode), if (stopped || mode == Island.Mode.OFF) R.color.bad else R.color.good)),
            nav(s(R.string.gest_title)) { open(Page.GESTURES) },
            nav(s(R.string.set_stops)) { open(Page.STOPS) },
            nav(s(R.string.set_permissions)) { open(Page.ACCESS) },
            row(s(R.string.set_version), null, value(version)),
        ))
    }

    private fun gestures(c: LinearLayout) {
        c.addView(group(s(R.string.gest_card),
            row(s(R.string.gest_tap), s(R.string.gest_tap_card)),
            row(s(R.string.gest_down), s(R.string.gest_down_card)),
            row(s(R.string.gest_up), s(R.string.gest_up_card)),
            row(s(R.string.gest_side), s(R.string.gest_side_card)),
        ))
        c.addView(group(s(R.string.gest_closed),
            row(s(R.string.gest_hold), s(R.string.gest_hold_closed)),
            row(s(R.string.gest_circle), s(R.string.gest_circle_closed)),
            row(s(R.string.gest_unread), s(R.string.gest_unread_closed)),
        ))
    }

    private fun name(mode: Island.Mode) = s(when (mode) { Island.Mode.NATIVE -> R.string.set_mode_native; Island.Mode.OVERLAY -> R.string.set_mode_overlay; else -> R.string.set_mode_off })

    /**
     * The top of this phone with the pill on it, as big as it is on the screen: a finger moves it to the sides, and the
     * real one follows when it is let go. A tap opens the page with the exact steps (also the way there for a screen reader).
     */
    private fun placeCard(): View {
        val cal = settings.calibration.safe()
        val mode = Island.mode(this)
        val own = mode != Island.Mode.OVERLAY
        val pill = line().apply {
            background = GradientDrawable().apply { cornerRadius = dp(cal.height).toFloat(); setColor(IslandTokens.ISLAND) }
            if (mode == Island.Mode.OFF || NotificationMirror.instance == null) alpha = 0.45f
            addView(FrameLayout(context).apply {
                addView(picture(R.drawable.ic_island_timer), FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = dp(11) })
            }, LinearLayout.LayoutParams(dp(maxOf(cal.side, 44)), -1))
            addView(View(context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF1A1A1E.toInt()) } }, square(12).apply { marginStart = dp(8); marginEnd = dp(8) })
            addView(words("18:42", weight = 600).apply { setTextColor(IslandTokens.TEXT); setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f); gravity = Gravity.CENTER_VERTICAL or Gravity.END; setPadding(0, 0, dp(11), 0); fontFeatureSettings = "tnum" }, LinearLayout.LayoutParams(dp(maxOf(cal.side, 44)), -1))
        }
        val density = resources.displayMetrics.density
        if (!own) pill.translationX = cal.x * density
        return FrameLayout(this).apply {
            background = PhoneTop(context); minimumHeight = dp(148); clipToOutline = true; outlineProvider = ViewOutlineProvider.BACKGROUND
            addView(pill, FrameLayout.LayoutParams(-2, dp(cal.height), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(28) })
            addView(words(if (own) name(mode) else s(R.string.set_drag), 14f, weight = 600).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(48 + cal.height); bottomMargin = dp(16); marginStart = dp(40); marginEnd = dp(40) })
            taps(s(R.string.set_place), 16) { open(Page.PLACE) }
            if (own) return@apply
            val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
            var from = 0f; var start = 0f; var dragging = false; var last = cal.x
            fun follow(finger: Float) {
                val dp = ((start + finger - from) / density).coerceIn(Calibration.X.first.toFloat(), Calibration.X.last.toFloat())
                // It holds at the middle, where the camera is on most phones.
                val x = if (kotlin.math.abs(dp) < 3) 0 else Math.round(dp)
                pill.translationX = x * density
                if (x != last && x == 0) tick(pill)
                last = x
            }
            @android.annotation.SuppressLint("ClickableViewAccessibility") // a touch that is no drag is passed on as the click it is
            setOnTouchListener { view, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { from = e.rawX; start = pill.translationX; dragging = false }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        if (!dragging && kotlin.math.abs(e.rawX - from) > slop) { dragging = true; parent.requestDisallowInterceptTouchEvent(true) }
                        if (dragging) follow(e.rawX)
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                        if (dragging) { follow(e.rawX); settings.calibration = settings.calibration.safe().copy(x = last); tick(view); previewNow() }
                        else if (e.actionMasked == android.view.MotionEvent.ACTION_UP) view.performClick()
                }
                true
            }
        }
    }

    /** Each is drawn by the real island at the top of the screen, said to be a sample. */
    private fun samplesStrip(c: LinearLayout) {
        c.addView(section(s(R.string.set_sec_preview)), wide(8))
        c.addView(sideways(line().apply {
            listOf("idle" to R.string.chip_idle, "music" to R.string.chip_music, "charging" to R.string.chip_charging, "call" to R.string.chip_call,
                "message" to R.string.chip_message, "timer" to R.string.chip_timer, "route" to R.string.chip_route, "delivery" to R.string.chip_delivery,
                "download" to R.string.chip_download, "bluetooth" to R.string.chip_bluetooth, "multi" to R.string.chip_multi).forEachIndexed { i, (kind, label) ->
                addView(chip(s(label)) { sample(kind) }, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = dp(8) })
            }
        }), wide(-6))
        c.addView(group(null, toggle(s(R.string.chip_open), null, openSample) { openSample = it }))
    }

    private fun sample(kind: String) {
        val mirror = NotificationMirror.instance ?: return Toast.makeText(this, R.string.set_need_listener, Toast.LENGTH_SHORT).show()
        mirror.sampleIsland(kind, openSample)
    }

    // MARK: Pages

    /** Sliders and steps for where the pill sits and how big it is; the island itself is the preview while they move. */
    private fun place(c: LinearLayout) {
        placeGroup(c)
        c.addView(note(s(R.string.set_place_note)))
    }

    private fun placeGroup(c: LinearLayout) {
        var cal = settings.calibration.safe()
        val sync = ArrayList<() -> Unit>()
        fun slider(title: String, range: IntRange, get: () -> Int, set: (Int) -> Unit, say: (Int) -> String) =
            slider(sync, title, range, get, { set(it); settings.calibration = cal }, say)
        fun moved(v: Int) = if (v == 0) s(R.string.set_auto) else "%+d dp".format(v)
        c.addView(group(null,
            slider(s(R.string.cal_x), Calibration.X, { cal.x }, { cal = cal.copy(x = it) }, ::moved),
            slider(s(R.string.cal_y), Calibration.Y, { cal.y }, { cal = cal.copy(y = it) }, ::moved),
            slider(s(R.string.cal_camera), Calibration.CAMERA, { cal.camera }, { cal = cal.copy(camera = it) }) { if (it == 0) s(R.string.set_auto) else "$it dp" },
            slider(s(R.string.cal_height), Calibration.HEIGHTS, { cal.height }, { cal = cal.copy(height = it) }) { "$it dp" },
            slider(s(R.string.cal_side), Calibration.SIDES, { cal.side }, { cal = cal.copy(side = it) }) { "$it dp" },
            action(s(R.string.set_reset)) { cal = Calibration(); settings.calibration = cal; sync.forEach { it() }; previewNow() },
        ))
        sync.forEach { it() }
    }

    /** The closed pill's words and pictures beside the status bar's own: the pill shows a symbol and the time while they move. */
    private fun match(c: LinearLayout) {
        var l = settings.look.safe()
        val sync = ArrayList<() -> Unit>()
        fun slider(title: String, range: IntRange, get: () -> Int, set: (Int) -> Unit, say: (Int) -> String) =
            slider(sync, title, range, get, { set(it); settings.look = l }, say)
        fun size(unit: String) = { v: Int -> "%.1f %s".format(v / 2f, unit) }
        fun moved(v: Int) = if (v == 0) "0 dp" else "%+.1f dp".format(v / 2f)
        c.addView(group(null, toggle(s(R.string.set_match), s(R.string.set_match_sub), l.match) { l = l.copy(match = it); settings.look = l; previewNow(); render() }))
        if (!l.match) return
        c.addView(group(s(R.string.set_sec_text),
            slider(s(R.string.look_text), Look.TEXTS, { l.text }, { l = l.copy(text = it) }, size("sp")),
            nav(s(R.string.look_weight), weight(l.weight)) {
                choose(s(R.string.look_weight), null, Look.WEIGHTS, l.weight, ::weight) { l = l.copy(weight = it); settings.look = l; previewNow() }
            },
            slider(s(R.string.look_text_y), Look.OFFSETS, { l.textY }, { l = l.copy(textY = it) }, ::moved),
        ))
        c.addView(group(s(R.string.set_sec_pictures),
            slider(s(R.string.look_icon), Look.ICONS, { l.icon }, { l = l.copy(icon = it) }, size("dp")),
            slider(s(R.string.look_picture), Look.ICONS, { l.picture }, { l = l.copy(picture = it) }, size("dp")),
            slider(s(R.string.look_icon_y), Look.OFFSETS, { l.iconY }, { l = l.copy(iconY = it) }, ::moved),
            slider(s(R.string.look_bars), Look.ICONS, { l.bars }, { l = l.copy(bars = it) }, size("dp")),
        ))
        c.addView(group(s(R.string.set_sec_spacing),
            slider(s(R.string.look_pad), Look.PADS, { l.pad }, { l = l.copy(pad = it) }, size("dp")),
            slider(s(R.string.look_clear), Look.CLEARS, { l.clear }, { l = l.copy(clear = it) }, size("dp")),
            action(s(R.string.set_reset_recommended)) { l = Look(); settings.look = l; previewNow(); render() },
        ))
        sync.forEach { it() }
    }

    private fun shown(c: LinearLayout) {
        c.addView(group(null,
            nav(s(R.string.set_notif_show), name(settings.preview)) {
                choose(s(R.string.set_notif_show), s(R.string.set_notif_note), IslandSettings.Preview.entries, settings.preview, ::name) { settings.preview = it }
            },
            nav(s(R.string.set_msg_buttons)) { open(Page.BUTTONS) },
            nav(s(R.string.set_charge_reminder), percent(settings.chargeLimit)) {
                choose(s(R.string.set_charge_reminder), s(R.string.set_charge_note), listOf(0, 80, 85, 90, 95, 100), settings.chargeLimit, ::percent) { settings.chargeLimit = it }
            },
        ))
        c.addView(group(null, *SHOWN_FEATURES.map { feature(it) }.toTypedArray()))
    }

    private fun buttons(c: LinearLayout) {
        c.addView(group(null, *listOf(Feature.OTP, Feature.LINKS, Feature.PHONES, Feature.TRACKING, Feature.DIRECTIONS).map { feature(it) }.toTypedArray()))
    }

    private fun feature(f: Feature): View {
        val masked = f in settings.current.off
        val need = (if (f == Feature.WEATHER) android.Manifest.permission.ACCESS_COARSE_LOCATION else IslandSources.permission(f))?.takeIf { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        // The profile holds it off: shown, but not a switch that would seem to do nothing.
        return toggle(title(f), if (masked) s(R.string.set_off_in_profile) else if (need != null && settings.on(f)) s(R.string.set_not_allowed) else about(f), settings.on(f)) { on ->
            // Asked only now, when the person turns it on; it stays off unless allowed.
            if (on && need != null) { asking = f; requestPermissions(arrayOf(need), ASK) } else settings.set(f, on)
            if (f in IslandSources.FEATURES) NotificationMirror.instance?.redrawIsland()
        }.apply { if (masked) { isEnabled = false; alpha = 0.5f } }
    }

    private var asking: Feature? = null

    private fun focus(c: LinearLayout) {
        c.addView(note(s(R.string.set_focus_note)))
        // The island shows it: without what that needs there is nothing to start.
        val missing = listOf(Access.LISTENER, Access.OVERLAY).firstOrNull { !it.given(this) }
        c.addView(if (missing != null) needed(missing) else keys(button(s(R.string.set_start), main = true) { NotificationMirror.instance?.pomodoro(true) }, button(s(R.string.set_stop)) { NotificationMirror.instance?.pomodoro(false) }), inset(Ui.EDGE))
    }

    /** Every app with an icon on the home screen: off keeps its notifications off the island. */
    private fun apps(c: LinearLayout) {
        c.addView(note(s(R.string.set_apps_note)))
        apps(c) { all ->
            val list = card().also { c.addView(it, inset(Ui.GAP)) }
            fill(list, all) { app ->
                val own = settings.previewOf(app.info.packageName)
                toggle(app.label, own?.let(::name), settings.allows(app.info.packageName), picture = app.picture) { settings.allow(app.info.packageName, it) }.apply {
                    // Touch and hold: what this app's notifications show, over the choice for all apps.
                    setOnLongClickListener {
                        choose(app.label, null, listOf<IslandSettings.Preview?>(null) + IslandSettings.Preview.entries, own, { it?.let(::name) ?: s(R.string.prev_same) }) {
                            settings.preview(app.info.packageName, it)
                        }
                        true
                    }
                }
            }
        }
    }

    private class Known(val info: ApplicationInfo, val label: String, val picture: Drawable)
    private var known: List<Known>? = null

    /**
     * Every app with an icon on the home screen, by name. Read beside the screen the first time, as a phone full of apps
     * would hold the page still; [then] gets them while the page is open.
     */
    private fun apps(c: LinearLayout, then: (List<Known>) -> Unit) {
        known?.let { return then(it) }
        val wait = note(s(R.string.set_apps_looking)).also(c::addView)
        Thread {
            @Suppress("DEPRECATION")
            val found = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.applicationInfo }
                .distinctBy { it.packageName }.filter { it.packageName != packageName }
                .map { Known(it, packageManager.getApplicationLabel(it).toString(), packageManager.getApplicationIcon(it)) }.sortedBy { it.label.lowercase() }
            runOnUiThread { known = found; if (c.isAttachedToWindow) { c.removeView(wait); then(found) } }
        }.start()
    }

    /** A screenful of rows at once, the rest as the phone finds time; drawn again, all at once, so the page stays where it was scrolled to. */
    private fun fill(list: LinearLayout, apps: List<Known>, row: (Known) -> View) {
        val now = if (list.isAttachedToWindow) 12 else apps.size
        apps.take(now).forEach { list.add(row(it)) }
        if (apps.size > now) list.post { if (list.isAttachedToWindow) fill(list, apps.drop(now), row) }
    }

    /** A full-screen rule of each app's own. Which app went full screen is known only with Usage access. */
    private fun fullscreen(c: LinearLayout) {
        if (!Island.usageAllowed(this)) c.addView(notice(R.drawable.pic_shield, s(R.string.perm_usage), s(R.string.perm_usage_sub), button(s(R.string.ob_allow), main = true) { usageSettings() }), inset(2))
        c.addView(note(s(R.string.set_fs_apps_note)))
        fun row(app: Known): View {
            val own = settings.fullscreenOf(app.info.packageName)
            val same = s(if (app.info.category == ApplicationInfo.CATEGORY_GAME) R.string.fs_game else R.string.fs_same)
            return nav(app.label, own?.let(::name) ?: same, picture = app.picture) {
                choose(app.label, null, listOf<IslandSettings.Fullscreen?>(null) + IslandSettings.Fullscreen.entries, own,
                    { it?.let(::name) ?: same }, { it?.takeIf { f -> f == IslandSettings.Fullscreen.DOT }?.let(::about) }) {
                    settings.setFullscreenOf(app.info.packageName, it); NotificationMirror.instance?.redrawIsland()
                }
            }
        }
        apps(c) { all ->
            val (ruled, others) = all.partition { settings.fullscreenOf(it.info.packageName) != null }
            if (ruled.isNotEmpty()) c.addView(group(s(R.string.set_fs_ruled), *ruled.map(::row).toTypedArray()))
            c.addView(words(s(R.string.set_fs_add), 14f, R.color.grey, 600).heading().apply { setPadding(dp(Ui.EDGE + 2), dp(18), dp(Ui.EDGE), dp(9)) })
            fill(card().also { c.addView(it, inset()) }, others, ::row)
        }
    }

    private fun banners(c: LinearLayout) {
        c.addView(group(null, toggle(title(Feature.BANNERS), s(R.string.set_banners_sub), settings.on(Feature.BANNERS)) { settings.set(Feature.BANNERS, it); applyQuiet() }))
        if (Quiet.allowed(this)) return
        val command = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
        c.addView(note(s(R.string.set_banners_note)))
        c.addView(words(command, Ui.SMALL).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); background = box(R.color.card, 12, R.color.edge); pad(Ui.EDGE, 14) }, inset(Ui.GAP))
        c.addView(keys(button(s(R.string.set_copy), main = true) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", command))
        }), inset(Ui.GAP))
    }

    /** Real notifications of Niro's own: each takes the whole way a notification takes. */
    private fun samples(c: LinearLayout) {
        c.addView(note(s(R.string.set_samples_note)))
        c.addView(group(null, *listOf(R.string.smp_message to ::tryMessage, R.string.smp_code to ::tryCode, R.string.smp_link to ::tryLink,
            R.string.smp_download to ::tryDownload, R.string.smp_timer to ::tryTimer, R.string.smp_route to ::tryRoute,
            R.string.smp_song to ::tryMusic, R.string.smp_order to ::tryOrder).map { (label, run) ->
            nav(s(label)) { go(run) }
        }.toTypedArray()))
    }

    // MARK: Prayer and wellness

    /** Each off until chosen; choosing one asks for what it needs then. A profile may hold one off: said under it. */
    private fun wellness(): View {
        fun held(f: Feature) = if (f in settings.current.off) s(R.string.set_off_in_profile) else null
        fun every(h: Int) = s(when (h) { 0 -> R.string.set_off; 1 -> R.string.every_1; else -> R.string.every_2 })
        fun reminder(f: Feature) = nav(title(f), every(if (settings.chosen(f)) settings.every(f) else 0), held(f)) {
            choose(title(f), s(R.string.reminder_note), listOf(0, 1, 2), if (settings.chosen(f)) settings.every(f) else 0, ::every) {
                if (it > 0) settings.every(f, it)
                settings.set(f, it > 0)
            }
        }
        fun hours(r: IntRange) = listOf(r.first, r.last).joinToString("–") { android.text.format.DateFormat.getTimeFormat(this).format(java.util.GregorianCalendar(2000, 0, 1, it, 0).time) }
        fun goal(n: Int) = if (n == 0) s(R.string.set_off) else java.text.NumberFormat.getIntegerInstance().format(n)
        val stepsAllowed = IslandWellness.healthConnect(this) && checkSelfPermission(HealthPermissions.READ_STEPS) == PackageManager.PERMISSION_GRANTED
        return group(null,
            nav(title(Feature.PRAYER), onOff(settings.chosen(Feature.PRAYER))) { open(Page.PRAYER) },
            reminder(Feature.WATER),
            reminder(Feature.STAND),
            nav(s(R.string.set_waking), hours(settings.wakeFrom..settings.wakeUntil)) {
                choose(s(R.string.set_waking), null, listOf(6..21, 7..22, 8..22, 9..23), settings.wakeFrom..settings.wakeUntil, ::hours) { settings.wake(it.first, it.last) }
            },
            // Hidden where Health Connect is not part of the system (before Android 14): Niro takes no library for it.
            if (!IslandWellness.healthConnect(this)) null else nav(title(Feature.STEPS),
                if (!settings.chosen(Feature.STEPS)) s(R.string.set_off) else if (stepsAllowed) goal(settings.stepsGoal) else s(R.string.set_not_allowed),
                held(Feature.STEPS) ?: s(R.string.steps_sub)) {
                choose(title(Feature.STEPS), s(R.string.steps_note), listOf(0, 5000, 8000, 10_000, 12_000), if (settings.chosen(Feature.STEPS)) settings.stepsGoal else 0, ::goal) {
                    if (it > 0) settings.stepsGoal = it
                    when {
                        it == 0 || stepsAllowed -> settings.set(Feature.STEPS, it > 0)
                        // Refused before: Android asks no more. Health Connect then, whose App permissions allow it (its page for
                        // one app is only for the system; the action is Jetpack's ACTION_HEALTH_CONNECT_SETTINGS, unnamed here).
                        // shortcut: the island reads a grant made there from the next screen-on; tell it on return if that wait matters.
                        settings.chosen(Feature.STEPS) -> runCatching { startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")) }
                        // Health Connect's own screen, for this one kind of data; turned on with its answer.
                        else -> requestPermissions(arrayOf(HealthPermissions.READ_STEPS), ASK_STEPS)
                    }
                }
            },
        )
    }

    private fun prayer(c: LinearLayout) {
        val place = settings.prayerPlace
        val method = settings.prayerMethod
        c.addView(group(null,
            toggle(title(Feature.PRAYER), s(R.string.prayer_sub), settings.chosen(Feature.PRAYER)) {
                settings.set(Feature.PRAYER, it)
                if (it && settings.prayerPlace == null) locate()
            },
            nav(s(R.string.prayer_method), name(method)) {
                choose(s(R.string.prayer_method), null, Prayer.Method.entries, method, ::name) { settings.prayerMethod = it }
            },
            nav(s(R.string.prayer_place), place?.let { "%.2f, %.2f".format(java.util.Locale.ROOT, it.first, it.second) } ?: s(R.string.prayer_place_none)) { placeDialog() },
        ))
        c.addView(note(s(R.string.prayer_place_note)))
        if (place == null) return
        val clock = android.text.format.DateFormat.getTimeFormat(this)
        c.addView(group(s(R.string.prayer_today), *Prayer.day(java.time.LocalDate.now(), place.first, place.second, method).map { (n, at) ->
            row(name(n), null, value(clock.format(java.util.Date(at.toEpochMilli())), R.color.ink))
        }.toTypedArray()))
    }

    /** The phone's last known place, coarse, or one found now; typed by hand when there is none or it is not allowed. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun locate() {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), ASK_PLACE)
        val places = getSystemService(LocationManager::class.java)
        val on = places.getProviders(true)
        val last = on.mapNotNull { runCatching { places.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        // A day old at most: the phone may have travelled since. An older one only when no new one comes.
        if (last != null && System.currentTimeMillis() - last.time < 86_400_000L) return keep(last)
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull { it in on }
            ?: return last?.let(::keep) ?: placeDialog(missing = true)
        places.getCurrentLocation(provider, null, mainExecutor) { found -> if (!isDestroyed) (found ?: last)?.let(::keep) ?: placeDialog(missing = true) }
    }

    /** Kept to two decimals, about a kilometre: prayer times move a minute in some 25 km. */
    private fun keep(place: Location) {
        fun near(v: Double) = Math.round(v * 100) / 100.0
        settings.prayerPlace = near(place.latitude) to near(place.longitude)
        render()
    }

    private fun placeDialog(missing: Boolean = false) {
        val place = settings.prayerPlace
        over(s(R.string.prayer_place), s(if (missing) R.string.prayer_no_location else R.string.prayer_place_note)) { dialog ->
            addView(keys(button(s(R.string.prayer_use_location)) { dialog.dismiss(); locate() }), inset(14))
            fun number(label: Int, value: Double?) = field().apply {
                id = View.generateViewId()
                setText(value?.toString().orEmpty())
                // A point or a comma, whichever the keyboard gives; the number pad all the same.
                keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,-")
                setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED)
                this@over.addView(words(s(label), Ui.SMALL, R.color.grey, 600).also { it.labelFor = id }, inset(14))
                this@over.addView(this, inset(6))
            }
            val lat = number(R.string.prayer_lat, place?.first)
            val lon = number(R.string.prayer_lon, place?.second)
            val wrong = text(Ui.SMALL, R.color.bad, 600).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            addView(wrong, inset(8))
            addView(keys(button(s(R.string.set_save), main = true) {
                fun read(f: EditText) = f.text.toString().trim().replace(',', '.').replace('−', '-').toDoubleOrNull()
                val a = read(lat); val o = read(lon)
                // A wrong number keeps it open, and says what is right.
                if (a == null || o == null || a !in -90.0..90.0 || o !in -180.0..180.0) return@button wrong.setText(R.string.prayer_bad_place)
                settings.prayerPlace = a to o
                dialog.dismiss(); render()
            }, button(s(R.string.set_cancel)) { dialog.cancel() }), inset(Ui.EDGE))
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        val granted = results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }
        // A feature's switch turned on: on only once allowed.
        if (code == ASK) asking?.also { asking = null }?.let { f -> if (granted) { settings.set(f, true); NotificationMirror.instance?.redrawIsland() } else permissions.firstOrNull()?.let { denied(title(f), it) } }
        if (code == ASK_PLACE) { if (granted) locate() else placeDialog() }
        // On either way (an empty answer is a cancelled request): read from now, or the row says "Not allowed" and nothing is read.
        if (code == ASK_STEPS && results.isNotEmpty()) {
            settings.set(Feature.STEPS, true)
            if (!granted) Toast.makeText(this, R.string.steps_denied, Toast.LENGTH_LONG).show()
        }
        render()
    }

    // HyperOS stops apps it thinks idle; the island lives in Niro's notification access, so it goes with them.
    private fun stops(c: LinearLayout) {
        c.addView(note(s(R.string.set_stops_note)))
        c.addView(group(null,
            nav(s(R.string.set_app_info)) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) },
            nav(s(R.string.set_guide)) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://ramiejleh.github.io/Nearside/guides/#background"))) },
        ))
    }

    private fun access(c: LinearLayout) {
        fun allowed(on: Boolean) = s(if (on) R.string.set_allowed else R.string.set_not_allowed)
        c.addView(group(null,
            *Access.entries.filter { it.there }.map { what -> nav(s(what.label), allowed(what.given(this)), s(what.why)) { allow(what) } }.toTypedArray(),
            // Android has no way to read it, so it is not said to be on or off.
            if (Autostart.applies(Build.MANUFACTURER)) nav(s(R.string.autostart_title), s(R.string.autostart_look), s(R.string.autostart_why)) { autostart() } else null,
        ))
        c.addView(group(s(R.string.access_more),
            nav(s(R.string.set_over), onOff(IslandOnTop.instance != null), s(R.string.set_over_sub)) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            nav(s(R.string.set_banners), allowed(Quiet.allowed(this)), s(R.string.perm_banners_sub)) { open(Page.BANNERS) },
            nav(s(R.string.perm_usage), allowed(Island.usageAllowed(this)), s(R.string.perm_usage_sub)) { usageSettings() },
        ))
    }

    // MARK: First run

    private var step: Int
        get() = ui.getInt(STEP, 0)
        set(value) = ui.edit().putInt(STEP, value).apply()

    /** Five short steps, once: what it is, the two permissions (each can wait), the camera's place, what to show. */
    private fun welcome(c: LinearLayout) {
        val last = 4
        c.addView(line().apply {
            minimumHeight = dp(56); setPadding(dp(Ui.EDGE), 0, dp(4), 0)
            addView(words(s(R.string.ob_step, step + 1, last + 1), 14f, R.color.grey, 600), rest())
            addView(words(s(R.string.ob_skip), 14f, R.color.link, 700).apply { gravity = Gravity.CENTER; minHeight = dp(48); pad(12, 8); taps(corner = 24) { finishWelcome() } })
        })
        c.addView(line().apply { for (i in 0..last) addView(View(context).apply { background = box(if (i <= step) R.color.accent else R.color.edge, 2) }, LinearLayout.LayoutParams(0, dp(4), 1f).apply { if (i > 0) marginStart = dp(6) }) }, inset())
        val (title, body) = when (step) {
            0 -> R.string.ob1_title to R.string.ob1_body
            1 -> R.string.ob2_title to R.string.ob2_body
            2 -> R.string.ob3_title to R.string.ob3_body
            3 -> R.string.set_place to R.string.ob4_body
            else -> R.string.ob5_title to R.string.ob5_body
        }
        stack.last().view.accessibilityPaneTitle = s(title)
        if (step == 1 || step == 2) c.addView(picture(if (step == 1) Access.OVERLAY.picture else Access.LISTENER.picture), square(128).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(36) })
        c.addView(words(s(title), 26f, weight = 800).heading(), inset(24))
        c.addView(words(s(body), 15f, R.color.ink_2).apply { setLineSpacing(0f, 1.12f) }, inset(8))
        val next = button(s(if (step == last) R.string.ob_done else R.string.ob_next), main = step == 0 || step >= 3) {
            if (step == last) finishWelcome() else { step++; render(); stack.last().scroll.scrollTo(0, 0) }
        }
        fun granted(on: Boolean, what: Access) = if (!on) button(s(R.string.ob_allow), main = true) { allow(what) } else {
            c.addView(line().apply { addView(glyph(R.drawable.ph_check_circle, R.color.good), square(20)); addView(words(s(R.string.set_allowed), weight = 600), rest().apply { marginStart = dp(8) }) }, inset(18))
            next.main(true); null
        }
        val first = when (step) {
            0 -> { c.addView(placeCard(), inset(20)); button(s(R.string.ob_show)) { sample("music") } }
            1 -> granted(Settings.canDrawOverlays(this), Access.OVERLAY)
            2 -> granted(NotificationMirror.instance != null, Access.LISTENER)
            3 -> { placeGroup(c); null }
            else -> { c.addView(group(null, *SHOWN_FEATURES.map { feature(it) }.toTypedArray())); null }
        }
        // What to do first is the filled one; on the first page that is to go on.
        stack.last().foot.apply { removeAllViews(); addView(capped(if (step == 0) keys(next, first) else if (first == null) keys(next) else keys(first, next)).apply { pad(Ui.EDGE, 8) }) }
    }

    private fun finishWelcome() {
        ui.edit().putBoolean(DONE, true).apply()
        stack.clear(); root.removeAllViews(); put(Page.MAIN)
        render()
    }

    // MARK: Pieces

    private fun tick(view: View) { if (settings.haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }

    /** [sheet], with the page drawn again for what was chosen. */
    private fun <T> choose(title: String, note: String?, options: List<T>, now: T, name: (T) -> String, about: (T) -> String? = { null }, pick: (T) -> Unit) {
        sheet(title, note, options, now, name, about) { pick(it); render() }
    }

    /** What the person has to do before the island works. */
    private fun needed(what: Access) = notice(what.picture, s(what.label), s(what.why), button(s(R.string.ob_allow), main = true) { allow(what) }.apply { contentDescription = "$text. ${s(what.label)}" })

    /** A labelled slider with a step either side and its value in words; [sync] puts it back to the saved value. */
    private fun slider(sync: MutableList<() -> Unit>, title: String, range: IntRange, get: () -> Int, set: (Int) -> Unit, say: (Int) -> String): View {
        val value = value("")
        val bar = SeekBar(this).apply {
            max = range.last - range.first
            contentDescription = title
            progressDrawable = LayerDrawable(arrayOf(box(R.color.edge, 2), ClipDrawable(box(R.color.accent, 2), Gravity.START, ClipDrawable.HORIZONTAL))).apply {
                setId(0, android.R.id.background); setId(1, android.R.id.progress)
                for (i in 0..1) { setLayerHeight(i, dp(4)); setLayerGravity(i, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL) }
            }
            thumb = box(R.color.main, 11).apply { setSize(dp(22), dp(22)); setStroke(dp(3), getColor(R.color.card)) }
            splitTrack = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, p: Int, user: Boolean) {
                    value.text = say(range.first + p)
                    view.stateDescription = value.text
                    if (!user) return
                    set(range.first + p); tick(view); previewNow(120)
                }
                override fun onStartTrackingTouch(view: SeekBar) = Unit
                override fun onStopTrackingTouch(view: SeekBar) = Unit
            })
        }
        fun step(by: Int) = { v: View ->
            val to = (get() + by).coerceIn(range)
            set(to); bar.progress = to - range.first; value.text = say(to); tick(v); previewNow()
        }
        sync += { bar.progress = get() - range.first; value.text = say(get()) }
        fun stepper(sign: Int, by: Int, words: Int) = glyph(sign, R.color.link).apply {
            background = within(box(R.color.soft, 18), 6, 6); pad(17, 17); taps(s(words, title), 24, go = step(by))
        }
        return column().apply {
            setPadding(dp(Ui.EDGE), dp(14), dp(Ui.EDGE), dp(6))
            addView(line().apply { addView(words(title, Ui.NAME, weight = 600), rest()); addView(value) })
            addView(line().apply {
                addView(stepper(R.drawable.ph_minus, -1, R.string.set_less), square(48))
                addView(bar, LinearLayout.LayoutParams(0, dp(48), 1f))
                addView(stepper(R.drawable.ph_plus, 1, R.string.set_more), square(48))
            }, wide().apply { marginStart = -dp(6); marginEnd = -dp(6) }) // what is seen of the keys lies under the words' edges
        }
    }

    /** The top of a phone on a pale card: its sides go down out of it, and its screen is light enough to see the black pill on it. */
    private class PhoneTop(private val context: Context) : Drawable() {
        private val dp = context.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
            fun round(inset: Float, top: Float, r: Float, foot: Float, color: Int) {
                paint.color = context.getColor(color); canvas.drawRoundRect(inset, top, w - inset, foot, r, r, paint)
            }
            round(0f, 0f, 16 * dp, h, R.color.tint_sky)
            canvas.save(); canvas.clipRect(0f, 0f, w, h)
            round(16 * dp, 14 * dp, 36 * dp, h * 2, R.color.ink); round(20 * dp, 18 * dp, 32 * dp, h * 2, R.color.phone)
            canvas.restore()
        }
        override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, 16 * dp)
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** A row that does one thing. */
    private fun action(title: String, run: () -> Unit) = row(title).taps { run() }

    private fun calm(on: Boolean) = s(if (on) R.string.set_calm else R.string.set_full)
    private fun onOff(on: Boolean) = s(if (on) R.string.set_on else R.string.set_off)
    private fun percent(v: Int) = if (v == 0) s(R.string.set_off) else "$v%"
    private fun weight(w: Int) = s(when (w) { 400 -> R.string.w_regular; 600 -> R.string.w_semibold; 700 -> R.string.w_bold; else -> R.string.w_medium })
    private fun name(p: IslandSettings.Preview) = s(when (p) { IslandSettings.Preview.FULL -> R.string.prev_full; IslandSettings.Preview.SENDER -> R.string.prev_sender; IslandSettings.Preview.APP -> R.string.prev_app })
    private fun name(f: IslandSettings.Fullscreen) = s(when (f) {
        IslandSettings.Fullscreen.URGENT -> R.string.fs_urgent; IslandSettings.Fullscreen.HIDE -> R.string.fs_hide
        IslandSettings.Fullscreen.SHOW -> R.string.fs_show; IslandSettings.Fullscreen.DOT -> R.string.fs_dot
    })
    private fun about(f: IslandSettings.Fullscreen) = when (f) {
        IslandSettings.Fullscreen.DOT -> s(R.string.fs_dot_sub)
        IslandSettings.Fullscreen.SHOW -> s(R.string.fs_show_sub)
        else -> null
    }

    private fun title(p: Profile) = s(when (p) {
        Profile.DEFAULT -> R.string.prof_default; Profile.WORK -> R.string.prof_work; Profile.GAMING -> R.string.prof_gaming
        Profile.DRIVING -> R.string.prof_driving; Profile.SLEEP -> R.string.prof_sleep; Profile.PRIVACY -> R.string.prof_privacy; Profile.BATTERY -> R.string.prof_battery
    })

    private fun about(p: Profile): String = s(when (p) {
        Profile.DEFAULT -> R.string.prof_default_sub; Profile.WORK -> R.string.prof_work_sub; Profile.GAMING -> R.string.prof_gaming_sub
        Profile.DRIVING -> R.string.prof_driving_sub; Profile.SLEEP -> R.string.prof_sleep_sub; Profile.PRIVACY -> R.string.prof_privacy_sub; Profile.BATTERY -> R.string.prof_battery_sub
    })

    private fun title(f: Feature) = s(when (f) {
        Feature.ALERTS -> R.string.feat_alerts; Feature.CALLS -> R.string.feat_calls; Feature.MUSIC -> R.string.feat_music
        Feature.PROGRESS -> R.string.feat_progress; Feature.TIMERS -> R.string.feat_timers; Feature.NAVIGATION -> R.string.feat_navigation
        Feature.CHARGING -> R.string.feat_charging; Feature.DEVICES -> R.string.feat_devices; Feature.TORCH -> R.string.feat_torch
        Feature.DELIVERY -> R.string.feat_delivery; Feature.PROMOS -> R.string.feat_promos; Feature.OTP -> R.string.feat_otp
        Feature.LINKS -> R.string.feat_links; Feature.PHONES -> R.string.feat_phones; Feature.TRACKING -> R.string.feat_tracking
        Feature.DIRECTIONS -> R.string.feat_directions; Feature.BANNERS -> R.string.feat_banners
        Feature.WEATHER -> R.string.feat_weather
        Feature.SPEED -> R.string.feat_speed; Feature.VOLUME -> R.string.feat_volume; Feature.SCREENSHOT -> R.string.feat_screenshot
        Feature.CALENDAR -> R.string.feat_calendar
        Feature.PRAYER -> R.string.feat_prayer; Feature.WATER -> R.string.feat_water; Feature.STAND -> R.string.feat_stand; Feature.STEPS -> R.string.feat_steps
    })

    private fun name(m: Prayer.Method) = s(when (m) { Prayer.Method.KEMENAG -> R.string.method_kemenag; Prayer.Method.MWL -> R.string.method_mwl; Prayer.Method.UMM_AL_QURA -> R.string.method_umm })

    private fun name(n: Prayer.Name) = s(when (n) {
        Prayer.Name.FAJR -> R.string.prayer_fajr; Prayer.Name.DHUHR -> R.string.prayer_dhuhr; Prayer.Name.ASR -> R.string.prayer_asr
        Prayer.Name.MAGHRIB -> R.string.prayer_maghrib; Prayer.Name.ISHA -> R.string.prayer_isha
    })

    /** A short line only where the name does not say enough. */
    private fun about(f: Feature): String? = when (f) {
        Feature.DEVICES -> s(R.string.feat_devices_sub)
        Feature.CHARGING -> s(R.string.feat_charging_sub)
        Feature.WEATHER -> s(R.string.feat_weather_sub)
        Feature.SPEED -> s(R.string.feat_speed_sub)
        Feature.VOLUME -> s(R.string.feat_volume_sub)
        Feature.SCREENSHOT -> s(R.string.feat_screenshot_sub)
        Feature.CALENDAR -> s(R.string.feat_calendar_sub)
        else -> null
    }

    private fun usageSettings() = runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }

    private fun redraw() { NotificationMirror.instance?.redrawIsland(); applyQuiet() }

    /** The phone's own banner and icons follow the switches at once (only while the island is up). */
    private fun applyQuiet() = Quiet.apply(this, NotificationMirror.instance != null && Island.mode(this) != Island.Mode.OFF)

    private val previewing = Runnable { NotificationMirror.instance?.previewIsland() }

    /** Shows the island as set now; while a finger drags, at most every 120 ms. */
    private fun previewNow(delay: Long = 0) { handler.removeCallbacks(previewing); handler.postDelayed(previewing, delay) }

    // MARK: Samples

    private fun go(sample: () -> Unit) {
        moveTaskToBack(true)
        handler.postDelayed(sample, 900)
    }

    /** [loud]: a message's importance, the one a phone draws a banner for, so the sample shows what a real one does. */
    private fun builder(title: String, text: String, loud: Boolean = false): Notification.Builder {
        val channel = if (loud) TRY_LOUD else TRY
        manager.createNotificationChannel(NotificationChannel(channel, if (loud) "Island samples (messages)" else "Island samples",
            if (loud) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null); enableVibration(false) })
        return Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, IslandSettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    }

    private fun show(id: Int, notification: Notification, seconds: Long) {
        manager.notify(id, notification)
        handler.postDelayed({ manager.cancel(id) }, seconds * 1000)
    }

    private fun message(text: String) = builder("Alex", text, loud = true).setCategory(Notification.CATEGORY_MESSAGE).addAction(
        Notification.Action.Builder(null, "Reply", PendingIntent.getBroadcast(this, 0, Intent(REPLY).setPackage(packageName),
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0) or PendingIntent.FLAG_UPDATE_CURRENT))
            .addRemoteInput(RemoteInput.Builder("text").setLabel("Reply").build()).build()).build()

    private fun tryMessage() = show(TRY_ID, message("Are we still on for lunch?"), 60)

    /** Takes the reply to the sample message, as a chat app takes one: it goes nowhere but back into the notification. */
    private val replies = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence("text")?.let { manager.notify(TRY_ID, message("You: $it")) }
        }
    }

    private var sample: MediaSession? = null

    /** A song that is not there: a player with buttons and a bar that work, and no sound. */
    private fun tryMusic() {
        sample?.release()
        val session = MediaSession(this, "Niro sample").also { sample = it }
        fun state(playing: Boolean, at: Long) = session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, at, if (playing) 1f else 0f).build())
        fun now() = session.controller.playbackState?.let {
            it.position + if (it.state == PlaybackState.STATE_PLAYING) SystemClock.elapsedRealtime() - it.lastPositionUpdateTime else 0 } ?: 0
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = state(true, now())
            override fun onPause() = state(false, now())
            override fun onSeekTo(to: Long) = state(session.controller.playbackState?.state == PlaybackState.STATE_PLAYING, to)
        })
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Sample song")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Niro").putLong(MediaMetadata.METADATA_KEY_DURATION, 221_000).build())
        state(true, 70_000)
        session.isActive = true
        handler.postDelayed({ session.release() }, 90_000)
    }

    override fun onDestroy() {
        unregisterReceiver(replies)
        sample?.release()
        super.onDestroy()
    }

    private fun tryCode() = show(TRY_ID + 1, builder("Your bank", "Your verification code is 482913. Do not share it.", loud = true).build(), 20)

    private fun tryLink() = show(TRY_ID + 2, builder("Alex", "The menu is at https://example.com/menu, call +1 202 555 0143", loud = true).build(), 20)

    private fun tryTimer() = show(TRY_ID + 3, builder("Timer", "").setOngoing(true).setUsesChronometer(true).setChronometerCountDown(true)
        .setShowWhen(true).setWhen(System.currentTimeMillis() + 90_000).build(), 60)

    private fun tryRoute() = show(TRY_ID + 4, builder("200 m · Turn left onto Main Street", "12 min · 4.2 km").setCategory(Notification.CATEGORY_NAVIGATION)
        .setOngoing(true).setSubText("Arrive 12:45").setProgress(100, 30, false).build(), 30)

    /** An order that moves through its stages, as a delivery app's notification would say them. Niro's own sample: no delivery app is involved. */
    private fun tryOrder() {
        val says = listOf("Finding a driver for your order", "Your driver is heading to the restaurant", "Your order is being prepared",
            "Your order is on the way", "Your driver has arrived", "Order delivered")
        fun step(i: Int) {
            manager.notify(TRY_ID + 6, builder("Sample order", says[i]).setOngoing(i < says.lastIndex)
                .addExtras(Bundle().apply { putBoolean(Island.DEMO_ORDER, true) }).build())
            if (i < says.lastIndex) handler.postDelayed({ step(i + 1) }, 3000) else handler.postDelayed({ manager.cancel(TRY_ID + 6) }, 10_000)
        }
        step(0)
    }

    /** A download that fills in steps, then says it is done. */
    private fun tryDownload() {
        fun step(percent: Int) {
            val done = percent >= 100
            val sample = builder(if (done) "Download complete" else "Downloading sample.zip", if (done) "Complete" else "$percent%").setOngoing(!done)
                .apply { if (!done) setProgress(100, percent, false) }.build()
            manager.notify(TRY_ID + 5, sample)
            if (!done) handler.postDelayed({ step(percent + 10) }, 700) else handler.postDelayed({ manager.cancel(TRY_ID + 5) }, 15_000)
        }
        step(0)
    }

    companion object {
        /** Opened on one page alone: the name of it, as in Home's own list (PcScreen.Do). */
        const val PAGE = "page"
        private const val TRY = "island-samples"
        private const val TRY_LOUD = "island-samples-loud"
        private const val TRY_ID = 7500
        private const val REPLY = "dev.niro.phone.SAMPLE_REPLY"
        private const val DONE = "welcome-done"
        private const val STEP = "welcome-step"
        private const val PAGES = "pages"
        private const val ASK = 7
        private const val ASK_PLACE = 1
        private const val ASK_STEPS = 2
        private val SHOWN_FEATURES = listOf(Feature.ALERTS, Feature.CALLS, Feature.MUSIC, Feature.PROGRESS, Feature.TIMERS, Feature.NAVIGATION,
            Feature.DELIVERY, Feature.PROMOS, Feature.DEVICES, Feature.CHARGING, Feature.TORCH, Feature.SPEED, Feature.VOLUME, Feature.SCREENSHOT, Feature.CALENDAR, Feature.WEATHER)
    }
}
