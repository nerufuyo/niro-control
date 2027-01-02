// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.niro.phone.direct.DirectAgents
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectMeeting
import dev.niro.phone.direct.DirectRelay
import dev.niro.phone.direct.DirectScreen
import dev.niro.phone.direct.DirectServer
import dev.niro.phone.direct.DirectServers
import dev.niro.phone.direct.PendingPairing

/**
 * The main screen: the computer on one large tile, a tile for each thing Niro has, and what is left to allow. What is
 * under the large tile is made again only when something of it changed.
 */
class MainActivity : NiroScreen() {
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    private lateinit var root: ViewGroup
    private lateinit var hero: LinearLayout
    private val edge get() = hero.background as Tile
    private lateinit var drop: Drop
    private lateinit var heading: TextView
    private lateinit var state: TextView
    private lateinit var about: TextView
    private lateinit var actions: LinearLayout
    private lateinit var parts: LinearLayout

    /** [screen]: the port here for its shared screen (DirectScreen), if it shares it. */
    private data class Computer(val name: String, val connected: Boolean, val relayed: Boolean, val screen: Int?, val fingerprint: String, val owner: Boolean)
    private enum class Do { SCAN, LISTENER, AUTOSTART, OVERLAY, LINKS, BACKGROUND, ISLAND, ICONS, AGENTS, MEETING }
    private data class Key(val does: Do, val icon: Int, val name: String, val state: String, val light: Light)
    private data class Step(val does: Do, val name: String, val why: String, val button: String)
    private data class Parts(val computers: List<Computer>, val keys: List<Key>, val servers: String, val steps: List<Step>, val watch: String?, val relay: Boolean)
    private data class Hero(val name: String, val state: String, val about: String, val main: String?, val computer: Computer?)
    private var shownParts: Parts? = null
    private var shownHero: Hero? = null

    /** Paired and connected computers last time: one more of either greets for a moment. */
    private var before: Pair<Int, Int>? = null
    private var greetUntil = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = column().apply { setPadding(dp(Noir.EDGE), dp(8), dp(Noir.EDGE), dp(24)) }
        // The logo's own full stop, the one thing of colour here.
        column.addView(name(SpannableString("Niro.").apply { setSpan(ForegroundColorSpan(Noir.EMBER), 4, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }, Noir.TITLE)
            .apply { contentDescription = "Niro"; isAccessibilityHeading = true; setPadding(dp(4), dp(8), 0, dp(Noir.EDGE)) })
        drop = Drop(this)
        heading = name("", Noir.TITLE).apply { gravity = Gravity.CENTER; isAccessibilityHeading = true }
        state = text(Noir.BODY).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) }
        about = text(Noir.SMALL, Noir.GREY).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) }
        actions = line().apply { gravity = Gravity.CENTER }
        hero = niro(drop, 96).apply {
            addView(heading); addView(state); addView(about)
            addView(actions, wide(top = Noir.EDGE))
        }
        column.addView(hero, wide())
        parts = column()
        column.addView(parts, wide())
        root = page(column)
        setContentView(root)
        // Android 13 and later hide Niro's own notifications (the link's, Xiaomi's island) until this is allowed.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    override fun onResume() {
        super.onResume()
        // Some phones (Xiaomi's Autostart) drop the boot and update broadcasts: opening the app
        // puts the listener back for its paired computers.
        if (DirectKeys.isOn(this) && DirectKeys.paired(this).isNotEmpty()) DirectServer.start(this)
        NotificationMirror.wake(this)
        DirectServers.watch(true)
        Thread { runCatching { NoirIcons.look(applicationContext) } }.start()
        handler.post(refresh)
        pass(root)
    }

    override fun onPause() {
        DirectServers.watch(false)
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun render() {
        val computers = computers()
        val here = computers.filter { it.connected }
        // A pairing link opened while a computer is connected waits behind it: what is connected comes first.
        val pairing = PendingPairing.current?.takeUnless { it.expired }?.takeIf { here.isEmpty() }
        val counts = computers.size to here.size
        before?.let { (paired, online) -> if (counts.first > paired || counts.second > online) greetUntil = SystemClock.uptimeMillis() + 2500 }
        before = counts

        val one = computers.singleOrNull()
        val anyone = s(R.string.home_several, computers.size)
        val relayed = DirectRelay.relay(this) != null
        show(when {
            pairing != null -> Hero(s(R.string.home_pairing, pairing.name), "", s(R.string.home_pairing_how), null, null)
            computers.isEmpty() -> Hero(s(R.string.home_pair), "", s(R.string.home_pair_how), s(R.string.home_scan), null)
            here.isNotEmpty() -> Hero(one?.name ?: anyone, if (one == null) s(R.string.home_several_on, here.size) else s(if (one.relayed) R.string.home_relay else R.string.home_here),
                s(if (here.any { it.owner }) R.string.home_shared else R.string.home_guest), null, one)
            else -> Hero(one?.name ?: anyone, s(R.string.home_away), s(if (relayed) R.string.home_away_relay else R.string.home_away_how), null, one)
        })
        edge.light = when { pairing != null -> Light.RUNNING; here.isNotEmpty() -> Light.ON; computers.isEmpty() -> Light.REST; else -> Light.OFF }
        drop.mood = when {
            SystemClock.uptimeMillis() < greetUntil -> Drop.Mood.HAPPY
            pairing != null -> Drop.Mood.WATCHING
            here.isNotEmpty() -> Drop.Mood.AWAKE
            computers.isEmpty() -> Drop.Mood.CURIOUS
            else -> Drop.Mood.ASLEEP
        }
        show(Parts(computers, keys(), DirectServers.list.toString(), steps(), watch(), relayed))
    }

    private fun show(now: Hero) {
        if (now == shownHero) return
        shownHero = now
        heading.text = now.name
        state.text = now.state; state.visibility = if (now.state.isEmpty()) View.GONE else View.VISIBLE
        about.text = now.about
        actions.removeAllViews()
        now.main?.let { actions.addView(button(it, main = true) { scan() }) }
        now.computer?.let { addActions(actions, it) }
        actions.visibility = if (actions.childCount == 0) View.GONE else View.VISIBLE
    }

    /** What can be done with a computer: its screen, if it shares it, and unpairing. */
    private fun addActions(to: LinearLayout, computer: Computer) {
        computer.screen?.let { port ->
            to.addView(button(s(R.string.home_screen), main = true) { openScreen(port) }.apply { contentDescription = s(R.string.home_screen_of, computer.name) })
        }
        to.addView(word(s(R.string.home_unpair)) { unpair(computer) }.apply { contentDescription = s(R.string.home_unpair_of, computer.name) })
    }

    private fun show(now: Parts) {
        if (now == shownParts) return
        shownParts = now
        parts.removeAllViews()
        // More than one (paired before a phone had one computer): each with what can be done with it.
        if (now.computers.size > 1) parts.addView(group(null, *now.computers.map { computer ->
            row(null, computer.name, s(if (!computer.connected) R.string.home_away else if (computer.relayed) R.string.home_relay else R.string.home_here),
                line().apply { addActions(this, computer) }, lead = stop(if (computer.connected) Stop.ON else Stop.OFF))
        }.toTypedArray()))
        keys(now.keys)
        val servers = DirectServers.list
        if (servers.length() > 0) parts.addView(group(s(R.string.home_servers), *(0 until servers.length()).mapNotNull { servers.optJSONObject(it) }.map { server ->
            val how = when { !server.optBoolean("ok") -> Stop.NOW; server.optBoolean("warn") -> Stop.HALF; else -> Stop.ON }
            row(null, server.optString("name"), server.optString("line"), lead = stop(how)).apply { isFocusable = true; contentDescription = "${server.optString("name")}. ${server.optString("line")}" }
        }.toTypedArray()))
        if (now.steps.isNotEmpty()) parts.addView(group(s(R.string.steps_title), *now.steps.map { step ->
            val press = button(step.button) { act(step.does, it) }.apply { contentDescription = "${step.button}. ${step.name}" }
            if (large) column().apply { addView(row(null, step.name, step.why, lead = stop(Stop.NOW))); addView(press, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(Noir.EDGE); bottomMargin = dp(12) }) }
            else row(null, step.name, step.why, press.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) } }, lead = stop(Stop.NOW))
        }.toTypedArray()))
        parts.addView(group(s(R.string.more_title),
            nav(R.drawable.ic_set_watch, s(R.string.more_watch), now.watch ?: s(R.string.more_watch_none), s(R.string.more_watch_how)) { chooseWatch() },
            row(R.drawable.ic_set_away, s(R.string.more_away), s(if (now.relay) R.string.more_away_on else R.string.more_away_off)),
            // Niro's issues, not Nearside's: problems with this fork go to its own repository.
            nav(R.drawable.ic_set_problem, s(R.string.more_problem), sub = s(R.string.more_problem_how)) { web("https://github.com/nerufuyo/niro-control/issues") },
        ))
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
        parts.addView(note(s(R.string.home_version, applicationInfo.loadLabel(packageManager), version)).apply { setPadding(dp(Noir.EDGE), dp(20), dp(Noir.EDGE), 0) })
    }

    /** What Niro has, two tiles beside each other; one alone, or with very large words, is as wide as the page. */
    private fun keys(keys: List<Key>) = keys.chunked(if (large) 1 else 2).forEach { pair ->
        parts.addView(LinearLayout(this).apply {
            pair.forEachIndexed { i, key ->
                addView(column().apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(20), dp(12), dp(18))
                    addView(icon(key.icon), LinearLayout.LayoutParams(dp(32), dp(32)).apply { bottomMargin = dp(12) })
                    addView(name(key.name).apply { gravity = Gravity.CENTER })
                    addView(text(Noir.SMALL, Noir.GREY).apply { text = key.state; gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
                    taps("${key.name}. ${key.state}", Tile(context).apply { light = key.light }) { act(key.does, it) }.button().sinks()
                }, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = dp(Noir.GAP) })
            }
        }, wide(top = Noir.GAP))
    }

    private fun keys(): List<Key> {
        val owner = DirectAgents.reachable(this)
        val island = if (NotificationMirror.instance == null || Island.mode(this) == Island.Mode.OFF) null else Light.ON
        val apps = NoirIcons.apps
        return listOfNotNull(
            Key(Do.ISLAND, R.drawable.ic_set_island, s(R.string.key_island), s(if (island == null) R.string.key_needs else R.string.key_on), island ?: Light.OFF),
            Key(Do.ICONS, R.drawable.ic_set_icons, s(R.string.key_icons), if (apps == null) "" else s(R.string.key_icons_count, apps.count { it.icon != null }, apps.size), Light.REST),
            if (owner && DirectAgents.available) Key(Do.AGENTS, R.drawable.ic_set_agents, s(R.string.key_agents), s(R.string.key_agents_sub), Light.REST) else null,
            if (owner && DirectMeeting.live) Key(Do.MEETING, R.drawable.ic_set_meeting, s(R.string.key_meeting), when (DirectMeeting.view?.optString("phase")) {
                "recording" -> s(R.string.meeting_recording); "writing" -> s(R.string.meeting_writing); "failed" -> s(R.string.meeting_failed); else -> s(R.string.meeting_done)
            }, if (DirectMeeting.view?.optString("phase") in listOf("recording", "writing")) Light.RUNNING else Light.REST) else null,
        )
    }

    /** What the person still has to allow, the first thing first. */
    private fun steps(): List<Step> {
        val listening = NotificationMirror.instance != null
        // Allowed, but the phone won't start it: Xiaomi's Autostart, off for every new app.
        val held = !listening && NotificationMirror.allowed(this)
        // A scanned code is a link to Niro's website: Android opens it here only once the user allows it.
        val links = if (Build.VERSION.SDK_INT < 31) emptyMap() else getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
            .getDomainVerificationUserState(packageName)?.hostToStateMap.orEmpty()
        return listOfNotNull(
            if (listening) null else if (held) Step(Do.AUTOSTART, s(R.string.step_notifications), s(R.string.step_notifications_held), s(R.string.step_open))
                else Step(Do.LISTENER, s(R.string.step_notifications), s(R.string.step_notifications_how), s(R.string.ob_allow)),
            if (listening && Island.mode(this) == Island.Mode.OFF) Step(Do.OVERLAY, s(R.string.step_overlay), s(R.string.step_overlay_how), s(R.string.ob_allow)) else null,
            if (Build.VERSION.SDK_INT < 31 || links.values.any { it != android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE }) null
                else Step(Do.LINKS, s(R.string.step_links), s(R.string.step_links_how, links.keys.firstOrNull() ?: "nerufuyo.github.io"), s(R.string.ob_allow)),
            if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) null
                else Step(Do.BACKGROUND, s(R.string.step_background), s(R.string.step_background_how), s(R.string.ob_allow)),
        )
    }

    private fun act(what: Do, from: View) {
        val app = Uri.parse("package:$packageName")
        when (what) {
            Do.SCAN -> scan()
            Do.LISTENER -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            Do.AUTOSTART -> openAutostart()
            Do.OVERLAY -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app))
            Do.LINKS -> if (Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, app))
            Do.BACKGROUND -> @android.annotation.SuppressLint("BatteryLife") startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app))
            Do.ISLAND -> go(from, IslandSettingsActivity::class.java)
            Do.ICONS -> go(from, IconsActivity::class.java)
            Do.AGENTS -> go(from, AgentsActivity::class.java)
            Do.MEETING -> go(from, MeetingActivity::class.java)
        }
    }

    /** Every computer paired with this phone, the connected ones first. */
    private fun computers(): List<Computer> {
        val online = DirectServer.sessions.associate { it.fingerprint to it.relayed }
        val screens = DirectScreen.all(this).associate { it.fingerprint to it.local }
        return DirectKeys.paired(this).map { (fingerprint, name) ->
            Computer(name, connected = fingerprint in online, relayed = online[fingerprint] == true, screen = screens[fingerprint],
                fingerprint = fingerprint, owner = DirectKeys.isOwner(this, fingerprint))
        }.sortedWith(compareBy({ !it.connected }, { it.name.lowercase() }))
    }

    /** Optional: the watch whose link and battery the computer shows. */
    @android.annotation.SuppressLint("MissingPermission") // the name: in runCatching
    private fun watch(): String? = (if (Watch.allowed(this)) Watch.chosen(this) else null)?.let { runCatching { it.name }.getOrNull() ?: it.address }

    @android.annotation.SuppressLint("MissingPermission") // the names: in runCatching
    private fun chooseWatch() {
        if (!Watch.allowed(this)) return requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
        sheet(s(R.string.more_watch_title), null, Watch.paired(this).map { it.address } + null, Watch.chosen(this)?.address, { address ->
            if (address == null) s(R.string.more_watch_none) else Watch.paired(this).firstOrNull { it.address == address }?.let { runCatching { it.name }.getOrNull() } ?: address
        }) {
            Watch.choose(this, it)
            PhoneStatus.watchChanged()
            render()
        }
    }

    /** Xiaomi's list of apps that may start by themselves; the app's own settings on other phones. */
    private fun openAutostart() {
        val xiaomi = Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        runCatching { startActivity(xiaomi) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    /** The phone's own code scanner, then its camera (which reads codes on most phones), then Google Lens. */
    private fun scan() {
        val launch = { pkg: String -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg) }
        for (intent in listOf(launch("com.xiaomi.scanner"), Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), launch("com.google.ar.lens"))) {
            if (runCatching { startActivity(intent) }.isSuccess) return
        }
    }

    /** Asks first: the computer can't reach this phone afterwards until it pairs again. */
    private fun unpair(computer: Computer) {
        ask(s(R.string.unpair_title, computer.name), s(R.string.unpair_how), s(R.string.home_unpair)) {
            DirectServer.unpair(this, computer.fingerprint)
            render()
        }
    }

    /** The computer's screen in a remote desktop app (Windows App takes rdp: links), at DirectScreen's port. */
    private fun openScreen(port: Int) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("rdp://full%20address=s:127.0.0.1:$port"))) }
            .onFailure { web("market://details?id=com.microsoft.rdc.androidx") }
    }

    private fun web(link: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
}
