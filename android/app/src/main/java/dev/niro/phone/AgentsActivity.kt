// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.niro.phone.direct.DirectAgents
import org.json.JSONObject

/**
 * Orca's agents on the computer: the list, and one agent (a second instance of this screen, so Back works): the
 * computer's screen with its last prompt, its reply and its terminal, and under it a keyboard to it.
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

    private lateinit var notice: Notice
    private lateinit var list: LinearLayout

    private lateinit var title: TextView
    private lateinit var state: TextView
    private lateinit var niro: Drop
    private lateinit var edge: Edge
    private lateinit var scroll: ScrollView
    private lateinit var only: TextView
    private lateinit var asked: TextView
    private lateinit var reply: TextView
    private lateinit var terminal: TextView
    private lateinit var bar: LinearLayout
    private lateinit var input: EditText
    private lateinit var send: TextView

    /** An agent in the list. Kept and filled in again, so what is read aloud or held is not taken away every two seconds. */
    private inner class Line(pane: String) {
        private val name = name("")
        private val how = text(Noir.BODY, Noir.GREY)
        private val said = text().apply { ellipsize = TextUtils.TruncateAt.END }
        private val about = text(Noir.SMALL, Noir.GREY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val light = beam(Light.REST)
        val view = column().apply {
            setPadding(dp(Noir.EDGE), dp(12), dp(Noir.EDGE), dp(12))
            addView((if (large) column() else line()).apply { addView(name, if (large) wide() else rest()); addView(how, LinearLayout.LayoutParams(-2, -2).apply { if (!large) marginStart = dp(16) }) })
            addView(said, wide(top = 4)); addView(about, wide(top = 4)); addView(light, LinearLayout.LayoutParams(-1, dp(2)).apply { topMargin = dp(12) })
            taps { go(it, AgentsActivity::class.java) { putExtra(PANE, pane) } }.button()
        }

        fun fill(agent: JSONObject) {
            val waits = DirectAgents.waits(agent); val works = agent.optString("state") == "working"
            val called = agent.optString("name")
            name.text = if (waits) Noir.due(called) else called
            name.textSize = if (waits) Noir.HEAD else Noir.NAME
            // The full stop and its question say it where it waits.
            how.text = if (waits) "" else s(if (works) R.string.agents_working else R.string.agents_done)
            how.visibility = if (waits) View.GONE else View.VISIBLE
            (light.background as Edge).light = if (works) Light.RUNNING else Light.REST
            light.visibility = if (works) View.VISIBLE else View.GONE
            said.text = if (waits) DirectAgents.asks(agent) else if (works) DirectAgents.tool(agent) else agent.optString("snippet")
            said.setTextColor(if (waits) Noir.WHITE else Noir.GREY); said.maxLines = if (waits) 4 else 2
            said.visibility = if (said.text.isEmpty()) View.GONE else View.VISIBLE
            about.text = listOf(agent.optString("project"), agent.optString("branch")).filter { it.isNotEmpty() }.joinToString(", ")
            about.visibility = if (waits && about.text.isNotEmpty()) View.VISIBLE else View.GONE
            view.contentDescription = listOf(called, status(agent), said.text, about.text).filter { it.isNotEmpty() }.joinToString(". ")
        }
    }
    private val lines = HashMap<String, Line>()
    private var order = emptyList<Pair<String, Int>>()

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
        if (pane.isEmpty()) {
            notice = Notice(); list = column()
            return setContentView(page(column().apply { addView(top(name(s(R.string.key_agents), Noir.TITLE))); addView(notice); addView(list); setPadding(0, 0, 0, dp(Noir.EDGE)) }))
        }
        title = name("").apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true }
        state = text(Noir.SMALL, Noir.GREY).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        niro = Drop(this, 0.38f)
        // Niro stands on the edge of the screen under it.
        val head = line().apply {
            gravity = Gravity.BOTTOM; clipChildren = false
            addView(back().apply { (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.TOP })
            addView(column().apply { setPadding(dp(2), dp(14), 0, dp(12)); addView(title); addView(state, wide(top = 2)) }, rest())
            addView(niro, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(20); topMargin = dp(8); bottomMargin = -niro.below })
        }
        only = name("")
        asked = reading(s(R.string.agents_you))
        reply = reading(s(R.string.agents_reply))
        terminal = reading(s(R.string.agents_terminal), 12f).apply { typeface = Typeface.MONOSPACE }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(20))
            addView(column().apply {
                setPadding(0, dp(18), 0, dp(18))
                addView(only)
                for (part in listOf(asked, reply, terminal)) addView(part.parent as View, wide().apply { bottomMargin = dp(18) })
            })
        }
        edge = Edge(this, 20, null, bezelDp = 9)
        val screen = FrameLayout(this).apply {
            background = edge; setPadding(dp(9 + 16), dp(9), dp(9 + 16), dp(9)); addView(scroll)
            addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ -> edge.from = (r - l - dp(12) - niro.width / 2).toFloat() }
        }
        input = field(s(R.string.agents_prompt)).apply {
            // A fixed id, so a half-typed prompt survives turning the phone.
            id = android.R.id.input
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(words: Editable) = ready()
                override fun beforeTextChanged(words: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(words: CharSequence, start: Int, before: Int, count: Int) = Unit
            })
        }
        send = button(s(R.string.agents_send)) { input.text.toString().takeIf { it.isNotBlank() }?.let { send("text", it) } }
        ready()
        bar = column().apply {
            setPadding(0, dp(10), 0, dp(10)); visibility = View.GONE
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false; clipToPadding = false; setPadding(dp(12), 0, dp(12), 0)
                addView(line().apply {
                    for ((label, key, spoken) in KEYS) addView(button(label) { send("key", key) }.apply {
                        contentDescription = spoken; minWidth = dp(48); setPadding(dp(14), 0, dp(14), 0)
                        if (label.length == 1) { textSize = Noir.NAME; paint.isFakeBoldText = true } // an arrow is small and thin in the phone's font
                    },
                        LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
                })
            })
            addView(line().apply {
                gravity = Gravity.BOTTOM
                addView(input, rest())
                addView(send, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
            }, inset(top = 8))
        }
        setContentView(frame(head, column().apply { addView(screen, LinearLayout.LayoutParams(-1, 0, 1f).apply { marginStart = dp(12); marginEnd = dp(12) }) }, bar))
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
        (input.background as Edge).light = Light.RUNNING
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

    private fun arrived() { sentAt = 0; (input.background as Edge).light = Light.REST }

    /** Send is white once there is something to send. */
    private fun ready() {
        val can = input.text.isNotBlank()
        send.isEnabled = can
        send.setTextColor(if (can) Noir.BLACK else Noir.GREY)
        send.background = Edge(this, fill = if (can) Noir.WHITE else 0)
    }

    private fun render() {
        if (!DirectAgents.reachable(this)) return say(s(R.string.agents_away), Light.OFF, Drop.Mood.ASLEEP)
        val view = DirectAgents.view
        // An answer about another agent is from the screen just left.
        if (view == null || view.optString("pane") != pane) return say(s(R.string.agents_asking), Light.RUNNING, Drop.Mood.LOOKING)
        if (view === shown) return
        shown = view
        if (view.has("error")) return say(view.optString("error"), Light.REST, Drop.Mood.SAD)
        val list = view.optJSONArray("list") ?: org.json.JSONArray()
        val agents = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
        if (pane.isEmpty()) showList(agents) else showAgent(view, agents.firstOrNull { it.optString("pane") == pane })
    }

    /** Only a sentence: nothing that could be typed into stays on screen. */
    private fun say(message: String, light: Light, mood: Drop.Mood) {
        shown = null
        if (pane.isEmpty()) { list.visibility = View.GONE; return notice.say(message, light, mood) }
        only.text = message; only.visibility = View.VISIBLE
        edge.light = light; niro.mood = mood
        for (view in listOf(asked.parent as View, reply.parent as View, terminal.parent as View, bar)) view.visibility = View.GONE
    }

    /** Those that wait come first and large; then those at work, each on a running light; then those that are done. */
    private fun showList(agents: List<JSONObject>) {
        if (agents.isEmpty()) return say(s(R.string.agents_none), Light.REST, Drop.Mood.CALM)
        notice.visibility = View.GONE
        list.visibility = View.VISIBLE
        val now = agents.distinctBy { it.optString("pane") }.map { it.optString("pane") to if (DirectAgents.waits(it)) 0 else if (it.optString("state") == "working") 1 else 2 }.sortedBy { it.second }
        if (now != order) {
            order = now
            list.removeAllViews(); lines.keys.retainAll(now.map { it.first }.toSet())
            for (part in 0..2) {
                val panes = now.filter { it.second == part }.ifEmpty { continue }
                list.addView(View(this), LinearLayout.LayoutParams(1, dp(16)))
                for ((pane, _) in panes) list.addView(lines.getOrPut(pane) { Line(pane) }.view, wide())
            }
        }
        agents.forEach { lines[it.optString("pane")]?.fill(it) }
    }

    private fun showAgent(view: JSONObject, agent: JSONObject?) {
        if (agent == null) return say(s(R.string.agents_gone), Light.OFF, Drop.Mood.SAD)
        val waits = DirectAgents.waits(agent); val works = agent.optString("state") == "working"
        title.text = if (waits) Noir.due(agent.optString("name")) else agent.optString("name")
        edge.light = if (waits) Light.ON else if (works) Light.RUNNING else Light.REST
        niro.mood = if (waits) Drop.Mood.NEEDED else if (works) Drop.Mood.THINKING else Drop.Mood.CALM
        // Stays at the newest line, unless the reader has scrolled up.
        val atEnd = !scroll.canScrollVertically(1)
        only.visibility = View.GONE
        fill(asked, view.optString("prompt"))
        fill(reply, view.optString("last"))
        fill(terminal, view.optString("screen"))
        val typable = view.has("screen")
        bar.visibility = if (typable) View.VISIBLE else View.GONE
        // The full stop says that it waits; a screen reader hears it.
        state.text = if (!typable) s(R.string.agents_chat) else if (waits) DirectAgents.tool(agent).ifEmpty { s(R.string.agents_needs) } else status(agent)
        state.contentDescription = if (typable) status(agent) else null
        // scrollTo, not fullScroll: that would take the focus out of the prompt being typed.
        if (atEnd) scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    private fun status(agent: JSONObject): String {
        val state = s(if (DirectAgents.waits(agent)) R.string.agents_needs else if (agent.optString("state") == "working") R.string.agents_working else R.string.agents_done)
        val tool = DirectAgents.tool(agent)
        return if (agent.optString("state") == "done" || tool.isEmpty()) state else "$state. $tool".take(120)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        const val PANE = "pane"
        /** Label, orca.rs's name for it, and what a screen reader says. */
        private val KEYS = listOf(
            Triple("Esc", "esc", "Escape"), Triple("Tab", "tab", "Tab"), Triple("Shift Tab", "shift-tab", "Shift Tab"),
            Triple("↑", "up", "Up"), Triple("↓", "down", "Down"), Triple("Enter", "enter", "Enter"),
            Triple("Ctrl C", "ctrl-c", "Control C"),
        )
    }
}
