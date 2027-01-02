// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import dev.niro.phone.direct.DirectFiles
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectServer
import org.json.JSONObject

/**
 * Things for the computer. "Send" in Niro: the phone's own picker, then how far the files are, how it went, and what can be
 * done about it. "To computer", under Niro in another app's share sheet: files go to its Shelf (the owner's phone only, see
 * DirectFiles), a link or some text to its clipboard, and that app is back at once. With several computers it asks which.
 */
class ShareActivity : NiroScreen() {
    /** Opened by Niro itself, not by another app's share sheet. */
    private val own get() = intent.action == null
    private var picking = false
    private var uris = emptyList<Uri>()
    private var shares = emptyList<DirectFiles.Share>()
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (own) {
            picking = savedInstanceState?.getBoolean(PICKING) ?: false
            uris = @Suppress("DEPRECATION") savedInstanceState?.getParcelableArrayList<Uri>(URIS).orEmpty()
            val ids = savedInstanceState?.getIntArray(SHARES) ?: intArrayOf()
            shares = DirectFiles.shares.filter { it.id in ids }
            // Made again while the picker is open or files are on their way: neither begins anew.
            return if (shares.isNotEmpty()) watch() else if (!picking) pick() else Unit
        }
        val uris = sharedUris(intent).filter(::isForeign)
        val text = if (uris.isEmpty()) sharedText(intent) else null
        if (uris.isEmpty() && text == null) return done(s(R.string.share_nothing))
        val computers = DirectServer.sessions.toList()
        if (computers.isEmpty()) return done(s(R.string.share_no_computer))
        which(computers) { to -> if (text != null) send(text, to) else refuses(to)?.let(::done) ?: offer(uris, to) { done(s(R.string.files_sending, called(to))) } }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean(PICKING, picking); out.putParcelableArrayList(URIS, ArrayList(uris)); out.putIntArray(SHARES, shares.map { it.id }.toIntArray())
    }

    override fun onDestroy() { handler.removeCallbacksAndMessages(null); super.onDestroy() }

    private fun which(computers: List<DirectServer.Session>, go: (List<DirectServer.Session>) -> Unit) {
        if (computers.size == 1) return go(computers)
        // One more than there are computers: all of them.
        sheet(s(R.string.share_to), null, (0..computers.size).toList(), -1, { computers.getOrNull(it)?.name ?: s(R.string.share_all) }) { which ->
            go(computers.getOrNull(which)?.let(::listOf) ?: computers)
        }.setOnCancelListener { finish() }
    }

    private fun called(to: List<DirectServer.Session>) = to.singleOrNull()?.name ?: s(R.string.share_computers)

    private fun send(text: String, to: List<DirectServer.Session>) {
        val sent = to.map { it.send(JSONObject().put("t", "shared-text").put("text", text)) }.any { it }
        done(s(if (sent) R.string.share_sent else R.string.share_failed, called(to)))
    }

    /** Why [to] would take no files from this phone. */
    private fun refuses(to: List<DirectServer.Session>) = to.firstOrNull { !it.files }?.let { s(R.string.share_old_computer, it.name) }
        ?: if (to.any { !DirectKeys.isOwner(this, it.fingerprint) }) s(R.string.files_why_guest) else null

    /** A notification says how far they are and how it went, also once this screen is gone: it is what may read them, so they are opened first. */
    private fun offer(uris: List<Uri>, to: List<DirectServer.Session>, then: (List<DirectFiles.Share>) -> Unit) = Thread {
        val shares = to.map { session ->
            DirectFiles.offer(applicationContext, session, uris.map { displayName(it) to runCatching { contentResolver.openAssetFileDescriptor(it, "r") }.getOrNull() })
        }
        runOnUiThread { then(shares) }
    }.start()

    // MARK: From Niro itself

    /** First whether it can go anywhere: nobody picks files for nothing. */
    private fun pick() {
        val computers = DirectServer.sessions.toList()
        val no = if (computers.isEmpty()) joins() else refuses(computers)
        if (no != null) return ask(s(if (computers.isEmpty()) R.string.home_away else R.string.send_cannot), no, s(R.string.pair_ok), no = null).setOnDismissListener { finish() }
        picking = true
        val files = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        @Suppress("DEPRECATION") runCatching { startActivityForResult(files, 1) }.onFailure { done(s(R.string.send_no_picker)) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        picking = false
        val many = data?.clipData
        uris = (if (many != null) (0 until many.itemCount).map { many.getItemAt(it).uri } else listOfNotNull(data?.data)).filter(::isForeign)
        if (result != RESULT_OK || uris.isEmpty()) return finish()
        go()
    }

    private fun go() {
        val computers = DirectServer.sessions.toList()
        // It went away while the files were picked.
        if (computers.isEmpty()) return ask(s(R.string.home_away), joins(), s(R.string.again)) { go() }.setOnCancelListener { finish() }
        which(computers) { to -> offer(uris, to) { shares = it; if (!isFinishing && !isDestroyed) watch() } }
    }

    /** How far they are, and how it went. Put away, they go on: the notification and Activity tell the same. */
    private fun watch() {
        over(s(R.string.do_send)) { dialog ->
            val parts = shares.map { share ->
                val picture = picture(R.drawable.pic_files).apply { background = box(R.color.tint_mint); pad(7, 7) }
                val name = words(if (share.files == 1) share.name else s(R.string.work_files, share.files, share.to), Ui.NAME, weight = 700).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
                val state = text(13.5f, R.color.ink_2, 600).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
                val far = progress()
                addView(line().apply {
                    addView(picture, square(54))
                    addView(column().apply { addView(name); addView(state, wide(4)); addView(far, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(10) }) }, rest().apply { marginStart = dp(Ui.GAP) })
                }, inset(18))
                val show = {
                    val percent = share.percent
                    far.visibility = if (share.over) View.GONE else View.VISIBLE
                    far.isIndeterminate = percent == null; far.progress = percent ?: 0
                    // Read aloud when it ends, not at every percent.
                    if (!share.over) { state.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE; state.say(percent?.let { s(R.string.is_sending_at, it) } ?: s(R.string.is_sending)) }
                    else {
                        state.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                        state.say(when { share.failed == 0 -> s(R.string.files_sent, share.to); share.arrived > 0 -> "${s(R.string.files_some, share.arrived, share.files, share.to)}. ${share.why}"; else -> "${s(R.string.is_failed)}. ${share.why}" })
                        state.setTextColor(getColor(if (share.failed == 0) R.color.good else R.color.bad))
                    }
                }
                show
            }
            val stop = button(s(R.string.cancel)) { shares.filter { !it.over }.forEach { DirectFiles.cancel(applicationContext, it) }; dialog.cancel() }
            val hide = button(s(R.string.send_hide), main = true) { dialog.cancel() }
            // What did not arrive at all is sent once more as it is; after a part of it, or when one is too big, files are picked again.
            val anew = { shares.any { it.arrived > 0 || it.big } }
            val again = button(s(R.string.again), main = true) { dialog.setOnDismissListener(null); dialog.dismiss(); if (anew()) pick() else go() }
            val close = button(s(R.string.pair_ok)) { dialog.cancel() }
            val going = keys(hide, stop); val lost = keys(again, close); val done = keys(button(s(R.string.pair_ok), main = true) { dialog.cancel() })
            for (keys in listOf(going, lost, done)) addView(keys, inset(18))
            val tick = object : Runnable {
                override fun run() {
                    parts.forEach { it() }
                    val over = shares.all { it.over }; val failed = shares.any { it.failed > 0 }
                    going.visibility = if (over) View.GONE else View.VISIBLE; lost.visibility = if (over && failed) View.VISIBLE else View.GONE; done.visibility = if (over && !failed) View.VISIBLE else View.GONE
                    again.say(s(if (anew()) R.string.send_pick else R.string.again))
                    if (!over) this@ShareActivity.handler.postDelayed(this, 300) // not the sheet's own, which is none yet
                }
            }
            tick.run()
        }.setOnDismissListener { finish() }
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
        const val PICKING = "picking"
        const val URIS = "uris"
        const val SHARES = "shares"
    }
}
