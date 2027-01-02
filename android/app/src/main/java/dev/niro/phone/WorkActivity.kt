// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.content.Context
import android.content.Intent
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.niro.phone.direct.DirectAgents
import dev.niro.phone.direct.DirectFiles

/** Activity: what goes on with the computer and what is done, the newest first, with what waits for the person above it. */
class WorkActivity : PcScreen() {
    private var over = false
    private var kind: Work.Kind? = null
    /** Only what waits for the person, or only what does not; null for both. */
    private var waits: Boolean? = null
    private lateinit var page: ScrollView
    private lateinit var tabs: LinearLayout
    private lateinit var kinds: LinearLayout
    private lateinit var status: TextView
    private val servers by lazy { Part() }
    private lateinit var list: LinearLayout
    private lateinit var empty: Empty
    private val items = ArrayList<Item>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        over = savedInstanceState?.getBoolean(OVER) ?: false
        kind = (savedInstanceState?.getString(KIND) ?: intent.getStringExtra(KIND).takeIf { savedInstanceState == null })?.let(Work.Kind::valueOf)
        tabs = line().apply { setPadding(dp(Ui.EDGE), 0, dp(Ui.EDGE), 0); addView(tab(R.string.work_now, false)); addView(tab(R.string.work_done, true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) }) }
        kinds = line().apply {
            for ((kind, label) in listOf(Work.Kind.AGENT to R.string.do_agents, Work.Kind.MEETING to R.string.do_meeting, Work.Kind.SERVER to R.string.do_servers))
                addView(chip(s(label)) { this@WorkActivity.kind = kind.takeIf { it != this@WorkActivity.kind }; turned() }.apply { tag = kind }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
        }
        status = chip("") { chooseStatus() }.apply {
            setCompoundDrawablesRelative(null, null, getDrawable(R.drawable.ph_down)!!.mutate().apply { setTint(getColor(R.color.ink_2)); setBounds(0, 0, dp(12), dp(12)) }, null); compoundDrawablePadding = dp(6)
        }
        list = column(); empty = Empty()
        page = scroll(capped(column().apply {
            setPadding(0, dp(6), 0, dp(Ui.EDGE))
            addView(sideways(line().apply { addView(kinds); addView(status) })); addView(servers, inset(8)); addView(list); addView(empty)
        }))
        val head = column().apply {
            addView(title(s(R.string.tab_work))); addView(hairline(), LinearLayout.LayoutParams(-1, 1).apply { topMargin = dp(6) }); addView(tabs, wide())
        }
        setContentView(frame(head, page, tab = Tab.WORK))
        turned()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putBoolean(OVER, over); out.putString(KIND, kind?.name) }

    override fun again() = page.smoothScrollTo(0, 0)

    private fun hairline() = View(this).apply { setBackgroundColor(getColor(R.color.edge)) }

    private fun tab(label: Int, over: Boolean) = words(s(label), 15f).apply {
        gravity = Gravity.CENTER; minHeight = dp(50); pad(10, 0); tag = over
        taps { this@WorkActivity.over = over; waits = null; turned(); page.scrollTo(0, 0) }
    }

    /** Another list was asked for. */
    private fun turned() {
        for (i in 0 until tabs.childCount) (tabs.getChildAt(i) as TextView).apply {
            val on = tag == over
            isSelected = on; setTextColor(getColor(if (on) R.color.ink else R.color.grey)); typeface = face(if (on) 700 else 600)
            background = if (!on) null else LayerDrawable(arrayOf(box(R.color.accent, 0))).apply { setLayerHeight(0, dp(3)); setLayerGravity(0, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL) }
        }
        kinds.chosen(kind)
        // What is done waits for nobody.
        status.visibility = if (over) View.GONE else View.VISIBLE
        status.text = s(when (waits) { null -> R.string.work_status; true -> R.string.work_waits; false -> R.string.work_goes })
        status.chosen(waits != null)
        render()
    }

    private fun chooseStatus() = sheet(s(R.string.work_status), null, listOf(null, true, false), waits, { s(when (it) { null -> R.string.work_any; true -> R.string.work_waits; false -> R.string.work_goes }) }) { waits = it; turned() }

    override fun render() {
        val all = works(); val now = all.part(over, kind, waits)
        // The same things in the same order are filled in again, so what is read aloud or held is not taken away.
        if (now.map { it.id } != items.map { it.work?.id }) {
            items.clear(); list.removeAllViews()
            now.forEach { _ -> items += Item().also { list.addView(it) } }
        }
        now.forEachIndexed { i, work -> items[i].show(work) }
        val read = all.filter { it.kind == Work.Kind.SERVER }.map { it.state }
        servers.show(if (over || kind != null || waits != null || read.isEmpty()) null else read) { if (over || kind != null || waits != null || read.isEmpty()) null else servers(read) }

        val pcs = pcs(); val view = DirectAgents.view
        when {
            now.isNotEmpty() -> empty.visibility = View.GONE
            pcs.isEmpty() -> empty.say(s(R.string.pc_none), s(R.string.work_pair), key = s(R.string.pair_go)) { pair() }
            over -> empty.say(s(R.string.work_none_done))
            pcs.none { it.connected } -> empty.say(s(R.string.home_away), joins(), Drop.Mood.ASLEEP)
            pcs.none { it.connected && it.owner } -> empty.say(s(R.string.pc_guest), s(R.string.guest_how))
            kind == Work.Kind.SERVER -> empty.say(s(R.string.servers_none), s(R.string.servers_how, SERVERS))
            kind == Work.Kind.MEETING -> empty.say(s(R.string.meeting_none), s(R.string.meeting_none_how))
            waits == true -> empty.say(s(R.string.work_none_waits))
            DirectAgents.available && view == null -> empty.say(s(R.string.checking), mood = Drop.Mood.LOOKING)
            view?.has("error") == true -> empty.say(s(R.string.agents_failed), view.optString("error"), Drop.Mood.SAD)
            kind == Work.Kind.AGENT -> empty.say(s(R.string.agents_none), s(R.string.agents_none_how))
            else -> empty.say(s(R.string.home_quiet), s(R.string.work_none_how))
        }
    }

    /** The servers in a line, and the way to each. */
    private fun servers(read: List<Work.State>): View {
        val down = read.count { it == Work.State.DOWN }; val check = read.count { it == Work.State.CHECK }
        val words = if (down > 0) s(R.string.servers_down, read.size - down, down) else if (check > 0) s(R.string.servers_check, read.size, check) else s(R.string.servers_fine, read.size)
        return line().apply {
            background = box(R.color.pale, Ui.CORNER, R.color.edge); minimumHeight = dp(54); pad(14, 10)
            addView(picture(R.drawable.pic_server), square(26))
            addView(words(words, 15f, if (down > 0) R.color.bad else R.color.ink_2, if (down > 0) 600 else 400), rest().apply { marginStart = dp(Ui.GAP); marginEnd = dp(Ui.GAP) })
            addView(glyph(R.drawable.ph_right), square(16))
            taps(words, Ui.CORNER) { kind = Work.Kind.SERVER; turned() }
        }
    }

    /** One of them: when it began, its picture and name, how it is, and what can be done about it. */
    private inner class Item : LinearLayout(this@WorkActivity) {
        var work: Work? = null
            private set
        private val time = text(Ui.SMALL, R.color.ink_2, 600)
        private val picture = picture(0).apply { pad(8, 8) }
        private val name = text(Ui.NAME, weight = 700).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1f) }
        private val sign = glyph(0)
        private val state = text(Ui.SMALL, R.color.ink_2, 600)
        private val said = text(Ui.SMALL, R.color.grey).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, dp(4)) }
        private val far = progress()
        private val go = button("") { press() }
        private val top = column().apply {
            setPadding(dp(Ui.EDGE), dp(14), dp(Ui.EDGE), dp(4))
            addView(time)
            addView(line().apply {
                gravity = Gravity.TOP
                addView(picture, square(66))
                addView(column().apply {
                    addView(name)
                    addView(line().apply { addView(sign, square(16)); addView(state, rest().apply { marginStart = dp(5) }) }, wide(6))
                    addView(far, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(10); bottomMargin = dp(4) })
                    addView((if (large) column() else line()).apply {
                        minimumHeight = dp(38)
                        addView(said, if (large) wide() else rest()); addView(go, LinearLayout.LayoutParams(-2, -2).apply { if (!large) marginStart = dp(10) })
                    }, wide())
                }, rest().apply { marginStart = dp(Ui.GAP) })
            }, wide(8))
        }

        init { orientation = VERTICAL; addView(top); addView(hairline(), LayoutParams(-1, 1).apply { topMargin = dp(8) }) }

        fun show(now: Work) {
            // Its time's words change by themselves at midnight.
            time.say(if (now.since <= 0 && now.over) "" else time(now.since)); time.visibility = if (time.text.isEmpty()) View.GONE else View.VISIBLE
            if (now == work) return
            val was = work; work = now
            if (was?.kind != now.kind) { picture.setImageResource(picture(now.kind)); picture.background = box(ground(now.kind), Ui.CORNER) }
            name.say(now.title); said.say(now.line); state.say(said(now))
            sign.setImageResource(now.state.glyph); sign.imageTintList = android.content.res.ColorStateList.valueOf(getColor(now.state.color))
            far.visibility = if (now.state == Work.State.SENDS) View.VISIBLE else View.GONE
            far.isIndeterminate = now.percent == null; far.progress = now.percent ?: 0
            val key = when { now.state == Work.State.SENDS -> R.string.cancel; now.state == Work.State.ASKS -> R.string.answer; opens(now) -> R.string.view; else -> null }
            go.visibility = if (key == null) View.GONE else View.VISIBLE
            if (key != null) { go.say(s(key)); go.contentDescription = "${s(key)}. ${now.title}"; go.main(now.state == Work.State.ASKS) }
            // Read as one thing, beside its key.
            if (opens(now) && was == null) top.taps { work?.let(::open) } else if (was == null) top.isScreenReaderFocusable = true
            top.contentDescription = listOf(now.title, state.text, now.line, time.text).filter { it.isNotBlank() }.joinToString(". ")
        }

        private fun press() {
            val work = work ?: return
            if (work.state != Work.State.SENDS) return open(work)
            DirectFiles.shares.firstOrNull { "files:${it.id}" == work.id }?.let { DirectFiles.cancel(context, it) }
            render()
        }
    }

    /** Servers and files are all here. */
    private fun opens(work: Work) = work.kind == Work.Kind.AGENT || work.kind == Work.Kind.MEETING

    companion object {
        private const val KIND = "kind"
        private const val OVER = "over"
        /** Where the computer's own list of servers is. */
        private const val SERVERS = "~/.config/niro-control/servers.json"

        /** Activity with only what is of one [kind]. */
        fun of(context: Context, kind: Work.Kind): Intent = Intent(context, WorkActivity::class.java).putExtra(KIND, kind.name)
    }
}
