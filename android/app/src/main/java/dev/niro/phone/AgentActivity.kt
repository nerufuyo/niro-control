// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.content.res.ColorStateList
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.niro.phone.direct.DirectAgents
import org.json.JSONObject

/** One of Orca's agents on the computer, as a chat: what it was asked last, its reply, its terminal, and a line to write to it. */
class AgentActivity : NiroScreen() {
    private val pane by lazy { intent.getStringExtra(PANE).orEmpty() }
    private val handler = Handler(Looper.getMainLooper())
    /** The answer drawn (null once only a sentence is shown), and the one there was when last asking. */
    private var shown: JSONObject? = null
    private var before: JSONObject? = null
    private var askedAt = 0L
    /** When the prompt or key on its way was sent (0: none), and the prompt's text. One at a time, so keys keep their order. */
    private var sentAt = 0L
    private var sentText: String? = null

    private lateinit var name: TextView
    private lateinit var sign: ImageView
    private lateinit var state: TextView
    private lateinit var scroll: ScrollView
    private lateinit var empty: Empty
    private lateinit var asked: TextView
    private lateinit var reply: TextView
    private lateinit var asks: TextView
    private lateinit var terminal: TextView
    private lateinit var foot: FrameLayout
    private lateinit var write: LinearLayout
    private lateinit var chat: TextView
    private lateinit var input: EditText
    private lateinit var send: ImageView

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
        name = text(Ui.NAME, weight = 700).heading().apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        sign = glyph(0)
        state = text(Ui.SMALL, R.color.ink_2, 600).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val head = column().apply {
            setBackgroundColor(getColor(R.color.card))
            addView(line().apply {
                setPadding(dp(3), dp(4), dp(Ui.EDGE), dp(8))
                addView(key(R.drawable.ph_back, s(R.string.set_back), R.color.ink) { finish() }, square(48))
                addView(tile(R.drawable.pic_agent, R.color.tint_lilac, 40, 30, 20), square(40))
                addView(column().apply { addView(name); addView(line().apply { addView(sign, square(14)); addView(state, rest().apply { marginStart = dp(4) }) }, wide(3)) }, rest().apply { marginStart = dp(10) })
            })
            addView(View(context).apply { setBackgroundColor(getColor(R.color.edge)) }, LinearLayout.LayoutParams(-1, 1))
        }
        asked = said(s(R.string.agents_you), R.color.soft, mine = true)
        reply = said(s(R.string.agents_reply), R.color.card)
        asks = said(s(R.string.is_asking), R.color.note, edge = R.color.note_edge)
        terminal = said(s(R.string.agents_terminal), R.color.term, wide = true).apply { typeface = Typeface.MONOSPACE; textSize = 12f; setTextColor(getColor(R.color.term_ink)) }
        empty = Empty()
        scroll = scroll(capped(column().apply {
            pad(Ui.EDGE, 4, 18)
            for (part in listOf(asked, reply, asks, terminal)) addView(part.parent as View, wide(14))
            addView(empty)
        }))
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
        send = key(R.drawable.ph_send, s(R.string.agents_send)) { input.text.toString().takeIf { it.isNotBlank() }?.let { send("text", it) } }
        write = column().apply {
            addView(sideways(line().apply {
                for ((label, key, spoken) in KEYS) addView(chip(label) { send("key", key) }.apply { contentDescription = spoken; minWidth = dp(48) }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            }))
            addView(line().apply { gravity = Gravity.BOTTOM; addView(input, rest()); addView(send, square(48).apply { marginStart = dp(8) }) }, inset(4))
        }
        chat = words(s(R.string.agents_chat), Ui.SMALL, R.color.grey).apply { gravity = Gravity.CENTER; pad(24, 8) }
        foot = FrameLayout(this).apply {
            setPadding(0, dp(6), 0, dp(10)); setBackgroundColor(getColor(R.color.card)); elevation = dp(10).toFloat(); visibility = View.GONE
            addView(capped(write)); addView(chat, FrameLayout.LayoutParams(-1, -2))
        }
        ready()
        setContentView(frame(head, scroll, foot, ground = R.color.ground))
    }

    /** What one of the two said, under who it was: the person's own on the right, as in any chat. */
    private fun said(who: String, color: Int, mine: Boolean = false, edge: Int = 0, wide: Boolean = false) = text(15f).also { said ->
        said.setTextIsSelectable(true); said.setLineSpacing(0f, 1.08f); said.background = box(color, 16, edge); said.pad(14, 11)
        column().apply {
            val side = if (mine) Gravity.END else Gravity.START
            addView(words(who, 12.5f, R.color.grey, 600).apply { setPadding(dp(4), 0, dp(4), dp(5)) }, LinearLayout.LayoutParams(-2, -2).apply { gravity = side })
            addView(said, LinearLayout.LayoutParams(if (wide) -1 else -2, -2).apply { gravity = side; if (mine) marginStart = dp(48) else if (!wide) marginEnd = dp(24) })
            visibility = View.GONE
        }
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
        if (!DirectAgents.send(this, pane, field, value)) return toast(s(R.string.home_away))
        sentAt = SystemClock.elapsedRealtime()
        sentText = value.takeIf { field == "text" }
        ready()
    }

    /** The prompt leaves the box only once the computer says Orca took it. */
    private fun sendAnswered(now: Long) {
        if (sentAt == 0L) return
        val answer = DirectAgents.sent
        if (answer == null) {
            // It may have arrived: never sent again by itself.
            if (now - sentAt > 25_000) { sentAt = 0; ready(); toast(s(R.string.agents_no_answer)) }
            return
        }
        sentAt = 0; ready()
        if (!answer.optBoolean("ok")) return toast(answer.optString("error"))
        if (sentText != null && input.text.toString() == sentText) input.text.clear()
        askedAt = 0
    }

    /** Send is red once there is something to send, and while it is on its way it shows that. */
    private fun ready() {
        val can = input.text.isNotBlank() && sentAt == 0L
        send.isEnabled = can
        send.setImageResource(if (sentAt == 0L) R.drawable.ph_send else R.drawable.ph_busy)
        send.contentDescription = s(if (sentAt == 0L) R.string.agents_send else R.string.is_sending)
        send.imageTintList = ColorStateList.valueOf(getColor(if (can) R.color.on_main else R.color.grey))
        send.background = within(box(if (can) R.color.main else R.color.round, 24), 2, 2)
    }

    private fun render() {
        if (!DirectAgents.reachable(this)) return say(s(R.string.home_away), s(R.string.agents_away), Drop.Mood.ASLEEP)
        val view = DirectAgents.view
        // An answer about another agent is from the screen just left.
        if (view == null || view.optString("pane") != pane) return say(s(R.string.checking), "", Drop.Mood.LOOKING)
        if (view === shown) return
        shown = view
        if (view.has("error")) return say(s(R.string.agents_failed), view.optString("error"), Drop.Mood.SAD)
        val list = view.optJSONArray("list") ?: org.json.JSONArray()
        show(view, (0 until list.length()).mapNotNull { list.optJSONObject(it) }.firstOrNull { it.optString("pane") == pane })
    }

    /** Only a sentence: nothing that could be typed into stays on screen. */
    private fun say(what: String, more: String, mood: Drop.Mood) {
        shown = null
        if (name.text.isEmpty()) name.text = s(R.string.do_agents)
        (sign.parent as View).visibility = View.GONE
        for (view in listOf(asked, reply, asks, terminal)) (view.parent as View).visibility = View.GONE
        foot.visibility = View.GONE
        empty.say(what, more, mood)
    }

    private fun show(view: JSONObject, agent: JSONObject?) {
        if (agent == null) return say(s(R.string.agents_gone), "", Drop.Mood.SAD)
        val now = DirectAgents.state(agent)
        name.say(agent.optString("name"))
        sign.setImageResource(now.glyph); sign.imageTintList = ColorStateList.valueOf(getColor(now.color))
        state.say(if (now == Work.State.RUNS) PcScreen.doing(agent, this).ifEmpty { s(now.words) } else s(now.words))
        (sign.parent as View).visibility = View.VISIBLE
        // Stays at the newest line, unless the reader has scrolled up.
        val atEnd = !scroll.canScrollVertically(1)
        empty.visibility = View.GONE
        fill(asked, view.optString("prompt"))
        fill(reply, view.optString("last"))
        fill(asks, if (agent.optString("state") == "blocked") DirectAgents.tool(agent) else "")
        fill(terminal, view.optString("screen"))
        val typable = view.has("screen")
        write.visibility = if (typable) View.VISIBLE else View.GONE; chat.visibility = if (typable) View.GONE else View.VISIBLE
        foot.visibility = View.VISIBLE
        // scrollTo, not fullScroll: that would take the focus out of the prompt being typed.
        if (atEnd) scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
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
