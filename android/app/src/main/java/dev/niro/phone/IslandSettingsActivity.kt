// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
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
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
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
import android.view.Window
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.niro.phone.bridge.Calibration
import dev.niro.phone.bridge.IslandSettings
import dev.niro.phone.bridge.IslandSettings.Feature
import dev.niro.phone.bridge.Look
import dev.niro.phone.bridge.Prayer
import dev.niro.phone.bridge.Profile
import dev.niro.phone.bridge.Quiet

/**
 * The island's settings: one list of groups, a page for each thing too big for a row, short choices in a sheet
 * from the bottom, and a strip of samples drawn by the real island at the real status bar. The first time it
 * opens it walks through the permissions and the camera's place, once.
 */
class IslandSettingsActivity : NiroScreen() {
    private val settings by lazy { IslandSettings(this) }
    private val ui by lazy { getSharedPreferences("island-settings-ui", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val t get() = if (dark) IslandTokens.DARK else IslandTokens.LIGHT
    // The token's red is made for dark; on the light page its words need a deeper one to be read (4.5:1).
    private val accent get() = if (dark) IslandTokens.ACCENT else Brand.BRICK_DEEP
    private val caution get() = if (dark) IslandTokens.WARNING else 0xFF8A5200.toInt()

    private enum class Page { MAIN, PLACE, MATCH, SHOWN, BUTTONS, FOCUS, APPS, BANNERS, SAMPLES, STOPS, PERMISSIONS, WELCOME, FULLSCREEN, PRAYER, LOOK, BEHAVIOR, WELLNESS, SYSTEM }
    private val stack = ArrayDeque<Page>()
    /** Where each page under the top one was scrolled to, so back returns to the same row. */
    private val scrolls = ArrayDeque<Int>()
    private lateinit var scroll: ScrollView
    private lateinit var holder: FrameLayout
    private var openSample = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Opaque, no frosted glass: the settings are a plain native list, and the screen behind stops drawing.
        setTranslucent(false)
        actionBar?.hide()
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.setBackgroundDrawable(ColorDrawable(t.background))
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(replies, IntentFilter(REPLY), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(replies, IntentFilter(REPLY))
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        holder = FrameLayout(this)
        scroll = page(holder).apply { setBackgroundColor(t.background) }
        setContentView(scroll)
        // A theme, language or rotation change makes the screen again: it opens on the same page.
        val pages = savedInstanceState?.getStringArray(PAGES)?.mapNotNull { name -> Page.entries.firstOrNull { it.name == name } }
        if (pages.isNullOrEmpty()) stack.addLast(if (ui.getBoolean(DONE, false)) Page.MAIN else Page.WELCOME)
        else { stack.addAll(pages); repeat(pages.size - 1) { scrolls.addLast(0) } }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putStringArray(PAGES, stack.map { it.name }.toTypedArray())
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
        val top = stack.lastOrNull()
        if (top == Page.WELCOME && step > 0) { step--; return render(0) }
        if (stack.size > 1) { stack.removeLast(); render(scrolls.removeLastOrNull() ?: 0) } else finish()
    }

    private fun open(page: Page) { scrolls.addLast(scroll.scrollY); stack.addLast(page); render(0) }

    private fun render(y: Int = scroll.scrollY) {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(32)) }
        when (stack.last()) {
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
            Page.PERMISSIONS -> permissions(column)
            Page.WELCOME -> welcome(column)
            Page.FULLSCREEN -> fullscreen(column)
            Page.PRAYER -> prayer(column)
            Page.LOOK -> look(column)
            Page.BEHAVIOR -> behavior(column)
            Page.WELLNESS -> { column.addView(bar(s(R.string.set_sec_wellness))); column.addView(wellness()) }
            Page.SYSTEM -> system(column)
        }
        holder.removeAllViews()
        holder.addView(column)
        scroll.post { scroll.scrollTo(0, y) }
    }

    // MARK: Main

    private fun main(c: LinearLayout) {
        c.addView(bar(s(R.string.set_title), root = true))
        c.addView(label(28f, t.text, medium = true).apply { text = s(R.string.set_title) })
        // Opened by Health Connect's "privacy policy" link: what Niro does with the steps, first.
        if (intent.action == Intent.ACTION_VIEW_PERMISSION_USAGE) c.addView(note(s(R.string.steps_privacy)))
        val listening = NotificationMirror.instance != null
        if (!listening || !Settings.canDrawOverlays(this)) c.addView(group(null,
            if (listening) null else warning(s(R.string.set_need_listener)) { listenerSettings() },
            if (Settings.canDrawOverlays(this)) null else warning(s(R.string.set_need_overlay)) { overlaySettings() },
        ))
        c.addView(placeCard(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        c.addView(previewStrip())

        c.addView(group(null,
            toggle(null, s(R.string.set_always), s(R.string.set_always_sub), settings.always) { settings.always = it; redraw() },
            toggle(null, s(R.string.set_hide_codes), s(R.string.set_hide_codes_sub), settings.hideCode) { settings.hideCode = it; redraw() },
            toggle(null, s(R.string.set_nights), s(R.string.set_nights_sub), settings.quietNights) { settings.quietNights = it; redraw() },
        ))
        val apps = settings.excluded.size
        val computer = dev.niro.phone.direct.DirectServer.hasComputers
        c.addView(group(null,
            nav(null, s(R.string.set_apps), sub = if (apps == 0) s(R.string.set_apps_all) else getString(R.string.set_apps_off, apps)) { open(Page.APPS) },
            row(null, s(R.string.set_computer), s(if (computer) R.string.set_computer_on else R.string.set_computer_off), View(this).apply {
                background = rounded(if (computer) IslandTokens.SUCCESS else t.text2, 99); layoutParams = LinearLayout.LayoutParams(dp(8), dp(8))
            }),
            row(null, s(R.string.set_movement), s(if (settings.calm) R.string.set_calm_sub else R.string.set_full_sub),
                segment(listOf(false to s(R.string.set_full), true to s(R.string.set_calm)), settings.calm) { settings.calm = it; redraw(); render() }),
        ))
        c.addView(group(null,
            nav(R.drawable.ic_set_bell, s(R.string.set_shown), getString(R.string.set_count, SHOWN_FEATURES.count { settings.on(it) }, SHOWN_FEATURES.size)) { open(Page.SHOWN) },
            nav(R.drawable.ic_set_look, s(R.string.set_sec_appearance)) { open(Page.LOOK) },
            nav(R.drawable.ic_set_fullscreen, s(R.string.set_sec_behavior), title(settings.profile)) { open(Page.BEHAVIOR) },
            nav(R.drawable.ic_island_water, s(R.string.set_sec_wellness)) { open(Page.WELLNESS) },
            nav(R.drawable.ic_set_play, s(R.string.set_samples)) { open(Page.SAMPLES) },
            nav(R.drawable.ic_set_help, s(R.string.set_sec_system)) { open(Page.SYSTEM) },
        ))
    }

    private fun look(c: LinearLayout) {
        c.addView(bar(s(R.string.set_sec_appearance)))
        c.addView(group(null,
            nav(R.drawable.ic_set_place, s(R.string.set_place)) { open(Page.PLACE) },
            nav(R.drawable.ic_set_text, s(R.string.set_matching), onOff(settings.look.match)) { open(Page.MATCH) },
        ))
        c.addView(group(null,
            if (HyperIsland.supported()) toggle(R.drawable.ic_set_island, s(R.string.set_own), s(R.string.set_own_sub), settings.system) { settings.system = it; redraw() } else null,
            toggle(R.drawable.ic_set_below, s(R.string.set_below), null, settings.below) { settings.below = it; redraw() },
            nav(R.drawable.ic_set_layers, s(R.string.set_over), onOff(IslandOnTop.instance != null), s(R.string.set_over_sub)) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            toggle(R.drawable.ic_set_haptics, s(R.string.set_haptics), null, settings.haptics) { settings.haptics = it },
        ))
    }

    private fun behavior(c: LinearLayout) {
        c.addView(bar(s(R.string.set_sec_behavior)))
        c.addView(group(null,
            nav(R.drawable.ic_set_profile, s(R.string.set_profile), title(settings.profile)) {
                sheet(s(R.string.set_profile), null, Profile.entries, settings.profile, ::title, ::about) { settings.profile = it; redraw() }
            },
            nav(R.drawable.ic_island_focus, s(R.string.set_focus)) { open(Page.FOCUS) },
        ))
        c.addView(group(null,
            nav(R.drawable.ic_set_fullscreen, s(R.string.set_fullscreen), name(settings.fullscreen)) {
                sheet(s(R.string.set_fullscreen), s(R.string.set_fullscreen_note), IslandSettings.Fullscreen.entries, settings.fullscreen, ::name, ::about) {
                    settings.fullscreen = it; NotificationMirror.instance?.redrawIsland()
                }
            },
            nav(R.drawable.ic_set_apps, s(R.string.set_fs_apps), when {
                !Island.usageAllowed(this) -> s(R.string.set_not_allowed)
                settings.fullscreenApps().isEmpty() -> s(R.string.fs_same)
                else -> getString(R.string.set_fs_apps_count, settings.fullscreenApps().size)
            }) { open(Page.FULLSCREEN) },
            toggle(R.drawable.ic_island_camera, s(R.string.set_cameras), null, settings.hideForCamera) { settings.hideForCamera = it; NotificationMirror.instance?.redrawIsland() },
            toggle(R.drawable.ic_set_rotate, s(R.string.set_sideways), null, settings.hideLandscape) { settings.hideLandscape = it; NotificationMirror.instance?.redrawIsland() },
            nav(R.drawable.ic_set_banner, s(R.string.set_banners), if (Quiet.allowed(this)) onOff(settings.on(Feature.BANNERS)) else s(R.string.set_not_allowed)) { open(Page.BANNERS) },
        ))
    }

    private fun system(c: LinearLayout) {
        c.addView(bar(s(R.string.set_sec_system)))
        val mode = Island.mode(this)
        val stopped = NotificationMirror.instance == null
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
        c.addView(group(null,
            info(R.drawable.ic_set_island, s(R.string.set_status), if (stopped) s(R.string.set_status_stopped) else name(mode), warn = stopped || mode == Island.Mode.OFF),
            nav(R.drawable.ic_set_help, s(R.string.set_stops)) { open(Page.STOPS) },
            nav(R.drawable.ic_set_shield, s(R.string.set_permissions)) { open(Page.PERMISSIONS) },
            info(R.drawable.ic_set_info, s(R.string.set_version), version),
        ))
    }

    private fun name(mode: Island.Mode) = s(when (mode) { Island.Mode.NATIVE -> R.string.set_mode_native; Island.Mode.OVERLAY -> R.string.set_mode_overlay; else -> R.string.set_mode_off })

    /**
     * The pill on a picture, as big as it is on the screen: a finger moves it to the sides, and the real one follows
     * when it is let go. A tap opens the page with the exact steps (also the way there for a screen reader).
     */
    private fun placeCard(): View {
        val cal = settings.calibration.safe()
        val own = Island.mode(this) != Island.Mode.OVERLAY
        val dot = { color: Int -> View(this).apply { background = rounded(color, 99) } }
        val pill = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(IslandTokens.ISLAND, 99)
            addView(FrameLayout(context).apply {
                addView(icon(R.drawable.ic_island_timer, IslandTokens.ISLAND).apply {
                    background = rounded(IslandTokens.ACCENT, 99); setPadding(dp(4), dp(4), dp(4), dp(4))
                }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(maxOf(cal.side, 44)), -1))
            addView(dot(0xFF1A1A1E.toInt()), LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginStart = dp(8); marginEnd = dp(8) })
            addView(label(13f, IslandTokens.TEXT, medium = true).apply { text = "18:42"; setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f); gravity = Gravity.CENTER; fontFeatureSettings = "tnum" }, LinearLayout.LayoutParams(dp(maxOf(cal.side, 44)), -1))
        }
        val density = resources.displayMetrics.density
        if (!own) pill.translationX = cal.x * density
        return FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF2B6F78.toInt(), 0xFFB9824A.toInt(), Brand.BRICK_DEEP)).apply { cornerRadius = dp(IslandTokens.RADIUS_GROUP).toFloat() }
            clipToOutline = true; minimumHeight = dp(96)
            addView(pill, FrameLayout.LayoutParams(-2, dp(cal.height), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(14) })
            addView(label(13f, Color.WHITE).apply { text = if (own) name(Island.mode(context)) else "‹   ${s(R.string.set_drag)}   ›" },
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(18 + cal.height); bottomMargin = dp(12) })
            contentDescription = s(R.string.set_place)
            isClickable = true; isFocusable = true
            setOnClickListener { open(Page.PLACE) }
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

    /** Two or three short choices beside each other, the chosen one filled. */
    private fun <T> segment(options: List<Pair<T, String>>, now: T, pick: (T) -> Unit) = LinearLayout(this).apply {
        background = rounded(t.elevated.let { if (dark) it else t.background }, 99)
        setPadding(dp(2), dp(2), dp(2), dp(2))
        options.forEach { (value, name) ->
            val on = value == now
            addView(label(13f, if (on) t.background else t.text, medium = on).apply {
                text = name; gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); minHeight = dp(36)
                background = if (on) rounded(t.text, 99) else press(99)
                isClickable = true; isFocusable = true; isSelected = on
                setOnClickListener { if (!on) pick(value) }
            })
        }
    }

    /** The samples: each is drawn by the real island at the top of the screen, said to be a sample. */
    private fun previewStrip(): View {
        val chips = LinearLayout(this).apply { setPadding(0, dp(4), 0, dp(4)) }
        listOf("idle" to R.string.chip_idle, "music" to R.string.chip_music, "charging" to R.string.chip_charging, "call" to R.string.chip_call,
            "message" to R.string.chip_message, "timer" to R.string.chip_timer, "route" to R.string.chip_route, "delivery" to R.string.chip_delivery,
            "download" to R.string.chip_download, "bluetooth" to R.string.chip_bluetooth, "multi" to R.string.chip_multi).forEach { (kind, label) ->
            chips.addView(chip(s(label), false) { sample(kind) }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        val open = chip(s(R.string.chip_open), openSample) {}
        open.setOnClickListener { openSample = !openSample; dressChip(open, openSample) }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(open, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            addView(View(context).apply { setBackgroundColor(t.divider) }, LinearLayout.LayoutParams(dp(1), dp(24)).apply { marginEnd = dp(8) })
            // "Open" stays in reach while the samples scroll beside it.
            addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(section(s(R.string.set_sec_preview)))
            addView(row)
            addView(label(13f, t.text2).apply { text = s(R.string.set_preview_note); setPadding(dp(16), dp(8), dp(16), 0) })
        }
    }

    private fun sample(kind: String) {
        val mirror = NotificationMirror.instance ?: return Toast.makeText(this, R.string.set_need_listener, Toast.LENGTH_SHORT).show()
        mirror.sampleIsland(kind, openSample)
    }

    // MARK: Pages

    /** Sliders and steps for where the pill sits and how big it is; the island itself is the preview while they move. */
    private fun place(c: LinearLayout) {
        c.addView(bar(s(R.string.set_place)))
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
        c.addView(bar(s(R.string.set_matching)))
        var l = settings.look.safe()
        val sync = ArrayList<() -> Unit>()
        fun slider(title: String, range: IntRange, get: () -> Int, set: (Int) -> Unit, say: (Int) -> String) =
            slider(sync, title, range, get, { set(it); settings.look = l }, say)
        fun size(unit: String) = { v: Int -> "%.1f %s".format(v / 2f, unit) }
        fun moved(v: Int) = if (v == 0) "0 dp" else "%+.1f dp".format(v / 2f)
        c.addView(group(null, toggle(null, s(R.string.set_match), s(R.string.set_match_sub), l.match) { l = l.copy(match = it); settings.look = l; previewNow(); render() }))
        if (!l.match) return
        c.addView(group(s(R.string.set_sec_text),
            slider(s(R.string.look_text), Look.TEXTS, { l.text }, { l = l.copy(text = it) }, size("sp")),
            nav(null, s(R.string.look_weight), weight(l.weight)) {
                sheet(s(R.string.look_weight), null, Look.WEIGHTS, l.weight, ::weight) { l = l.copy(weight = it); settings.look = l; previewNow() }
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
        c.addView(bar(s(R.string.set_shown)))
        c.addView(group(null,
            nav(R.drawable.ic_set_lock, s(R.string.set_notif_show), name(settings.preview)) {
                sheet(s(R.string.set_notif_show), s(R.string.set_notif_note), IslandSettings.Preview.entries, settings.preview, ::name) { settings.preview = it }
            },
            nav(R.drawable.ic_set_link, s(R.string.set_msg_buttons)) { open(Page.BUTTONS) },
            nav(R.drawable.ic_set_charge, s(R.string.set_charge_reminder), percent(settings.chargeLimit)) {
                sheet(s(R.string.set_charge_reminder), s(R.string.set_charge_note), listOf(0, 80, 85, 90, 95, 100), settings.chargeLimit, ::percent) { settings.chargeLimit = it }
            },
        ))
        c.addView(group(null, *SHOWN_FEATURES.map { feature(it) }.toTypedArray()))
    }

    private fun buttons(c: LinearLayout) {
        c.addView(bar(s(R.string.set_msg_buttons)))
        c.addView(group(null, *listOf(Feature.OTP, Feature.LINKS, Feature.PHONES, Feature.TRACKING, Feature.DIRECTIONS).map { feature(it) }.toTypedArray()))
    }

    private fun feature(f: Feature): View {
        val masked = f in settings.current.off
        val need = (if (f == Feature.WEATHER) android.Manifest.permission.ACCESS_COARSE_LOCATION else IslandSources.permission(f))?.takeIf { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        // The profile holds it off: shown, but not a switch that would seem to do nothing.
        return toggle(null, title(f), if (masked) s(R.string.set_off_in_profile) else if (need != null && settings.on(f)) s(R.string.set_not_allowed) else about(f), settings.on(f)) { on ->
            // Asked only now, when the person turns it on; it stays off unless allowed.
            if (on && need != null) { asking = f; requestPermissions(arrayOf(need), ASK) } else settings.set(f, on)
            if (f in IslandSources.FEATURES) NotificationMirror.instance?.redrawIsland()
        }.apply { if (masked) { isEnabled = false; alpha = 0.5f } }
    }

    private var asking: Feature? = null

    private fun focus(c: LinearLayout) {
        c.addView(bar(s(R.string.set_focus)))
        c.addView(note(s(R.string.set_focus_note)))
        c.addView(LinearLayout(this).apply {
            addView(button(s(R.string.set_start), primary = true) { NotificationMirror.instance?.pomodoro(true) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            addView(button(s(R.string.set_stop)) { NotificationMirror.instance?.pomodoro(false) }, LinearLayout.LayoutParams(0, -2, 1f))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    /** Every app with an icon on the home screen: off keeps its notifications off the island. */
    private fun apps(c: LinearLayout) {
        c.addView(bar(s(R.string.set_apps)))
        c.addView(note(s(R.string.set_apps_note)))
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val rows = packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }.filter { it.packageName != packageName }
            .map { it to packageManager.getApplicationLabel(it).toString() }.sortedBy { it.second.lowercase() }
            .map { (app, label) ->
                val own = settings.previewOf(app.packageName)
                toggle(null, label, own?.let(::name), settings.allows(app.packageName), picture = packageManager.getApplicationIcon(app)) { settings.allow(app.packageName, it) }.apply {
                    // Touch and hold: what this app's notifications show, over the choice for all apps.
                    setOnLongClickListener {
                        sheet(label, null, listOf<IslandSettings.Preview?>(null) + IslandSettings.Preview.entries, own, { it?.let(::name) ?: s(R.string.prev_same) }) {
                            settings.preview(app.packageName, it); render()
                        }
                        true
                    }
                }
            }
        c.addView(group(null, *rows.toTypedArray()))
    }

    /** A full-screen rule of each app's own. Which app went full screen is known only with Usage access. */
    private fun fullscreen(c: LinearLayout) {
        c.addView(bar(s(R.string.set_fs_apps)))
        if (!Island.usageAllowed(this)) c.addView(group(null, warning(s(R.string.set_need_usage)) { usageSettings() }))
        c.addView(note(s(R.string.set_fs_apps_note)))
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }.filter { it.packageName != packageName }
            .map { it to packageManager.getApplicationLabel(it).toString() }.sortedBy { it.second.lowercase() }
        fun row(app: android.content.pm.ApplicationInfo, name: String): View {
            val own = settings.fullscreenOf(app.packageName)
            val game = app.category == android.content.pm.ApplicationInfo.CATEGORY_GAME
            return nav(null, name, own?.let(::name) ?: s(if (game) R.string.fs_game else R.string.fs_same), picture = packageManager.getApplicationIcon(app)) {
                sheet(name, null, listOf<IslandSettings.Fullscreen?>(null) + IslandSettings.Fullscreen.entries, own,
                    { it?.let(::name) ?: s(if (game) R.string.fs_game else R.string.fs_same) }, { it?.takeIf { f -> f == IslandSettings.Fullscreen.DOT }?.let(::about) }) {
                    settings.setFullscreenOf(app.packageName, it); NotificationMirror.instance?.redrawIsland()
                }
            }
        }
        val (ruled, rest) = apps.partition { settings.fullscreenOf(it.first.packageName) != null }
        if (ruled.isNotEmpty()) c.addView(group(s(R.string.set_fs_ruled), *ruled.map { (app, name) -> row(app, name) }.toTypedArray()))
        c.addView(group(s(R.string.set_fs_add), *rest.map { (app, name) -> row(app, name) }.toTypedArray()))
    }

    private fun banners(c: LinearLayout) {
        c.addView(bar(s(R.string.set_banners)))
        c.addView(group(null, toggle(null, title(Feature.BANNERS), s(R.string.set_banners_sub), settings.on(Feature.BANNERS)) { settings.set(Feature.BANNERS, it); applyQuiet() }))
        if (Quiet.allowed(this)) return
        val command = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
        c.addView(note(s(R.string.set_banners_note)))
        c.addView(label(13f, t.text).apply {
            text = command; typeface = Typeface.MONOSPACE; setTextIsSelectable(true)
            background = rounded(t.surface, IslandTokens.RADIUS_CONTROL); setPadding(dp(12), dp(10), dp(12), dp(10))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        c.addView(button(s(R.string.set_copy)) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", command))
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
    }

    /** Real notifications of Niro's own: each takes the whole way a notification takes. */
    private fun samples(c: LinearLayout) {
        c.addView(bar(s(R.string.set_samples)))
        c.addView(note(s(R.string.set_samples_note)))
        c.addView(group(null, *listOf(R.string.smp_message to ::tryMessage, R.string.smp_code to ::tryCode, R.string.smp_link to ::tryLink,
            R.string.smp_download to ::tryDownload, R.string.smp_timer to ::tryTimer, R.string.smp_route to ::tryRoute,
            R.string.smp_song to ::tryMusic, R.string.smp_order to ::tryOrder).map { (label, run) ->
            nav(R.drawable.ic_set_play, s(label), chevron = false) { go(run) }
        }.toTypedArray()))
    }

    // MARK: Prayer and wellness

    /** Each off until chosen; choosing one asks for what it needs then. A profile may hold one off: said under it. */
    private fun wellness(): View {
        fun held(f: Feature) = if (f in settings.current.off) s(R.string.set_off_in_profile) else null
        fun every(h: Int) = s(when (h) { 0 -> R.string.set_off; 1 -> R.string.every_1; else -> R.string.every_2 })
        fun reminder(f: Feature, icon: Int) = nav(icon, title(f), every(if (settings.chosen(f)) settings.every(f) else 0), held(f)) {
            sheet(title(f), s(R.string.reminder_note), listOf(0, 1, 2), if (settings.chosen(f)) settings.every(f) else 0, ::every) {
                if (it > 0) settings.every(f, it)
                settings.set(f, it > 0)
            }
        }
        fun hours(r: IntRange) = "%02d:00–%02d:00".format(r.first, r.last)
        fun goal(n: Int) = if (n == 0) s(R.string.set_off) else java.text.NumberFormat.getIntegerInstance().format(n)
        val stepsAllowed = IslandWellness.healthConnect(this) && checkSelfPermission(HealthPermissions.READ_STEPS) == PackageManager.PERMISSION_GRANTED
        return group(null,
            nav(R.drawable.ic_island_prayer, title(Feature.PRAYER), onOff(settings.chosen(Feature.PRAYER))) { open(Page.PRAYER) },
            reminder(Feature.WATER, R.drawable.ic_island_water),
            reminder(Feature.STAND, R.drawable.ic_island_stand),
            nav(R.drawable.ic_island_timer, s(R.string.set_waking), hours(settings.wakeFrom..settings.wakeUntil)) {
                sheet(s(R.string.set_waking), null, listOf(6..21, 7..22, 8..22, 9..23), settings.wakeFrom..settings.wakeUntil, ::hours) { settings.wake(it.first, it.last) }
            },
            // Hidden where Health Connect is not part of the system (before Android 14): Niro takes no library for it.
            if (!IslandWellness.healthConnect(this)) null else nav(R.drawable.ic_island_steps, title(Feature.STEPS),
                if (!settings.chosen(Feature.STEPS)) s(R.string.set_off) else if (stepsAllowed) goal(settings.stepsGoal) else s(R.string.set_not_allowed),
                held(Feature.STEPS) ?: s(R.string.steps_sub)) {
                sheet(title(Feature.STEPS), s(R.string.steps_note), listOf(0, 5000, 8000, 10_000, 12_000), if (settings.chosen(Feature.STEPS)) settings.stepsGoal else 0, ::goal) {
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
        c.addView(bar(title(Feature.PRAYER)))
        val place = settings.prayerPlace
        val method = settings.prayerMethod
        c.addView(group(null,
            toggle(null, title(Feature.PRAYER), s(R.string.prayer_sub), settings.chosen(Feature.PRAYER)) {
                settings.set(Feature.PRAYER, it)
                if (it && settings.prayerPlace == null) locate()
            },
            nav(null, s(R.string.prayer_method), name(method)) {
                sheet(s(R.string.prayer_method), null, Prayer.Method.entries, method, ::name) { settings.prayerMethod = it }
            },
            nav(null, s(R.string.prayer_place), place?.let { "%.2f, %.2f".format(java.util.Locale.ROOT, it.first, it.second) } ?: s(R.string.prayer_place_none)) { placeDialog() },
        ))
        c.addView(note(s(R.string.prayer_place_note)))
        if (place == null) return
        val clock = android.text.format.DateFormat.getTimeFormat(this)
        c.addView(group(s(R.string.prayer_today), *Prayer.day(java.time.LocalDate.now(), place.first, place.second, method).map { (n, at) ->
            row(null, name(n), null, label(15f, t.text).apply { text = clock.format(java.util.Date(at.toEpochMilli())) })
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
        fun field(hint: Int, value: Double?) = EditText(this).apply {
            setHint(hint); setText(value?.toString().orEmpty())
            // A point or a comma, whichever the keyboard gives; the number pad all the same.
            keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,-")
            setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED)
        }
        val place = settings.prayerPlace
        val lat = field(R.string.prayer_lat, place?.first)
        val lon = field(R.string.prayer_lon, place?.second)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(lat); addView(lon) }
        val dialog = AlertDialog.Builder(this, if (dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle(R.string.prayer_place).setMessage(if (missing) R.string.prayer_no_location else R.string.prayer_place_note).setView(form)
            .setPositiveButton(R.string.set_save, null).setNegativeButton(R.string.set_cancel, null)
            .setNeutralButton(R.string.prayer_use_location) { _, _ -> locate() }.show()
        // Its own listener, so a wrong number keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            fun read(f: EditText) = f.text.toString().trim().replace(',', '.').replace('−', '-').toDoubleOrNull()
            val a = read(lat); val o = read(lon)
            if (a == null || o == null || a !in -90.0..90.0 || o !in -180.0..180.0) return@setOnClickListener Toast.makeText(this, R.string.prayer_bad_place, Toast.LENGTH_LONG).show()
            settings.prayerPlace = a to o
            dialog.dismiss(); render()
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        val granted = results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }
        // A feature's switch turned on: on only once allowed.
        if (code == ASK) asking?.also { asking = null }?.let { f -> if (granted) { settings.set(f, true); NotificationMirror.instance?.redrawIsland() } }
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
        c.addView(bar(s(R.string.set_stops)))
        c.addView(note(s(R.string.set_stops_note)))
        c.addView(group(null,
            nav(null, s(R.string.set_app_info)) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) },
            nav(null, s(R.string.set_guide)) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://ramiejleh.github.io/Nearside/guides/#background"))) },
        ))
    }

    private fun permissions(c: LinearLayout) {
        c.addView(bar(s(R.string.set_permissions)))
        fun allowed(on: Boolean) = s(if (on) R.string.set_allowed else R.string.set_not_allowed)
        c.addView(group(null,
            nav(null, s(R.string.perm_listener), allowed(NotificationMirror.instance != null), s(R.string.perm_listener_sub)) { listenerSettings() },
            nav(null, s(R.string.perm_overlay), allowed(Settings.canDrawOverlays(this)), s(R.string.perm_overlay_sub)) { overlaySettings() },
            nav(null, s(R.string.set_over), onOff(IslandOnTop.instance != null), s(R.string.set_over_sub)) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            nav(null, s(R.string.set_banners), allowed(Quiet.allowed(this)), s(R.string.perm_banners_sub)) { open(Page.BANNERS) },
            nav(null, s(R.string.perm_usage), allowed(Island.usageAllowed(this)), s(R.string.perm_usage_sub)) { usageSettings() },
        ))
    }

    // MARK: First run

    private var step: Int
        get() = ui.getInt(STEP, 0)
        set(value) = ui.edit().putInt(STEP, value).apply()

    /** Five short steps, once: what it is, the two permissions (each can wait), the camera's place, what to show. */
    private fun welcome(c: LinearLayout) {
        val last = 4
        c.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            addView(label(13f, t.text2).apply { text = getString(R.string.ob_step, step + 1, last + 1) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(textButton(s(R.string.ob_skip)) { finishWelcome() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = -dp(12) }) // the word itself at the edge
        })
        val (title, body) = when (step) {
            0 -> R.string.ob1_title to R.string.ob1_body
            1 -> R.string.ob2_title to R.string.ob2_body
            2 -> R.string.ob3_title to R.string.ob3_body
            3 -> R.string.set_place to R.string.ob4_body
            else -> R.string.ob5_title to R.string.ob5_body
        }
        c.addView(label(26f, t.text, medium = true).apply { text = s(title); setPadding(0, dp(8), 0, 0) })
        c.addView(label(15f, t.text2).apply { text = s(body); setPadding(0, dp(8), 0, dp(8)) })
        fun granted(on: Boolean, ask: () -> Unit) = if (on) c.addView(group(null, info(R.drawable.ic_set_check, s(R.string.set_allowed), null, iconColor = IslandTokens.SUCCESS)))
            else c.addView(button(s(R.string.ob_allow), primary = true) { ask() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        when (step) {
            0 -> c.addView(button(s(R.string.ob_show)) { sample("music") }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            1 -> granted(Settings.canDrawOverlays(this)) { overlaySettings() }
            2 -> granted(NotificationMirror.instance != null) { listenerSettings() }
            3 -> placeGroup(c)
            else -> c.addView(group(null, *SHOWN_FEATURES.map { feature(it) }.toTypedArray()))
        }
        c.addView(button(s(if (step == last) R.string.ob_done else R.string.ob_next), primary = step == 0 || step >= 3) {
            if (step == last) finishWelcome() else { step++; render(0) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
    }

    private fun finishWelcome() {
        ui.edit().putBoolean(DONE, true).apply()
        stack.clear(); stack.addLast(Page.MAIN)
        render(0)
    }

    // MARK: Pieces

    private fun s(id: Int) = getString(id)

    private fun label(size: Float, color: Int, medium: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color); setLineSpacing(0f, 1.1f)
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun icon(id: Int, color: Int = t.text) = ImageView(this).apply { setImageResource(id); imageTintList = ColorStateList.valueOf(color) }

    private fun press(radius: Int = 0) = RippleDrawable(ColorStateList.valueOf(if (dark) 0x1FFFFFFF else 0x14000000), null,
        if (radius == 0) ColorDrawable(Color.WHITE) else rounded(Color.WHITE, radius))

    private fun tick(view: View) { if (settings.haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }

    /** The page's top: back and its name; the first page ([root]) has its name large under it. */
    private fun bar(title: String, root: Boolean = false) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        addView(icon(R.drawable.ic_set_back).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12)); background = press(99); contentDescription = s(R.string.set_back)
            setOnClickListener { if (root) finish() else back() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        if (!root) addView(label(22f, t.text, medium = true).apply { text = title; setPadding(dp(8), 0, 0, 0) })
    }

    private fun section(title: String) = label(13f, t.text2).apply { text = title; setPadding(dp(16), dp(20), dp(16), dp(8)) }

    private fun note(text: String) = label(13f, t.text2).apply { this.text = text; setPadding(dp(16), dp(10), dp(16), 0) }

    /** Rows on one surface, with a fine line between them; a missing row (null) is left out. */
    private fun group(title: String?, vararg rows: View?): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        if (title != null) addView(section(title)) else addView(View(context), LinearLayout.LayoutParams(1, dp(12)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(t.surface, IslandTokens.RADIUS_GROUP)
            outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
            rows.filterNotNull().forEachIndexed { i, row ->
                if (i > 0) addView(View(context).apply { setBackgroundColor(t.divider) },
                    LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(if (row.getTag(R.id.island_row_icon) == true) 56 else 16); marginEnd = dp(16) })
                addView(row)
            }
        })
    }

    /** A row: an icon or a picture, the label with an optional short line under it, and [end] at the right. */
    private fun row(iconId: Int?, title: String, sub: String?, end: View?, picture: android.graphics.drawable.Drawable? = null, iconColor: Int = t.text) =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            if (iconId != null || picture != null) {
                setTag(R.id.island_row_icon, true)
                addView(if (picture != null) ImageView(context).apply { setImageDrawable(picture) } else icon(iconId!!, iconColor),
                    LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(15f, t.text).apply { text = title })
                if (!sub.isNullOrBlank()) addView(label(13f, t.text2).apply { text = sub; setPadding(0, dp(2), 0, 0) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (end != null) addView(end)
        }

    private fun nav(iconId: Int?, title: String, value: String? = null, sub: String? = null, chevron: Boolean = true, iconColor: Int = t.text,
                    picture: android.graphics.drawable.Drawable? = null, go: () -> Unit): View {
        val under = !value.isNullOrBlank() && resources.configuration.fontScale > 1.4f // large words have no room beside each other
        val end = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (!under && !value.isNullOrBlank()) addView(label(13f, t.text2).apply { text = value; maxWidth = dp(150); setPadding(dp(12), 0, dp(4), 0) })
            if (chevron) addView(icon(R.drawable.ic_set_chevron, t.text2), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = -dp(6) }) // the arrow itself at the edge, not its box
        }
        return row(iconId, title, if (under) listOfNotNull(value, sub).joinToString("\n") else sub, end, picture, iconColor = iconColor).apply {
            background = press(); isClickable = true; isFocusable = true
            contentDescription = listOfNotNull(title, value, sub).joinToString(". ")
            setOnClickListener { go() }
        }
    }

    private fun info(iconId: Int, title: String, value: String?, warn: Boolean = false, iconColor: Int = t.text) =
        row(iconId, title, null, iconColor = iconColor, end = value?.let { label(13f, if (warn) caution else t.text2).apply { text = it; maxWidth = dp(180); gravity = Gravity.END } })

    private fun warning(title: String, go: () -> Unit) = nav(R.drawable.ic_set_warning, title, iconColor = caution, go = go)

    /** A switch row: the whole row turns it, and it reads as one switch to TalkBack. */
    private fun toggle(iconId: Int?, title: String, sub: String?, on: Boolean, picture: android.graphics.drawable.Drawable? = null, change: (Boolean) -> Unit): View {
        val sw = switch(on) { change(it) }
        sw.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        return row(iconId, title, sub, sw, picture).apply {
            background = press(); isClickable = true; isFocusable = true
            contentDescription = listOfNotNull(title, sub).joinToString(". ")
            setOnClickListener { sw.isChecked = !sw.isChecked }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name; info.isCheckable = true; info.isChecked = sw.isChecked
                }
            }
        }
    }

    private fun switch(on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = on
        isClickable = false; isFocusable = false // the row turns it
        fun track(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(99).toFloat(); setSize(dp(44), dp(22)) }
        trackDrawable = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), track(accent))
            addState(intArrayOf(), track(if (dark) 0xFF58585E.toInt() else 0xFFD1D1D6.toInt()))
        }
        // Its knob stays inside the track, 2 dp from every side of it, so on or off the switch ends at the same edge.
        val knob = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setSize(dp(18), dp(18)) }
        // (not an InsetDrawable: Switch takes its insets off the track)
        thumbDrawable = LayerDrawable(arrayOf(knob)).apply { setLayerInset(0, dp(2), dp(2), dp(2), dp(2)) }
        thumbTextPadding = 0; switchMinWidth = dp(44)
        setOnCheckedChangeListener { _, value -> change(value) }
    }

    /** A labelled slider with a step either side and its value in words; [sync] puts it back to the saved value. */
    private fun slider(sync: MutableList<() -> Unit>, title: String, range: IntRange, get: () -> Int, set: (Int) -> Unit, say: (Int) -> String): View {
        val value = label(13f, t.text2)
        val bar = SeekBar(this).apply {
            max = range.last - range.first
            contentDescription = title
            progressTintList = ColorStateList.valueOf(accent); thumbTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(t.text2)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, p: Int, user: Boolean) {
                    value.text = say(range.first + p)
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
        fun stepper(sign: String, by: Int, words: Int) = label(20f, t.text).apply {
            text = sign; gravity = Gravity.CENTER; background = press(99); isClickable = true; isFocusable = true
            contentDescription = getString(words, title); setOnClickListener(step(by))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(4))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label(15f, t.text).apply { text = title }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(value)
            })
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(-dp(14), 0, -dp(14), 0) // the signs under the words' edges, not their 44 dp to touch
                addView(stepper("−", -1, R.string.set_less), LinearLayout.LayoutParams(dp(44), dp(44)))
                addView(bar, LinearLayout.LayoutParams(0, dp(44), 1f))
                addView(stepper("+", 1, R.string.set_more), LinearLayout.LayoutParams(dp(44), dp(44)))
            })
        }
    }

    /** A row that does one thing, in the accent's colour. */
    private fun action(title: String, run: () -> Unit) = label(15f, accent).apply {
        text = title; minHeight = dp(52); gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(16), 0); background = press(); isClickable = true; isFocusable = true
        setOnClickListener { run() }
    }

    private fun button(title: String, primary: Boolean = false, run: () -> Unit) = label(15f, if (primary) t.background else t.text, medium = true).apply {
        text = title; gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(20), dp(6), dp(20), dp(6))
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(if (primary) t.text else t.elevated, 99)
            .apply { if (!primary && !dark) setStroke(1, t.divider) }, null)
        isClickable = true; isFocusable = true
        setOnClickListener { run() }
    }

    private fun textButton(title: String, run: () -> Unit) = label(15f, accent, medium = true).apply {
        text = title; gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(12), 0, dp(12), 0)
        background = press(99); isClickable = true; isFocusable = true; setOnClickListener { run() }
    }

    private fun chip(title: String, on: Boolean, run: () -> Unit) = label(13f, t.text).apply {
        text = title; gravity = Gravity.CENTER; minHeight = dp(40); setPadding(dp(16), 0, dp(16), 0)
        isClickable = true; isFocusable = true
        dressChip(this, on)
        setOnClickListener { run() }
    }

    private fun dressChip(chip: TextView, on: Boolean) {
        chip.setTextColor(if (on) t.background else t.text)
        chip.background = RippleDrawable(ColorStateList.valueOf(if (dark) 0x33FFFFFF else 0x1F000000),
            rounded(if (on) t.text else t.surface, 99).apply { if (!on && !dark) setStroke(1, t.divider) }, null)
        chip.contentDescription = if (on) "${chip.text}, ${s(R.string.set_on)}" else chip.text
    }

    /** A short choice: a sheet from the bottom, the chosen one ticked; picking one closes it and saves. */
    private fun <T> sheet(title: String, note: String?, options: List<T>, now: T, name: (T) -> String, about: (T) -> String? = { null }, pick: (T) -> Unit) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(16))
            background = GradientDrawable().apply {
                setColor(if (dark) t.elevated else t.surface)
                val r = dp(IslandTokens.RADIUS_GROUP).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            addView(View(context).apply { background = rounded(t.divider, 99) }, LinearLayout.LayoutParams(dp(32), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
            addView(label(15f, t.text, medium = true).apply { text = title; setPadding(dp(20), dp(8), dp(20), if (note == null) dp(8) else 0) })
            if (note != null) addView(label(13f, t.text2).apply { text = note; setPadding(dp(20), dp(4), dp(20), dp(8)) })
            options.forEach { option ->
                val chosen = option == now
                addView(row(null, name(option), about(option), if (chosen) icon(R.drawable.ic_set_check, accent).apply { layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)) } else null).apply {
                    setPadding(dp(20), dp(10), dp(20), dp(10))
                    background = press(); isClickable = true; isFocusable = true
                    contentDescription = listOfNotNull(name(option), about(option), if (chosen) s(R.string.set_selected) else null).joinToString(". ")
                    setOnClickListener { pick(option); dialog.dismiss(); render() }
                })
            }
        }
        dialog.setContentView(ScrollView(this).apply { addView(list) })
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) // the screen's own theme turns the dim off
            setDimAmount(0.4f)
        }
        dialog.show()
    }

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
        Feature.PROMOS -> s(R.string.feat_promos_sub)
        Feature.WEATHER -> s(R.string.feat_weather_sub)
        Feature.SPEED -> s(R.string.feat_speed_sub)
        Feature.VOLUME -> s(R.string.feat_volume_sub)
        Feature.SCREENSHOT -> s(R.string.feat_screenshot_sub)
        Feature.CALENDAR -> s(R.string.feat_calendar_sub)
        else -> null
    }

    private fun overlaySettings() = startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    private fun listenerSettings() = startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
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

    private companion object {
        const val TRY = "island-samples"
        const val TRY_LOUD = "island-samples-loud"
        const val TRY_ID = 7500
        const val REPLY = "dev.niro.phone.SAMPLE_REPLY"
        const val DONE = "welcome-done"
        const val STEP = "welcome-step"
        const val PAGES = "pages"
        const val ASK = 7
        const val ASK_PLACE = 1
        const val ASK_STEPS = 2
        val SHOWN_FEATURES = listOf(Feature.ALERTS, Feature.CALLS, Feature.MUSIC, Feature.PROGRESS, Feature.TIMERS, Feature.NAVIGATION,
            Feature.DELIVERY, Feature.PROMOS, Feature.DEVICES, Feature.CHARGING, Feature.TORCH, Feature.SPEED, Feature.VOLUME, Feature.SCREENSHOT, Feature.CALENDAR, Feature.WEATHER)
    }
}
