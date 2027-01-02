// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.direct

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import dev.niro.phone.Computer
import dev.niro.phone.Drop
import dev.niro.phone.Light
import dev.niro.phone.MainActivity
import dev.niro.phone.NiroScreen
import dev.niro.phone.Noir
import dev.niro.phone.R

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
        val here = Computer(this)
        val page = column().apply { clipChildren = false; addView(here, inset()); setPadding(0, 0, 0, dp(Noir.EDGE)) }
        setContentView(page(page))
        fun title(words: String) = name(words, Noir.TITLE).apply { isAccessibilityHeading = true; setPadding(dp(Noir.EDGE), dp(Noir.EDGE), dp(Noir.EDGE), dp(8)) }
        fun words(words: String, color: Int = Noir.WHITE) = text(color = color).apply { text = words; setPadding(dp(Noir.EDGE), 0, dp(Noir.EDGE), dp(Noir.GAP)) }
        if (pending == null) {
            here.show(Light.OFF, Drop.Mood.SAD)
            here.screen.addView(View(this), LinearLayout.LayoutParams(1, dp(110)))
            page.addView(title(s(R.string.pair_bad))); page.addView(words(s(R.string.pair_bad_how)))
            return page.addView(keys(button(s(R.string.pair_ok), main = true) { finish() }), inset(top = 8))
        }
        here.show(Light.REST, Drop.Mood.CURIOUS)
        here.screen.addView(text(Noir.BODY, Noir.GREY).apply { text = pending.name })
        here.screen.addView(name(pending.code, 56f).apply {
            setPadding(0, dp(14), 0, dp(30)); fontFeatureSettings = "tnum"; maxLines = 1
            contentDescription = pending.code.toList().joinToString(" ") // digit by digit, as it is compared
        })
        page.addView(title(s(if (pending.owner) R.string.pair_owner else R.string.pair_with, pending.name)))
        page.addView(words(s(R.string.pair_check)))
        page.addView(words(if (pending.owner) s(R.string.pair_owner_gets) else s(R.string.pair_guest_gets, pending.name), Noir.GREY))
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
        page.addView(keys(yes, word(s(R.string.set_cancel)) { finish() }), inset(top = 8))
    }
}
