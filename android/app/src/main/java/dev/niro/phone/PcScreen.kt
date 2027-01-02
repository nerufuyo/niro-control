// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import dev.niro.phone.direct.DirectAgents
import dev.niro.phone.direct.DirectFiles
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectMeeting
import dev.niro.phone.direct.DirectRelay
import dev.niro.phone.direct.DirectScreen
import dev.niro.phone.direct.DirectServer
import dev.niro.phone.direct.DirectServers
import org.json.JSONObject
import java.time.ZoneId
import java.util.Date
import kotlin.math.ceil

/**
 * What Home, Activity and the account share: the computer, what goes on with it, what the phone still has to allow, and the
 * sheets about them. Each looks again every second while it is open, and makes again only what changed.
 */
abstract class PcScreen : NiroScreen() {
    private val handler = Handler(Looper.getMainLooper())
    private var askedAt = 0L
    private var openedAt = 0L
    private val refresh = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            if (DirectAgents.available && now - askedAt > 5000 && DirectAgents.reachable(this@PcScreen)) { askedAt = now; DirectAgents.ask(this@PcScreen, "") }
            render(); mark()
            handler.postDelayed(this, 1000)
        }
    }

    protected abstract fun render()

    /** A part of the page: made again only when what it shows is another. */
    protected inner class Part : FrameLayout(this@PcScreen) {
        private var shown: Any? = this
        init { clipChildren = false }
        fun show(what: Any?, make: () -> View?) {
            if (what == shown) return
            shown = what; removeAllViews()
            val view = make()
            if (view != null) addView(view, LayoutParams(-1, -2))
            visibility = if (view == null) GONE else VISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        open = true
        // Some phones (Xiaomi's autostart) drop the boot and update broadcasts: opening the app
        // puts the listener back for its paired computers.
        if (DirectKeys.isOn(this) && DirectKeys.paired(this).isNotEmpty()) DirectServer.start(this)
        NotificationMirror.wake(this)
        DirectServers.watch(true)
        askedAt = 0; openedAt = SystemClock.uptimeMillis()
        handler.post(refresh)
    }

    override fun onPause() {
        open = false
        DirectServers.watch(false)
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    // MARK: What is so now

    /** [screen]: the port here for its shared screen (DirectScreen), if it shares it. */
    protected data class Pc(val name: String, val connected: Boolean, val relayed: Boolean, val screen: Int?, val fingerprint: String, val owner: Boolean)

    /** Every computer paired with this phone, the connected ones first. (More than one only from before a phone had one.) */
    protected fun pcs(): List<Pc> {
        val online = DirectServer.sessions.associate { it.fingerprint to it.relayed }
        val screens = DirectScreen.all(this).associate { it.fingerprint to it.local }
        return DirectKeys.paired(this).map { (fingerprint, name) ->
            Pc(name, connected = fingerprint in online, relayed = online[fingerprint] == true, screen = screens[fingerprint],
                fingerprint = fingerprint, owner = DirectKeys.isOwner(this, fingerprint))
        }.sortedWith(compareBy({ !it.connected }, { it.name.lowercase() }))
    }

    /** What goes on with the computer and what is done: its agents, its meeting, its servers, the files on their way to it. */
    protected fun works(): List<Work> = DirectAgents.list(this).map { agent ->
        val state = DirectAgents.state(agent)
        Work("agent:" + agent.optString("pane"), Work.Kind.AGENT, state, agent.optString("name"),
            when (state) { Work.State.ASKS -> asks(agent); Work.State.RUNS -> doing(agent, this).ifEmpty { agent.optString("snippet") }; else -> agent.optString("snippet") }, agent.optLong("since"))
    } + listOfNotNull(meeting()) + DirectServers.list.let { list -> (0 until list.length()).mapNotNull { list.optJSONObject(it) } }.map { server ->
        Work("server:" + server.optString("name"), Work.Kind.SERVER, if (!server.optBoolean("ok")) Work.State.DOWN else if (server.optBoolean("warn")) Work.State.CHECK else Work.State.FINE,
            server.optString("name"), server.optString("line"))
    } + DirectFiles.shares.map { share ->
        Work("files:${share.id}", Work.Kind.FILES, if (share.cancelled) Work.State.CANCELLED else if (!share.over) Work.State.SENDS else if (share.failed == 0) Work.State.DONE else Work.State.FAILED,
            if (share.files == 1) share.name else s(R.string.work_files, share.files, share.to),
            if (share.cancelled || !share.over || share.failed == 0) "" else listOfNotNull(if (share.arrived > 0) s(R.string.files_some, share.arrived, share.files, share.to) else null, share.why).joinToString(". "),
            share.at, share.percent)
    }

    private fun meeting(): Work? {
        val view = DirectMeeting.view ?: return null
        if (!DirectServer.hasComputers) return null
        val (state, line) = when (view.optString("phase")) {
            "recording" -> Work.State.RECORDS to s(R.string.meeting_later)
            "writing" -> Work.State.WRITES to ""
            "done" -> Work.State.DONE to view.optJSONObject("notes")?.optString("summary").orEmpty()
            "failed" -> Work.State.FAILED to view.optString("error")
            else -> return null
        }
        val since = view.optLong("ended_ms").takeIf { state >= Work.State.FAILED && it > 0 } ?: view.optLong("started_ms")
        return Work("meeting", Work.Kind.MEETING, state, s(R.string.meeting_on, pcs().firstOrNull { it.connected }?.name.orEmpty()), line, since)
    }

    /** What plays on this phone, as far as its notification access lets Niro see. */
    protected fun player() = if (NotificationMirror.instance == null) null else runCatching {
        getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(this, NotificationMirror::class.java))
    }.getOrNull()?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING && !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank() }

    /** What an agent that waits wants to know, or which tool it wants to use. */
    private fun asks(agent: JSONObject) = DirectAgents.asks(agent).let { if (agent.optString("state") == "blocked" && it == DirectAgents.tool(agent)) s(R.string.doing_asks, it) else it }

    // MARK: How it is said

    protected fun picture(kind: Work.Kind) = when (kind) {
        Work.Kind.AGENT -> R.drawable.pic_agent; Work.Kind.MEETING -> R.drawable.pic_meeting; Work.Kind.SERVER -> R.drawable.pic_server
        Work.Kind.FILES -> R.drawable.pic_files; Work.Kind.MUSIC -> R.drawable.pic_music
    }

    protected fun ground(kind: Work.Kind) = when (kind) {
        Work.Kind.AGENT, Work.Kind.SERVER -> R.color.tint_lilac; Work.Kind.MEETING -> R.color.tint_sky; Work.Kind.FILES -> R.color.tint_mint; Work.Kind.MUSIC -> R.color.tint_sand
    }

    protected fun said(work: Work): String = when {
        work.state == Work.State.SENDS && work.percent != null -> s(R.string.is_sending_at, work.percent)
        work.state == Work.State.DONE && work.kind == Work.Kind.FILES -> s(R.string.is_there)
        work.state == Work.State.DONE && work.kind == Work.Kind.MEETING -> s(R.string.meeting_done)
        else -> s(work.state.words)
    }

    /** "Today, 09:32": the clock as the phone shows it. */
    protected fun time(at: Long): String {
        if (at <= 0) return s(R.string.time_now)
        val clock = android.text.format.DateFormat.getTimeFormat(this).format(Date(at))
        return when (day(at, System.currentTimeMillis(), ZoneId.systemDefault())) {
            Day.TODAY -> s(R.string.time_today, clock)
            Day.YESTERDAY -> s(R.string.time_yesterday, clock)
            Day.EARLIER -> "${android.text.format.DateUtils.formatDateTime(this, at, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)}, $clock"
        }
    }

    protected fun open(work: Work) = when (work.kind) {
        Work.Kind.AGENT -> startActivity(Intent(this, AgentActivity::class.java).putExtra(AgentActivity.PANE, work.id.removePrefix("agent:")))
        Work.Kind.MEETING -> startActivity(Intent(this, MeetingActivity::class.java))
        Work.Kind.SERVER, Work.Kind.FILES -> startActivity(WorkActivity.of(this, work.kind))
        Work.Kind.MUSIC -> { player()?.sessionActivity?.let { runCatching { startIntentSender(it.intentSender, null, 0, 0, 0) } }; Unit }
    }

    // MARK: What is left to allow

    /** Something the person should see to on the phone; [close] when it can also be put away. */
    protected class Step(val id: String, val words: String, val key: String, val picture: Int, val close: (() -> Unit)? = null, val go: () -> Unit)

    /** [all]: also what only matters to connect a computer. */
    protected fun steps(all: Boolean): List<Step> {
        fun step(what: Access, words: Int) = if (!what.there || what.given(this)) null else Step(what.name, s(words), s(R.string.ob_allow), what.picture) { allow(what) }
        // Allowed, yet not running for a while: the phone stopped it, as Xiaomi's autostart does while it is off.
        val held = NotificationMirror.instance == null && Access.LISTENER.given(this) && SystemClock.uptimeMillis() - openedAt > 3000
        return listOfNotNull(
            step(Access.LISTENER, R.string.step_listener),
            if (held) Step("held", s(R.string.step_held), s(R.string.step_set), R.drawable.pic_plug) { autostart() } else null,
            if (NotificationMirror.instance == null) null else step(Access.OVERLAY, R.string.step_overlay),
            when {
                held || !Autostart.asks(this) -> null
                Autostart.looked -> Step("looked", s(R.string.step_looked), s(R.string.step_looked_yes), R.drawable.pic_plug, ::settle, ::settle)
                else -> Step("autostart", s(R.string.step_autostart), s(R.string.step_set), R.drawable.pic_plug, ::settle) { autostart() }
            },
            if (!all && DirectKeys.paired(this).isNotEmpty()) null else step(Access.LINKS, R.string.step_links),
            step(Access.BACKGROUND, R.string.step_background),
            step(Access.NOTICES, R.string.step_notices),
        )
    }

    private fun settle() { Autostart.settle(this); render() }

    /** The steps as cards beside each other; one alone is as wide as the page. */
    protected fun steps(steps: List<Step>): View? = strip(steps.map { step -> { card(step) } }, 302)

    private fun card(step: Step) = line().apply {
        background = box(R.color.note, 16, R.color.note_edge); minimumHeight = dp(112); setPadding(dp(Ui.EDGE), dp(14), dp(Ui.EDGE), dp(6)); gravity = Gravity.BOTTOM
        addView(column().apply {
            addView(words(step.words, 15f, R.color.note_ink, 700))
            addView(Space(context), LinearLayout.LayoutParams(1, 0, 1f)) // a View would take all the room there is
            addView(words(step.key, 14f, weight = 600).apply {
                gravity = Gravity.CENTER; minHeight = dp(48); pad(16, 8); background = within(box(R.color.card, 16, R.color.edge), 8)
                taps("${step.key}. ${step.words}", 16, 8) { step.go() }
            }, LinearLayout.LayoutParams(-2, -2))
        }, LinearLayout.LayoutParams(0, -1, 1f))
        addView(FrameLayout(context).apply {
            addView(picture(step.picture), FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).apply { bottomMargin = dp(8) })
            if (step.close != null) addView(key(R.drawable.ph_close, s(R.string.step_close), R.color.note_ink) { step.close.invoke() }.apply { pad(16, 16) }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { topMargin = -dp(14); marginEnd = -dp(Ui.EDGE) })
        }, LinearLayout.LayoutParams(dp(72), -1).apply { marginStart = dp(8) })
    }

    /** Cards of one width beside each other; one alone is as wide as the page. Null when there are none. */
    protected fun strip(cards: List<() -> View>, width: Int): View? = when (cards.size) {
        0 -> null
        1 -> FrameLayout(this).apply { pad(Ui.EDGE, 0); addView(cards[0](), FrameLayout.LayoutParams(-1, -2)) }
        else -> sideways(line().apply {
            val wide = dp(minOf(width, resources.configuration.screenWidthDp - 56))
            cards.forEachIndexed { i, card -> addView(card(), LinearLayout.LayoutParams(wide, -1).apply { if (i > 0) marginStart = dp(10) }) }
        })
    }

    // MARK: What can be done

    /** What Niro has, each with its picture: eight on Home, all of them under More. */
    protected enum class Do(val label: Int, val picture: Int, val ground: Int) {
        AGENTS(R.string.do_agents, R.drawable.pic_agent, R.color.tint_lilac), MEETING(R.string.do_meeting, R.drawable.pic_meeting, R.color.tint_sky),
        SERVERS(R.string.do_servers, R.drawable.pic_server, R.color.tint_lilac), ISLAND(R.string.tab_island, R.drawable.pic_island, R.color.tint_sky),
        ICONS(R.string.tab_icons, R.drawable.pic_icons, R.color.tint_sand), WATCH(R.string.more_watch, R.drawable.pic_watch, R.color.tint_sky),
        AWAY(R.string.do_away, R.drawable.pic_away, R.color.tint_mint), MORE(R.string.pc_more, R.drawable.ph_all, R.color.round),
        SCREEN(R.string.do_screen, R.drawable.pic_pc, R.color.tint_sky), SEND(R.string.do_send, R.drawable.pic_files, R.color.tint_mint),
        FOCUS(R.string.set_focus, R.drawable.pic_focus, R.color.tint_sand), PRAYER(R.string.feat_prayer, R.drawable.pic_prayer, R.color.tint_lilac),
        ACCESS(R.string.set_permissions, R.drawable.pic_shield, R.color.tint_sky),
    }

    /** What is not set up yet opens what sets it up. */
    protected fun act(what: Do) {
        val paired = DirectKeys.paired(this).isNotEmpty()
        when (what) {
            Do.AGENTS -> if (paired) startActivity(WorkActivity.of(this, Work.Kind.AGENT)) else pair()
            Do.SERVERS -> if (paired) startActivity(WorkActivity.of(this, Work.Kind.SERVER)) else pair()
            Do.MEETING -> if (paired) startActivity(Intent(this, MeetingActivity::class.java)) else pair()
            Do.ISLAND -> open(Tab.ISLAND)
            Do.ICONS -> open(Tab.ICONS)
            Do.WATCH -> chooseWatch()
            Do.AWAY -> away()
            Do.MORE -> more()
            Do.SCREEN -> screen()
            Do.SEND -> if (paired) startActivity(Intent(this, ShareActivity::class.java)) else pair()
            Do.FOCUS, Do.PRAYER, Do.ACCESS -> startActivity(Intent(this, IslandSettingsActivity::class.java).putExtra(IslandSettingsActivity.PAGE, what.name))
        }
    }

    /** [what] in rows, each with what it [says] over its picture. */
    protected fun grid(what: List<Do>, says: Map<Do, String>, then: () -> Unit = {}): View = column().apply {
        clipChildren = false; pad(8, 0)
        val across = if (large || narrow) 3 else 4
        what.chunked(across).forEach { row -> addView(line().apply {
            gravity = Gravity.TOP; clipChildren = false
            row.forEach { addView(tile(it, says[it], then), rest()) }
            repeat(across - row.size) { addView(Space(context), rest()) }
        }) }
    }

    private fun tile(what: Do, says: String?, then: () -> Unit) = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, 0, 0, dp(8)); clipChildren = false
        addView(FrameLayout(context).apply {
            clipChildren = false
            fun at(x: Int, y: Int, size: Int) = FrameLayout.LayoutParams(dp(size), dp(size)).apply { leftMargin = dp(x); topMargin = dp(y) }
            if (what == Do.MORE) addView(glyph(what.picture).apply { background = box(what.ground, 28); pad(15, 15) }, at(6, 9, 55))
            else { addView(View(context).apply { background = box(what.ground, 16) }, at(6, 9, 55)); addView(picture(what.picture), at(13, 13, 54)) }
            if (says != null) {
                val tag = words(says, color = R.color.page, weight = 700).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f * resources.configuration.fontScale.coerceAtMost(1.5f))
                    background = Say(context, getColor(R.color.ink)); setPadding(dp(6), dp(2), dp(6), dp(2 + Say.TAIL)); isSingleLine = true
                }
                // As wide as its words, past the picture too: they are never cut.
                addView(tag, FrameLayout.LayoutParams(ceil(tag.paint.measureText(says)).toInt() + dp(12), -2).apply { leftMargin = dp(3) })
            }
        }, LinearLayout.LayoutParams(dp(67), dp(67)))
        addView(words(s(what.label), 12.5f, R.color.ink_2, 600).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), dp(5), dp(2), 0) }, wide())
        taps(listOfNotNull(s(what.label), says?.lowercase()).joinToString(". "), 16) { then(); act(what) }
    }

    private fun more() { over(s(R.string.more_title)) { dialog -> addView(grid(Do.entries - Do.MORE, emptyMap()) { dialog.dismiss() }, wide(8)) } }

    /** What can be done with one computer. */
    protected fun look(pc: Pc) = over(pc.name, how(pc)) { dialog ->
        fun row(glyph: Int, name: Int, go: () -> Unit) = add(nav(s(name), glyph = glyph) { dialog.dismiss(); go() })
        addView(View(context), LinearLayout.LayoutParams(1, dp(6)))
        row(R.drawable.ph_monitor, R.string.do_screen, ::screen)
        row(R.drawable.ph_send, R.string.do_send) { act(Do.SEND) }
        row(R.drawable.ph_qr, R.string.pc_other, ::pair)
        row(R.drawable.ph_unlink, R.string.pc_unpair) { unpair(pc) }
    }

    /** How one computer is, in a line. */
    protected fun how(pc: Pc) = s(if (!pc.connected) R.string.pc_away else if (pc.owner) R.string.pc_owner else R.string.pc_guest)

    /** The three things to do, in the order they are done, and the phone's scanner. */
    protected fun pair() {
        val now = pcs().singleOrNull()
        over(s(R.string.pair_title), now?.let { s(R.string.pair_replaces, it.name) }) { dialog ->
            listOf(R.string.pair_step_1, R.string.pair_step_2, R.string.pair_step_3).forEachIndexed { i, step ->
                addView(line().apply {
                    addView(words("${i + 1}", 14f, R.color.link, 700).apply { gravity = Gravity.CENTER; background = box(R.color.soft, 14) }, square(28))
                    addView(words(s(step), 15f), rest().apply { marginStart = dp(Ui.GAP) })
                }, inset(if (i == 0) 18 else 14))
            }
            addView(keys(button(s(R.string.pair_scan), main = true) { dialog.dismiss(); scan() }), inset(18))
        }
    }

    /** The phone's own code scanner, then its camera (which reads codes on most phones), then Google Lens. */
    private fun scan() {
        val launch = { app: String -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app) }
        for (intent in listOf(launch("com.xiaomi.scanner"), Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), launch("com.google.ar.lens"))) {
            if (runCatching { startActivity(intent) }.isSuccess) return
        }
    }

    /** Asks first: the computer can't reach this phone afterwards until it pairs again. */
    private fun unpair(pc: Pc) = ask(s(R.string.unpair_title, pc.name), s(R.string.unpair_how), s(R.string.pc_unpair)) { DirectServer.unpair(this, pc.fingerprint); render() }

    /** The computer's screen in a remote desktop app, or what has to be done first to see it. */
    protected fun screen() {
        val pcs = pcs(); val here = pcs.filter { it.connected }; val shared = here.filter { it.screen != null }
        when {
            pcs.isEmpty() -> pair()
            here.isEmpty() -> ask(s(R.string.home_away), joins(), s(R.string.pair_ok), no = null)
            shared.size == 1 -> openScreen(shared[0].screen!!)
            shared.size > 1 -> sheet(s(R.string.do_screen), null, shared, null, { it!!.name }) { openScreen(it!!.screen!!) }
            here.none { it.owner } -> ask(s(R.string.do_screen), s(R.string.guest_how), s(R.string.pair_ok), no = null)
            else -> command(s(R.string.screen_off), s(R.string.screen_how), "niro-phone screen on")
        }
    }

    /** At DirectScreen's port; Windows App takes rdp: links. */
    private fun openScreen(port: Int) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("rdp://full%20address=s:127.0.0.1:$port"))) }
            .onFailure { ask(s(R.string.do_screen), s(R.string.screen_app), s(R.string.screen_app_get)) { web("market://details?id=com.microsoft.rdc.androidx") } }
    }

    private fun away() {
        if (DirectKeys.paired(this).isEmpty()) return pair()
        if (DirectRelay.relay(this) != null) ask(s(R.string.do_away), s(R.string.relay_on), s(R.string.pair_ok), no = null) else command(s(R.string.do_away), s(R.string.relay_off), "niro-phone relay set")
    }

    /** What is done on the computer, with the words to type there. */
    protected fun command(name: String, how: String, command: String) = over(name, how) { dialog ->
        addView(words(command, 14f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); background = box(R.color.pale, 12, R.color.edge); pad(Ui.EDGE, 14) }, inset(14))
        addView(keys(button(s(R.string.pair_ok), main = true) { dialog.dismiss() }), inset(14))
    }

    /** Optional: the watch whose link and battery the computer shows. */
    private fun chooseWatch() {
        if (!Watch.allowed(this)) return requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), ASK_WATCH)
        sheet(s(R.string.more_watch_title), s(R.string.more_watch_how), Watch.paired(this).map { it.address } + null, Watch.chosen(this)?.address, { address ->
            if (address == null) s(R.string.more_watch_none) else Watch.paired(this).firstOrNull { it.address == address }?.let(Watch::name) ?: address
        }) {
            Watch.choose(this, it)
            PhoneStatus.watchChanged()
            render()
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != ASK_WATCH || results.isEmpty()) return
        if (results[0] == PackageManager.PERMISSION_GRANTED) chooseWatch()
        // Android asks no more: from here on only the app's own page can allow it.
        else if (!shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) ask(s(R.string.more_watch), s(R.string.more_watch_denied), s(R.string.step_open)) { startActivity(Access.app(this)) }
    }

    companion object {
        private const val ASK_WATCH = 1
        /** One of them is in front, and shows by itself that a computer connects. */
        @Volatile var open = false
            private set

        /** What an agent does, in everyday words where its tool is one that most of them have; else the tool as it is called. */
        fun doing(agent: JSONObject, context: android.content.Context): String {
            val tool = if (agent.isNull("tool")) "" else agent.optString("tool")
            val what = agent.optString("input").trim().lineSequence().first()
            val file = what.trimEnd('/').substringAfterLast('/')
            val (words, of) = when (tool.lowercase()) {
                "edit", "multiedit", "write", "notebookedit", "apply_patch" -> R.string.doing_edit to file
                "read" -> R.string.doing_read to file
                "bash", "shell", "exec", "exec_command" -> R.string.doing_run to what
                "grep", "glob", "websearch", "web_search" -> R.string.doing_search to what
                "webfetch" -> R.string.doing_open to what
                else -> return listOf(tool, what).filter { it.isNotBlank() }.joinToString(": ")
            }
            return if (of.isBlank()) tool else context.getString(words, of)
        }
    }
}
