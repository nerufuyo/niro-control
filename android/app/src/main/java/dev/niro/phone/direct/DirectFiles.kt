// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro; 2027: a file is asked for by the id it was offered with, never by a
// path, and only the owner's phone shares files. See android/NOTICE.
package dev.niro.phone.direct

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import dev.niro.phone.MainActivity
import dev.niro.phone.R
import dev.niro.phone.Trace
import org.json.JSONObject
import java.io.OutputStream
import java.util.Timer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.timerTask

/**
 * Files over the link, both ways, with the computer that paired this phone as its owner's (its side is files.rs in
 * crates/niro-phone, which refuses any other phone too).
 * - To the computer: "file-ready" {id, name, size} offers a file; it asks for it with "file-get" {id, stream} and gets its
 *   pieces (kind 1 frames) and "file-end" {stream, ok}. "file-pulled" {id}: it is on the Shelf; "file-refused" {id, why}:
 *   it isn't. The id is all a computer can ask with: only files the person shared are ever read.
 * - From the computer: "file-put" {stream, name, size}, pieces, "file-end": saved in Download/Niro, hidden until it is
 *   whole, answered "file-put-done" {stream, name} (no name: it failed).
 */
object DirectFiles {
    private const val CHANNEL = "files"
    private const val CHUNK = 64 * 1024
    /** As the computer's (share/session.rs in crates/island-daemon). */
    private const val MAX_FILE = 4_000_000_000L
    /** A share nothing moved in for this long is over: the computer went without a word. */
    private const val SILENT_MS = 120_000L
    private const val TELL_EVERY_MS = 500L
    val types = setOf("file-get", "file-pulled", "file-refused", "file-put", "file-end")

    private val reads = Executors.newSingleThreadExecutor { r -> Thread(r, "direct-files").apply { isDaemon = true } }
    private val clock = Timer("direct-files-clock", true)

    /** What was shared at once, with one notification and one place in the app: how far it is, then how it went. */
    class Share(internal val session: DirectServer.Session, val name: String, val files: Int, private val bytes: Long) {
        val id = UUID.randomUUID().hashCode()
        val to get() = session.name
        val at = System.currentTimeMillis()
        @Volatile var sent = 0L; internal set
        @Volatile var arrived = 0; internal set
        @Volatile var failed = 0; internal set
        /** The first file that did not arrive, and why. */
        @Volatile var failure = ""; internal set
        /** The same where its name is said already. */
        val why get() = if (files == 1) failure.removePrefix("$name: ") else failure
        /** One of them is too big, and would be so again. */
        @Volatile var big = false; internal set
        @Volatile var cancelled = false; internal set
        internal var told = 0L
        @Volatile internal var moved = SystemClock.elapsedRealtime()
        val over get() = arrived + failed >= files
        /** How much of it is there, of 100; null when the app it came from does not know how long it is. */
        val percent get() = if (bytes > 0) (sent * 100 / bytes).toInt().coerceAtMost(100) else null
    }

    /** What was shared since the app started, the newest last. */
    val shares = CopyOnWriteArrayList<Share>()

    private class Offer(val share: Share, val name: String, val source: AssetFileDescriptor)
    private val offers = ConcurrentHashMap<String, Offer>()

    /** A file the computer is sending. */
    class Put(val uri: Uri, val out: OutputStream, val size: Long) {
        var bytes = 0L
        var failed = false
    }

    /** On the session's reader thread, in order with the pieces. */
    fun handle(context: Context, session: DirectServer.Session, msg: JSONObject) {
        val stream = msg.optInt("stream")
        val id = msg.optString("id")
        when (msg.optString("t")) {
            "file-get" -> reads.execute { send(context, session, id, stream) }
            "file-pulled" -> settle(context, session, id, null)
            "file-refused" -> settle(context, session, id, msg.optString("why"))
            "file-put" -> start(context, session, msg.optString("name"), msg.optLong("size", -1))?.let { session.puts[stream] = it }
                ?: session.send(JSONObject().put("t", "file-put-done").put("stream", stream))
            "file-end" -> session.puts.remove(stream)?.let { finish(context, session, stream, it, msg.optBoolean("ok")) }
        }
    }

    /** The session ended: what was on its way isn't any more. */
    fun closed(context: Context, session: DirectServer.Session) {
        for (put in session.puts.values) {
            runCatching { put.out.close() }
            runCatching { context.contentResolver.delete(put.uri, null, null) }
        }
        session.puts.clear()
        offers.filterValues { it.share.session === session }.keys.forEach { settle(context, session, it, "lost") }
    }

    // --- To the computer ---------------------------------------------------------------------

    /** Offers [files], each a name and the file, opened; null for one that couldn't be. They are closed here. */
    fun offer(context: Context, session: DirectServer.Session, files: List<Pair<String, AssetFileDescriptor?>>): Share {
        val share = Share(session, files.first().first, files.size, files.sumOf { it.second?.length?.coerceAtLeast(0) ?: 0 })
        shares += share
        if (shares.size > 20) shares.firstOrNull { it.over }?.let(shares::remove)
        // All of them before the first answer can come: the share is over when each has one.
        val mine = files.map { (name, source) -> UUID.randomUUID().toString() to (name to source) }
        for ((id, file) in mine) file.second?.let { offers[id] = Offer(share, file.first, it) }
        tell(context, share)
        for ((id, file) in mine) {
            val (name, source) = file
            if (source == null) { count(context, share, name, "unreadable"); continue }
            if (source.length > MAX_FILE) { settle(context, session, id, "too-big"); continue } // the computer would refuse it
            val msg = JSONObject().put("t", "file-ready").put("id", id).put("name", name)
            if (source.length >= 0) msg.put("size", source.length) // some apps don't know how long theirs are
            if (!session.send(msg)) settle(context, session, id, "lost")
        }
        val watch = timerTask {
            if (share.over) cancel()
            else if (SystemClock.elapsedRealtime() - share.moved > SILENT_MS) session.close() // its reader ends, and then `closed`
        }
        clock.schedule(watch, 10_000, 10_000)
        return share
    }

    /** Not to be sent after all: what is on its way stops at its next piece, and the computer throws the half of it away. */
    fun cancel(context: Context, share: Share) {
        share.cancelled = true
        offers.filterValues { it.share === share }.keys.forEach { settle(context, share.session, it, "cancelled") }
        context.getSystemService(NotificationManager::class.java).cancel(share.id)
    }

    private fun send(context: Context, session: DirectServer.Session, id: String, stream: Int) {
        val offer = offers[id]?.takeIf { it.share.session === session }
        val ok = offer != null && runCatching {
            offer.source.createInputStream().use { input ->
                val buffer = ByteArray(CHUNK)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    // Refused meanwhile (too long, no room left) or cancelled here: the rest needn't go.
                    if (offers[id] !== offer || !session.sendData(stream, buffer, n)) throw java.io.IOException("no longer wanted")
                    offer.share.sent += n
                    offer.share.moved = SystemClock.elapsedRealtime()
                    if (SystemClock.elapsedRealtime() - offer.share.told > TELL_EVERY_MS) tell(context, offer.share)
                }
            }
        }.onFailure { Trace.note("${session.label} file-get stream=$stream: ${it.javaClass.simpleName}") }.isSuccess
        session.send(JSONObject().put("t", "file-end").put("stream", stream).put("ok", ok))
    }

    /** A file is on the computer, or ([why]) isn't. */
    private fun settle(context: Context, session: DirectServer.Session, id: String, why: String?) {
        val offer = offers[id]?.takeIf { it.share.session === session } ?: return
        if (offers.remove(id) == null) return
        runCatching { offer.source.close() }
        count(context, offer.share, offer.name, why)
    }

    private fun count(context: Context, share: Share, name: String, why: String?) {
        synchronized(share) {
            share.moved = SystemClock.elapsedRealtime()
            if (why == null) share.arrived++ else {
                if (share.failed++ == 0) share.failure = "$name: ${reason(context, why)}"
                if (why == "too-big") share.big = true
            }
        }
        tell(context, share)
    }

    private fun reason(context: Context, why: String) = context.getString(when (why) {
        "guest" -> R.string.files_why_guest
        "shelf-full" -> R.string.files_why_shelf
        "too-big" -> R.string.files_why_big
        "disk" -> R.string.files_why_disk
        "unreadable" -> R.string.files_why_unreadable
        "lost", "incomplete" -> R.string.files_why_lost
        else -> R.string.files_why_failed
    })

    /** The share's one notification, as it stands. */
    private fun tell(context: Context, share: Share) = synchronized(share) {
        share.told = SystemClock.elapsedRealtime()
        if (share.cancelled) return@synchronized // the person knows
        val to = share.session.name
        // A group of its own: beside "Connected to …" Android would fold both into one line each, without the bar.
        val n = Notification.Builder(context, channel(context)).setSmallIcon(R.drawable.ic_notification).setOnlyAlertOnce(true).setGroup(CHANNEL)
        if (!share.over) {
            val percent = share.percent
            n.setContentTitle(context.getString(R.string.files_sending, to)).setOngoing(true).setProgress(100, percent ?: 0, percent == null)
                .setContentText((if (percent != null) "$percent% · " else "") +
                    if (share.files == 1) share.name else context.getString(R.string.files_count, share.arrived + share.failed, share.files))
        } else {
            n.setAutoCancel(true).setOngoing(false)
            n.setContentTitle(when {
                share.failed == 0 -> context.getString(R.string.files_sent, to)
                share.arrived == 0 -> context.getString(R.string.files_failed, to)
                else -> context.getString(R.string.files_some, share.arrived, share.files, to)
            })
            val text = share.failure.ifEmpty { if (share.files == 1) share.name else context.getString(R.string.files_all, share.files) }
            n.setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
        }
        // It opens where the app shows the same, and where it can be cancelled.
        n.setContentIntent(PendingIntent.getActivity(context, 1, MainActivity.work(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        context.getSystemService(NotificationManager::class.java).notify(share.id, n.build())
    }

    // --- From the computer -------------------------------------------------------------------

    private fun start(context: Context, session: DirectServer.Session, name: String, size: Long): Put? = runCatching {
        if (!DirectKeys.isOwner(context, session.fingerprint) || size !in 0..MAX_FILE) return@runCatching null
        val safe = safeName(name)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(safe.substringAfterLast('.', "").lowercase())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safe)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Niro")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (type != null) put(MediaStore.MediaColumns.MIME_TYPE, type)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        Put(uri, context.contentResolver.openOutputStream(uri)!!, size)
    }.onFailure { Trace.note("${session.label} file-put: can't start saving: ${it.javaClass.simpleName}") }.getOrNull()

    fun data(session: DirectServer.Session, stream: Int, bytes: ByteArray, offset: Int) {
        val put = session.puts[stream] ?: return
        put.bytes += bytes.size - offset
        if (put.bytes > put.size) put.failed = true
        if (!put.failed) runCatching { put.out.write(bytes, offset, bytes.size - offset) }.onFailure { put.failed = true }
    }

    private fun finish(context: Context, session: DirectServer.Session, stream: Int, put: Put, ok: Boolean) {
        val resolver = context.contentResolver
        val closed = runCatching { put.out.close() }.isSuccess
        val answer = JSONObject().put("t", "file-put-done").put("stream", stream)
        val saved = ok && closed && !put.failed && put.bytes == put.size && runCatching {
            resolver.update(put.uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1
        }.getOrDefault(false)
        if (saved) {
            // Android may have renamed it ("name (1).jpg") next to one of the same name.
            val name = resolver.query(put.uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
            answer.put("name", name)
            received(context, session.name, name)
        } else {
            Trace.note("${session.label} file-put stream=$stream failed after ${put.bytes}B")
            runCatching { resolver.delete(put.uri, null, null) }
        }
        session.send(answer)
    }

    private fun received(context: Context, from: String, name: String) {
        val open = PendingIntent.getActivity(context, 0,
            Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, channel(context))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.files_received, from))
            .setContentText(context.getString(R.string.files_where, name))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setGroup(CHANNEL)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(name.hashCode(), notification)
    }

    private fun channel(context: Context): String {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.files_channel), NotificationManager.IMPORTANCE_DEFAULT))
        return CHANNEL
    }
}

/** A name from the computer as the phone saves it: no folders, not hidden, nothing that takes no room or turns text around. */
internal fun safeName(name: String): String = name.substringAfterLast('/')
    .filter { c ->
        val kind = Character.getType(c).toByte()
        // Joiners stay: names with emoji or in Indic scripts need them.
        c == '\u200c' || c == '\u200d' || kind != Character.CONTROL && kind != Character.FORMAT &&
            kind != Character.LINE_SEPARATOR && kind != Character.PARAGRAPH_SEPARATOR
    }
    .trim().trimStart('.').trim().take(255).ifEmpty { "file" }
