// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import dev.niro.phone.direct.DirectMeeting
import org.json.JSONObject

/** The meeting the computer is recording: what is heard, the answer to the last question, then the notes. Read-only. */
class MeetingActivity : NiroScreen() {
    private val handler = Handler(Looper.getMainLooper())
    private var shown: JSONObject? = null

    private lateinit var subtitle: TextView
    private lateinit var scroll: ScrollView
    private lateinit var notice: Notice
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
        subtitle = text(Noir.SMALL, Noir.GREY).apply { maxLines = 2; visibility = View.GONE }
        notice = Notice()
        hint = note("")
        answer = card(s(R.string.meeting_answer))
        notes = listOf(R.string.meeting_summary, R.string.meeting_decisions, R.string.meeting_actions, R.string.meeting_email).map { card(s(it)) }
        heard = card(s(R.string.meeting_heard), Noir.SMALL)
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; clipToPadding = false
            addView(column().apply {
                setPadding(dp(Noir.EDGE), 0, dp(Noir.EDGE), dp(Noir.EDGE))
                addView(notice, wide(top = Noir.GAP)); addView(hint)
                for (card in listOf(answer) + notes + heard) addView(card.parent as View, wide(top = Noir.GAP))
            })
        }
        setContentView(frame(top(name(s(R.string.key_meeting), Noir.TITLE), subtitle), scroll))
    }

    override fun onResume() {
        super.onResume()
        shown = null
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun render() {
        val view = DirectMeeting.view
        if (view === shown) return
        shown = view
        val phase = view?.optString("phase").orEmpty()
        if (view == null || phase == "idle" || phase.isEmpty()) return say(s(R.string.meeting_none), Light.OFF, Drop.Mood.ASLEEP)
        if (phase == "failed") return say((listOf(s(R.string.meeting_failed), view.optString("error"), view.optString("hint"))).filter { it.isNotEmpty() }.joinToString("\n"), Light.REST, Drop.Mood.CURIOUS)
        val writing = phase == "writing"
        if (writing) notice.say(s(R.string.meeting_writing), Light.RUNNING, Drop.Mood.WATCHING) else notice.visibility = View.GONE
        hint.text = view.optString("hint")
        hint.visibility = if (hint.text.isEmpty()) View.GONE else View.VISIBLE
        subtitle.text = s(if (phase == "recording") R.string.meeting_recording else R.string.meeting_done)
        subtitle.visibility = if (writing) View.GONE else View.VISIBLE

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
        // The light runs while it listens.
        ((heard.parent as View).background as Tile).light = if (phase == "recording") Light.RUNNING else Light.REST
        // Live, the newest line stays in view unless the reader scrolled up.
        if (atEnd && phase == "recording") scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    /** Only a sentence: nothing of an earlier meeting stays on screen. */
    private fun say(message: String, light: Light, mood: Drop.Mood) {
        notice.say(message, light, mood)
        subtitle.visibility = View.GONE
        for (view in listOf(hint) + (listOf(answer) + notes + heard).map { it.parent as View }) view.visibility = View.GONE
    }
}
