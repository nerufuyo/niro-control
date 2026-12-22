// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * A line for every message between the phone app and a computer, and for every one dropped on
 * the way (and why). Only the message's type, request and stream ids,
 * link and size: never what's in it.
 *
 * Kept in the app's own files (trace.log, then trace.1.log; 2 MB each), as Android's log only
 * holds a minute or so on a busy phone. A debug build's can be read with
 * `adb shell run-as dev.niro.phone.dev cat files/trace.log`.
 */
object Trace {
    private const val TAG = "Niro"
    private const val MAX = 2_000_000L
    @Volatile private var dir: File? = null
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "trace").apply { isDaemon = true } }
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT)

    /** Where the file goes; until it's set, lines only go to Android's log. */
    fun start(context: Context) {
        if (dir == null) dir = context.applicationContext.filesDir
    }

    /** [link]: "direct:<computer>". */
    fun sent(link: String, msg: JSONObject, bytes: Int) = line("$link → ${summary(msg)} ${bytes}B")
    fun received(link: String, msg: JSONObject, bytes: Int) = line("$link ← ${summary(msg)} ${bytes}B")
    fun dropped(msg: JSONObject, why: String) = line("dropped ${summary(msg)}: $why")
    fun note(text: String) = line(text)

    private fun summary(msg: JSONObject): String {
        val parts = mutableListOf(msg.optString("t").ifEmpty { "?" })
        // Not "to" or "from" values beyond a computer id: in some messages those are numbers.
        for (key in listOf("req", "stream")) if (msg.has(key)) parts += "$key=${msg.opt(key)}"
        return parts.joined()
    }

    private fun List<String>.joined() = joinToString(" ")

    private fun line(text: String) {
        Log.i(TAG, text)
        val folder = dir ?: return
        val stamped = "${synchronized(time) { time.format(Date()) }} $text\n"
        writer.execute {
            runCatching {
                val file = File(folder, "trace.log")
                if (file.length() > MAX) file.renameTo(File(folder, "trace.1.log"))
                file.appendText(stamped)
            }
        }
    }
}
