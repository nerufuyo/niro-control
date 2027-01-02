// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.niro.phone.direct.DirectMeeting
import org.json.JSONObject

/** The meeting the computer is recording: what is heard, the answer to the last question, then the notes. Read-only. */
class MeetingActivity : NiroScreen() {
    private val handler = Handler(Looper.getMainLooper())
    private var shown: JSONObject? = null

    private lateinit var state: TextView
    private lateinit var niro: Drop
    private lateinit var line: View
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
        state = text(Noir.BODY, Noir.GREY)
        niro = Drop(this, 0.42f)
        line = beam(Light.REST)
        notice = Notice()
        hint = note("").apply { setPadding(0, 0, 0, dp(Noir.EDGE)) }
        answer = reading(s(R.string.meeting_answer))
        notes = listOf(R.string.meeting_summary, R.string.meeting_decisions, R.string.meeting_actions, R.string.meeting_email).map { reading(s(it)) }
        heard = reading(s(R.string.meeting_heard))
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(Noir.EDGE))
            addView(column().apply {
                setPadding(dp(Noir.EDGE), dp(Noir.EDGE), dp(Noir.EDGE), 0)
                addView(hint)
                for (part in listOf(answer) + notes + heard) addView(part.parent as View, wide().apply { bottomMargin = dp(28) })
            })
        }
        // Niro listens beside the name, on the line its light goes along while the computer records.
        val head = column().apply {
            clipChildren = false
            addView(back())
            addView(line().apply {
                gravity = Gravity.BOTTOM; clipChildren = false
                addView(column().apply { addView(name(s(R.string.key_meeting), Noir.TITLE).apply { isAccessibilityHeading = true; setPadding(0, dp(6), 0, 0) }); addView(state, wide(top = 2).apply { bottomMargin = dp(14) }) }, rest())
                addView(niro, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = -niro.below })
            }, inset())
            addView(line, LinearLayout.LayoutParams(-1, dp(2)).apply { marginStart = dp(Noir.EDGE); marginEnd = dp(Noir.EDGE) })
        }
        setContentView(frame(head, FrameLayout(this).apply { addView(scroll); addView(notice) }))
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
        if (phase == "failed") return say((listOf(s(R.string.meeting_failed), view.optString("error"), view.optString("hint"))).filter { it.isNotEmpty() }.joinToString("\n"), Light.REST, Drop.Mood.SAD)
        if (phase == "writing") return say(s(R.string.meeting_writing), Light.RUNNING, Drop.Mood.LOOKING)
        val recording = phase == "recording"
        notice.visibility = View.GONE; scroll.visibility = View.VISIBLE
        hint.text = view.optString("hint")
        hint.visibility = if (hint.text.isEmpty()) View.GONE else View.VISIBLE
        // The ember's full stop is the red light of a recorder here.
        state.text = if (recording) Noir.due(s(R.string.meeting_recording)) else s(R.string.meeting_done)
        state.visibility = View.VISIBLE
        niro.visibility = View.VISIBLE; line.visibility = View.VISIBLE
        niro.mood = if (recording) Drop.Mood.LISTENING else Drop.Mood.CALM
        (line.background as Edge).light = if (recording) Light.RUNNING else Light.REST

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
        if (atEnd && recording) scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    /** Only a sentence: nothing of an earlier meeting stays on screen. */
    private fun say(message: String, light: Light, mood: Drop.Mood) {
        notice.say(message, light, mood)
        for (view in listOf(scroll, state, niro, line)) view.visibility = View.GONE
    }
}
