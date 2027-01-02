// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.app.AppOpsManager
import android.app.Notification
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.net.Network
import android.provider.AlarmClock
import android.provider.MediaStore
import android.media.MediaMetadata
import android.net.Uri
import android.media.AudioManager
import android.os.BatteryManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.niro.phone.bridge.Activities
import dev.niro.phone.bridge.Charge
import dev.niro.phone.bridge.Delivery
import dev.niro.phone.bridge.FullscreenApps
import dev.niro.phone.bridge.GameSession
import dev.niro.phone.bridge.IslandSettings
import dev.niro.phone.bridge.IslandSettings.Feature
import dev.niro.phone.bridge.IslandSettings.Fullscreen
import dev.niro.phone.bridge.IslandSettings.Preview
import dev.niro.phone.bridge.Live
import dev.niro.phone.bridge.Played
import dev.niro.phone.bridge.Quiet
import dev.niro.phone.bridge.Sensitive
import dev.niro.phone.bridge.SmartAction
import dev.niro.phone.bridge.SmartActionsConfig
import dev.niro.phone.bridge.SmartActionType
import dev.niro.phone.bridge.SmartActionsExtractor
import dev.niro.phone.bridge.Sources
import dev.niro.phone.bridge.Waiting
import kotlin.math.abs

/**
 * The phone's Dynamic Island: what is happening, at the top of the screen around the camera. A call comes
 * first, then an alert (a notification, a charger: a few seconds), then what is going on in the order of
 * [Activities] (a route, a timer, music, a download: for as long as it lasts). What shows, and for which
 * apps, is up to [IslandSettings].
 *
 * It lives in [NotificationMirror], whose notification access it reads the notifications and the media
 * sessions with, and sends nothing anywhere: what it shows never leaves the phone. Niro draws it
 * ([IslandOverlay], with "Display over other apps"), or a Xiaomi phone's own island does ([HyperIsland]).
 * All state is touched on the main thread only.
 */
class Island(private val service: NotificationMirror) {
    enum class Mode { NATIVE, OVERLAY, OFF }

    companion object {
        /** Where the closed pill ends, in px from the top of the screen (0: it has had no place yet): Niro's own pages begin under it. */
        var foot = 0

        /** How the island shows on this phone: the system's own (Xiaomi), a window of ours, or not until allowed. */
        fun mode(context: android.content.Context) = when {
            IslandSettings(context).system && HyperIsland.ready(context) -> Mode.NATIVE
            Settings.canDrawOverlays(context) || IslandOnTop.instance != null -> Mode.OVERLAY
            HyperIsland.ready(context) -> Mode.NATIVE
            else -> Mode.OFF
        }

        /** Usage access, given by the person in the system's settings: with it the island asks which app went full screen. */
        fun usageAllowed(context: Context): Boolean {
            val mode = context.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
            return if (mode == AppOpsManager.MODE_DEFAULT) context.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
                else mode == AppOpsManager.MODE_ALLOWED
        }

        /** How far back the app in front is looked for. */
        private const val FRONT_MS = 3_600_000L

        /** Marks Niro's own sample order (the "Try it" button), which is the one case of a delivery card not made by a delivery app. */
        const val DEMO_ORDER = "niro.demo.order"
        /** Android 16's Live Updates: Notification.FLAG_PROMOTED_ONGOING, and the few words its status bar chip would say. */
        private const val PROMOTED = 0x40000
        /** A connected device says how full it is (hidden in BluetoothDevice), and what counts as low. */
        private const val BUDS = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        private const val LOW = 20
        private const val CRITICAL = "android.shortCriticalText"
        /** Ready answers under a reply: short, and right in any language a chat is in. */
        private val ANSWERS = listOf("OK", "👍", "🙏", "😂")
        /** The focus timer: minutes of work and of rest. */
        private const val FOCUS_MIN = 25L
        private const val BREAK_MIN = 5L
        private const val ALERT_MS = 4500L
        /** How long the pill says that a reply went out. */
        private const val SENT_MS = 1600L
        /** How many alerts said at once a swipe goes through. */
        private const val STACK_MAX = 5
        /** A card with buttons stays longer: time to read it and reach one. */
        private const val BUTTONS_MS = 8000L
        private const val OPEN_MS = 5000L
        /** About as long as a card takes to close. */
        private const val GONE_MS = 500L
        /** Niro's "connected" alert, at most this often: a flapping link isn't news. */
        private const val LINKED_EVERY_MS = 60_000L
        // A colour means one thing: red ends a call, green answers it or says done, violet is under way, amber is time.
        // The two buttons are dark enough for white words (over 4.5:1).
        // The design's colours (IslandTokens), by what they say here.
        private const val RED = IslandTokens.ERROR
        private const val GREEN = IslandTokens.ANSWER
        private const val DONE = IslandTokens.SUCCESS
        private const val AMBER = IslandTokens.WARNING
        private const val EMBER = IslandTokens.ACCENT
        private const val GREY = IslandTokens.ELEVATED
        private const val GREY_TEXT = IslandTokens.TEXT_2
        private const val RED_TEXT = IslandTokens.ERROR
        /** The panel a tap or a long press on the empty pill opens. */
        private const val QUICK = "quick"
        private const val SYSTEM_MS = 3000L
        private val URGENT = setOf("battery-low", "pomodoro-done")
        private const val QUICK_MS = 10_000L
        private const val PREVIEW_MS = 6000L
        /** Ranking.lockscreenVisibilityOverride when the user set none. */
        private const val NO_OVERRIDE = -1000
    }

    /** A card of something going on, and which kind of thing, for choosing between them. */
    private class LiveCard(val kind: Live.Kind, val card: IslandCard, val at: Long)

    private val main = Handler(Looper.getMainLooper())

    /** The island Niro draws, and what a finger does to it. */
    private val overlay = IslandOverlay(service, object : IslandOverlay.Events {
        override fun tap() {
            if (!opened()) return gone?.takeIf { SystemClock.uptimeMillis() - goneAt < GONE_MS }?.let { gone = null; enter(it) } ?: expand()
            val card = shown ?: return
            collapse()
            enter(card)
        }
        private fun enter(card: IslandCard) { card.tap?.invoke() ?: card.open?.let { service.launch(it) } }
        /** The circle's thing takes the pill, and keeps it while it lasts; open, its card comes to the front at once. A message opens: reading it is what it is there for. */
        override fun tapSecond() {
            val key = second ?: return
            sampleNow()?.let { (first, other) -> if (other?.key == key) { sampled = other to first; return update() } }
            val open = opened()
            close()
            if (reopen(key)) return
            chosen = key
            if (open) holdOpen() else update()
        }
        override fun expand() {
            val said = alert
            if (shown == null) quick()
            else if (said != null && said.key != QUICK && said.key == shown?.key) readWhole(said.key)
            else if (!reopen(shown?.key)) holdOpen()
        }
        /** On the closed pill it opens the quick actions, whatever goes on. */
        override fun hold() { if (opened()) expand() else quick() }
        override fun collapse() { (alert ?: shown)?.let { waiting.seen(it.key) }; close(); openUntil = 0; update() }
        override fun later() { val left = alert?.takeIf(::keeps); close(); left?.let { waiting.add(it.key, it) }; openUntil = 0; update() }
        override fun sent(card: IslandCard) {
            waiting.seen(card.key); close(); openUntil = 0
            sent = IslandCard("sent", card.icon, card.title, accent = DONE, pill = listOf("✓"))
            main.removeCallbacks(sentOver); main.postDelayed(sentOver, SENT_MS)
            update()
        }
        override fun outside() { if (alert?.key == QUICK) unquick() else if (whole != null || (alert == null && openUntil > 0)) collapse() }
        // Not whenever a player exists: many phones have one that plays nothing, and it would swallow the taps.
        override fun song() = shown?.let { it.key.startsWith("music") || second == "music" } == true
        override fun doubleTap() {
            val player = player() ?: return
            if (playing(player)) player.transportControls.pause() else player.transportControls.play()
        }
        override fun swipe(step: Int) {
            if (alert != null) { // among the unseen ones, or away
                if (stack.size < 2) return collapse()
                java.util.Collections.rotate(stack, step)
                if (whole != null) alert?.let { readWhole(it.key) } else { expire(BUTTONS_MS); update() }
                return
            }
            chosen = Activities.next(ordered(), step) ?: return
            if (opened()) holdOpen() else update()
        }
        override fun fullscreen(full: Boolean) { this@Island.full = full; inFront(full); update() }
        override fun touched() {
            if (alert != null) expire(BUTTONS_MS)
            else if (opened()) peek()
        }
    })
    private var shown: IslandCard? = null
    /** What the person swiped or tapped to, and what sits in the bubble. */
    private var chosen: String? = null
    private var second: String? = null

    // MARK: What there is to show

    private var call: IslandCard? = null
    private var callKey: String? = null
    /** What was said since the card opened: the newest is [alert], the one on show. Setting it adds (or replaces its own key); null drops the one on show. */
    private val stack = ArrayList<IslandCard>()
    /** What each order was last said to be at, so only a change is said again. */
    private val stages = HashMap<String, String>()
    /** When an order was last said to come ("18:20"), for the updates that no longer say it. */
    private val estimates = HashMap<String, String>()
    /** The orders whose app draws them itself (Grab's): they are the order, and that app's other notifications only alerts. */
    private val drawn = HashSet<String>()
    private var alert: IslandCard?
        get() = stack.lastOrNull()
        set(card) {
            if (card == null) { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex); return }
            stack.removeAll { it.key == card.key }
            // Behind the one being read, not in its place.
            stack.add(if (stack.isNotEmpty() && stack.last().key == whole) stack.lastIndex else stack.size, card)
            if (stack.size > STACK_MAX) stack.removeAt(0)
        }
    /** The alert opened whole (swiped down or pressed long): it stays until it is put away. */
    private var whole: String? = null
    private fun readWhole(key: String) { whole = key; waiting.seen(key); main.removeCallbacks(clearAlert); update() }

    /** Messages not read when their cards closed. Only where the pill takes a tap to read them and a swipe to put them away. */
    private val waiting: Waiting<IslandCard> = Waiting(STACK_MAX) { it.time }
    private fun keeps(card: IslandCard) = card.kind == HyperIsland.Kind.MESSAGE && card.key.startsWith("n:") &&
        mode(service) == Mode.OVERLAY && (IslandOnTop.instance != null || settings.below)

    /** The cards of what was said close: a message not read yet waits on the pill. */
    private fun close() {
        main.removeCallbacks(clearAlert)
        waiting.closed(stack.filter(::keeps).map { it.key to it })
        stack.clear()
    }

    /** Opens the messages that wait, [key]'s on top, until they are put away. False when it is none of them. */
    private fun reopen(key: String?): Boolean {
        if (key == null || key !in waiting) return false
        stack.clear(); stack.addAll(waiting.all.map { it.second }.sortedBy { it.key == key })
        readWhole(key)
        return true
    }

    /** What waits, as the closed pill shows it: who wrote last, or how many chats. */
    private fun waitingCard(): IslandCard? = waiting.newest?.takeIf { stack.isEmpty() }?.also { it.chats = waiting.size }

    /** A reply that just went out: said on the pill for a moment, in place of the card it was written on. */
    private var sent: IslandCard? = null
    private val sentOver = Runnable { sent = null; update() }

    /** The alert whose time ran out, and when: a tap that comes as it closes still means it. */
    private var gone: IslandCard? = null
    private var goneAt = 0L

    /** The alert on show goes in [ms], unless it is opened whole. */
    private fun expire(ms: Long) {
        main.removeCallbacks(clearAlert)
        if (whole == null || alert?.key != whole) main.postDelayed(clearAlert, ms)
    }
    private var zenAt = -10_000L

    /**
     * HyperOS draws an island of its own, with no notification behind it, for Do Not Disturb and the charger: Niro's
     * pill would sit on it, so it steps aside for [SYSTEM_MS] (measured: gone by then) and comes back.
     */
    private var systemUntil = 0L
    private fun systemSays() {
        systemUntil = SystemClock.uptimeMillis() + SYSTEM_MS
        update(); main.postDelayed({ update() }, SYSTEM_MS + 50)
    }
    private fun systemIsland() = focus.isNotEmpty() || SystemClock.uptimeMillis() < systemUntil
    private fun dndOn() = service.getSystemService(android.app.NotificationManager::class.java).currentInterruptionFilter > android.app.NotificationManager.INTERRUPTION_FILTER_ALL

    // MARK: Keeping out of the way

    /** An app hides the status bar (told by [IslandOverlay.watchBars]); cameras some app has open now. */
    private var full = false
    private val camerasOpen = HashSet<String>()
    private val cameraUse = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(id: String) { if (camerasOpen.add(id)) { quiet(); update() } }
        override fun onCameraAvailable(id: String) { if (camerasOpen.remove(id)) { quiet(); update() } }
    }

    /** The phone's own banners stay away only while the island says what arrives: in a video call it is hidden, and they come back. */
    private fun quiet() = Quiet.apply(service, mode(service) != Mode.OFF && !(mode(service) == Mode.OVERLAY && camerasOpen.isNotEmpty() && settings.hideForCamera))

    /** The app that went full screen, and whether it is a game: asked once when it did, kept only until it ends. Null without Usage access. */
    private var front: String? = null
    private var frontGame = false

    /**
     * Full screen is watched only while a rule acts on it: its 1 px window is an app overlay, and Android posts
     * "displaying over other apps" again at each unlock while one is there (deleting the channel, so it can't be turned off).
     */
    private fun watching() = settings.fullscreen != Fullscreen.SHOW || settings.fullscreenApps().any { settings.fullscreenOf(it) != Fullscreen.SHOW }

    /** The full-screen rule now: the app's own, else a game's, else the one for all apps. */
    private fun rule() = if (!full) settings.fullscreen else FullscreenApps.rule(settings.fullscreen, front?.let(settings::fullscreenOf), frontGame)

    /** A camera in use or a sideways screen, as the person set it: out of the way whatever the full-screen rule. */
    private fun aside() = (camerasOpen.isNotEmpty() && settings.hideForCamera) ||
        (settings.hideLandscape && service.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)

    /** A full-screen app, a camera in use or a sideways screen, as the person set it: the island shows only what [URGENT] allows, a dot, or nothing. */
    // Only Niro's own window: where the system draws the island (HyperOS), full screen is the system's to handle.
    private fun immersed() = mode(service) == Mode.OVERLAY && ((full && rule() != Fullscreen.SHOW) || aside())

    /** "A dot only" in full screen: a dot of what goes on instead of nothing. */
    private fun dotOnly() = full && rule() == Fullscreen.DOT && !aside()

    /** What may still show then: a ringing call, a battery about to die, a focus timer's end. */
    private fun urgent(card: IslandCard?) = card != null && rule() != Fullscreen.HIDE && (card.ringing || card.key in URGENT)

    // MARK: The app in front, and games

    private val game = GameSession()
    /** Out of full screen a while with the screen on: the game's session is over. */
    private val gameOver = Runnable {
        if (service.getSystemService(PowerManager::class.java).isInteractive) game.end(SystemClock.elapsedRealtime())?.let(::played)
    }

    /** Full screen began or ended: which app it is (asked on this change only, never polled), and a game's time. */
    private fun inFront(on: Boolean) {
        val now = SystemClock.elapsedRealtime()
        main.removeCallbacks(gameOver)
        if (!on) { front = null; frontGame = false; game.leave(now); main.postDelayed(gameOver, GameSession.GAP_MS); return }
        val app = foreground()
        front = app
        frontGame = app != null && runCatching { service.packageManager.getApplicationInfo(app, 0).category == ApplicationInfo.CATEGORY_GAME }.getOrDefault(false)
        (if (app != null && frontGame) game.start(app, now) else game.end(now))?.let(::played)
    }

    /**
     * The app in front: the one whose activity the system last saw resumed and not paused (Usage access). Read
     * here and kept nowhere but [front].
     */
    private fun foreground(): String? {
        if (!usageAllowed(service)) return null
        val now = System.currentTimeMillis()
        // shortcut: an app resumed over an hour before it goes full screen is not found and follows the rule for all apps; look further back if that is common.
        val events = runCatching { service.getSystemService(UsageStatsManager::class.java).queryEvents(now - FRONT_MS, now) }.getOrNull() ?: return null
        val e = UsageEvents.Event()
        val seen = ArrayList<Pair<String, Boolean>>()
        while (events.getNextEvent(e)) when (e.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> seen += e.packageName to true
            UsageEvents.Event.ACTIVITY_PAUSED -> seen += e.packageName to false
        }
        return FullscreenApps.front(seen)
    }

    /** A game session of [GameSession.MIN_MINUTES] or more ended: the time measured, said once. */
    private fun played(p: Played) = alert(IslandCard("played", appIcon(p.pkg), "Time played", figure = "${p.minutes} min", app = appName(p.pkg), accent = EMBER))

    /** Notifications the system draws its own island for (HyperOS): while one is up, Niro's closed pill would cover it. */
    private val focus = HashSet<String>()
    /** What is going on, by the key of the notification that says so. */
    private val lives = LinkedHashMap<String, LiveCard>()
    /** Downloads that finished, so a re-post of "done" is not shown twice. */
    private val done = HashSet<String>()
    private val settings = IslandSettings(service)
    /** Network speed, volume, screenshots and the next meeting: each off until turned on. */
    private val sources = IslandSources(service, settings, { alert(it) }, { update() })
    private var openUntil = 0L
    private var lastTrack = ""
    private var lastLinked = -LINKED_EVERY_MS
    /** What each notification last showed, so a re-post (a progress tick) is not another alert. */
    private val seen = HashMap<String, String>()
    private var sessions = emptyList<MediaController>()

    private val clearAlert: Runnable = Runnable {
        gone = alert?.takeIf { it.tap != null || it.open != null }; goneAt = SystemClock.uptimeMillis()
        close() // the older ones do not come back by themselves: the pill says that messages wait
        update()
    }
    private val refresh = Runnable { update() }
    /** Once a second while the system's song card is up, so its bar follows the song. */
    private val tick = Runnable { update() }
    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = update()
        override fun onMetadataChanged(metadata: MediaMetadata?) = update()
    }
    private val sessionManager = service.getSystemService(MediaSessionManager::class.java)
    private val listener = ComponentName(service, NotificationMirror::class.java)
    private val onSessions = MediaSessionManager.OnActiveSessionsChangedListener { track(it.orEmpty()) }

    /** The screen is off or locked. Above the status bar is above the lock screen too, where nothing of this may show. */
    private var away = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            away = intent.action == Intent.ACTION_SCREEN_OFF || (intent.action == Intent.ACTION_SCREEN_ON && locked())
            if (away) overlay.cancelReply()
            else if (settings.on(Feature.WEATHER)) weather.check()
            // A game's time stops with the screen; back on, it goes on if the game is still full screen, else the session ends.
            val now = SystemClock.elapsedRealtime()
            main.removeCallbacks(gameOver)
            if (intent.action == Intent.ACTION_SCREEN_OFF) game.leave(now)
            else if (!away) front.let { if (full && frontGame && it != null) game.start(it, now) else main.postDelayed(gameOver, GameSession.GAP_MS) }
            sources.watch()
            again()
            update()
        }
    }
    private fun locked() = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private val weather = Weather(service) { chance, celsius ->
        alert(IslandCard("weather", service.getDrawable(R.drawable.ic_island_rain), "Rain likely within the hour",
            "%.0f °C".format(celsius).takeIf { !celsius.isNaN() }.orEmpty(), figure = "$chance%", app = "Weather", accent = IslandTokens.INFO))
    }

    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_POWER_CONNECTED) {
                if (HyperIsland.supported()) systemSays() // its charging island; Niro's card (watts, warmth) comes after it
                plugged = battery()?.let { percent(it) to SystemClock.elapsedRealtime() }
                watchLevel(true)
                // The current takes a moment to settle after the plug goes in; on HyperOS its own island goes first.
                main.postDelayed({ charging() }, if (HyperIsland.supported()) SYSTEM_MS else 1500)
            } else {
                watchLevel(false)
                unplugged()
            }
        }
    }

    /** The level and the time the charger went in, for what the charge did when it comes out. */
    private var plugged: Pair<Int, Long>? = null
    private var lastLevel = -1
    /** Only while charging: every change of the battery, for the person's charge reminder. */
    private val level = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val now = percent(intent)
            val limit = settings.chargeLimit
            if (Charge.reached(limit, lastLevel, now)) {
                alert(IslandCard("charge-limit", service.getDrawable(R.drawable.ic_island_bolt), if (limit >= 100) "Battery full" else "Charged to $limit%",
                    "You can unplug the charger", accent = DONE, app = "Battery", level = now, fraction = now / 100f))
                feel()
            }
            lastLevel = now
        }
    }
    private var levelOn = false

    private fun watchLevel(on: Boolean) {
        if (on == levelOn) return
        levelOn = on
        lastLevel = -1
        if (on) runCatching { service.registerReceiver(level, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } else runCatching { service.unregisterReceiver(level) }
    }

    private fun battery() = service.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    private fun percent(battery: Intent) = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)

    /** The charger came out: where the battery is, and what this charge gave. */
    private fun unplugged() {
        val from = plugged.also { plugged = null }
        if (!settings.on(Feature.CHARGING)) return
        val now = battery()?.let(::percent)?.takeIf { it >= 0 } ?: return
        val gained = from?.let { Charge.gained(it.first, now, SystemClock.elapsedRealtime() - it.second) }.orEmpty()
        alert(IslandCard("charging", service.getDrawable(R.drawable.ic_island_bolt), "Unplugged", gained, accent = GREY_TEXT, app = "Battery", level = now, fraction = now / 100f))
    }

    /** A gentle tap, when the person wants them. */
    private fun feel() {
        if (!settings.haptics) return
        val vibrator = service.getSystemService(android.os.Vibrator::class.java) ?: return
        runCatching { vibrator.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_DOUBLE_CLICK)) }
    }

    // MARK: The flashlight

    private val cameras = service.getSystemService(CameraManager::class.java)
    /** When the flashlight went on (wall clock), 0 while off. */
    private var torchSince = 0L
    private var torchId: String? = null
    private val torch = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, on: Boolean) {
            if (on == (torchSince > 0) && (!on || id == torchId)) return
            if (on) { torchId = id; torchSince = System.currentTimeMillis() } else if (id == torchId) torchSince = 0
            update()
        }
    }

    /** The camera with a flash, the one the flashlight is. */
    private fun flashCamera() = torchId ?: runCatching {
        cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    }.getOrNull()

    private fun setTorch(on: Boolean) {
        val id = flashCamera() ?: return
        runCatching { cameras.setTorchMode(id, on) }.onFailure {
            alert(IslandCard("torch-busy", service.getDrawable(R.drawable.ic_island_torch), "Flashlight", "The camera is in use", accent = AMBER))
        }
    }

    private fun torchCard(): IslandCard? = if (torchSince == 0L || !settings.on(Feature.TORCH)) null else
        IslandCard("torch", service.getDrawable(R.drawable.ic_island_torch), "Flashlight", since = torchSince, kind = HyperIsland.Kind.TIMER,
            persistent = true, accent = AMBER, buttons = listOf(IslandButton("Turn off", GREY) { setTorch(false) }))

    // MARK: The internet

    /** Said that the internet went, so its coming back is news. */
    private var offline = false
    private val connectivity = service.getSystemService(ConnectivityManager::class.java)
    /** A switch from Wi-Fi to mobile data drops the network for a moment: only a gap that lasts is said. */
    private val noInternet = Runnable {
        if (connectivity.activeNetwork != null || !settings.on(Feature.DEVICES)) return@Runnable
        offline = true
        alert(IslandCard("internet", service.getDrawable(R.drawable.ic_island_wifi), "No internet", "Wi-Fi and mobile data are off or out of reach", app = "Network", accent = RED_TEXT))
    }
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) { main.removeCallbacks(noInternet); main.postDelayed(noInternet, 4000) }
        override fun onAvailable(network: Network) {
            main.removeCallbacks(noInternet)
            if (!offline) return
            offline = false
            alert(IslandCard("internet", service.getDrawable(R.drawable.ic_island_wifi), "Back online", "", app = "Network", accent = DONE))
        }
    }

    /** What the phone itself says happened, from system broadcasts only: nothing is polled. */
    private val events = object : BroadcastReceiver() {
        private val last = HashMap<String, Long>()
        @android.annotation.SuppressLint("MissingPermission") // the device's name: in runCatching
        override fun onReceive(context: Context, intent: Intent) {
            if (isInitialStickyBroadcast || !settings.on(Feature.DEVICES)) return // (Android repeats the ringer's last change to each new listener: no news)
            val card = when (intent.action) {
                Intent.ACTION_BATTERY_LOW -> (battery()?.let(::percent) ?: -1).let { now ->
                    IslandCard("battery-low", service.getDrawable(R.drawable.ic_island_bolt), "Battery low", "Plug in soon", app = "Battery", accent = RED, level = now, fraction = if (now < 0) -1f else now / 100f)
                }
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    // The name needs the Bluetooth permission; without it the card says so in general words.
                    @Suppress("DEPRECATION") val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val name = runCatching { device?.name }.getOrNull().orEmpty()
                    // Every profile of one device says it, and a flaky one says it again and again: once in 10 s per device and way.
                    if (SystemClock.uptimeMillis() - (last["${intent.action}$name"] ?: -20_000L) < 10_000) return
                    last["${intent.action}$name"] = SystemClock.uptimeMillis()
                    val on = intent.action == BluetoothDevice.ACTION_ACL_CONNECTED
                    if (!on) worn.remove(device?.address)
                    val level = if (on) device?.let(Watch::battery) else null // most say it a few seconds later: [BUDS]
                    if (level != null) worn[device?.address.orEmpty()] = name to level
                    wornCard(device, name, if (on) "Connected" else "Disconnected", level, if (on) IslandTokens.INFO else GREY_TEXT)
                }
                BUDS -> {
                    @Suppress("DEPRECATION") val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                    val level = intent.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1)
                    if (level !in 0..100) return
                    val name = runCatching { device.name }.getOrNull().orEmpty()
                    val before = worn.put(device.address, name to level)?.second
                    // Its first word after connecting completes the card; from then on only running low is news.
                    if (before != null && !(level <= LOW && before > LOW)) return
                    wornCard(device, name, if (level <= LOW) "Battery low" else "Connected", level, if (level <= LOW) RED else IslandTokens.INFO)
                }
                android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    zenAt = SystemClock.uptimeMillis()
                    if (HyperIsland.supported()) return systemSays() // HyperOS says it in its own island already
                    val dnd = dndOn()
                    // One key with the ringer's: turning one on often moves the other, and it is one change to the person.
                    IslandCard("ringer", service.getDrawable(R.drawable.ic_island_dnd), if (dnd) "Do Not Disturb" else "Do Not Disturb off", if (dnd) "Notifications are silenced" else "Notifications are back", app = "Sound", accent = if (dnd) EMBER else DONE)
                }
                // Do Not Disturb silences the ringer too, either broadcast first: on HyperOS that is the one change its island says.
                AudioManager.RINGER_MODE_CHANGED_ACTION -> when (service.getSystemService(AudioManager::class.java).ringerMode) {
                    AudioManager.RINGER_MODE_SILENT -> IslandCard("ringer", service.getDrawable(R.drawable.ic_set_bell), "Silent", "No sound or vibration", app = "Sound", accent = AMBER)
                    AudioManager.RINGER_MODE_VIBRATE -> IslandCard("ringer", service.getDrawable(R.drawable.ic_set_bell), "Vibrate", "No sound", app = "Sound", accent = AMBER)
                    else -> IslandCard("ringer", service.getDrawable(R.drawable.ic_set_bell), "Ring", "Sound is on", app = "Sound", accent = DONE)
                }
                else -> return
            }
            // Do Not Disturb moves the ringer too, its broadcast before or after: on HyperOS, whose island says that
            // change, the ringer's card waits for both and goes if Do Not Disturb moved.
            if (card.key == "ringer" && intent.action == AudioManager.RINGER_MODE_CHANGED_ACTION && HyperIsland.supported()) {
                main.postDelayed({ if (!dndOn() && SystemClock.uptimeMillis() - zenAt > 1500) alert(card) }, 800)
                return
            }
            alert(card)
        }
    }

    /** What is connected over Bluetooth and says how full it is: its name and level, by address. */
    private val worn = LinkedHashMap<String, Pair<String, Int>>()

    @android.annotation.SuppressLint("MissingPermission") // its kind: in runCatching
    private fun wornCard(device: BluetoothDevice?, name: String, said: String, level: Int?, accent: Int): IslandCard {
        val kind = runCatching { device?.bluetoothClass?.deviceClass }.getOrNull()
        val buds = kind == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET || kind == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES || kind == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE
        return IslandCard("bluetooth", service.getDrawable(if (buds) R.drawable.ic_island_buds else R.drawable.ic_island_bluetooth), name.ifBlank { "Bluetooth device" }, said,
            app = if (name.isBlank()) "" else "Bluetooth", accent = accent, level = level ?: -1, fraction = if (level == null) -1f else level / 100f)
    }

    /** Prayer times, reminders and steps, each off until turned on. */
    private val wellness = IslandWellness(service, ::alert, ::drop) { update() }

    fun start() {
        runCatching { service.registerReceiver(events, IntentFilter(Intent.ACTION_BATTERY_LOW).apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION); addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }) }
        runCatching { service.registerReceiver(events, IntentFilter(BUDS), if (Build.VERSION.SDK_INT >= 33) Context.RECEIVER_EXPORTED else 0) }
        worn.putAll(Watch.levels(service)) // connected before Niro started
        runCatching { cameras.registerTorchCallback(torch, main) }
        runCatching { cameras.registerAvailabilityCallback(cameraUse, main) }
        // Called back on the main thread, like everything here.
        runCatching { connectivity.registerDefaultNetworkCallback(network, main) }
        android.util.Log.i("Niro", "island: ${mode(service)} (Xiaomi island ${HyperIsland.supported()}, allowed ${HyperIsland.allowed(service)}, overlay ${Settings.canDrawOverlays(service)})")
        HyperIsland.onButton = { i -> shown?.let { if (i >= 0) it.buttons.getOrNull(i)?.run?.invoke() else it.tap?.invoke() } }
        runCatching { service.registerReceiver(power, IntentFilter(Intent.ACTION_POWER_CONNECTED).apply { addAction(Intent.ACTION_POWER_DISCONNECTED) }) }
        if ((battery()?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0) watchLevel(true) // started while charging
        away = locked()
        runCatching { service.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }) }
        quiet()
        // A system island already up (a timer started before Niro) keeps the camera too.
        runCatching { service.activeNotifications }.getOrNull().orEmpty().filter {
            !(it.packageName == service.packageName && it.id == HyperIsland.ID) && settings.allows(it.packageName) && it.notification.extras.containsKey("miui.focus.param")
        }.mapTo(focus) { it.key }
        runCatching {
            sessionManager.addOnActiveSessionsChangedListener(onSessions, listener, main)
            track(sessionManager.getActiveSessions(listener))
        }
        sources.watch()
        wellness.start()
    }

    fun stop() {
        wellness.stop()
        runCatching { service.unregisterReceiver(power) }
        watchLevel(false)
        runCatching { cameras.unregisterTorchCallback(torch) }
        runCatching { cameras.unregisterAvailabilityCallback(cameraUse) }
        overlay.watchBars(false)
        runCatching { connectivity.unregisterNetworkCallback(network) }
        runCatching { service.unregisterReceiver(events) }
        runCatching { service.unregisterReceiver(screen) }
        runCatching { sessionManager.removeOnActiveSessionsChangedListener(onSessions) }
        sources.stop()
        sessions.forEach { it.unregisterCallback(callback) }
        sessions = emptyList()
        main.removeCallbacksAndMessages(null)
        overlay.detach()
        HyperIsland.onButton = null
        if (nativeUp) HyperIsland.cancel(service)
        nativeUp = false
        Quiet.apply(service, false)
    }

    /** [again]: it is only read once more (the phone was unlocked), and opens nothing. */
    fun posted(sbn: StatusBarNotification, again: Boolean = false) {
        if (sbn.packageName == service.packageName && sbn.id == HyperIsland.ID) return // our own island
        if (!settings.allows(sbn.packageName)) return
        val n = sbn.notification
        // An app with an island of its own (a Xiaomi focus notification) is not drawn twice, and the closed pill steps aside for it.
        if (n.extras.containsKey("miui.focus.param")) { if (focus.add(sbn.key)) update(); return }
        if (service.isCall(n)) return if (settings.on(Feature.CALLS)) call(sbn) else Unit
        val ranking = NotificationListenerService.Ranking()
        val ranked = service.currentRanking.getRanking(sbn.key, ranking)
        // On the lock screen the island shows what the lock screen would: nothing of a secret one, the app's name for a private one.
        val locked = locked()
        val override = if (ranked && Build.VERSION.SDK_INT >= 31) ranking.lockscreenVisibilityOverride else NO_OVERRIDE
        val visibility = if (override != NO_OVERRIDE) override else n.visibility
        if (locked && visibility == Notification.VISIBILITY_SECRET) return
        val preview = settings.preview(sbn.packageName)
        val hidden = (locked && (visibility == Notification.VISIBILITY_PRIVATE && !privateAllowed())) || settings.profile.hideContent || preview == Preview.APP
        val senderOnly = !hidden && preview == Preview.SENDER
        if (live(sbn, hidden, senderOnly)) return
        // Ongoing (music) and group summaries aren't alerts; a secret one says it shows nothing.
        if (sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.visibility == Notification.VISIBILITY_SECRET) return
        if (service.justReplied(sbn.key) && waiting.remove("n:${sbn.key}")) update() // answered, here or on the computer
        if (!settings.on(Feature.ALERTS) || service.justReplied(sbn.key)) return
        if (!ranked ||
            ranking.importance < android.app.NotificationManager.IMPORTANCE_DEFAULT || !ranking.matchesInterruptionFilter()) return
        val extras = n.extras
        val title = if (hidden) appName(sbn.packageName) else extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = if (hidden || senderOnly) "New notification" else extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val shownTitle = if (hidden) title else masked(sbn.packageName, title, title, text)
        val shownText = if (hidden) text else masked(sbn.packageName, text, title, text)
        if (title.isBlank() && text.isBlank()) return
        val before = seen.put(sbn.key, "$title\u0000$text")
        val picture = if (hidden) null else picture(n)
        val reply = if (hidden || locked) null else service.replyTo(sbn.key, n)
        val read = if (hidden || locked) null else n.actions.orEmpty().firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ && it.actionIntent != null }
        val buttons = (if (hidden || senderOnly) emptyList() else smartButtons(title, text, extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty())) +
            listOfNotNull(read?.let { IslandButton(it.title?.toString().orEmpty().ifBlank { "Mark as read" }, GREY, if (reply == null) 0 else R.drawable.ic_set_check) { service.launch(it.actionIntent); drop("n:${sbn.key}") } })
        val message = n.category == Notification.CATEGORY_MESSAGE || extras.getString(Notification.EXTRA_TEMPLATE).orEmpty().contains("MessagingStyle")
        // A chat's notification is posted again with each message: the same card counts them instead of a new one each time.
        val count = if (!message || hidden) 0 else maxOf(extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.size ?: 0, n.number)
        val named = if (count > 1 && !shownTitle.trimEnd().endsWith(")")) "$shownTitle ($count)" else shownTitle
        val card = IslandCard("n:${sbn.key}", picture ?: appIcon(sbn.packageName), named.ifBlank { shownText }, if (title.isBlank()) "" else shownText, tap = { alert = null; service.open(sbn.key) }, open = n.contentIntent,
            kind = if (message) HyperIsland.Kind.MESSAGE else HyperIsland.Kind.TEXT, buttons = buttons, reply = reply,
            replies = if (reply == null) emptyList() else (service.choices(n) + (if (ranked) ranking.smartReplies.map { it.toString() } else emptyList()) + ANSWERS).distinct().take(6),
            app = appName(sbn.packageName), time = sbn.postTime, accent = IslandTokens.onDark(n.color, Color.WHITE),
            pill = if (message) listOf(shownTitle.substringBefore(':').trim().substringBefore(' '), "${count.coerceAtLeast(1)}").filter { it.isNotEmpty() } else emptyList(),
            full = if (hidden || senderOnly) "" else full(sbn.packageName, extras, title))
        if (!again && before != "$title\u0000$text" && !Live.quiet(before != null, n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0, n.group)) return alert(card)
        // Its card says the new words (or has the reply that came after them) while it is up; none opens for them.
        val at = stack.indexOfFirst { it.key == card.key }
        if (at >= 0) stack[at] = card
        if (waiting.update(card.key, card) || at >= 0) update()
    }

    /** All a notification says: a chat's last messages, a mail app's lines or its long text, each masked as its short text is. */
    private fun full(pkg: String, extras: android.os.Bundle, title: String): String {
        @Suppress("DEPRECATION") val messages = Notification.MessagingStyle.Message.getMessagesFromBundleArray(extras.getParcelableArray(Notification.EXTRA_MESSAGES))
        return Live.full(messages.map { it.senderPerson?.name?.toString().orEmpty() to it.text?.toString().orEmpty() }, extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION),
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().map { it.toString() }, extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty())
            .joinToString("\n") { masked(pkg, it, title, it) }.let { masked(pkg, it, title, it) } // again as one: a code may stand a line under its words
    }

    fun removed(sbn: StatusBarNotification) {
        if (focus.remove(sbn.key)) update()
        seen.remove(sbn.key)
        stages.remove(sbn.key)
        estimates.remove(sbn.key)
        drawn.remove(sbn.key)
        done.remove(sbn.key)
        if (callKey == sbn.key) { call = null; callKey = null; update() }
        else {
            val was = lives.remove(sbn.key) != null
            val said = stack.removeAll { it.key == "n:${sbn.key}" || (was && it.key == "live:${sbn.key}") }
            if (waiting.remove("n:${sbn.key}") || was || said) update()
        }
    }

    /** Whether the user lets the lock screen show the content of private notifications. */
    private fun privateAllowed() = Settings.Secure.getInt(service.contentResolver, "lock_screen_allow_private_notifications", 1) != 0

    private fun appName(pkg: String) = runCatching {
        service.packageManager.getApplicationLabel(service.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /**
     * A notification that stays and changes while something goes on (a route, a timer, a download) is not an
     * alert: it is a card of its own for as long as it lives. True when it was one (shown or not: off is off).
     * [hidden] shows only its app, and how far it is; [senderOnly] its title too.
     */
    private fun live(sbn: StatusBarNotification, hidden: Boolean, senderOnly: Boolean): Boolean {
        val n = sbn.notification
        val e = n.extras
        fun str(key: String) = e.getCharSequence(key)?.toString()?.trim().orEmpty()
        val title = str(Notification.EXTRA_TITLE).ifEmpty { str(Notification.EXTRA_TITLE_BIG) }
        val text = str(Notification.EXTRA_TEXT).ifEmpty { str(Notification.EXTRA_BIG_TEXT) }
        if ((sbn.packageName in Delivery.APPS || (sbn.packageName == service.packageName && e.getBoolean(DEMO_ORDER))) && delivery(sbn, title, text, hidden || senderOnly)) return true
        val signals = Live.Signals(
            pkg = sbn.packageName, category = n.category, template = e.getString(Notification.EXTRA_TEMPLATE).orEmpty(),
            showsChronometer = e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER), whenMs = n.`when`,
            progressMax = e.getInt(Notification.EXTRA_PROGRESS_MAX), progress = e.getInt(Notification.EXTRA_PROGRESS),
            indeterminate = e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE), ongoing = sbn.isOngoing, channelId = n.channelId,
            title = title, text = text, subText = str(Notification.EXTRA_SUB_TEXT), infoText = str(Notification.EXTRA_INFO_TEXT),
            promoted = n.flags and PROMOTED != 0 || e.getBoolean("android.requestPromotedOngoing"),
        )
        val shown = if (hidden) "" else title
        val said = if (hidden || senderOnly) "" else text
        val kind = Live.kind(signals) ?: return finished(sbn, signals, if (hidden) appName(sbn.packageName) else title)
        val feature = when (kind) { Live.Kind.NAVIGATION -> Feature.NAVIGATION; Live.Kind.TIMER -> Feature.TIMERS; Live.Kind.PROGRESS -> Feature.PROGRESS; Live.Kind.DELIVERY -> Feature.DELIVERY }
        if (!settings.on(feature)) return true
        val key = "live:${sbn.key}"
        val app = appName(sbn.packageName)
        // The app's own symbol for it (a download's arrow) marks how far it is.
        val glyph = lives[sbn.key]?.card?.glyph ?: runCatching { n.smallIcon?.loadDrawable(service) }.getOrNull()
        val color = IslandTokens.onDark(n.color, EMBER)
        val picture = picture(n).takeUnless { hidden } ?: appIcon(sbn.packageName)
        val buttons = if (hidden || senderOnly) emptyList() else actionButtons(n)
        val card = when (kind) {
            Live.Kind.PROGRESS -> {
                val p = Live.progress(signals)
                // A finished download shows its tick for a moment and goes; its notification stays.
                if (p.finished && !done.add(sbn.key)) { lives.remove(sbn.key); update(); return true }
                if (p.finished) main.postDelayed({ if (lives.remove(sbn.key) != null) update() }, ALERT_MS)
                IslandCard(key, picture, shown.ifBlank { said.ifBlank { app } }, said.takeIf { shown.isNotBlank() }.orEmpty(), open = n.contentIntent, kind = HyperIsland.Kind.PROGRESS,
                    app = if (shown.isBlank() && said.isBlank()) "" else app, glyph = glyph,
                    percent = if (p.indeterminate) -1 else p.percent, finished = p.finished,
                    accent = if (p.finished) DONE else color, fraction = if (p.finished) 1f else if (p.indeterminate) -1f else p.percent / 100f,
                    buttons = if (p.finished) emptyList() else buttons, pill = listOf(str(CRITICAL)).filter { it.isNotEmpty() && !p.finished && !hidden && !senderOnly })
            }
            Live.Kind.DELIVERY -> return false // made by [delivery], never by [Live.kind]
            Live.Kind.TIMER -> {
                val down = e.getBoolean("android.chronometerCountDown") || n.`when` > System.currentTimeMillis()
                IslandCard(key, picture, shown.ifBlank { app }, "", app = if (shown.isBlank()) "" else app,
                    since = if (down) 0 else n.`when`, until = if (down) n.`when` else 0, open = n.contentIntent,
                    kind = HyperIsland.Kind.TIMER, persistent = true, accent = AMBER, buttons = buttons)
            }
            Live.Kind.NAVIGATION -> {
                // Its title is a street, not who it is from.
                fun step(key: String) = if (hidden || senderOnly) "" else str(key)
                val nav = Live.nav(if (senderOnly) "" else shown, step(Notification.EXTRA_TEXT), step(Notification.EXTRA_BIG_TEXT), step(Notification.EXTRA_SUB_TEXT),
                    signals.progressMax, signals.progress, app)
                // The app's own picture is its arrow when it sends one; else the words say which way.
                val arrow = if (n.getLargeIcon() == null) Live.turn(nav.instruction)?.let(::arrow) else null
                IslandCard(key, arrow ?: picture, nav.instruction, listOf(nav.distance, nav.eta).filter { it.isNotEmpty() }.joinToString(" • "), open = n.contentIntent, kind = HyperIsland.Kind.NAV, distance = nav.distance, eta = nav.eta,
                    app = if (hidden || senderOnly) "" else app, glyph = glyph, symbol = arrow != null, percent = nav.percent, persistent = true, accent = color, fraction = if (nav.percent < 0) -1f else nav.percent / 100f, buttons = buttons)
            }
        }
        val old = lives[sbn.key]
        val fresh = old == null
        lives[sbn.key] = LiveCard(kind, card, old?.at ?: SystemClock.uptimeMillis()) // since it began: two downloads would take the pill from each other at each step
        // One island, one card: a new timer or route behind a more urgent one is said once, then waits its turn.
        if (alert?.key == key) alert = card
        if (fresh && kind != Live.Kind.PROGRESS && (live() !== card || mode(service) == Mode.OVERLAY)) alert(card) else update()
        return true
    }

    /**
     * An order of a delivery app: a card with its stage that follows the order. Its offers stay off the island unless
     * asked for; anything else of the app (a message from the driver) is an ordinary alert. True when taken here.
     */
    private fun delivery(sbn: StatusBarNotification, title: String, text: String, hidden: Boolean): Boolean {
        val n = sbn.notification
        if (Delivery.offers(n.channelId)) return !settings.on(Feature.PROMOS)
        val lines = Drawn.read(service, n)
        val own = Delivery.drawn(lines)
        val order = own?.takeIf { title.isEmpty() && text.isEmpty() }
        val words = if (order != null) order.status else "$title\n$text"
        // "Arriving by 18:20" and no more says no stage: it is still at the last one.
        val stage = Delivery.stage(words, sbn.packageName) ?: stages[sbn.key]?.takeIf { order != null && Delivery.arrival(words) != null }?.let { at -> Delivery.Stage.entries.firstOrNull { it.name == at } }
        if (order == null && stage == null) return !settings.on(Feature.PROMOS) && Delivery.promo(words)
        if (!settings.on(Feature.DELIVERY)) return true
        fun sameApp(key: String) = key != sbn.key && key.split('|').getOrNull(1) == sbn.packageName
        if (order == null && drawn.any(::sameApp)) return false // its running order is on the island already
        if (order != null && drawn.add(sbn.key) || sbn.packageName in Delivery.SHOPS) lives.entries.removeAll { it.value.kind == Live.Kind.DELIVERY && it.key !in drawn && sameApp(it.key) }
        val done = stage == Delivery.Stage.DELIVERED
        // What the app says of the driver: the plate and when they arrive, wherever its words have them, its own picture (often the driver's).
        fun str(key: String) = n.extras.getCharSequence(key)?.toString().orEmpty()
        val here = done || stage == Delivery.Stage.ARRIVED
        val now = if (hidden || here) "" else own?.arrival.orEmpty().ifEmpty {
            listOf(words, str(CRITICAL), str(Notification.EXTRA_BIG_TEXT), str(Notification.EXTRA_SUB_TEXT)).firstNotNullOfOrNull(Delivery::arrival).orEmpty()
        }
        // An app may stop saying when, once the food is with the driver: its last time stays, as the time of day it meant.
        if (now.isNotEmpty()) estimates[sbn.key] = java.time.LocalTime.now().let { Delivery.clock(now, it.hour * 60 + it.minute) }
        else if (BuildConfig.DEBUG && !hidden && !here) android.util.Log.i("Niro", "island: an order says no time: " + (lines + ("words" to words)).joinToString { (id, said) ->
            "$id=" + said.replace(Regex("\\p{L}"), "a").replace(Regex("\\d"), "9") }) // its shape only: whose words these are is nobody's business
        val kept = if (now.isEmpty() && !hidden && !here) estimates[sbn.key].orEmpty() else ""
        val arrival = now.ifEmpty { kept }
        val window = order?.window.orEmpty().ifEmpty { arrival }.takeIf { it.isNotEmpty() && it !in words }
        val about = if (hidden) "" else (listOfNotNull(window?.let { service.getString(if (kept.isEmpty()) R.string.isl_arrives else R.string.isl_last_estimate, it) }, Delivery.plate(words)) + order?.about.orEmpty()).joinToString(" · ")
        val app = if (hidden) "" else listOf(appName(sbn.packageName), order?.place.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        val picture = picture(n).takeUnless { hidden }
        // The app's own words where it has them; a stage only places the order on its line.
        val said = if (hidden) appName(sbn.packageName) else order?.status ?: stage?.label ?: service.getString(R.string.isl_order)
        val card = IslandCard("live:${sbn.key}", picture ?: appIcon(sbn.packageName), said, about, open = n.contentIntent,
            kind = HyperIsland.Kind.PROGRESS, percent = stage?.let { (it.fraction * 100).toInt() } ?: -1, finished = done, persistent = !done, eta = arrival, buttons = if (hidden) emptyList() else actionButtons(n),
            accent = if (done) DONE else IslandTokens.onDark(n.color, EMBER), fraction = stage?.fraction ?: -1f, app = app,
            stages = if (stage != null) Delivery.STEPS else 0, glyph = if (hidden) null else glyph(stage))
        val old = lives[sbn.key]
        val fresh = old == null
        val at = stage?.name ?: words.filterNot { it.isDigit() } // minutes counting down are no news
        val moved = stages.put(sbn.key, at) != at
        if (done) { lives.remove(sbn.key); if (moved) alert(card) else update(); return true } // said once, and the order is over
        lives[sbn.key] = LiveCard(Live.Kind.DELIVERY, card, old?.at ?: SystemClock.uptimeMillis())
        if (fresh || moved) alert(card) else update()
        return true
    }

    private fun glyph(stage: Delivery.Stage?): Drawable? = when (stage) {
        Delivery.Stage.FINDING -> R.drawable.ic_island_find
        Delivery.Stage.PREPARING -> R.drawable.ic_island_pot
        Delivery.Stage.ACCEPTED, Delivery.Stage.DELIVERING -> R.drawable.ic_island_scooter
        Delivery.Stage.ARRIVED -> R.drawable.ic_turn_arrive
        Delivery.Stage.READY -> R.drawable.ic_island_cup
        Delivery.Stage.DELIVERED -> R.drawable.ic_set_check
        null -> null
    }?.let(service::getDrawable)

    /**
     * A download whose notification stops showing progress: done, its tick is said for a moment like any alert (true). Paused or
     * failed, its card goes and the notification is one like any other.
     */
    private fun finished(sbn: StatusBarNotification, signals: Live.Signals, title: String): Boolean {
        val was = lives[sbn.key]?.takeIf { it.kind == Live.Kind.PROGRESS } ?: return false
        lives.remove(sbn.key)
        if (!Live.done(signals, was.card.percent)) { update(); return false }
        done.add(sbn.key)
        val n = sbn.notification
        alert(IslandCard(was.card.key, was.card.icon, title.ifBlank { was.card.title }, "", app = was.card.app, open = n.contentIntent,
            kind = HyperIsland.Kind.PROGRESS, percent = 100, finished = true, accent = DONE, fraction = 1f))
        update()
        return true
    }

    /** The arrow of a [turn]; null for a roundabout, whose exit the words do not say the direction of. */
    private fun arrow(turn: Live.Turn): Drawable? {
        return service.getDrawable(when (turn) {
            Live.Turn.ROUNDABOUT -> return null
            Live.Turn.UTURN -> R.drawable.ic_turn_back
            Live.Turn.ARRIVE -> R.drawable.ic_turn_arrive
            Live.Turn.SLIGHT_LEFT -> R.drawable.ic_turn_slight_left
            Live.Turn.SLIGHT_RIGHT -> R.drawable.ic_turn_slight_right
            Live.Turn.SHARP_LEFT -> R.drawable.ic_turn_sharp_left
            Live.Turn.SHARP_RIGHT -> R.drawable.ic_turn_sharp_right
            Live.Turn.LEFT -> R.drawable.ic_turn_left
            Live.Turn.RIGHT -> R.drawable.ic_turn_right
            Live.Turn.STRAIGHT -> R.drawable.ic_turn_ahead
        })
    }

    /** The notification's own buttons (a route's "Exit", a timer's "Stop"), at most two, as the island's. */
    private fun actionButtons(n: Notification) = n.actions.orEmpty().filter { it.actionIntent != null && !it.title.isNullOrBlank() }.take(2).map {
        val pending = it.actionIntent
        IslandButton(it.title.toString(), GREY, open = pending, type = HyperIsland.typeOf(pending)) { service.launch(pending) }
    }

    /** What is going on that matters most: a route, then a timer, then a download; the newest of a kind. */
    private fun live(): IslandCard? = lives.values.sortedWith(compareBy<LiveCard>({ it.kind.ordinal }, { -it.at })).firstOrNull()?.card

    /** A code to copy, a link to open, a number to call, a parcel to track, a place to go: buttons for what the text holds. */
    private fun smartButtons(title: String, text: String, bigText: String): List<IslandButton> {
        val found = SmartActionsExtractor.extract(listOf(title, text.takeIf { it.isNotBlank() } ?: bigText, bigText.takeIf { it != text }.orEmpty())
            .filter { it.isNotBlank() }.joinToString("\n"), settings.smart(), maxActions = 2)
        return found.map { smartButton(it) }
    }

    /** [part] of a notification as the island may show it: no sign-in code (unless allowed), no sums or account numbers of a bank. */
    private fun masked(pkg: String, part: String, title: String, text: String): String {
        val code = if (!settings.masksCodes()) null else SmartActionsExtractor.extract("$title\n$text",
            SmartActionsConfig(enabled = true, otp = true, url = false, phone = false, tracking = false, navigation = false)).firstOrNull()
        val safe = if (code == null) part else Sensitive.code(part, code.target)
        return if (Sensitive.finance(pkg)) Sensitive.money(safe) else safe
    }

    private fun smartButton(a: SmartAction): IslandButton {
        fun view(action: String, uri: String, label: String): IslandButton {
            val intent = Intent(action, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(service, uri.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return IslandButton(label, GREY, open = pending) { runCatching { service.startActivity(intent) } }
        }
        return when (a.type) {
            SmartActionType.OTP -> IslandButton(if (settings.masksCodes()) "Copy code" else "Copy ${a.value}", GREY) {
                service.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", a.target).apply {
                    // Keeps the code out of the clipboard preview the system shows (Android 13 and up).
                    if (Build.VERSION.SDK_INT >= 33) description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                })
            }
            SmartActionType.URL -> view(Intent.ACTION_VIEW, a.target, "Open link")
            SmartActionType.PHONE -> view(Intent.ACTION_DIAL, "tel:${a.target}", "Call")
            SmartActionType.TRACKING -> view(Intent.ACTION_VIEW, a.target, "Track ${a.carrier ?: "parcel"}")
            SmartActionType.NAVIGATION -> view(Intent.ACTION_VIEW, a.target, "Directions")
        }
    }

    /** A charger plugged in: how full the battery is and how fast it fills, said for a few seconds. */
    private fun charging() {
        if (!settings.on(Feature.CHARGING)) return
        val battery = battery() ?: return
        val level = percent(battery)
        if (battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0 || level < 0) return
        // shortcut: the current is read in microamps as most phones give it; one that does not gives a wrong or no figure, then none is shown.
        val microamps = abs(service.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW))
        val watts = microamps / 1e6 * battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) / 1e3
        val celsius = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) / 10.0
        // "≈": worked out from the current and the voltage the battery reports, not measured at the plug.
        // Android's own guess at the time to full, when it has one (-1 while it learns the charger).
        val full = service.getSystemService(BatteryManager::class.java).computeChargeTimeRemaining()
        alert(IslandCard("charging", service.getDrawable(R.drawable.ic_island_bolt), "Charging",
            listOfNotNull(Charge.full(full).takeIf { it.isNotEmpty() }, "≈%.0f W".format(watts).takeIf { watts in 1.0..250.0 },
                "%.0f °C".format(celsius).takeIf { celsius in 0.0..80.0 }).joinToString(" · "),
            app = "Battery", accent = DONE, fraction = level / 100f, level = level))
    }

    /** A computer connected to the phone: said once a minute at most, and not over Niro's own screen that shows it. */
    fun linked() {
        val now = SystemClock.uptimeMillis()
        if (now - lastLinked < LINKED_EVERY_MS) return
        lastLinked = now
        if (!PcScreen.open) alert(IslandCard("niro", appIcon(service.packageName), "Niro Control", "Connected to your computer"))
    }

    private fun call(sbn: StatusBarNotification) {
        val n = sbn.notification
        val extras = n.extras
        val type = extras.getInt(NotificationMirror.EXTRA_CALL_TYPE)
        @Suppress("DEPRECATION") val person = extras.getParcelable<android.app.Person>("android.callPerson")
        val name = (person?.name ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty().ifBlank { "Unknown" }
        val can = NotificationMirror.CALL_INTENTS.filter { service.callIntent(n, it.second) != null }.map { it.first }
        fun button(action: String, label: String, color: Int, icon: Int) =
            if (action in can) IslandButton(label, color, icon) { service.callAction(sbn.key, action) } else null
        val ringing = type != 2
        val since = if (!ringing && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) n.`when` else 0L
        callKey = sbn.key
        if (ringing) overlay.cancelReply()
        call = IslandCard("call:$type", runCatching { person?.icon?.loadDrawable(service) }.getOrNull() ?: appIcon(sbn.packageName), name,
            if (ringing) (if (type == 3) "Screening call" else "Incoming call") else if (since > 0) "" else "On call", since = since,
            kind = if (since > 0) HyperIsland.Kind.TIMER else HyperIsland.Kind.TEXT, persistent = true, accent = DONE, app = appName(sbn.packageName), ringing = ringing, open = n.contentIntent,
            buttons = if (ringing) listOfNotNull(button("decline", "Decline", RED, R.drawable.ic_island_call_end), button("answer", "Answer", GREEN, R.drawable.ic_island_call))
                else listOfNotNull(button("hangup", "Hang up", RED, R.drawable.ic_island_call_end)))
        update()
    }

    private fun track(list: List<MediaController>) {
        sessions.forEach { it.unregisterCallback(callback) }
        sessions = list
        list.forEach { it.registerCallback(callback, main) }
        update()
    }

    private fun playing(c: MediaController) = c.playbackState?.state.let { it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING }

    private fun player() = sessions.firstOrNull(::playing) ?: sessions.firstOrNull()

    private fun music(): IslandCard? {
        if (!settings.on(Feature.MUSIC)) return null
        val player = player() ?: return null
        val meta = player.metadata ?: return null
        val song = (meta.getString(MediaMetadata.METADATA_KEY_TITLE) ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))
            ?.takeIf { it.isNotBlank() } ?: return null
        // A new song opens its buttons for a moment where the pill takes no tap: in the status bar, without [IslandOnTop].
        val track = "${player.packageName}\u0000$song"
        if (track != lastTrack) { lastTrack = track; if (playing(player) && lives.isEmpty() && IslandOnTop.instance == null && !settings.below) peek() }
        val open = SystemClock.uptimeMillis() < openUntil
        if (!playing(player) && !open) return null
        val cover = (meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART))
            ?.let { BitmapDrawable(service.resources, it) } ?: appIcon(player.packageName)
        val own = mode(service) == Mode.OVERLAY
        if (track != tintOf) { tintOf = track; tint = vivid(cover); playerName = appName(player.packageName) }
        if (!open && !own) return IslandCard("music", cover, song, compact = true, tap = { holdOpen() }, open = player.sessionActivity)
        fun control(label: String, res: Int, run: () -> Unit) = IslandButton(label, Color.TRANSPARENT, res) { holdOpen(); run() }
        val controls = player.transportControls
        // Only what the player says it can do; one that says nothing at all gets all three, as before.
        val actions = player.playbackState?.actions ?: 0L
        fun can(action: Long) = actions == 0L || actions and action != 0L
        return IslandCard(if (own) "music" else "music-open", cover, song,
            listOf(MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM).mapNotNull { meta.getString(it)?.takeIf(String::isNotBlank) }.distinct().joinToString(" · "),
            buttons = listOfNotNull(
                control("Previous", R.drawable.ic_island_prev) { controls.skipToPrevious() }.takeIf { can(PlaybackState.ACTION_SKIP_TO_PREVIOUS) },
                if (playing(player)) control("Pause", R.drawable.ic_island_pause) { controls.pause() }
                    else control("Play", R.drawable.ic_island_play) { controls.play() },
                control("Next", R.drawable.ic_island_next) { controls.skipToNext() }.takeIf { can(PlaybackState.ACTION_SKIP_TO_NEXT) },
            ),
            app = playerName, accent = tint, player = IslandPlayer(playing(player), position(player), meta.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
                if ((player.playbackState?.actions ?: 0) and PlaybackState.ACTION_SEEK_TO != 0L) { to -> holdOpen(); controls.seekTo(to) } else null),
            tap = { player.sessionActivity?.let { service.launch(it) } }, open = player.sessionActivity,
            music = HyperIsland.Music(position(player), meta.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
                listOf(android.R.drawable.ic_media_previous, if (playing(player)) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    android.R.drawable.ic_media_next)))
    }

    /** Where the song is now: the last position the player said, and the time it has played since. */
    private fun position(c: MediaController): Long {
        val state = c.playbackState ?: return 0
        if (!playing(c)) return state.position
        return state.position + ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
    }

    private fun peek() {
        openUntil = SystemClock.uptimeMillis() + OPEN_MS
        main.removeCallbacks(refresh)
        main.postDelayed(refresh, OPEN_MS)
    }

    private var tint = Color.WHITE
    private var tintOf = ""
    private var playerName = ""

    /** The cover's strongest colour, light enough to read on black; white for a grey one. */
    private fun vivid(cover: Drawable?): Int {
        val small = runCatching { cover?.toBitmap(12) }.getOrNull() ?: return Color.WHITE
        val hsv = FloatArray(3)
        val best = (0 until 144).map { small.getPixel(it % 12, it / 12) }.maxByOrNull { Color.colorToHSV(it, hsv); hsv[1] * hsv[2] } ?: return Color.WHITE
        Color.colorToHSV(best, hsv)
        if (hsv[1] < 0.2f) return Color.WHITE
        return Color.HSVToColor(floatArrayOf(hsv[0], hsv[1].coerceAtMost(0.6f), 1f))
    }

    private fun Drawable.toBitmap(size: Int): Bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
        val old = copyBounds(); setBounds(0, 0, size, size); draw(Canvas(it)); bounds = old
    }

    private fun holdOpen() { peek(); update() }

    private fun alert(card: IslandCard) {
        // Nobody sees it with the screen off, and a call has the island already; in full screen only what is urgent shows. A message then waits on the pill.
        val unseen = call != null || !service.getSystemService(PowerManager::class.java).isInteractive
        if (unseen || (immersed() && !urgent(card))) {
            if (keeps(card)) waiting.add(card.key, card)
            return if (unseen) Unit else update() // what it says may still colour the dot
        }
        alert = card
        expire(if (card.buttons.isEmpty() && card.reply == null) ALERT_MS else BUTTONS_MS)
        update()
    }

    private fun opened() = alert != null || call?.ringing == true || SystemClock.uptimeMillis() < openUntil

    /** Everything going on, the one to show first. */
    private fun ordered(): List<Activities.Item<IslandCard>> = Activities.order(buildList {
        call?.let { add(Activities.Item(it.key, Activities.Weight.CALL, 0, it)) }
        lives.values.forEach { add(Activities.Item(it.card.key, when (it.kind) {
            Live.Kind.NAVIGATION -> Activities.Weight.NAVIGATION
            Live.Kind.TIMER -> Activities.Weight.TIMER
            Live.Kind.PROGRESS -> Activities.Weight.PROGRESS
            Live.Kind.DELIVERY -> Activities.Weight.DELIVERY
        }, it.at, it.card)) }
        pomodoroCard()?.let { add(Activities.Item("pomodoro", Activities.Weight.POMODORO, 0, it)) }
        wellness.card()?.let { add(Activities.Item(it.key, Activities.Weight.TIMER, 0, it)) }
        stopwatchCard()?.let { add(Activities.Item("stopwatch", Activities.Weight.TIMER, 0, it)) }
        torchCard()?.let { add(Activities.Item("torch", Activities.Weight.TORCH, 0, it)) }
        waitingCard()?.let { add(Activities.Item(it.key, Activities.Weight.MESSAGE, 0, it)) }
        music()?.let { add(Activities.Item("music", Activities.Weight.MUSIC, 0, it)) }
        addAll(sources.items())
    }, chosen)

    // MARK: Focus timer

    /** Work or rest, and the clock times it runs between. Lost if the service restarts. */
    private class Pomo(val focus: Boolean, val from: Long, val until: Long)
    private var pomo: Pomo? = null

    private fun phase(focus: Boolean): Pomo {
        val now = System.currentTimeMillis()
        return Pomo(focus, now, now + (if (focus) FOCUS_MIN else BREAK_MIN) * 60_000L)
    }

    /** Ends a part and begins the other, said once. */
    private val pomoStep: Runnable = Runnable {
        val done = pomo ?: return@Runnable
        val next = phase(!done.focus).also { pomo = it }
        main.postDelayed(pomoStep, next.until - next.from)
        feel()
        alert(IslandCard("pomodoro-done", service.getDrawable(R.drawable.ic_island_focus), if (done.focus) "Focus done" else "Break over",
            if (done.focus) "Rest for $BREAK_MIN minutes" else "Back to focus", app = "Focus timer", accent = if (done.focus) DONE else AMBER))
    }

    fun pomodoro(on: Boolean) {
        main.removeCallbacks(pomoStep)
        pomo = if (on) phase(true) else null
        pomo?.let { main.postDelayed(pomoStep, it.until - it.from) }
        update()
    }

    private fun pomodoroCard(): IslandCard? {
        val p = pomo ?: return null
        return IslandCard("pomodoro", service.getDrawable(R.drawable.ic_island_focus), if (p.focus) "Focus" else "Break", app = "Focus timer", from = p.from, until = p.until, kind = HyperIsland.Kind.TIMER,
            persistent = true, accent = if (p.focus) AMBER else DONE, buttons = listOf(IslandButton("Stop", GREY) { pomodoro(false) }))
    }

    // MARK: Stopwatch

    /** Started at [start] (wall clock, moved on by each pause), stopped at [paused] (0 while it runs). Lost if the service restarts. */
    private class Stopwatch(val start: Long, val paused: Long = 0, val laps: Int = 0, val split: Long = 0) {
        fun elapsed(now: Long) = (if (paused > 0) paused else now) - start
    }
    private var stopwatch: Stopwatch? = null

    private fun stopwatchCard(): IslandCard? {
        val w = stopwatch ?: return null
        val now = System.currentTimeMillis()
        fun set(to: Stopwatch?) { stopwatch = to; update() }
        val buttons = if (w.paused > 0) listOf(IslandButton("Resume", GREY) { set(Stopwatch(w.start + System.currentTimeMillis() - w.paused, 0, w.laps, w.split)) }, IslandButton("Reset", GREY) { set(null) })
            else listOf(IslandButton("Pause", GREY) { set(Stopwatch(w.start, System.currentTimeMillis(), w.laps, w.split)) },
                IslandButton("Lap", GREY) { set(Stopwatch(w.start, 0, w.laps + 1, System.currentTimeMillis() - w.start)) }, IslandButton("Reset", GREY) { set(null) })
        val lap = if (w.laps > 0) "Lap ${w.laps} at ${clockText(w.split)}" else ""
        // Paused, the closed pill shows the time it stopped at: there is no clock to run.
        return if (w.paused > 0) IslandCard("stopwatch", service.getDrawable(R.drawable.ic_island_stopwatch), "Stopwatch", figure = clockText(w.elapsed(now)), sub = listOf("Paused", lap).filter { it.isNotEmpty() }.joinToString(" · "),
            persistent = true, accent = AMBER, buttons = buttons)
        else IslandCard("stopwatch", service.getDrawable(R.drawable.ic_island_stopwatch), lap.ifEmpty { "Stopwatch" }, since = w.start, kind = HyperIsland.Kind.TIMER,
            persistent = true, accent = AMBER, buttons = buttons)
    }

    private fun clockText(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        // As the running clock writes it, so pausing does not change how it looks.
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
    }

    // MARK: Quick actions

    /** What a touch on the empty pill opens: things one reaches for, each closing the panel. */
    private fun quick() {
        fun go(label: String, icon: Int, on: Boolean = false, run: () -> Unit) = IslandButton(label, if (on) EMBER else GREY, icon) { unquick(); run() }
        fun open(intent: Intent) = runCatching { service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        val battery = battery()
        val power = battery?.let(::percent)?.takeIf { it >= 0 }?.let { "Battery $it%" + if (battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0) ", charging" else "" }.orEmpty()
        val today = android.text.format.DateUtils.formatDateTime(service, System.currentTimeMillis(), android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_NO_YEAR)
        alert(IslandCard(QUICK, appIcon(service.packageName), today, (listOf(power) + worn.values.map { (name, level) -> "$name $level%" } + wellness.stepsLine()).filter { it.isNotBlank() }.joinToString(" · "), buttons = listOfNotNull(
            go(if (torchSince > 0) "Flashlight off" else "Flashlight", R.drawable.ic_island_torch, torchSince > 0) { setTorch(torchSince == 0L) }.takeIf { flashCamera() != null },
            // The clock app runs it: it rings when the phone sleeps, and its notification is the island's timer card.
            go("Timer, 5 minutes", R.drawable.ic_island_timer) {
                if (!open(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, 300).putExtra(AlarmClock.EXTRA_SKIP_UI, true)))
                    alert(IslandCard("no-timer", service.getDrawable(R.drawable.ic_island_timer), "Timer", "No clock app here takes timers", accent = AMBER))
            },
            go(if (stopwatch == null) "Stopwatch" else "Stopwatch reset", R.drawable.ic_island_stopwatch, stopwatch != null) { stopwatch = if (stopwatch == null) Stopwatch(System.currentTimeMillis()) else null; update() },
            go(if (pomo == null) "Focus timer" else "Stop focus", R.drawable.ic_island_focus, pomo != null) { pomodoro(pomo == null) },
            go("Camera", R.drawable.ic_island_camera) { open(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)) },
            go("Internet", R.drawable.ic_island_wifi) { open(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) },
            go("Bluetooth", R.drawable.ic_island_bluetooth) { open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
            // Once the panel is gone, or it would be in the picture.
            IslandOnTop.instance?.let { top -> go("Screenshot", R.drawable.ic_island_screenshot) { main.postDelayed({ top.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) }, 700) } },
        )))
        main.removeCallbacks(clearAlert); main.postDelayed(clearAlert, QUICK_MS)
    }

    private fun unquick() = drop(QUICK)

    /** Takes the card of [key] away, said or waiting. */
    private fun drop(key: String) {
        if (waiting.remove(key) or stack.removeAll { it.key == key }) update()
    }

    // MARK: Calibrating

    /** Until when the empty pill shows anyway, so the person sees where it goes while they move it. */
    private var previewUntil = 0L

    /** While the person sets the place or the look: a symbol and the time, to hold beside the status bar's own clock and icons. */
    private fun previewCard() = if (SystemClock.uptimeMillis() >= previewUntil || mode(service) != Mode.OVERLAY) null else
        IslandCard("preview", service.getDrawable(R.drawable.ic_island_timer), android.text.format.DateFormat.getTimeFormat(service).format(java.util.Date()))

    /** The settings' preview: a sample drawn by the real island, said to be one, never mixed with what goes on. */
    private var sampled: Pair<IslandCard, IslandCard?>? = null
    private var sampleUntil = 0L

    /**
     * Shows a sample of [kind] (music, charging, call, message, timer, route, delivery, download, bluetooth, multi,
     * speed, volume, screenshot, meeting, prayer, water, stand, steps; anything else: the empty pill) for [PREVIEW_MS],
     * opened when [open]. Its words say "Sample": no device data.
     */
    /** Debug builds: the overlay's geometry guides on or off ([IslandOverlay.guides]). */
    fun guides(on: Boolean) { overlay.guides = on }

    /** [value]: the charging sample's level or the timer's seconds left (debug checks of figures that change width). */
    fun sample(kind: String, open: Boolean, value: Int = -1) {
        fun d(id: Int) = service.getDrawable(id)
        fun none(label: String, icon: Int) = IslandButton(label, Color.TRANSPARENT, icon) {}
        val now = System.currentTimeMillis()
        val music = IslandCard("sample-music", d(R.drawable.ic_island_play), "Sample song", "Sample artist · Sample album", app = "Sample player",
            buttons = listOf(none("Previous", R.drawable.ic_island_prev), none("Pause", R.drawable.ic_island_pause), none("Next", R.drawable.ic_island_next)),
            player = IslandPlayer(true, 72_000, 214_000, null), accent = IslandTokens.ACCENT)
        val timer = IslandCard("sample-timer", d(R.drawable.ic_island_timer), "Sample timer", "", app = "Sample clock", until = now + 1000L * (if (value >= 0) value else 4 * 60 + 59) + 500,
            kind = HyperIsland.Kind.TIMER, accent = IslandTokens.WARNING, buttons = listOf(IslandButton("Pause", GREY) {}, IslandButton("Cancel", GREY) {}))
        sampled = when (kind) {
            "music" -> music to null
            "charging" -> IslandCard("sample-charging", d(R.drawable.ic_island_bolt), "Charging", "Full in 52 min · ≈18 W · 33 °C", app = "Sample",
                accent = IslandTokens.SUCCESS, fraction = (if (value >= 0) value else 64) / 100f, level = if (value >= 0) value else 64) to null
            "call" -> IslandCard("call:sample", appIcon(service.packageName), "Sample caller", "Incoming call", app = "Sample app",
                buttons = listOf(IslandButton("Decline", RED, R.drawable.ic_island_call_end) {}, IslandButton("Answer", GREEN, R.drawable.ic_island_call) {})) to null
            "message" -> IslandCard("sample-message", appIcon(service.packageName), "Sample sender",
                "A sample message, to see how one reads here before a real one comes.", kind = HyperIsland.Kind.MESSAGE,
                app = "Sample app", time = now - 120_000, accent = IslandTokens.SUCCESS,
                open = PendingIntent.getActivity(service, 0, Intent(service, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE), // its app is Niro
                reply = { true }, replies = ANSWERS, buttons = listOf(IslandButton("Mark as read", GREY, R.drawable.ic_set_check) {})) to null
            "timer" -> timer to null
            "route" -> IslandCard("sample-route", d(R.drawable.ic_turn_ahead), "Continue on Sample Street", "", kind = HyperIsland.Kind.NAV,
                app = "Sample maps", distance = "200 m", eta = "12 min", percent = 35, fraction = 0.35f, accent = IslandTokens.INFO, glyph = d(R.drawable.ic_turn_arrive)) to null
            "delivery" -> Delivery.Stage.entries[(if (value >= 0) value else 2).coerceAtMost(Delivery.Stage.entries.lastIndex)].let { at ->
                IslandCard("sample-delivery", d(R.drawable.ic_island_scooter), at.label, service.getString(R.string.isl_arrives, "18:05 - 18:20"),
                    kind = HyperIsland.Kind.PROGRESS, percent = (at.fraction * 100).toInt(), fraction = at.fraction, eta = "18:20", app = "Sample",
                    accent = IslandTokens.SUCCESS, stages = Delivery.STEPS, glyph = glyph(at))
            } to null
            "download" -> (if (value >= 0) value else 42).let { at ->
                IslandCard("sample-download", appIcon(service.packageName), "sample-file-with-a-long-name.zip", "18 of 43 MB", kind = HyperIsland.Kind.PROGRESS, app = "Sample",
                    percent = at, finished = at >= 100, fraction = at / 100f, accent = if (at >= 100) DONE else IslandTokens.ACCENT, glyph = d(R.drawable.ic_island_download),
                    buttons = if (at >= 100) emptyList() else listOf(IslandButton("Pause", GREY) {}, IslandButton("Cancel", GREY) {}))
            } to null
            "bluetooth" -> IslandCard("sample-bluetooth", d(R.drawable.ic_island_buds), "Sample earbuds", "Connected", app = "Bluetooth", accent = IslandTokens.INFO, level = 80, fraction = 0.8f) to null
            "multi" -> music to timer
            "speed" -> sources.speedCard(1_234_000, 48_000, sample = true) to null
            "volume" -> sources.volumeCard(ring = false, percent = if (value >= 0) value else 60, sample = true) to null
            "screenshot" -> sources.shotCard(null, null) to null
            "meeting" -> sources.meetingCard(Sources.Event(0, "Sample meeting", now + 8 * 60_000 + 500, link = "https://meet.google.com/sample"), sample = true) to null
            "prayer", "water", "stand", "steps" -> wellness.sample(kind)?.let { it to null }
            else -> null
        }
        sampleUntil = SystemClock.uptimeMillis() + PREVIEW_MS
        previewUntil = if (sampled == null) sampleUntil else 0L // nothing to show: the empty pill, with the time
        openUntil = if (open && sampled != null) sampleUntil else 0L
        main.removeCallbacks(refresh); main.postDelayed(refresh, PREVIEW_MS)
        update()
    }

    private fun sampleNow() = sampled?.takeIf { SystemClock.uptimeMillis() < sampleUntil }

    fun preview() {
        previewUntil = SystemClock.uptimeMillis() + PREVIEW_MS
        main.removeCallbacks(refresh); main.postDelayed(refresh, PREVIEW_MS)
        // Not made again: each step of a slider would start the pill over from the camera.
        overlay.tune = settings.calibration.safe(); overlay.look = settings.look.safe()
        overlay.retune()
        update()
    }

    private fun update() {
        // Again if "Display over other apps" came after the start (HyperOS takes it back on each update), or a rule changed.
        if (!watching()) full = false
        overlay.watchBars(watching())
        // The one being read went, or something else has the screen: what is left goes in its own time again.
        if (whole != null && (alert?.key != whole || away || call != null || immersed())) {
            whole = null
            if (stack.isNotEmpty() && !main.hasCallbacks(clearAlert)) expire(ALERT_MS)
        }
        if (away && IslandOnTop.instance != null && mode(service) == Mode.OVERLAY) return show(null, null)
        val items = ordered()
        val said = alert?.also { it.more = if (stack.size > 1) "+${stack.size - 1}" else "" }
        // Full screen and the like: only what is urgent, else a dot or nothing (no empty pill either); what goes on is kept for after.
        if (immersed()) {
            val urgent = (call ?: said)?.takeIf(::urgent)
            val lead = items.firstOrNull()?.card
            if (urgent != null || lead == null || !dotOnly()) return show(urgent, null)
            main.removeCallbacks(tick)
            shown = null
            if (nativeUp) { nativeUp = false; HyperIsland.cancel(service) }
            return overlay.dot(lead.accent) // what matters most going on, in its colour
        }
        // The system's island has the camera now: Niro shows only what is opened (an alert, a ringing call, a long press).
        if (systemIsland() && mode(service) == Mode.OVERLAY && !opened()) return show(null, null)
        sampleNow()?.let { (first, second) -> return show(first, second?.let { Activities.Item(it.key, Activities.Weight.TIMER, 0, it) }) }
        // A call that is only going on gives way to what the person chose over it.
        val first = call?.takeIf { it.ringing || said != null || chosen == null } ?: said ?: sent ?: items.firstOrNull()?.card ?: previewCard()
        show(first, items.firstOrNull { it.card.key != first?.key }) // the first other thing going on, never the same one twice
    }

    private fun appIcon(pkg: String): Drawable? = theirs(runCatching { service.packageManager.getApplicationIcon(pkg) }.getOrNull())
    private fun picture(n: Notification): Drawable? = theirs(runCatching { n.getLargeIcon()?.loadDrawable(service) }.getOrNull())
    /** An app's own vector, wrapped so it is not taken for one of our symbols and coloured ([IslandCard.symbol]). */
    private fun theirs(d: Drawable?) = if (d is android.graphics.drawable.VectorDrawable) android.graphics.drawable.LayerDrawable(arrayOf(d)) else d

    // MARK: Showing it

    /** The system's own island is up (so its notification is ours to take down). */
    private var nativeUp = false

    private fun show(card: IslandCard?, next: Activities.Item<IslandCard>?) {
        main.removeCallbacks(tick)
        val mode = mode(service)
        if (card == null || mode == Mode.OFF) {
            shown = null
            openUntil = 0 // what was held open is gone: or a tap on the empty pill would only try to close it
            if (nativeUp) { nativeUp = false; HyperIsland.cancel(service) }
            if (away) return overlay.detach() // at once: with the screen off no frame closes it, and the lock screen would show its last half second
            overlay.tune = settings.calibration.safe()
            overlay.look = settings.look.safe()
            return overlay.hide(idle = card == null && mode == Mode.OVERLAY && settings.idle() && !away && !systemIsland() && !immersed())
        }
        val again = card.key == shown?.key
        shown = card
        if (mode == Mode.NATIVE) { // the system draws it: no window of ours
            overlay.detach()
            HyperIsland.post(service, HyperIsland.Spec(card.title, listOf(card.figure, card.sub).filter { it.isNotBlank() }.joinToString(" · "), card.icon,
                card.buttons.map { HyperIsland.Button(it.label, it.color, it.open, it.type) }, card.compact, card.open, card.tap != null, card.music,
                card.kind, card.percent, card.finished, card.since, card.until, card.distance, card.eta, card.persistent, nativeUp && again))
            nativeUp = true
            if (card.music != null) main.postDelayed(tick, 1000) // the bar moves
            return
        }
        if (nativeUp) { nativeUp = false; HyperIsland.cancel(service) }
        second = next?.key
        overlay.below = settings.below
        overlay.tune = settings.calibration.safe()
        overlay.look = settings.look.safe()
        overlay.haptics = settings.haptics
        overlay.calm = settings.calm
        overlay.show(card, next?.card, opened(), whole == card.key)
        val counts = card.from > 0 || (next?.card?.from ?: 0) > 0 // its line and ring move with the time
        if (opened() && (card.player?.playing == true || counts)) main.postDelayed(tick, 1000) else if (counts) main.postDelayed(tick, 10_000)
    }

    /** The screen turned, the settings changed or the island may show at last: the window is made again for what is there now. */
    fun redraw() { quiet(); overlay.detach(); sources.watch(); again(); update() }

    /** What goes on, and the messages that wait, are read once more: the profile, or the lock screen, may hide now what it showed. */
    private fun again() = runCatching { service.activeNotifications }.getOrNull().orEmpty().filter { it.key in lives || "n:${it.key}" in waiting }.forEach { posted(it, again = true) }
}
