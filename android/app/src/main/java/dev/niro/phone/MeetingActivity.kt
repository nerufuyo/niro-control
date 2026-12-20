// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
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
    private lateinit var notice: TextView
    private lateinit var answer: TextView
    private lateinit var notes: TextView
    private lateinit var heard: TextView

    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dressWindow()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageColor)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            addView(pill("‹") { finish() }.apply { contentDescription = "Back"; textSize = 20f })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
                addView(text(18f, bold = true).apply { text = "Meeting"; maxLines = 1 })
                subtitle = text(13f).apply { maxLines = 2; visibility = View.GONE; setTextColor(soft) }
                addView(subtitle)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(16))
        }
        notice = text(15f).apply { setTextColor(soft); setPadding(dp(6), dp(12), dp(6), dp(12)) }
        answer = card(15f)
        notes = card(15f)
        heard = card(14f)
        column.addView(notice, block())
        for (view in listOf(answer, notes, heard)) column.addView(view, block(top = 10))
        scroll = ScrollView(this).apply { addView(column) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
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
        if (view == null || phase == "idle" || phase.isEmpty()) return say("No meeting is being recorded on your computer. Start one from the island's Meeting page.")
        if (phase == "failed") return say(listOf(view.optString("error"), view.optString("hint")).filter { it.isNotEmpty() }.joinToString("\n"))
        notice.text = view.optString("hint")
        notice.visibility = if (notice.text.isEmpty()) View.GONE else View.VISIBLE
        subtitle.text = when (phase) { "recording" -> "Recording"; "writing" -> "Writing the notes…"; else -> "Done" }
        subtitle.visibility = View.VISIBLE

        val reply = view.optJSONObject("reply")
        val say = reply?.optString("say").orEmpty().ifEmpty { if (reply?.optString("status") == "thinking") "…" else "" }
        fill(answer, if (reply == null) "" else listOf(reply.optString("question"), say).filter { it.isNotEmpty() }.joinToString("\n\n"))

        val n = view.optJSONObject("notes")
        fill(notes, if (n == null) "" else listOf(
            n.optString("summary"),
            section("Decisions", n.optJSONArray("decisions")),
            section("Action items", n.optJSONArray("actions")),
            n.optString("email").takeIf { it.isNotEmpty() }?.let { "Follow-up email\n$it" }.orEmpty(),
        ).filter { it.isNotEmpty() }.joinToString("\n\n"))

        val lines = view.optJSONArray("lines")
        val atEnd = !scroll.canScrollVertically(1)
        fill(heard, (0 until (lines?.length() ?: 0)).mapNotNull { lines?.optJSONObject(it) }
            .joinToString("\n") { (if (it.optString("who") == "me") "Me: " else "Them: ") + it.optString("text") })
        // Live, the newest line stays in view unless the reader scrolled up.
        if (atEnd && phase == "recording") scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    private fun section(title: String, list: org.json.JSONArray?): String =
        if (list == null || list.length() == 0) "" else title + "\n" + (0 until list.length()).joinToString("\n") { "• " + list.optString(it) }

    /** Only a sentence: nothing of an earlier meeting stays on screen. */
    private fun say(message: String) {
        notice.text = message
        notice.visibility = View.VISIBLE
        subtitle.visibility = View.GONE
        for (view in listOf(answer, notes, heard)) view.visibility = View.GONE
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
}
