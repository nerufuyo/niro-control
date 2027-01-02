// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.niro.phone.direct.DirectAgents
import org.json.JSONObject

/**
 * Orca's agents on the computer: the list, and one agent (a second instance of this screen, so Back
 * works) with its last prompt and reply, its terminal, and a prompt and keys to it.
 */
class AgentsActivity : NiroScreen() {
    /** The agent shown; empty for the list. */
    private val pane by lazy { intent.getStringExtra(PANE).orEmpty() }
    private val handler = Handler(Looper.getMainLooper())
    /** The answer drawn (null once only a sentence is shown), and the one there was when last asking. */
    private var shown: JSONObject? = null
    private var before: JSONObject? = null
    private var askedAt = 0L
    /** When the prompt or key on its way was sent (0: none), and the prompt's text. One at a time, so keys keep their order. */
    private var sentAt = 0L
    private var sentText: String? = null

    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var mark: View
    private lateinit var under: View
    private lateinit var scroll: ScrollView
    private lateinit var notice: Notice
    private lateinit var readOnly: TextView
    private lateinit var list: LinearLayout
    private lateinit var asked: TextView
    private lateinit var reply: TextView
    private lateinit var terminal: TextView
    private lateinit var bar: LinearLayout
    private lateinit var input: EditText

    /** An agent in the list. Kept and filled in again, so what is read aloud or held is not taken away every two seconds. */
    private inner class Line(pane: String) {
        val name = name("").apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val mark = stop(Stop.NOW)
        val state = text(Noir.SMALL).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val about = text(Noir.SMALL, Noir.GREY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val said = text(Noir.SMALL, Noir.GREY).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val tile = column().apply {
            setPadding(dp(20), dp(Noir.EDGE), dp(20), dp(Noir.EDGE))
            addView(name)
            addView(line().apply { addView(mark, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) }); addView(state, rest()) }, wide(top = 4))
            addView(about, wide(top = 2)); addView(said, wide(top = 8))
            taps(surface = Tile(context)) { go(it, AgentsActivity::class.java) { putExtra(PANE, pane) } }.button().sinks()
        }

        fun fill(agent: JSONObject) {
            name.text = agent.optString("name")
            val needs = needs(agent)
            mark.visibility = if (needs) View.VISIBLE else View.GONE
            state.text = status(agent); state.setTextColor(if (needs) Noir.WHITE else Noir.GREY)
            about.text = listOf(agent.optString("project"), agent.optString("branch")).filter { it.isNotEmpty() }.joinToString(" · ")
            said.text = agent.optString("snippet"); said.visibility = if (said.text.isEmpty()) View.GONE else View.VISIBLE
            (tile.background as Tile).light = if (needs) Light.ON else if (agent.optString("state") == "working") Light.RUNNING else Light.REST
        }
    }
    private val lines = LinkedHashMap<String, Line>()

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            sendAnswered(now)
            // Every two seconds, but not on top of a question the computer hasn't answered yet.
            val waited = now - askedAt
            if (waited > 2000 && (DirectAgents.view !== before || waited > 10_000 || askedAt == 0L)) ask(now)
            render()
            handler.postDelayed(this, 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = name(s(R.string.key_agents), Noir.TITLE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        subtitle = text(Noir.SMALL, Noir.GREY).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        mark = stop(Stop.NOW)
        under = line().apply { visibility = View.GONE; addView(mark, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) }); addView(subtitle, rest()) }
        notice = Notice()
        readOnly = note(s(R.string.agents_chat))
        list = column()
        asked = card(s(R.string.agents_you), Noir.SMALL)
        reply = card(s(R.string.agents_reply))
        terminal = card(s(R.string.agents_terminal), 12f).apply { typeface = Typeface.MONOSPACE }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; clipToPadding = false
            addView(column().apply {
                setPadding(dp(Noir.EDGE), 0, dp(Noir.EDGE), dp(Noir.EDGE))
                addView(notice, wide(top = Noir.GAP)); addView(readOnly); addView(list)
                for (card in listOf(asked, reply, terminal)) addView(card.parent as View, wide(top = Noir.GAP))
            })
        }

        input = field(s(R.string.agents_prompt)).apply {
            // A fixed id, so a half-typed prompt survives turning the phone.
            id = android.R.id.input
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
        }
        bar = column().apply {
            setPadding(dp(Noir.EDGE), dp(8), dp(Noir.EDGE), dp(8))
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(line().apply {
                    for ((label, key, spoken) in KEYS) addView(button(label) { send("key", key) }.apply { contentDescription = spoken }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
                })
            })
            addView(line().apply {
                gravity = Gravity.BOTTOM
                addView(input, rest())
                addView(button(s(R.string.agents_send), main = true) { input.text.toString().takeIf { it.isNotBlank() }?.let { send("text", it) } }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            }, wide(top = 8))
        }
        setContentView(frame(top(title, under), scroll, bar))
    }

    override fun onResume() {
        super.onResume()
        askedAt = 0
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun ask(now: Long) {
        askedAt = now
        before = DirectAgents.view
        DirectAgents.ask(this, pane)
    }

    private fun send(field: String, value: String) {
        if (sentAt != 0L) return
        if (!DirectAgents.send(this, pane, field, value)) return toast(s(R.string.agents_not_sent))
        sentAt = SystemClock.elapsedRealtime()
        (input.background as Tile).light = Light.RUNNING
        sentText = value.takeIf { field == "text" }
    }

    /** The prompt leaves the box only once the computer says Orca took it. */
    private fun sendAnswered(now: Long) {
        if (sentAt == 0L) return
        val answer = DirectAgents.sent
        if (answer == null) {
            // It may have arrived: never sent again by itself.
            if (now - sentAt > 25_000) { arrived(); toast(s(R.string.agents_no_answer)) }
            return
        }
        arrived()
        if (!answer.optBoolean("ok")) return toast(answer.optString("error"))
        if (sentText != null && input.text.toString() == sentText) input.text.clear()
        askedAt = 0
    }

    private fun arrived() { sentAt = 0; (input.background as Tile).light = Light.REST }

    private fun render() {
        if (!DirectAgents.reachable(this)) return say(s(R.string.agents_away), Light.OFF, Drop.Mood.ASLEEP)
        val view = DirectAgents.view
        // An answer about another agent is from the screen just left.
        if (view == null || view.optString("pane") != pane) return say(s(R.string.agents_asking), Light.RUNNING, Drop.Mood.WATCHING)
        if (view === shown) return
        shown = view
        if (view.has("error")) return say(view.optString("error"))
        val list = view.optJSONArray("list") ?: org.json.JSONArray()
        val agents = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
        if (pane.isEmpty()) showList(agents) else showAgent(view, agents.firstOrNull { it.optString("pane") == pane })
    }

    /** Only a sentence: nothing that could be typed into stays on screen. */
    private fun say(message: String, light: Light = Light.REST, mood: Drop.Mood = Drop.Mood.CURIOUS) {
        notice.say(message, light, mood)
        shown = null
        for (view in listOf(readOnly, list, asked.parent as View, reply.parent as View, terminal.parent as View, bar)) view.visibility = View.GONE
    }

    private fun showList(agents: List<JSONObject>) {
        if (agents.isEmpty()) return say(s(R.string.agents_none), mood = Drop.Mood.AWAKE)
        for (view in listOf(notice, readOnly, bar)) view.visibility = View.GONE
        list.visibility = View.VISIBLE
        val panes = agents.map { it.optString("pane") }
        if (lines.keys.toList() != panes) {
            val had = HashMap(lines)
            lines.clear(); list.removeAllViews()
            for (pane in panes.distinct()) list.addView((had[pane] ?: Line(pane)).also { lines[pane] = it }.tile, wide(top = Noir.GAP))
        }
        agents.forEach { lines[it.optString("pane")]?.fill(it) }
    }

    private fun showAgent(view: JSONObject, agent: JSONObject?) {
        if (agent == null) return say(s(R.string.agents_gone))
        title.text = agent.optString("name")
        subtitle.text = status(agent)
        mark.visibility = if (needs(agent)) View.VISIBLE else View.GONE
        under.visibility = View.VISIBLE
        // Stays at the newest line, unless the reader has scrolled up.
        val atEnd = !scroll.canScrollVertically(1)
        fill(asked, view.optString("prompt"))
        fill(reply, view.optString("last"))
        fill(terminal, view.optString("screen"))
        val typable = view.has("screen")
        bar.visibility = if (typable) View.VISIBLE else View.GONE
        readOnly.visibility = if (typable) View.GONE else View.VISIBLE
        notice.visibility = View.GONE
        list.visibility = View.GONE
        // scrollTo, not fullScroll: that would take the focus out of the prompt being typed.
        if (atEnd) scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    private fun status(agent: JSONObject): String {
        val state = s(when (agent.optString("state")) { "blocked", "waiting" -> R.string.agents_needs; "working" -> R.string.agents_working; else -> R.string.agents_done })
        val tool = if (agent.isNull("tool")) "" else agent.optString("tool")
        if (state == s(R.string.agents_done) || tool.isEmpty()) return state
        return "$state · $tool ${agent.optString("input")}".trim().take(120)
    }

    private fun needs(agent: JSONObject) = agent.optString("state") in listOf("blocked", "waiting")

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val PANE = "pane"
        /** Label, orca.rs's name for it, and what a screen reader says. */
        val KEYS = listOf(
            Triple("Esc", "esc", "Escape"), Triple("⇧Tab", "shift-tab", "Shift Tab"), Triple("Tab", "tab", "Tab"),
            Triple("↑", "up", "Up"), Triple("↓", "down", "Down"), Triple("Enter", "enter", "Enter"),
            Triple("Ctrl+C", "ctrl-c", "Control C"),
        )
    }
}
