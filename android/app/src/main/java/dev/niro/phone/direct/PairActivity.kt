// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.direct

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import dev.niro.phone.Drop
import dev.niro.phone.Hills
import dev.niro.phone.MainActivity
import dev.niro.phone.NiroScreen
import dev.niro.phone.R
import dev.niro.phone.Ui

/**
 * A computer's pairing link: niro://pair?s=<secret>&c=<computer key>&n=<name>. Asks first,
 * every time (any app could open this link), then waits ten minutes for that computer to connect
 * and prove it knows the secret.
 */
class PairActivity : NiroScreen() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // niro://pair?s=…, or the code itself: https://…/niro-control/pair/#s=… (niro-phone's pair::link).
        val uri = intent?.data?.let { if (it.scheme == "https") android.net.Uri.parse("niro://pair?${it.encodedFragment}") else it }
        val pending = PendingPairing.from(uri?.getQueryParameter("s"), uri?.getQueryParameter("c"), uri?.getQueryParameter("n"),
            owner = uri?.getQueryParameter("o") == "1")
        if (pending == null) {
            val bad = Empty().apply { say(s(R.string.pair_bad), s(R.string.pair_bad_how), Drop.Mood.SAD, s(R.string.pair_ok), ::finish) }
            return setContentView(frame(top(""), scroll(bad)))
        }
        val before = DirectKeys.paired(this).filterKeys { it != pending.computerFingerprint }.values.firstOrNull()
        val hills = Hills(this)
        // Niro stands on the card.
        val head = FrameLayout(this).apply { clipChildren = false; addView(Drop(context, 100), FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = -dp(3) }) }
        val card = card().apply {
            pad(20, 22)
            addView(words(s(if (pending.owner) R.string.pair_owner else R.string.pair_with, pending.name), Ui.TITLE, weight = 800).heading().apply { gravity = Gravity.CENTER })
            addView(words(pending.code, 52f, weight = 800).apply {
                gravity = Gravity.CENTER; background = box(R.color.round, Ui.CORNER); pad(8, 12); fontFeatureSettings = "tnum"; maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(20, 52, 2, android.util.TypedValue.COMPLEX_UNIT_SP)
                contentDescription = pending.code.toList().joinToString(" ") // digit by digit, as it is compared
            }, wide(18))
            addView(words(s(R.string.pair_check), weight = 600).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.08f) }, wide(16))
            addView(words(listOfNotNull(if (pending.owner) s(R.string.pair_owner_gets) else s(R.string.pair_guest_gets, pending.name), before?.let { s(R.string.pair_replaces, it) }).joinToString("\n\n"), color = R.color.grey)
                .apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.08f) }, wide(12))
        }
        val yes = button(s(R.string.pair_yes), main = true) {
            PendingPairing.current = pending
            DirectServer.start(this)
            DirectServer.stopIfUnpaired(applicationContext, pending)
            // What's left to allow on the phone, while the computer finishes pairing.
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
        // Another app drawing over the question can't trick a tap onto Pair.
        yes.filterTouchesWhenObscured = true
        val page = column().apply { background = hills; clipChildren = false; setPadding(0, 0, 0, dp(20)); addView(head, wide()); addView(capped(card), inset()) }
        val foot = capped(keys(yes, button(s(R.string.set_cancel)) { finish() }).apply { pad(Ui.EDGE, 8) })
        setContentView(frame(null, scroll(page), foot, ground = R.color.ground) { clock ->
            hills.high = clock + dp(196); head.layoutParams.height = clock + dp(116); head.requestLayout()
        })
    }
}
