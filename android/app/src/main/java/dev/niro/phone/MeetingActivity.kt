// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectMeeting
import dev.niro.phone.direct.DirectServer
import org.json.JSONObject

/** The meeting the computer is recording: what is heard, the answer to the last question, then the notes. Read-only. */
class MeetingActivity : NiroScreen() {
    private val handler = Handler(Looper.getMainLooper())
    private var shown: JSONObject? = null

    private lateinit var scroll: ScrollView
    private lateinit var empty: Empty
    private lateinit var head: View
    private lateinit var name: TextView
    private lateinit var sign: ImageView
    private lateinit var state: TextView
    private lateinit var hint: TextView
    private lateinit var answer: TextView
    private lateinit var notes: List<TextView>
    private lateinit var heard: TextView

    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        name = text(Ui.NAME, weight = 700); sign = glyph(0); state = text(Ui.SMALL, R.color.ink_2, 600)
        hint = text(Ui.SMALL, R.color.grey)
        head = card().apply {
            addView(line().apply {
                pad(14, 14)
                addView(tile(R.drawable.pic_meeting, R.color.tint_sky, 56, 44), square(56))
                addView(column().apply {
                    addView(name); addView(line().apply { addView(sign, square(16)); addView(state, rest().apply { marginStart = dp(5) }) }, wide(5)); addView(hint, wide(4))
                }, rest().apply { marginStart = dp(Ui.GAP) })
            })
        }
        answer = reading(R.string.meeting_answer)
        notes = listOf(R.string.meeting_summary, R.string.meeting_decisions, R.string.meeting_actions, R.string.meeting_email).map(::reading)
        heard = reading(R.string.meeting_heard)
        empty = Empty()
        scroll = scroll(capped(column().apply {
            pad(Ui.EDGE, 4, 24)
            addView(head, wide())
            for (part in listOf(answer) + notes + heard) addView(part.parent as View, wide(Ui.GAP))
            addView(empty)
        }))
        setContentView(frame(top(s(R.string.do_meeting)), scroll, ground = R.color.ground))
    }

    /** A card with words to read in peace: they can be selected. */
    private fun reading(name: Int) = text(15f).also { said ->
        said.setTextIsSelectable(true); said.setLineSpacing(0f, 1.12f)
        card().apply { pad(Ui.EDGE, 14); addView(words(s(name), 14f, R.color.grey, 600).heading()); addView(said, wide(8)) }
    }

    override fun onResume() {
        super.onResume()
        shown = null
        render()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun render() {
        val computer = DirectServer.sessions.firstOrNull { DirectKeys.isOwner(this, it.fingerprint) }
        if (computer == null) return say(s(R.string.home_away), s(R.string.agents_away), Drop.Mood.ASLEEP)
        val view = DirectMeeting.view
        val phase = view?.optString("phase").orEmpty()
        if (view == null || phase == "idle" || phase.isEmpty()) return say(s(R.string.meeting_none), s(R.string.meeting_none_how))
        if (view === shown) return
        if (phase == "failed") return say(s(R.string.failed_title), listOf(view.optString("error"), view.optString("hint")).filter { it.isNotEmpty() }.joinToString("\n"), Drop.Mood.SAD)
        if (phase == "writing") return say(s(R.string.meeting_writing), mood = Drop.Mood.LOOKING)
        shown = view
        val now = if (phase == "recording") Work.State.RECORDS else Work.State.DONE
        empty.visibility = View.GONE; head.visibility = View.VISIBLE
        name.say(s(R.string.meeting_on, computer.name))
        sign.setImageResource(now.glyph); sign.imageTintList = ColorStateList.valueOf(getColor(now.color))
        state.say(s(if (now == Work.State.DONE) R.string.meeting_done else now.words))
        hint.say(view.optString("hint").ifEmpty { if (now == Work.State.DONE) "" else s(R.string.meeting_later) })
        hint.visibility = if (hint.text.isEmpty()) View.GONE else View.VISIBLE

        val reply = view.optJSONObject("reply")
        val said = reply?.optString("say").orEmpty().ifEmpty { if (reply?.optString("status") == "thinking") s(R.string.meeting_thinking) else "" }
        fill(answer, if (reply == null) "" else listOf(reply.optString("question"), said).filter { it.isNotEmpty() }.joinToString("\n\n"))

        val n = view.optJSONObject("notes")
        fun points(key: String) = n?.optJSONArray(key).let { list -> (0 until (list?.length() ?: 0)).joinToString("\n") { "• " + list!!.optString(it) } }
        notes.zip(listOf(n?.optString("summary").orEmpty(), points("decisions"), points("actions"), n?.optString("email").orEmpty())).forEach { (card, words) -> fill(card, words) }

        val lines = view.optJSONArray("lines")
        val atEnd = !scroll.canScrollVertically(1)
        fill(heard, (0 until (lines?.length() ?: 0)).mapNotNull { lines?.optJSONObject(it) }
            .joinToString("\n") { s(if (it.optString("who") == "me") R.string.meeting_me else R.string.meeting_them) + ": " + it.optString("text") })
        // Live, the newest line stays in view unless the reader scrolled up.
        if (atEnd && now == Work.State.RECORDS) scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    /** Only a sentence: nothing of an earlier meeting stays on screen. */
    private fun say(what: String, more: String = "", mood: Drop.Mood = Drop.Mood.CALM) {
        shown = null
        for (view in listOf(head) + (listOf(answer) + notes + heard).map { it.parent as View }) view.visibility = View.GONE
        empty.say(what, more, mood)
    }
}
