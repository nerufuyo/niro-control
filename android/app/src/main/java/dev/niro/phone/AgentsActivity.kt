// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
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
    private var shownRows = ""
    private var askedAt = 0L
    /** When the prompt or key on its way was sent (0: none), and the prompt's text. One at a time, so keys keep their order. */
    private var sentAt = 0L
    private var sentText: String? = null

    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var scroll: ScrollView
    private lateinit var notice: TextView
    private lateinit var rows: LinearLayout
    private lateinit var asked: TextView
    private lateinit var reply: TextView
    private lateinit var terminal: TextView
    private lateinit var bar: LinearLayout
    private lateinit var input: EditText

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
        dressWindow()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageColor)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            addView(pill("‹") { finish() }.apply { contentDescription = "Back"; textSize = 20f })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
                title = text(18f, bold = true).apply { text = "Agents"; maxLines = 1 }
                subtitle = text(13f).apply { maxLines = 2; visibility = View.GONE }
                addView(title)
                addView(subtitle)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(header)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(16))
        }
        notice = text(15f).apply { setTextColor(soft); setPadding(dp(6), dp(12), dp(6), dp(12)) }
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        asked = card(14f).apply { setTextColor(soft) }
        reply = card(15f)
        terminal = card(11f).apply { typeface = Typeface.MONOSPACE }
        for (view in listOf(notice, rows)) column.addView(view, block())
        for (view in listOf(asked, reply, terminal)) column.addView(view, block(top = 10))
        scroll = ScrollView(this).apply { addView(column) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        val keys = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, key, spoken) in KEYS) {
            keys.addView(pill(label) { send("key", key) }.apply { contentDescription = spoken },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = dp(6) })
        }
        bar.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(keys) })
        val prompt = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM; setPadding(0, dp(8), 0, 0) }
        input = EditText(this).apply {
            // A fixed id, so a half-typed prompt survives turning the phone.
            id = android.R.id.input
            hint = "Prompt"
            textSize = 15f
            setTextColor(ink)
            setHintTextColor(soft)
            background = rounded(pageColor, 20)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
        }
        prompt.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        prompt.addView(pill("Send", brick = true) { input.text.toString().takeIf { it.isNotBlank() }?.let { send("text", it) } },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        bar.addView(prompt)
        root.addView(bar)
        setContentView(root)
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
        if (!DirectAgents.send(this, pane, field, value)) return toast("Your computer isn't connected")
        sentAt = SystemClock.elapsedRealtime()
        sentText = value.takeIf { field == "text" }
    }

    /** The prompt leaves the box only once the computer says Orca took it. */
    private fun sendAnswered(now: Long) {
        if (sentAt == 0L) return
        val answer = DirectAgents.sent
        if (answer == null) {
            // It may have arrived: never sent again by itself.
            if (now - sentAt > 25_000) { sentAt = 0; toast("No answer. Check the terminal before sending again.") }
            return
        }
        sentAt = 0
        if (!answer.optBoolean("ok")) return toast(answer.optString("error"))
        if (sentText != null && input.text.toString() == sentText) input.text.clear()
        askedAt = 0
    }

    private fun render() {
        if (!DirectAgents.reachable(this)) return say("Your computer isn't connected. Niro shows its agents to the owner's phone only.")
        val view = DirectAgents.view
        // An answer about another agent is from the screen just left.
        if (view == null || view.optString("pane") != pane) return say("Asking your computer…")
        if (view === shown) return
        shown = view
        if (view.has("error")) return say(view.optString("error"))
        val list = view.optJSONArray("list") ?: org.json.JSONArray()
        val agents = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
        if (pane.isEmpty()) showList(agents) else showAgent(view, agents.firstOrNull { it.optString("pane") == pane })
    }

    /** Only a sentence: nothing that could be typed into stays on screen. */
    private fun say(message: String) {
        notice.text = message
        notice.visibility = View.VISIBLE
        shown = null
        for (view in listOf(rows, asked, reply, terminal, bar)) view.visibility = View.GONE
        shownRows = ""
    }

    private fun showList(agents: List<JSONObject>) {
        if (agents.isEmpty()) return say("No agents are running in Orca.")
        notice.visibility = View.GONE
        rows.visibility = View.VISIBLE
        val now = agents.toString()
        if (now == shownRows) return
        shownRows = now
        rows.removeAllViews()
        for (agent in agents) {
            val about = listOf(agent.optString("project"), agent.optString("branch")).filter { it.isNotEmpty() }.joinToString(" · ")
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(surface, 18)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener { startActivity(Intent(this@AgentsActivity, AgentsActivity::class.java).putExtra(PANE, agent.optString("pane"))) }
            }
            line.addView(text(15f, bold = true).apply { text = agent.optString("name"); maxLines = 2 })
            line.addView(text(13f).apply { text = status(agent); setTextColor(colour(agent)) })
            line.addView(text(13f).apply { text = about; setTextColor(soft); maxLines = 1 })
            agent.optString("snippet").takeIf { it.isNotEmpty() }?.let { snippet ->
                line.addView(text(13f).apply { text = snippet; setTextColor(soft); maxLines = 2 })
            }
            rows.addView(line, block(top = 8))
        }
    }

    private fun showAgent(view: JSONObject, agent: JSONObject?) {
        if (agent == null) return say("This agent is gone.")
        title.text = agent.optString("name")
        subtitle.text = status(agent)
        subtitle.visibility = View.VISIBLE
        subtitle.setTextColor(colour(agent))
        // Stays at the newest line, unless the reader has scrolled up.
        val atEnd = !scroll.canScrollVertically(1)
        fill(asked, view.optString("prompt").let { if (it.isEmpty()) "" else "You: $it" })
        fill(reply, view.optString("last"))
        fill(terminal, view.optString("screen"))
        val typable = view.has("screen")
        bar.visibility = if (typable) View.VISIBLE else View.GONE
        notice.text = "This agent runs as a chat on the computer: it can be read here, not typed into."
        notice.visibility = if (typable) View.GONE else View.VISIBLE
        rows.visibility = View.GONE
        // scrollTo, not fullScroll: that would take the focus out of the prompt being typed.
        if (atEnd) scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    /** Set only when it changed, so text being selected stays selected. */
    private fun fill(view: TextView, value: String) {
        view.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        if (view.text.toString() != value) view.text = value
    }

    private fun card(size: Float) = text(size).apply {
        background = rounded(surface, 18)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setTextIsSelectable(true)
        visibility = View.GONE
    }

    private fun status(agent: JSONObject): String {
        val state = when (agent.optString("state")) { "blocked", "waiting" -> "Needs you"; "working" -> "Working"; else -> "Done" }
        val tool = if (agent.isNull("tool")) "" else agent.optString("tool")
        if (state == "Done" || tool.isEmpty()) return state
        return "$state · $tool ${agent.optString("input")}".trim().take(120)
    }

    private fun colour(agent: JSONObject) = when (agent.optString("state")) {
        "blocked", "waiting" -> if (dark) 0xFFFF9F0A.toInt() else 0xFF9A5B00.toInt()
        "working" -> if (dark) 0xFF409CFF.toInt() else 0xFF0A62C9.toInt()
        else -> if (dark) 0xFF30D158.toInt() else 0xFF1D7A37.toInt()
    }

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
