// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.direct

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle

/**
 * A computer's pairing link: niro://pair?s=<secret>&c=<computer key>&n=<name>. Asks first,
 * every time (any app could open this link), then waits ten minutes for that computer to connect
 * and prove it knows the secret.
 */
class PairActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // niro://pair?s=…, or the code itself: https://…/niro-control/pair/#s=… (niro-phone's pair::link).
        val uri = intent?.data?.let { if (it.scheme == "https") android.net.Uri.parse("niro://pair?${it.encodedFragment}") else it }
        val pending = PendingPairing.from(uri?.getQueryParameter("s"), uri?.getQueryParameter("c"), uri?.getQueryParameter("n"),
            owner = uri?.getQueryParameter("o") == "1")
        if (pending == null) {
            AlertDialog.Builder(this)
                .setTitle("This pairing link doesn't work")
                .setMessage("Scan the code your computer shows again.")
                .setPositiveButton("OK") { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(if (pending.owner) "Pair as ${pending.name}'s owner?" else "Pair with ${pending.name}?")
            .setMessage("Your computer shows ${pending.code} beside the code. Pair only if it does, and you scanned it there a moment ago.\n\n" +
                if (pending.owner) "This is the computer's owner's phone: it gets the computer's own things too (its screen, its servers, its clipboard), from anywhere through its relay."
                else "${pending.name} will show this phone's notifications and status. As a guest, this phone gets nothing of the computer's own.")
            .setPositiveButton("Pair") { _, _ ->
                PendingPairing.current = pending
                DirectServer.start(this)
                DirectServer.stopIfUnpaired(applicationContext, pending)
                // What's left to allow on the phone, while the computer finishes pairing.
                startActivity(android.content.Intent(this, dev.niro.phone.MainActivity::class.java))
                finish()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
            // Another app drawing over the dialog can't trick a tap onto Pair.
            .getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }
}
