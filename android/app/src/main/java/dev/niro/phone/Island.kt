// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.app.Notification
import android.app.KeyguardManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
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
import dev.niro.phone.bridge.Delivery
import dev.niro.phone.bridge.IslandSettings
import dev.niro.phone.bridge.IslandSettings.Feature
import dev.niro.phone.bridge.Live
import dev.niro.phone.bridge.Quiet
import dev.niro.phone.bridge.Sensitive
import dev.niro.phone.bridge.SmartAction
import dev.niro.phone.bridge.SmartActionsConfig
import dev.niro.phone.bridge.SmartActionType
import dev.niro.phone.bridge.SmartActionsExtractor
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
        /** How the island shows on this phone: the system's own (Xiaomi), a window of ours, or not until allowed. */
        fun mode(context: android.content.Context) = when {
            IslandSettings(context).system && HyperIsland.ready(context) -> Mode.NATIVE
            Settings.canDrawOverlays(context) || IslandOnTop.instance != null -> Mode.OVERLAY
            HyperIsland.ready(context) -> Mode.NATIVE
            else -> Mode.OFF
        }

        /** Marks Niro's own sample order (the "Try it" button), which is the one case of a delivery card not made by a delivery app. */
        const val DEMO_ORDER = "niro.demo.order"
        /** The focus timer: minutes of work and of rest. */
        private const val FOCUS_MIN = 25L
        private const val BREAK_MIN = 5L
        private const val ALERT_MS = 4500L
        /** How many unseen alerts wait, how long each older one shows when its turn comes, and when one is too old to show. */
        private const val STACK_MAX = 5
        private const val NEXT_MS = 3000L
        private const val STALE_MS = 60_000L
        /** A card with buttons stays longer: time to read it and reach one. */
        private const val BUTTONS_MS = 8000L
        private const val OPEN_MS = 5000L
        /** Niro's "connected" alert, at most this often: a flapping link isn't news. */
        private const val LINKED_EVERY_MS = 60_000L
        // A colour means one thing: red ends a call, green answers it or says done, violet is under way, amber is time.
        // The two buttons are dark enough for white words (over 4.5:1).
        private const val RED = 0xFFC62A2F.toInt()
        private const val GREEN = 0xFF18794E.toInt()
        private const val DONE = 0xFF34D399.toInt()
        private const val AMBER = 0xFFFBBF24.toInt()
        private const val VIOLET = 0xFFA78BFA.toInt()
        private const val GREY = 0x33FFFFFF
        /** Ranking.lockscreenVisibilityOverride when the user set none. */
        private const val NO_OVERRIDE = -1000
    }

    /** A card of something going on, and which kind of thing, for choosing between them. */
    private class LiveCard(val kind: Live.Kind, val card: IslandCard, val at: Long)

    private val main = Handler(Looper.getMainLooper())

    /** The island Niro draws, and what a finger does to it. */
    private val overlay = IslandOverlay(service, object : IslandOverlay.Events {
        override fun tap() {
            if (!opened()) return expand()
            val card = shown ?: return
            collapse()
            card.tap?.invoke() ?: card.open?.let { service.launch(it) }
        }
        override fun tapSecond() { second?.let { chosen = it; expand() } }
        override fun expand() = holdOpen()
        override fun collapse() { main.removeCallbacks(clearAlert); stack.clear(); openUntil = 0; update() }
        override fun outside() { if (alert == null && openUntil > 0) collapse() }
        override fun doubleTap() {
            val player = player() ?: return
            if (playing(player)) player.transportControls.pause() else player.transportControls.play()
        }
        override fun swipe(step: Int) {
            if (alert != null) { // among the unseen ones, or away
                if (stack.size < 2) return collapse()
                java.util.Collections.rotate(stack, step)
                main.removeCallbacks(clearAlert); main.postDelayed(clearAlert, BUTTONS_MS)
                return update()
            }
            chosen = Activities.next(ordered(), step) ?: return
            if (opened()) holdOpen() else update()
        }
        override fun touched() {
            if (alert != null) { main.removeCallbacks(clearAlert); main.postDelayed(clearAlert, BUTTONS_MS) }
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
    /** What was said and may not have been seen: the newest is [alert], the one on show. Setting it adds (or replaces its own key); null drops the one on show. */
    private val stack = ArrayList<IslandCard>()
    private val arrived = HashMap<String, Long>()
    /** The stage each order was last said at, so only a new one is said again. */
    private val stages = HashMap<String, Delivery.Stage>()
    private var alert: IslandCard?
        get() = stack.lastOrNull()
        set(card) {
            if (card == null) { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex); return }
            stack.removeAll { it.key == card.key }
            stack.add(card)
            arrived[card.key] = SystemClock.uptimeMillis()
            if (stack.size > STACK_MAX) stack.removeAt(0)
        }
    /** What is going on, by the key of the notification that says so. */
    private val lives = LinkedHashMap<String, LiveCard>()
    /** Downloads that finished, so a re-post of "done" is not shown twice. */
    private val done = HashSet<String>()
    private val settings = IslandSettings(service)
    private var openUntil = 0L
    private var lastTrack = ""
    private var lastLinked = -LINKED_EVERY_MS
    /** What each notification last showed, so a re-post (a progress tick) is not another alert. */
    private val seen = HashMap<String, String>()
    private var sessions = emptyList<MediaController>()

    private val clearAlert: Runnable = Runnable {
        alert = null
        // The older ones come back, one after another, unless they have gone stale.
        while (stack.isNotEmpty() && SystemClock.uptimeMillis() - (arrived[stack.last().key] ?: 0) > STALE_MS) stack.removeAt(stack.lastIndex)
        if (stack.isNotEmpty()) main.postDelayed(clearAlert, NEXT_MS)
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
            update()
        }
    }
    private fun locked() = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // The current takes a moment to settle after the plug goes in.
            if (intent.action == Intent.ACTION_POWER_CONNECTED) main.postDelayed({ charging() }, 1500)
        }
    }

    /** What the phone itself says happened, from system broadcasts only: nothing is polled. */
    private val events = object : BroadcastReceiver() {
        private val last = HashMap<String, Long>()
        override fun onReceive(context: Context, intent: Intent) {
            if (!settings.on(Feature.DEVICES)) return
            val card = when (intent.action) {
                Intent.ACTION_BATTERY_LOW -> IslandCard("battery-low", service.getDrawable(R.drawable.ic_bolt), "Battery low", "Plug in soon", accent = RED)
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    // The name needs the Bluetooth permission; without it the card says so in general words.
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    val name = runCatching { device?.name }.getOrNull().orEmpty()
                    if (SystemClock.uptimeMillis() - (last[name] ?: -20_000L) < 10_000) return // every profile of one device says it
                    last[name] = SystemClock.uptimeMillis()
                    IslandCard("bluetooth", appIcon(service.packageName), name.ifBlank { "Bluetooth device" }, "Connected", accent = VIOLET)
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> when (service.getSystemService(AudioManager::class.java).ringerMode) {
                    AudioManager.RINGER_MODE_SILENT -> IslandCard("ringer", appIcon(service.packageName), "Silent", "No sound or vibration", accent = AMBER)
                    AudioManager.RINGER_MODE_VIBRATE -> IslandCard("ringer", appIcon(service.packageName), "Vibrate", "No sound", accent = AMBER)
                    else -> IslandCard("ringer", appIcon(service.packageName), "Ring", "Sound is on", accent = DONE)
                }
                else -> return
            }
            alert(card)
        }
    }

    fun start() {
        runCatching { service.registerReceiver(events, IntentFilter(Intent.ACTION_BATTERY_LOW).apply { addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(AudioManager.RINGER_MODE_CHANGED_ACTION) }) }
        android.util.Log.i("Niro", "island: ${mode(service)} (Xiaomi island ${HyperIsland.supported()}, allowed ${HyperIsland.allowed(service)}, overlay ${Settings.canDrawOverlays(service)})")
        HyperIsland.onButton = { i -> shown?.let { if (i >= 0) it.buttons.getOrNull(i)?.run?.invoke() else it.tap?.invoke() } }
        runCatching { service.registerReceiver(power, IntentFilter(Intent.ACTION_POWER_CONNECTED)) }
        away = locked()
        runCatching { service.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }) }
        Quiet.apply(service, mode(service) != Mode.OFF)
        runCatching {
            sessionManager.addOnActiveSessionsChangedListener(onSessions, listener, main)
            track(sessionManager.getActiveSessions(listener))
        }
    }

    fun stop() {
        runCatching { service.unregisterReceiver(power) }
        runCatching { service.unregisterReceiver(events) }
        runCatching { service.unregisterReceiver(screen) }
        runCatching { sessionManager.removeOnActiveSessionsChangedListener(onSessions) }
        sessions.forEach { it.unregisterCallback(callback) }
        sessions = emptyList()
        main.removeCallbacksAndMessages(null)
        overlay.detach()
        HyperIsland.onButton = null
        if (nativeUp) HyperIsland.cancel(service)
        nativeUp = false
        Quiet.apply(service, false)
    }

    fun posted(sbn: StatusBarNotification) {
        if (sbn.packageName == service.packageName && sbn.id == HyperIsland.ID) return // our own island
        if (!settings.allows(sbn.packageName)) return
        val n = sbn.notification
        // An app with an island of its own (a Xiaomi focus notification) is not drawn twice.
        if (n.extras.containsKey("miui.focus.param")) return
        if (service.isCall(n)) return if (settings.on(Feature.CALLS)) call(sbn) else Unit
        if (live(sbn)) return
        // Ongoing (music) and group summaries aren't alerts; a secret one says it shows nothing.
        if (sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.visibility == Notification.VISIBILITY_SECRET) return
        if (!settings.on(Feature.ALERTS) || service.justReplied(sbn.key)) return
        val ranking = NotificationListenerService.Ranking()
        if (!service.currentRanking.getRanking(sbn.key, ranking) ||
            ranking.importance < android.app.NotificationManager.IMPORTANCE_DEFAULT || !ranking.matchesInterruptionFilter()) return
        // On the lock screen the island shows what the lock screen would: nothing of a secret one, the app's name for a private one.
        val locked = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val visibility = if (ranking.lockscreenVisibilityOverride != NO_OVERRIDE) ranking.lockscreenVisibilityOverride else n.visibility
        if (locked && visibility == Notification.VISIBILITY_SECRET) return
        val hidden = (locked && (visibility == Notification.VISIBILITY_PRIVATE && !privateAllowed())) || settings.profile.hideContent
        val extras = n.extras
        val title = if (hidden) appName(sbn.packageName) else extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = if (hidden) "New notification" else extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val shownTitle = if (hidden) title else masked(sbn.packageName, title, title, text)
        val shownText = if (hidden) text else masked(sbn.packageName, text, title, text)
        if (title.isBlank() && text.isBlank()) return
        if (seen.put(sbn.key, "$title\u0000$text") == "$title\u0000$text") return
        val picture = if (hidden) null else runCatching { n.getLargeIcon()?.loadDrawable(service) }.getOrNull()
        val buttons = if (hidden) emptyList() else smartButtons(title, text, extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty())
        val message = n.category == Notification.CATEGORY_MESSAGE || extras.getString(Notification.EXTRA_TEMPLATE).orEmpty().contains("MessagingStyle")
        val reply = if (hidden || locked) null else service.replyTo(sbn.key, n)
        alert(IslandCard("n:${sbn.key}", picture ?: appIcon(sbn.packageName), shownTitle.ifBlank { shownText }, if (title.isBlank()) "" else shownText, tap = { alert = null; service.open(sbn.key) }, open = n.contentIntent,
            kind = if (message) HyperIsland.Kind.MESSAGE else HyperIsland.Kind.TEXT, buttons = buttons, reply = reply))
    }

    fun removed(sbn: StatusBarNotification) {
        seen.remove(sbn.key)
        stages.remove(sbn.key)
        done.remove(sbn.key)
        if (callKey == sbn.key) { call = null; callKey = null; update() }
        else {
            val was = lives.remove(sbn.key) != null
            val said = stack.removeAll { it.key == "n:${sbn.key}" || (was && it.key == "live:${sbn.key}") }
            if (was || said) update()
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
     */
    private fun live(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        val e = n.extras
        fun str(key: String) = e.getCharSequence(key)?.toString()?.trim().orEmpty()
        val title = str(Notification.EXTRA_TITLE).ifEmpty { str(Notification.EXTRA_TITLE_BIG) }
        val text = str(Notification.EXTRA_TEXT).ifEmpty { str(Notification.EXTRA_BIG_TEXT) }
        if ((sbn.packageName in Delivery.APPS || (sbn.packageName == service.packageName && e.getBoolean(DEMO_ORDER))) && delivery(sbn, title, text)) return true
        val signals = Live.Signals(
            pkg = sbn.packageName, category = n.category, template = e.getString(Notification.EXTRA_TEMPLATE).orEmpty(),
            showsChronometer = e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER), whenMs = n.`when`,
            progressMax = e.getInt(Notification.EXTRA_PROGRESS_MAX), progress = e.getInt(Notification.EXTRA_PROGRESS),
            indeterminate = e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE), ongoing = sbn.isOngoing, channelId = n.channelId,
            title = title, text = text, subText = str(Notification.EXTRA_SUB_TEXT), infoText = str(Notification.EXTRA_INFO_TEXT),
        )
        val kind = Live.kind(signals) ?: return finished(sbn, title)
        val feature = when (kind) { Live.Kind.NAVIGATION -> Feature.NAVIGATION; Live.Kind.TIMER -> Feature.TIMERS; Live.Kind.PROGRESS -> Feature.PROGRESS; Live.Kind.DELIVERY -> Feature.DELIVERY }
        if (!settings.on(feature)) return true
        val key = "live:${sbn.key}"
        val picture = runCatching { n.getLargeIcon()?.loadDrawable(service) }.getOrNull() ?: appIcon(sbn.packageName)
        val card = when (kind) {
            Live.Kind.PROGRESS -> {
                val p = Live.progress(signals)
                // A finished download shows its tick for a moment and goes; its notification stays.
                if (p.finished && !done.add(sbn.key)) { lives.remove(sbn.key); update(); return true }
                if (p.finished) main.postDelayed({ if (lives.remove(sbn.key) != null) update() }, ALERT_MS)
                IslandCard(key, picture, title.ifBlank { text.ifBlank { appName(sbn.packageName) } }, text.takeIf { title.isNotBlank() }.orEmpty(), open = n.contentIntent, kind = HyperIsland.Kind.PROGRESS,
                    percent = if (p.indeterminate) -1 else p.percent, finished = p.finished,
                    accent = if (p.finished) DONE else VIOLET, fraction = if (p.finished) 1f else if (p.indeterminate) -1f else p.percent / 100f)
            }
            Live.Kind.DELIVERY -> return false // made by [delivery], never by [Live.kind]
            Live.Kind.TIMER -> {
                val down = e.getBoolean("android.chronometerCountDown") || n.`when` > System.currentTimeMillis()
                IslandCard(key, picture, title.ifBlank { appName(sbn.packageName) }, "",
                    since = if (down) 0 else n.`when`, until = if (down) n.`when` else 0, open = n.contentIntent,
                    kind = HyperIsland.Kind.TIMER, persistent = true, accent = AMBER, buttons = actionButtons(n))
            }
            Live.Kind.NAVIGATION -> {
                val nav = Live.nav(title, str(Notification.EXTRA_TEXT), str(Notification.EXTRA_BIG_TEXT), str(Notification.EXTRA_SUB_TEXT),
                    signals.progressMax, signals.progress, appName(sbn.packageName))
                // The app's own picture is its arrow when it sends one; else the words say which way.
                val arrow = if (n.getLargeIcon() == null) Live.turn(nav.instruction)?.let(::arrow) else null
                IslandCard(key, arrow ?: picture, nav.instruction, listOf(nav.distance, nav.eta).filter { it.isNotEmpty() }.joinToString(" • "), open = n.contentIntent, kind = HyperIsland.Kind.NAV, distance = nav.distance, eta = nav.eta,
                    percent = nav.percent, persistent = true, accent = VIOLET, fraction = if (nav.percent < 0) -1f else nav.percent / 100f, buttons = actionButtons(n))
            }
        }
        val fresh = lives.remove(sbn.key) == null
        lives[sbn.key] = LiveCard(kind, card, SystemClock.uptimeMillis())
        // One island, one card: a new timer or route behind a more urgent one is said once, then waits its turn.
        if (alert?.key == key) alert = card
        if (fresh && kind != Live.Kind.PROGRESS && (live() !== card || mode(service) == Mode.OVERLAY)) alert(card) else update()
        return true
    }

    /**
     * An order of a delivery app: a card with its stage that follows the order. Its offers stay off the island unless
     * asked for; anything else of the app (a message from the driver) is an ordinary alert. True when taken here.
     */
    private fun delivery(sbn: StatusBarNotification, title: String, text: String): Boolean {
        val words = "$title\n$text"
        val stage = Delivery.stage(words) ?: return !settings.on(Feature.PROMOS) && Delivery.promo(words)
        if (!settings.on(Feature.DELIVERY)) return true
        val n = sbn.notification
        val done = stage == Delivery.Stage.DELIVERED
        val card = IslandCard("live:${sbn.key}", appIcon(sbn.packageName), stage.label, appName(sbn.packageName), open = n.contentIntent,
            kind = HyperIsland.Kind.PROGRESS, percent = (stage.fraction * 100).toInt(), finished = done, persistent = !done,
            accent = if (done) DONE else VIOLET, fraction = stage.fraction)
        val fresh = lives.remove(sbn.key) == null
        val moved = stages.put(sbn.key, stage) != stage
        if (done) { alert(card); return true } // said once, and the order is over
        lives[sbn.key] = LiveCard(Live.Kind.DELIVERY, card, SystemClock.uptimeMillis())
        if (fresh || moved) alert(card) else update()
        return true
    }

    /** A download whose notification stops showing progress is done: its tick, said for a moment like any alert. True when it was one. */
    private fun finished(sbn: StatusBarNotification, title: String): Boolean {
        val was = lives[sbn.key]?.takeIf { it.kind == Live.Kind.PROGRESS } ?: return false
        lives.remove(sbn.key)
        done.add(sbn.key)
        val n = sbn.notification
        alert(IslandCard(was.card.key, was.card.icon, title.ifBlank { was.card.title }, "", open = n.contentIntent,
            kind = HyperIsland.Kind.PROGRESS, percent = 100, finished = true, accent = DONE, fraction = 1f))
        update()
        return true
    }

    /** The arrow of a [turn]; null for a roundabout, whose exit the words do not say the direction of. */
    private fun arrow(turn: Live.Turn): Drawable? {
        val shape = service.getDrawable(when (turn) {
            Live.Turn.ROUNDABOUT -> return null
            Live.Turn.UTURN -> R.drawable.ic_turn_back
            Live.Turn.ARRIVE -> R.drawable.ic_turn_arrive
            else -> R.drawable.ic_turn_ahead
        }) ?: return null
        val size = 144
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.rotate(turn.degrees.toFloat(), size / 2f, size / 2f)
        shape.setBounds(0, 0, size, size)
        shape.draw(canvas)
        return BitmapDrawable(service.resources, bitmap)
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
        val battery = service.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0 || level < 0) return
        // shortcut: the current is read in microamps as most phones give it; one that does not gives a wrong or no figure, then none is shown.
        val microamps = abs(service.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW))
        val watts = microamps / 1e6 * battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) / 1e3
        alert(IslandCard("charging", service.getDrawable(R.drawable.ic_bolt), "Charging · $level%",
            if (watts in 1.0..250.0) "%.0f W".format(watts) else ""))
    }

    /** A computer connected to the phone: said once a minute at most. */
    fun linked() {
        val now = SystemClock.uptimeMillis()
        if (now - lastLinked < LINKED_EVERY_MS) return
        lastLinked = now
        alert(IslandCard("niro", appIcon(service.packageName), "Niro", "Connected to your ${Desktop.name(service)}"))
    }

    private fun call(sbn: StatusBarNotification) {
        val n = sbn.notification
        val extras = n.extras
        val type = extras.getInt(NotificationMirror.EXTRA_CALL_TYPE)
        @Suppress("DEPRECATION") val person = extras.getParcelable<android.app.Person>("android.callPerson")
        val name = (person?.name ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty().ifBlank { "Unknown" }
        val can = NotificationMirror.CALL_INTENTS.filter { service.callIntent(n, it.second) != null }.map { it.first }
        fun button(action: String, label: String, color: Int) =
            if (action in can) IslandButton(label, color) { service.callAction(sbn.key, action) } else null
        val ringing = type != 2
        val since = if (!ringing && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) n.`when` else 0L
        callKey = sbn.key
        if (ringing) overlay.cancelReply()
        call = IslandCard("call:$type", runCatching { person?.icon?.loadDrawable(service) }.getOrNull() ?: appIcon(sbn.packageName), name,
            if (ringing) (if (type == 3) "Screening call" else "Incoming call") else if (since > 0) "" else "On call", since = since,
            kind = if (since > 0) HyperIsland.Kind.TIMER else HyperIsland.Kind.TEXT, persistent = true, accent = DONE, ringing = ringing, open = n.contentIntent,
            buttons = if (ringing) listOfNotNull(button("decline", "Decline", RED), button("answer", "Answer", GREEN))
                else listOfNotNull(button("hangup", "Hang up", RED)))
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
        // A new song opens its buttons for a moment: the closed pill sits in the status bar, which takes the taps.
        val track = "${player.packageName}\u0000$song"
        if (track != lastTrack) { lastTrack = track; if (playing(player) && lives.isEmpty()) peek() }
        val open = SystemClock.uptimeMillis() < openUntil
        if (!playing(player) && !open) return null
        val cover = (meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART))
            ?.let { BitmapDrawable(service.resources, it) } ?: appIcon(player.packageName)
        val own = mode(service) == Mode.OVERLAY
        if (track != tintOf) { tintOf = track; tint = vivid(cover) }
        if (!open && !own) return IslandCard("music", cover, song, compact = true, tap = { holdOpen() }, open = player.sessionActivity)
        fun control(label: String, res: Int, run: () -> Unit) = IslandButton(label, GREY, res) { holdOpen(); run() }
        val controls = player.transportControls
        return IslandCard(if (own) "music" else "music-open", cover, song, meta.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            buttons = listOf(
                control("Previous", R.drawable.ic_island_prev) { controls.skipToPrevious() },
                if (playing(player)) control("Pause", R.drawable.ic_island_pause) { controls.pause() }
                    else control("Play", R.drawable.ic_island_play) { controls.play() },
                control("Next", R.drawable.ic_island_next) { controls.skipToNext() },
            ),
            accent = tint, player = IslandPlayer(playing(player), position(player), meta.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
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
        // Nobody sees it with the screen off, and a call has the island already.
        if (call != null || !service.getSystemService(PowerManager::class.java).isInteractive) return
        alert = card
        main.removeCallbacks(clearAlert)
        main.postDelayed(clearAlert, if (card.buttons.isEmpty()) ALERT_MS else BUTTONS_MS)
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
        music()?.let { add(Activities.Item("music", Activities.Weight.MUSIC, 0, it)) }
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
        alert(IslandCard("pomodoro-done", appIcon(service.packageName), if (done.focus) "Focus done" else "Break over",
            if (done.focus) "Rest for $BREAK_MIN minutes" else "Back to focus", accent = if (done.focus) DONE else AMBER))
    }

    /** Moves the ring: every 30 s while the screen is on, and not at all while it is off. */
    private val pomoTick: Runnable = Runnable {
        if (pomo == null) return@Runnable
        if (service.getSystemService(PowerManager::class.java).isInteractive) update()
        main.postDelayed(pomoTick, 30_000)
    }

    fun pomodoro(on: Boolean) {
        main.removeCallbacks(pomoStep); main.removeCallbacks(pomoTick)
        pomo = if (on) phase(true) else null
        pomo?.let { main.postDelayed(pomoStep, it.until - it.from); main.postDelayed(pomoTick, 30_000) }
        update()
    }

    private fun pomodoroCard(): IslandCard? {
        val p = pomo ?: return null
        val gone = (System.currentTimeMillis() - p.from).toFloat() / (p.until - p.from)
        return IslandCard("pomodoro", appIcon(service.packageName), if (p.focus) "Focus" else "Break", until = p.until, kind = HyperIsland.Kind.TIMER,
            persistent = true, accent = if (p.focus) AMBER else DONE, fraction = gone.coerceIn(0f, 1f), buttons = listOf(IslandButton("Stop", GREY) { pomodoro(false) }))
    }

    private fun update() {
        if (away && IslandOnTop.instance != null && mode(service) == Mode.OVERLAY) return show(null, null)
        val items = ordered()
        val said = alert?.also { it.more = if (stack.size > 1) "+${stack.size - 1} more" else "" }
        show(call ?: said ?: items.firstOrNull()?.card, items.getOrNull(1))
    }

    private fun appIcon(pkg: String): Drawable? = runCatching { service.packageManager.getApplicationIcon(pkg) }.getOrNull()

    // MARK: Showing it

    /** The system's own island is up (so its notification is ours to take down). */
    private var nativeUp = false

    private fun show(card: IslandCard?, next: Activities.Item<IslandCard>?) {
        main.removeCallbacks(tick)
        val mode = mode(service)
        if (card == null || mode == Mode.OFF) {
            shown = null
            if (nativeUp) { nativeUp = false; HyperIsland.cancel(service) }
            return overlay.hide(idle = card == null && mode == Mode.OVERLAY && settings.idle() && !away)
        }
        val again = card.key == shown?.key
        shown = card
        if (mode == Mode.NATIVE) { // the system draws it: no window of ours
            overlay.detach()
            HyperIsland.post(service, HyperIsland.Spec(card.title, card.sub, card.icon,
                card.buttons.map { HyperIsland.Button(it.label, it.color, it.open, it.type) }, card.compact, card.open, card.tap != null, card.music,
                card.kind, card.percent, card.finished, card.since, card.until, card.distance, card.eta, card.persistent, nativeUp && again))
            nativeUp = true
            if (card.music != null) main.postDelayed(tick, 1000) // the bar moves
            return
        }
        if (nativeUp) { nativeUp = false; HyperIsland.cancel(service) }
        second = next?.key
        overlay.below = settings.below
        overlay.show(card, next?.card, opened())
        if (opened() && card.player?.playing == true) main.postDelayed(tick, 1000)
    }

    /** The screen turned or the settings changed: the window is made again for what is there now. */
    fun redraw() { overlay.detach(); update() }
}
