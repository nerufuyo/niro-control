// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import dev.niro.phone.direct.DirectServer
import org.json.JSONObject

/**
 * "Send to computer" in the share sheet, for a link or some text: hands it over and closes. With several
 * computers connected it asks which one first, or all of them.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.takeIf { it.action == Intent.ACTION_SEND }?.getCharSequenceExtra(Intent.EXTRA_TEXT)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TEXT) ?: return done("Nothing to send")
        val computers = DirectServer.sessions.toList()
        if (computers.isEmpty()) return done("Your computer isn't connected")
        if (computers.size == 1) return send(text, computers)
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Send to")
            .setItems((computers.map { it.name } + "All of them").toTypedArray()) { _, which -> send(text, computers.getOrNull(which)?.let(::listOf) ?: computers) }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun send(text: String, to: List<DirectServer.Session>) {
        val where = to.singleOrNull()?.name ?: "your computers"
        val sent = to.map { it.send(JSONObject().put("t", "shared-text").put("text", text)) }.any { it }
        done(if (sent) "Sent to $where" else "Couldn't send to $where")
    }

    private fun done(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    private companion object {
        /** Characters of shared text sent at most (a page of it, not a book). */
        const val MAX_TEXT = 100_000
    }
}
