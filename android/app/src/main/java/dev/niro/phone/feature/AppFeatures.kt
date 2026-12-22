// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.feature

import android.content.Context
import dev.niro.phone.NotificationMirror
import dev.niro.phone.PhoneStatus
import dev.niro.phone.direct.DirectServer
import org.json.JSONObject

/** The phone app's features, registered once when the app's process starts. */
object AppFeatures {
    /** Once per process, however many links ask. */
    fun registerAll() = registered

    private val registered by lazy { Features.register(Link, Notifications, Status, DirectFeatures.Clipboard, DirectFeatures.NowPlaying) }

    private fun JSONObject.strings(name: String): List<String> =
        optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    /** The link itself: a health check of the whole path. */
    object Link : PhoneFeature {
        override val types = setOf("ping")
        override fun handle(context: Context, msg: JSONObject) {
            DirectServer.send(JSONObject().put("t", "pong").put("id", msg.opt("id")).put("to", msg.optString("from")))
        }
    }

    object Notifications : PhoneFeature {
        override val types = setOf("notif-dismiss", "notif-filter", "notif-action")
        override fun handle(context: Context, msg: JSONObject) {
            val mirror = NotificationMirror.instance
            when (msg.optString("t")) {
                "notif-dismiss" -> mirror?.dismiss(msg.optString("key"))
                "notif-filter" -> NotificationMirror.setMuted(msg.strings("muted").filter { it.isNotEmpty() }.toSet())
                "notif-action" -> mirror?.runAction(msg.optString("key"), msg.optInt("i", -1),
                    if (msg.has("text")) msg.optString("text") else null)
            }
        }
        override fun computersChanged(context: Context, connected: Boolean) {
            if (connected) NotificationMirror.macConnected()
        }
    }

    object Status : PhoneFeature {
        override val types = emptySet<String>()
        override fun handle(context: Context, msg: JSONObject) {}
        override fun computersChanged(context: Context, connected: Boolean) {
            PhoneStatus.macConnectionChanged(context, connected)
        }
    }
}
