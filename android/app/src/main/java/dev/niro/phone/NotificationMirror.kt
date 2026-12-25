// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import dev.niro.phone.direct.DirectServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Mirrors the phone's notifications to the computer over the direct link.
 *   → {"t":"notif","key","pkg","app","title","text","when","icon":<base64 png>,
 *      "actions":[{"title","reply":bool}],"quiet":bool}
 *   → {"t":"notif-removed","key"}          dismissed or opened on the phone
 *   → {"t":"notif-active","keys":[…]}      after catch-up: what's still showing
 *   ← {"t":"notif-dismiss","key"}          dismissed on the Mac
 *   ← {"t":"notif-filter","muted":[pkg…]}  apps the computer doesn't want (never sent to it)
 *   ← {"t":"notif-action","key","i","text"?}  button (or reply with text) clicked on the Mac
 * A call has a card on the island (its buttons are [callAction]); the computer isn't told of it.
 * All state is touched on the main thread only.
 */
class NotificationMirror : NotificationListenerService() {
    companion object {
        @Volatile var instance: NotificationMirror? = null
            private set
        private const val SAMPLE = BuildConfig.APPLICATION_ID + ".SAMPLE"
        private const val MAX_TEXT = 2000
        private const val MAX_ACTIONS = 3
        /** Catch-up shows this many newest as banners; older ones go quietly to the list. */
        private const val CATCH_UP_BANNERS = 3
        /** ...and only ones posted this recently (a link that dropped for a moment); older ones
         *  were already seen on the phone, or are simply still there: quiet. */
        private const val CATCH_UP_RECENT_MS = 2 * 60_000L
        /** After a reply from the Mac, the app re-posts with our reply added: don't re-alert. */
        private const val QUIET_AFTER_ACTION_MS = 8_000L
        /** CallStyle's extras (hidden constants; their values are stable across releases). */
        internal const val EXTRA_CALL_TYPE = "android.callType"
        internal val CALL_INTENTS = listOf(
            "answer" to "android.answerIntent",
            "decline" to "android.declineIntent",
            "hangup" to "android.hangUpIntent",
        )

        /**
         * Apps whose notifications the computer doesn't want: they aren't sent at all. Kept across connections; each computer sends its own list right after connecting.
         */
        @Volatile private var muted: Set<String> = emptySet()

        /** A new list from the computer: what's now muted is taken back, what's unmuted is sent. */
        fun setMuted(packages: Set<String>) {
            val mirror = instance
            if (mirror == null) { muted = packages; return }
            mirror.main.post { mirror.applyMuted(packages) }
        }

        /** Whether the user gave notification access, running or not. */
        fun allowed(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(context, NotificationMirror::class.java))

        /** Access given, yet not started: some phones (Xiaomi's Autostart) refuse it after a reboot. Asks again. */
        fun wake(context: Context) {
            if (instance == null && allowed(context)) requestRebind(ComponentName(context, NotificationMirror::class.java))
        }

        /** Called (on any thread) when the Mac connects: send what it missed. */
        fun macConnected() {
            val mirror = instance ?: return
            mirror.main.post { mirror.catchUp(); mirror.island?.linked() }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    /** The phone's own Dynamic Island: fed from here, shown without a computer. */
    private var island: Island? = null
    /** What the Mac has, per key: so unchanged re-posts (progress ticks…) aren't re-sent. */
    private val delivered = HashMap<String, String>()
    /** Current notification per key, to run its actions when the Mac asks. */
    private val active = HashMap<String, Notification>()
    private val quietUntil = HashMap<String, Long>()
    private val icons = HashMap<String, String>()
    /** Packages whose icon this Mac connection has: the Mac keeps icons per package. */
    private val iconsSent = HashSet<String>()

    override fun onListenerConnected() {
        instance = this
        island?.stop()
        island = Island(this).also { it.start() }
        if (BuildConfig.DEBUG && !sampling) runCatching {
            registerReceiver(samples, android.content.IntentFilter(SAMPLE), android.Manifest.permission.DUMP, main, RECEIVER_EXPORTED); sampling = true
        }
        if (DirectServer.hasComputers) catchUp()
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        island?.stop(); island = null
    }

    /**
     * Debug builds only: `adb shell am broadcast -a dev.niro.phone.dev.SAMPLE --es kind music --ez open true` shows a
     * sample on the island, for checking it on a phone; `--ez guides true` draws its geometry guides. Only a sender
     * holding DUMP (adb's shell, the system) reaches it.
     */
    private var sampling = false
    private val samples = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            if (intent.hasExtra("guides")) island?.guides(intent.getBooleanExtra("guides", false))
            else island?.sample(intent.getStringExtra("kind").orEmpty(), intent.getBooleanExtra("open", false), intent.getIntExtra("value", -1))
        }
    }

    override fun onDestroy() {
        if (sampling) runCatching { unregisterReceiver(samples) }.also { sampling = false }
        if (instance === this) instance = null
        island?.stop(); island = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        island?.redraw()
    }

    /** Starts or stops the island's focus timer. */
    fun pomodoro(on: Boolean) = main.post { island?.pomodoro(on) }

    /** The island's place or who draws it changed. */
    fun redrawIsland() = main.post { island?.redraw() }

    /** The island's place or size is being set: it shows, empty if nothing goes on, so the person sees it move. */
    fun previewIsland() = main.post { island?.preview() }

    /** A sample of [kind] on the real island, for the settings' preview (see [Island.sample]). */
    fun sampleIsland(kind: String, open: Boolean = false) = main.post { island?.sample(kind, open) }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        island?.posted(sbn)
        mirror(sbn, quiet = false)
    }


    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        island?.removed(sbn)
        active.remove(sbn.key)
        quietUntil.remove(sbn.key)
        if (delivered.remove(sbn.key) != null) {
            DirectServer.send(JSONObject().put("t", "notif-removed").put("key", sbn.key))
        }
    }

    /**
     * Sends one notification unless it's filtered or the Mac already has this version.
     * Returns whether it was sent.
     */
    private fun mirror(sbn: StatusBarNotification, quiet: Boolean): Boolean {
        val n = sbn.notification
        if (sbn.packageName == packageName) return false
        if (isCall(n)) { active[sbn.key] = n; return false }
        if (sbn.packageName in muted) return false
        // Ongoing (music, navigation, foreground services) and group summaries aren't alerts.
        if (sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty().take(MAX_TEXT)
        if (title.isBlank() && text.isBlank()) return false

        active[sbn.key] = n
        // No Mac: nothing to build (catch-up sends it when one connects).
        if (!DirectServer.hasComputers) return false
        // Buttons are part of the version: the Mac's button index must match the phone's list.
        val fingerprint = "$title\u0000$text\u0000" + usableActions(n).joinToString("\u0001") { it.title.toString() }
        if (delivered[sbn.key] == fingerprint) return false

        val actions = JSONArray()
        usableActions(n).forEach { action ->
            actions.put(JSONObject().put("title", action.title.toString()).put("reply", replyInputs(action).isNotEmpty()))
        }
        val msg = JSONObject()
            .put("t", "notif")
            .put("key", sbn.key)
            .put("pkg", sbn.packageName)
            .put("app", appLabel(sbn.packageName))
            .put("title", title)
            .put("text", text)
            .put("when", sbn.postTime)
            .put("actions", actions)
            .put("quiet", quiet || SystemClock.uptimeMillis() < (quietUntil[sbn.key] ?: 0))
        if (sbn.packageName !in iconsSent) icon(sbn.packageName)?.let { msg.put("icon", it) }
        // Only remember it as delivered if it actually reached the Mac; otherwise catch-up sends it.
        if (!DirectServer.send(msg)) return false
        delivered[sbn.key] = fingerprint
        iconsSent += sbn.packageName
        return true
    }

    /**
     * Everything still showing, sent again to a computer that (re)connected: what it never had and
     * arrived in the last two minutes, the newest few as banners; the rest quietly (what was sent
     * before: a link that died unnoticed may have swallowed it; the computer replaces it by key,
     * without alerting).
     */
    private fun catchUp() {
        val showing = runCatching { activeNotifications }.getOrNull() ?: return
        val sorted = showing.sortedByDescending { it.postTime }
        val sentBefore = delivered.keys.toSet()
        delivered.clear()
        iconsSent.clear() // a new connection: maybe another Mac, without our icons
        var banners = 0
        val now = System.currentTimeMillis()
        for (sbn in sorted) {
            val alert = sbn.key !in sentBefore && now - sbn.postTime < CATCH_UP_RECENT_MS && banners < CATCH_UP_BANNERS
            if (mirror(sbn, quiet = !alert) && alert) banners++
        }
        val keys = JSONArray().apply { sorted.forEach { put(it.key) } }
        DirectServer.send(JSONObject().put("t", "notif-active").put("keys", keys))
    }

    private fun applyMuted(packages: Set<String>) {
        val before = muted
        muted = packages
        if (packages == before) return
        val showing = runCatching { activeNotifications }.getOrNull().orEmpty()
        // Newly muted: gone from the computer.
        for (sbn in showing) {
            if (sbn.packageName in packages && sbn.packageName !in before && delivered.remove(sbn.key) != null) {
                DirectServer.send(JSONObject().put("t", "notif-removed").put("key", sbn.key))
            }
        }
        // Unmuted: what they have showing now goes over, quietly.
        if (DirectServer.hasComputers) {
            for (sbn in showing) {
                if (sbn.packageName in before && sbn.packageName !in packages) mirror(sbn, quiet = true)
            }
        }
    }

    /** Dismiss on the phone because it was dismissed on the Mac. */
    fun dismiss(key: String) = main.post {
        delivered.remove(key) // don't echo a removal back
        runCatching { cancelNotification(key) }
            .onSuccess { android.util.Log.i("Niro", "dismissed on the phone") }
            .onFailure { android.util.Log.w("Niro", "dismiss failed: $it") }
    }

    /** Runs action [index] of notification [key]; [text] fills its reply field, if any. */
    fun runAction(key: String, index: Int, text: String?) = main.post {
        val n = active[key] ?: return@post
        val action = usableActions(n).getOrNull(index) ?: return@post
        val inputs = replyInputs(action)
        runCatching {
            if (text != null && inputs.isNotEmpty()) {
                answer(key, action, inputs, text)
            } else {
                fire(action.actionIntent, null)
            }
        }.onFailure { android.util.Log.w("Niro", "notification action failed: ${it.javaClass.simpleName}") }
    }

    /** Opens the notification's target, as tapping it would. */
    fun open(key: String) = main.post {
        val n = active[key] ?: runCatching { getActiveNotifications(arrayOf(key)) }.getOrNull()?.firstOrNull()?.notification
            ?: run { // already gone here: the Mac's copy is stale, drop it
            android.util.Log.i("Niro", "notification to open is no longer showing")
            DirectServer.send(JSONObject().put("t", "notif-removed").put("key", key))
            return@post
        }
        val target = n.contentIntent ?: run {
            android.util.Log.i("Niro", "notification to open has nothing to open")
            return@post
        }
        runCatching { fire(target, null) }.onSuccess { android.util.Log.i("Niro", "opened a notification") }
            .onFailure { android.util.Log.i("Niro", "notification open failed: ${it.message}") }
        // Tapping an auto-cancel notification removes it; do the same.
        // The removal is reported back as usual: the Mac's banner went, but its notification list keeps it until then.
        if (n.flags and Notification.FLAG_AUTO_CANCEL != 0) {
            runCatching { cancelNotification(key) }
        }
    }

    // MARK: Calls

    /** A call screen's notification (CallStyle): the Phone app's and VoIP apps' alike. */
    internal fun isCall(n: Notification) =
        n.extras.getString(Notification.EXTRA_TEMPLATE) == "android.app.Notification\$CallStyle"

    /** Answer, decline or hang up from the island: the call notification's own button. */
    fun callAction(key: String, action: String) = main.post {
        val n = active[key]?.takeIf { isCall(it) } ?: return@post
        val extra = CALL_INTENTS.firstOrNull { it.first == action }?.second ?: return@post
        val intent = callIntent(n, extra) ?: return@post
        runCatching { fire(intent, null) }
            .onSuccess { android.util.Log.i("Niro", "call: $action") }
            .onFailure { android.util.Log.i("Niro", "call: $action failed: $it") }
    }

    internal fun callIntent(n: Notification, extra: String): PendingIntent? =
        @Suppress("DEPRECATION") n.extras.getParcelable<PendingIntent>(extra)

    private fun answer(key: String, action: Notification.Action, inputs: List<RemoteInput>, text: String) {
        val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs.toTypedArray(), fill, Bundle().apply {
            inputs.forEach { putCharSequence(it.resultKey, text) }
        })
        quietUntil[key] = SystemClock.uptimeMillis() + QUIET_AFTER_ACTION_MS
        fire(action.actionIntent, fill)
    }

    /** Sends a reply to the conversation of [n] and says whether its app took it; null when it takes none. */
    internal fun replyTo(key: String, n: Notification): ((String) -> Boolean)? {
        val action = replyAction(n) ?: return null
        return { text ->
            runCatching { answer(key, action, replyInputs(action), text) }.onFailure {
                android.util.Log.w("Niro", "island: reply failed: $it")
                android.widget.Toast.makeText(this, "Niro couldn't send the reply", android.widget.Toast.LENGTH_LONG).show()
            }.isSuccess
        }
    }

    /** The action that takes a typed answer: among the notification's own, else those it keeps for a watch. */
    private fun replyAction(n: Notification) = (n.actions.orEmpty().toList() + Notification.WearableExtender(n).actions)
        .firstOrNull { it.actionIntent != null && replyInputs(it).isNotEmpty() }

    /** The answers the app itself offers to a message. */
    internal fun choices(n: Notification) = replyAction(n)?.let(::replyInputs).orEmpty().flatMap { it.choices.orEmpty().toList() }.map { it.toString() }

    /** The app posts its notification again with the reply in it: not news. */
    internal fun justReplied(key: String) = SystemClock.uptimeMillis() < (quietUntil[key] ?: 0)

    /** Starts what a card or its button points at. */
    internal fun launch(intent: PendingIntent) { runCatching { fire(intent, null) }.onFailure { android.util.Log.w("Niro", "island: open failed: $it") } }

    private fun fire(intent: PendingIntent, fillIn: Intent?) {
        // From Android 14 the sender says it lets an activity start from the background; the tap is the person's.
        val allow = if (android.os.Build.VERSION.SDK_INT < 34) null else android.app.ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
        intent.send(this, 0, fillIn, null, null, null, allow)
    }

    private fun usableActions(n: Notification): List<Notification.Action> =
        n.actions.orEmpty().filter { it.actionIntent != null && !it.title.isNullOrBlank() }.take(MAX_ACTIONS)

    private fun replyInputs(action: Notification.Action): List<RemoteInput> =
        action.remoteInputs.orEmpty().filter { it.allowFreeFormInput }

    private fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** The posting app's icon as a 96 px PNG, cached per package. */
    private fun icon(pkg: String): String? = icons[pkg] ?: runCatching {
        val drawable = packageManager.getApplicationIcon(pkg)
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()?.also { icons[pkg] = it }
}
