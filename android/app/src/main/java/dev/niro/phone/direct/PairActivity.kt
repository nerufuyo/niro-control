// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.direct

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import dev.niro.phone.MainActivity
import dev.niro.phone.NiroScreen
import dev.niro.phone.Noir
import dev.niro.phone.R
import dev.niro.phone.Tile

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
        if (pending == null) return ask(s(R.string.pair_bad), s(R.string.pair_bad_how), s(R.string.pair_ok), no = null) { finish() }.setOnCancelListener { finish() }
        over(s(if (pending.owner) R.string.pair_owner else R.string.pair_with, pending.name), s(R.string.pair_check)) { dialog ->
            addView(name(pending.code, 34f).apply {
                gravity = Gravity.CENTER; background = Tile(context); setPadding(dp(Noir.EDGE), dp(20), dp(Noir.EDGE), dp(20))
                contentDescription = pending.code.toList().joinToString(" ") // digit by digit, as it is compared
            }, wide(top = 8).apply { marginStart = dp(20); marginEnd = dp(20) })
            addView(text(Noir.SMALL, Noir.GREY).apply {
                text = if (pending.owner) s(R.string.pair_owner_gets) else s(R.string.pair_guest_gets, pending.name); setPadding(dp(20), dp(14), dp(20), 0)
            })
            // Another app drawing over the question can't trick a tap onto Pair.
            answers(dialog, s(R.string.pair_yes)) {
                PendingPairing.current = pending
                DirectServer.start(this@PairActivity)
                DirectServer.stopIfUnpaired(applicationContext, pending)
                // What's left to allow on the phone, while the computer finishes pairing.
                startActivity(Intent(this@PairActivity, MainActivity::class.java))
                finish()
            }.filterTouchesWhenObscured = true
        }.setOnCancelListener { finish() }
    }
}
