// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.text.Spanned
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.niro.phone.direct.DirectAgents
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectMeeting
import dev.niro.phone.direct.DirectRelay
import dev.niro.phone.direct.DirectScreen
import dev.niro.phone.direct.DirectServer
import dev.niro.phone.direct.DirectServers
import dev.niro.phone.direct.PendingPairing
import org.json.JSONObject

/**
 * The main screen: the computer with what matters most now on its screen, under it what else goes on or waits, and at
 * the foot what Niro has. Every line is a fact from now; what has not changed is not made again.
 */
class MainActivity : NiroScreen() {
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            // The same question the Agents screen asks, here only for who waits.
            val now = SystemClock.uptimeMillis()
            if (DirectAgents.available && now - askedAt > 5000 && DirectAgents.reachable(this@MainActivity)) { askedAt = now; DirectAgents.ask(this@MainActivity, "") }
            render()
            handler.postDelayed(this, 1000)
        }
    }
    private var askedAt = 0L

    private lateinit var computer: Computer
    private lateinit var facts: LinearLayout
    private lateinit var dock: LinearLayout

    /** [screen]: the port here for its shared screen (DirectScreen), if it shares it. */
    private data class Paired(val name: String, val connected: Boolean, val relayed: Boolean, val screen: Int?, val fingerprint: String, val owner: Boolean)
    private enum class Do { SCAN, SCREEN, UNPAIR, COMPUTER, AGENT, AGENTS, LISTENER, AUTOSTART, OVERLAY, LINKS, BACKGROUND, ISLAND, ICONS, MEETING, WATCH, PLAYER, AWAY, GUEST, PROBLEM }
    /** What a press does, and [with] what. */
    private data class Act(val does: Do, val with: String = "")
    private data class Key(val act: Act, val label: String, val spoken: String = label)
    /** What the computer's screen says: small its [name] and [way] when something else matters more, large the thing, then more of it. */
    private data class Scene(val name: String, val way: String, val now: String, val waits: Boolean, val more: String, val keys: List<Key>, val lit: Boolean = true)
    private data class Fact(val name: String, val value: String? = null, val more: String? = null, val waits: Boolean = false, val act: Act? = null, val key: String? = null)
    private data class Tool(val act: Act, val icon: Int, val name: String, val state: String)
    private data class Home(val scene: Scene, val facts: List<Fact>, val rest: List<Fact>, val tools: List<Tool>)
    private var shown: Home? = null

    /** Paired and connected computers last time: one more of either greets for a moment. */
    private var before: Pair<Int, Int>? = null
    private var greetUntil = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        computer = Computer(this)
        facts = column()
        dock = line().apply { setPadding(dp(Noir.GAP), dp(8), dp(Noir.GAP), dp(8)) }
        val page = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(Noir.EDGE))
            addView(column().apply { clipChildren = false; addView(computer, inset()); addView(facts, wide(top = Noir.GAP)) })
        }
        setContentView(frame(null, page, dock))
        // Android 13 and later hide Niro's own notifications (the link's, Xiaomi's island) until this is allowed.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    override fun onResume() {
        super.onResume()
        open = true
        // Some phones (Xiaomi's Autostart) drop the boot and update broadcasts: opening the app
        // puts the listener back for its paired computers.
        if (DirectKeys.isOn(this) && DirectKeys.paired(this).isNotEmpty()) DirectServer.start(this)
        NotificationMirror.wake(this)
        DirectServers.watch(true)
        Thread { runCatching { NoirIcons.look(applicationContext) } }.start()
        askedAt = 0
        handler.post(refresh)
    }

    override fun onPause() {
        open = false
        DirectServers.watch(false)
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    // MARK: What is so now

    private fun render() {
        val computers = computers()
        val here = computers.filter { it.connected }
        // A pairing link opened while a computer is connected waits behind it: what is connected comes first.
        val pairing = PendingPairing.current?.takeUnless { it.expired }?.takeIf { here.isEmpty() }
        val counts = computers.size to here.size
        before?.let { (paired, online) -> if (counts.first > paired || counts.second > online) greetUntil = SystemClock.uptimeMillis() + 2500 }
        before = counts

        val waiting = if (here.isEmpty()) emptyList() else waiting()
        val scene = when {
            pairing != null -> Scene("", "", s(R.string.home_pairing, pairing.name), false, s(R.string.home_pairing_how), emptyList())
            computers.isEmpty() -> Scene("", "", s(R.string.home_pair), false, s(R.string.home_pair_how), listOf(Key(Act(Do.SCAN), s(R.string.home_scan))))
            else -> scene(computers, here, waiting.firstOrNull())
        }
        val now = Home(scene, waiting.drop(1) + steps(computers.isEmpty()) + others(computers) + going(here.isNotEmpty()), rest(computers), tools())
        computer.show(when { pairing != null -> Light.RUNNING; here.isNotEmpty() -> Light.ON; computers.isEmpty() -> Light.REST; else -> Light.OFF }, when {
            SystemClock.uptimeMillis() < greetUntil -> Drop.Mood.HAPPY
            pairing != null -> Drop.Mood.LOOKING
            scene.waits -> Drop.Mood.NEEDED
            here.isNotEmpty() -> Drop.Mood.CALM
            computers.isEmpty() -> Drop.Mood.CURIOUS
            else -> Drop.Mood.ASLEEP
        })
        val was = shown
        if (now == was) return
        shown = now
        if (now.scene != was?.scene) show(now.scene, toss = now.scene.waits && was != null && was.scene.now != now.scene.now)
        if (now.facts != was?.facts || now.rest != was.rest || (large && now.tools != was.tools)) show(now.facts, now.rest, now.tools)
        if (now.tools != was?.tools) show(now.tools)
    }

    /** The computer's screen while it is paired: what of it waits for the person, else its name and how it is reached. */
    private fun scene(computers: List<Paired>, here: List<Paired>, waits: Fact?): Scene {
        val one = (here.ifEmpty { computers }).singleOrNull()
        val name = one?.name ?: s(R.string.home_several, computers.size)
        val way = when { here.isEmpty() -> s(R.string.home_away); one == null -> s(R.string.home_several_on, here.size); else -> s(if (one.relayed) R.string.home_relay else R.string.home_here) }
        val open = one?.takeIf { it.screen != null }?.let { Key(Act(Do.SCREEN, it.screen.toString()), s(R.string.home_screen), s(R.string.home_screen_of, it.name)) }
        if (here.isEmpty()) return Scene("", "", name, false, "$way. ${s(if (DirectRelay.relay(this) != null) R.string.home_away_relay else R.string.home_away_how)}", emptyList(), lit = false)
        if (waits == null) return Scene("", "", name, false, way, listOfNotNull(open))
        return Scene(name, way, waits.name, true, waits.more.orEmpty(), listOfNotNull(waits.act?.let { Key(it, s(if (it.does == Do.AGENT) R.string.home_answer else R.string.step_open)) }, open))
    }

    /** What on the computer waits for the person: an agent's question, a server that is down, a meeting that failed. */
    private fun waiting() = agents().filter(DirectAgents::waits).map { agent ->
        Fact(agent.optString("name"), more = DirectAgents.asks(agent), waits = true, act = Act(Do.AGENT, agent.optString("pane")))
    } + servers().filter { !it.optBoolean("ok") }.map { Fact(it.optString("name"), more = it.optString("line"), waits = true) } +
        listOfNotNull(DirectMeeting.view?.takeIf { it.optString("phase") == "failed" }?.let { Fact(s(R.string.key_meeting), more = it.optString("error"), waits = true, act = Act(Do.MEETING)) })

    /** What goes on without the person: agents at work, a meeting, what plays, the watch, the servers that are fine. */
    private fun going(here: Boolean): List<Fact> {
        val busy = if (here) agents().filter { it.optString("state") == "working" } else emptyList()
        val watch = if (Watch.allowed(this)) Watch.read(this) else null
        return listOfNotNull(
            busy.singleOrNull()?.let { Fact(it.optString("name"), s(R.string.agents_working), act = Act(Do.AGENT, it.optString("pane"))) },
            if (busy.size > 1) Fact(s(R.string.home_agents, busy.size), s(R.string.agents_working), act = Act(Do.AGENTS)) else null,
            if (!here) null else when (DirectMeeting.view?.optString("phase")) { "recording" -> R.string.meeting_recording; "writing" -> R.string.meeting_writing; else -> null }
                ?.let { Fact(s(R.string.key_meeting), s(it), act = Act(Do.MEETING)) },
            player()?.metadata?.let { Fact(it.getString(MediaMetadata.METADATA_KEY_TITLE), it.getString(MediaMetadata.METADATA_KEY_ARTIST), act = Act(Do.PLAYER)) },
            watch?.let { Fact(it.name, if (!it.connected) s(R.string.home_away) else it.battery?.let { full -> "$full%" } ?: s(R.string.set_computer_on), act = Act(Do.WATCH)) },
        ) + (if (here) servers() else emptyList()).filter { it.optBoolean("ok") }.map { Fact(it.optString("name"), it.optString("line")) }
    }

    /** Agents at work or waiting, as Orca lists them: not those that are done. */
    private fun agents(): List<JSONObject> {
        val list = (if (DirectAgents.reachable(this)) DirectAgents.view?.optJSONArray("list") else null) ?: return emptyList()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it) }.filter { it.optBoolean("listed", true) && (DirectAgents.waits(it) || it.optString("state") == "working") }
    }

    private fun servers() = DirectServers.list.let { list -> (0 until list.length()).mapNotNull { list.optJSONObject(it) } }

    /** What plays on this phone, as far as its notification access lets Niro see. */
    private fun player() = if (NotificationMirror.instance == null) null else runCatching {
        getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(this, NotificationMirror::class.java))
    }.getOrNull()?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING && !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank() }

    /** More than one (paired before a phone had one computer): each with what can be done with it. */
    private fun others(computers: List<Paired>) = if (computers.size < 2) emptyList() else computers.map {
        Fact(it.name, s(if (!it.connected) R.string.home_away else if (it.relayed) R.string.home_relay else R.string.home_here), act = Act(Do.COMPUTER, it.fingerprint))
    }

    /** What the person still has to allow: the first thing waits, the others are for after it. Codes are scanned only to [pair]. */
    private fun steps(pair: Boolean): List<Fact> {
        val listening = NotificationMirror.instance != null
        // Allowed, but the phone won't start it: Xiaomi's Autostart, off for every new app.
        val held = !listening && NotificationMirror.allowed(this)
        // A scanned code is a link to Niro's website: Android opens it here only once the user allows it.
        val links = if (!pair || Build.VERSION.SDK_INT < 31) emptyMap() else getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
            .getDomainVerificationUserState(packageName)?.hostToStateMap.orEmpty()
        return listOfNotNull(
            if (listening) null else if (held) Fact(s(R.string.step_notifications), more = s(R.string.step_notifications_held), act = Act(Do.AUTOSTART), key = s(R.string.step_open))
                else Fact(s(R.string.step_notifications), more = s(R.string.step_notifications_how), act = Act(Do.LISTENER), key = s(R.string.ob_allow)),
            if (listening && Island.mode(this) == Island.Mode.OFF) Fact(s(R.string.step_overlay), more = s(R.string.step_overlay_how), act = Act(Do.OVERLAY), key = s(R.string.ob_allow)) else null,
            if (!pair || Build.VERSION.SDK_INT < 31 || links.values.any { it != android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE }) null
                else Fact(s(R.string.step_links), more = s(R.string.step_links_how, links.keys.firstOrNull() ?: "nerufuyo.github.io"), act = Act(Do.LINKS), key = s(R.string.ob_allow)),
            if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) null
                else Fact(s(R.string.step_background), more = s(R.string.step_background_how), act = Act(Do.BACKGROUND), key = s(R.string.ob_allow)),
        ).mapIndexed { i, step -> step.copy(waits = i == 0) }
    }

    private fun rest(computers: List<Paired>) = listOfNotNull(
        if (Watch.allowed(this) && Watch.chosen(this) != null) null else Fact(s(R.string.more_watch), s(R.string.more_watch_none), act = Act(Do.WATCH)),
        Fact(s(R.string.more_away), s(if (DirectRelay.relay(this) != null) R.string.set_on else R.string.set_off), act = Act(Do.AWAY)),
        if (computers.any { it.connected && !it.owner }) Fact(s(R.string.home_guest), act = Act(Do.GUEST)) else null,
        // Niro's issues, not Nearside's: problems with this fork go to its own repository.
        Fact(s(R.string.more_problem), "GitHub", act = Act(Do.PROBLEM)),
        computers.singleOrNull()?.let { Fact(s(R.string.home_unpair_of, it.name), act = Act(Do.UNPAIR, it.fingerprint)) },
    )

    private fun tools(): List<Tool> {
        val owner = DirectAgents.reachable(this)
        val island = NotificationMirror.instance != null && Island.mode(this) != Island.Mode.OFF
        val apps = NoirIcons.apps
        return listOfNotNull(
            Tool(Act(Do.ISLAND), R.drawable.ic_set_island, s(R.string.key_island), s(if (island) R.string.set_on else R.string.key_needs)),
            Tool(Act(Do.ICONS), R.drawable.ic_set_icons, s(R.string.key_icons), if (apps == null) "" else s(R.string.icons_have, apps.count { it.icon != null }, apps.size)),
            if (owner && DirectAgents.available) Tool(Act(Do.AGENTS), R.drawable.ic_set_agents, s(R.string.key_agents), "") else null,
            if (owner && DirectMeeting.live) Tool(Act(Do.MEETING), R.drawable.ic_set_meeting, s(R.string.key_meeting), "") else null,
        )
    }

    // MARK: How it is shown

    private fun show(now: Scene, toss: Boolean) {
        val grey = if (now.lit) Noir.WHITE else Noir.GREY
        val main = name(if (now.waits) Noir.due(now.now) else now.now, if (now.now.length > 28) Noir.TITLE else Noir.NOW).apply { setTextColor(grey); isAccessibilityHeading = true }
        if (now.waits) main.contentDescription = "${now.now}. ${s(R.string.agents_needs)}"
        computer.screen.apply {
            removeAllViews()
            if (now.name.isNotEmpty()) addView(line().apply {
                addView(text().apply { text = now.name; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, rest())
                addView(text(Noir.SMALL, Noir.GREY).apply { text = now.way }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(Noir.GAP) })
            }, wide().apply { bottomMargin = dp(18) })
            addView(main)
            if (now.more.isNotEmpty()) addView(text(color = if (now.waits) Noir.WHITE else Noir.GREY).apply { text = now.more; maxLines = 4; ellipsize = TextUtils.TruncateAt.END }, wide(top = 8))
            if (now.keys.isNotEmpty()) addView(keys(*now.keys.mapIndexed { i, key -> button(key.label, main = i == 0) { act(key.act, it) }.apply { contentDescription = key.spoken } }.toTypedArray()), wide(top = 20))
            else addView(View(context), LinearLayout.LayoutParams(1, dp(Noir.EDGE)))
        }
        if (toss) toss(main)
    }

    /** A drop of its ember jumps out of Niro's side and becomes the full stop: this waits for you, since now. */
    private fun toss(to: TextView) {
        val stop = (to.text as? Spanned)?.getSpans(0, to.text.length, Due::class.java)?.firstOrNull() ?: return
        if (!Noir.moves) return
        stop.size = 0f
        // Once Niro has landed, if it is on its way.
        to.postDelayed({
            val words = to.layout ?: return@postDelayed
            val at = to.text.length - 1; val from = IntArray(2); val end = IntArray(2)
            computer.niro.getLocationInWindow(from); to.getLocationInWindow(end)
            val x0 = from[0] + computer.niro.width * 0.18f; val y0 = from[1] + computer.niro.feet * 0.8f
            val x1 = end[0] + words.getPrimaryHorizontal(at) + to.textSize * 0.145f; val y1 = end[1] + words.getLineBaseline(words.getLineForOffset(at)) - to.textSize * 0.105f
            val drop = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Noir.EMBER) }
            val over = window.decorView.overlay.also { it.add(drop) }
            val r = to.textSize * 0.105f
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = Noir.HOP; interpolator = LinearInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    val x = x0 + (x1 - x0) * t; val y = y0 + (y1 - y0) * t - dp(40) * 4 * t * (1 - t)
                    drop.setBounds((x - r).toInt(), (y - r).toInt(), (x + r).toInt(), (y + r).toInt())
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        over.remove(drop)
                        ValueAnimator.ofFloat(1.8f, 1f).apply { duration = Noir.CHANGE; interpolator = Noir.EASE; addUpdateListener { stop.size = it.animatedValue as Float; to.invalidate() }; start() }
                    }
                })
                start()
            }
        }, if (computer.hops) Noir.HOP else 0)
    }

    private fun show(now: List<Fact>, rest: List<Fact>, tools: List<Tool>) {
        facts.removeAllViews()
        // With very large words what Niro has is part of the page: four words beside each other no longer fit at its foot.
        if (large) tools.forEach { tool -> facts.addView(thing(tool.name, sub = tool.state) { act(tool.act, it) }) }
        now.forEach { fact ->
            if (fact.key == null) facts.addView(thing(fact.name, fact.value, fact.more, fact.waits, fact.act?.let { what -> { from: View -> act(what, from) } }))
            else facts.addView(row(name(if (fact.waits) Noir.due(fact.name) else fact.name), fact.more, button(fact.key) { act(fact.act!!, it) }.apply { contentDescription = "${fact.key}. ${fact.name}" }))
        }
        facts.addView(View(this), LinearLayout.LayoutParams(1, dp(Noir.EDGE)))
        rest.forEach { fact -> facts.addView(nav(fact.name, fact.value) { act(fact.act!!, it) }) }
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
        facts.addView(note(s(R.string.home_version, applicationInfo.loadLabel(packageManager), version)).apply { setPadding(dp(Noir.EDGE), dp(Noir.GAP), dp(Noir.EDGE), dp(Noir.EDGE)) })
    }

    /** What Niro has, each a NOIR icon as it would be on the home screen. */
    private fun show(tools: List<Tool>) {
        dock.removeAllViews()
        dock.visibility = if (large) View.GONE else View.VISIBLE
        tools.forEach { tool ->
            dock.addView(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(6), 0, dp(6))
                addView(icon(tool.icon).apply { setBackgroundResource(R.drawable.tile_noir); setPadding(dp(14), dp(14), dp(14), dp(14)) }, LinearLayout.LayoutParams(dp(56), dp(56)))
                addView(text(Noir.SMALL).apply { text = tool.name; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) })
                taps(listOf(tool.name, tool.state).filter { it.isNotEmpty() }.joinToString(". "), Edge(context, 20, rim = false)) { act(tool.act, it) }.button()
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    // MARK: What is pressed

    private fun act(what: Act, from: View) {
        val app = Uri.parse("package:$packageName")
        when (what.does) {
            Do.SCAN -> scan()
            Do.SCREEN -> openScreen(what.with.toInt())
            Do.UNPAIR -> computers().firstOrNull { it.fingerprint == what.with }?.let(::unpair)
            Do.COMPUTER -> computers().firstOrNull { it.fingerprint == what.with }?.let(::look)
            Do.LISTENER -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            Do.AUTOSTART -> openAutostart()
            Do.OVERLAY -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app))
            Do.LINKS -> if (Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, app))
            Do.BACKGROUND -> @android.annotation.SuppressLint("BatteryLife") startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app))
            Do.ISLAND -> go(from, IslandSettingsActivity::class.java)
            Do.ICONS -> go(from, IconsActivity::class.java)
            Do.AGENT -> go(from, AgentsActivity::class.java) { putExtra(AgentsActivity.PANE, what.with) }
            Do.AGENTS -> go(from, AgentsActivity::class.java)
            Do.MEETING -> go(from, MeetingActivity::class.java)
            Do.WATCH -> chooseWatch()
            Do.PLAYER -> player()?.sessionActivity?.let { runCatching { startIntentSender(it.intentSender, null, 0, 0, 0) } }
            Do.AWAY -> ask(s(R.string.more_away), s(if (DirectRelay.relay(this) != null) R.string.more_away_on else R.string.more_away_off), s(R.string.pair_ok), no = null) {}
            Do.GUEST -> ask(s(R.string.home_guest), s(R.string.home_guest_how), s(R.string.pair_ok), no = null) {}
            Do.PROBLEM -> web("https://github.com/nerufuyo/niro-control/issues")
        }
    }

    private fun look(computer: Paired) = over(computer.name) { dialog ->
        computer.screen?.let { port -> addView(nav(s(R.string.home_screen)) { dialog.dismiss(); openScreen(port) }) }
        addView(nav(s(R.string.home_unpair)) { dialog.dismiss(); unpair(computer) })
    }

    /** Every computer paired with this phone, the connected ones first. */
    private fun computers(): List<Paired> {
        val online = DirectServer.sessions.associate { it.fingerprint to it.relayed }
        val screens = DirectScreen.all(this).associate { it.fingerprint to it.local }
        return DirectKeys.paired(this).map { (fingerprint, name) ->
            Paired(name, connected = fingerprint in online, relayed = online[fingerprint] == true, screen = screens[fingerprint],
                fingerprint = fingerprint, owner = DirectKeys.isOwner(this, fingerprint))
        }.sortedWith(compareBy({ !it.connected }, { it.name.lowercase() }))
    }

    /** Optional: the watch whose link and battery the computer shows. */
    @android.annotation.SuppressLint("MissingPermission") // the names: in runCatching
    private fun chooseWatch() {
        if (!Watch.allowed(this)) return requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
        sheet(s(R.string.more_watch_title), s(R.string.more_watch_how), Watch.paired(this).map { it.address } + null, Watch.chosen(this)?.address, { address ->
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
    private fun unpair(computer: Paired) {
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

    companion object {
        /** It is in front, and shows by itself that a computer connects. */
        @Volatile var open = false
            private set
    }
}
