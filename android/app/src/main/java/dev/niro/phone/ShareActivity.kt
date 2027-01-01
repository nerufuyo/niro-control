// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import dev.niro.phone.direct.DirectFiles
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectServer
import org.json.JSONObject

/**
 * "To computer", under Niro in the share sheet: files go to its Shelf (the owner's phone only, see DirectFiles), a link or
 * some text to its clipboard. With several computers connected it asks which one first, or all of them.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = sharedUris(intent).filter(::isForeign)
        val text = if (uris.isEmpty()) sharedText(intent) else null
        if (uris.isEmpty() && text == null) return done(getString(R.string.share_nothing))
        val computers = DirectServer.sessions.toList()
        if (computers.isEmpty()) return done(getString(R.string.share_no_computer))
        fun go(to: List<DirectServer.Session>) = if (text != null) send(text, to) else send(uris, to)
        if (computers.size == 1) return go(computers)
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.share_to)
            .setItems((computers.map { it.name } + getString(R.string.share_all)).toTypedArray()) { _, which -> go(computers.getOrNull(which)?.let(::listOf) ?: computers) }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun send(text: String, to: List<DirectServer.Session>) {
        val where = to.singleOrNull()?.name ?: getString(R.string.share_computers)
        val sent = to.map { it.send(JSONObject().put("t", "shared-text").put("text", text)) }.any { it }
        done(getString(if (sent) R.string.share_sent else R.string.share_failed, where))
    }

    /** A notification says how far they are and how it went; this screen stays only until they are open, as it is what may read them. */
    private fun send(uris: List<Uri>, to: List<DirectServer.Session>) {
        to.firstOrNull { !it.files }?.let { return done(getString(R.string.share_old_computer, it.name)) }
        if (to.any { !DirectKeys.isOwner(this, it.fingerprint) }) return done(getString(R.string.files_why_guest))
        Thread {
            for (session in to) {
                DirectFiles.offer(applicationContext, session, uris.map { displayName(it) to runCatching { contentResolver.openAssetFileDescriptor(it, "r") }.getOrNull() })
            }
            runOnUiThread { done(getString(R.string.files_sending, to.singleOrNull()?.name ?: getString(R.string.share_computers))) }
        }.start()
    }

    private fun done(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun sharedText(intent: Intent): String? =
        intent.takeIf { it.action == Intent.ACTION_SEND }?.getCharSequenceExtra(Intent.EXTRA_TEXT)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TEXT)

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }

    /**
     * Only content shared *by another app*. A file:// path or one of our own providers would
     * let any app make us read and send Niro's private files (a confused deputy).
     */
    private fun isForeign(uri: Uri): Boolean {
        if (uri.scheme != "content") return false
        val authority = uri.authority ?: return false
        val owner = runCatching { packageManager.resolveContentProvider(authority, 0)?.packageName }.getOrNull()
        return owner != null && owner != packageName
    }

    private fun displayName(uri: Uri): String =
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    private companion object {
        /** Characters of shared text sent at most (a page of it, not a book). */
        const val MAX_TEXT = 100_000
    }
}
