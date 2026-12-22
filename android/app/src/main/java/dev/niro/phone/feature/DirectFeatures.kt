// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.feature

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper
import dev.niro.phone.Media
import dev.niro.phone.NotificationMirror
import dev.niro.phone.direct.DirectServer
import org.json.JSONObject

/** The clipboard and what's playing, shared with the paired computers. */
object DirectFeatures {

    /** Text copied on a computer. Apps may set the clipboard any time (only reading it is limited). */
    object Clipboard : PhoneFeature {
        override val types = setOf("clip")
        override fun handle(context: Context, msg: JSONObject) {
            val text = msg.optString("text")
            Handler(Looper.getMainLooper()).post {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Niro", text))
            }
            // One clipboard for the phone and every computer.
            val from = msg.optString("from")
            val passOn = JSONObject().put("t", "clip").put("text", text).put("ts", msg.optLong("ts", System.currentTimeMillis()))
            DirectServer.sessions.filter { it.id != from }.forEach { it.send(passOn) }
        }
    }

    /**
     * What's playing and its controls ([Media]), with the sessions the app may see because it's a
     * notification listener.
     */
    object NowPlaying : PhoneFeature {
        override val types = setOf("media-watch", "media-cmd")
        private val watchers = java.util.concurrent.CopyOnWriteArraySet<String>()
        @Volatile private var set = false

        override fun handle(context: Context, msg: JSONObject) {
            setUp(context)
            when (msg.optString("t")) {
                "media-cmd" -> Media.command(msg)
                "media-watch" -> {
                    val from = msg.optString("from")
                    if (msg.optBoolean("on")) watchers += from else watchers -= from
                    Media.update()
                    if (msg.optBoolean("on")) Media.snapshot { DirectServer.send(it.put("to", from)) }
                }
            }
        }

        override fun computersChanged(context: Context, connected: Boolean) {
            if (connected) return
            watchers.clear()
            if (set) Media.update()
        }

        private fun setUp(context: Context) {
            if (set) return
            set = true
            val app = context.applicationContext
            val listener = ComponentName(app, NotificationMirror::class.java)
            // Empty without notification access (a SecurityException): nothing shows as playing.
            Media.sessionsFrom = { app.getSystemService(MediaSessionManager::class.java).getActiveSessions(listener) }
            Media.packages = { app.packageManager }
            Media.wanted = { DirectServer.sessions.any { it.id in watchers } }
            Media.onChange = { change ->
                DirectServer.sessions.filter { it.id in watchers }.forEach { it.send(JSONObject(change.toString())) }
            }
        }
    }
}
