// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.feature

import android.content.Context
import dev.niro.phone.Desktop
import dev.niro.phone.FileNotifications
import dev.niro.phone.NotificationMirror
import dev.niro.phone.PhoneBook
import dev.niro.phone.PhoneStatus
import dev.niro.phone.PhotoFeed
import dev.niro.phone.SmsBridge
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectServer
import dev.niro.phone.link.HelperConnection
import dev.niro.phone.phone.DroppedFiles
import dev.niro.phone.phone.InUseNotification
import org.json.JSONObject

/** The phone app's features, registered once when the app's process starts. */
object AppFeatures {
    /** Once per process, however many links ask. */
    fun registerAll() = registered

    private val registered by lazy { Features.register(Link, Notifications, Calls, Dialer, Messages, Photos, Files, PhoneApps, Status,
        DirectFeatures.Clipboard, DirectFeatures.NowPlaying) }

    private fun JSONObject.strings(name: String): List<String> =
        optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    /** The link itself: what kind of computer it is, and a health check of the whole path. */
    object Link : PhoneFeature {
        override val id = "link"
        override val types = setOf("desktop", "ping", "direct-start", "direct-stop", "logs-get")
        private val logs = background("logs")
        override fun handle(context: Context, msg: JSONObject) {
            when (msg.optString("t")) {
                "desktop" -> Desktop.set(context, msg.optString("kind"))
                "ping" -> HelperConnection.reply(msg, JSONObject().put("t", "pong").put("id", msg.opt("id")))
                // A computer moving back to the simple setup (through the helper), or up to
                // Wireless debugging (over the direct link): the pairings stay either way.
                "direct-start" -> if (DirectKeys.paired(context).isNotEmpty()) DirectServer.start(context)
                "direct-stop" -> if (DirectServer.sessions.none { it.id != msg.optString("from") }) DirectServer.stop(context)
                // A computer saving logs for a bug report: this app's, without message content.
                "logs-get" -> logs.execute {
                    val version = runCatching {
                        context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" }
                    }.getOrNull()
                    HelperConnection.reply(msg, JSONObject().put("t", "logs").put("text", "Niro $version\n" + dev.niro.phone.Trace.dump()))
                }
            }
        }
    }

    object Notifications : PhoneFeature {
        override val id = "notifications"
        override val types = setOf("notif-dismiss", "notif-filter", "notif-open", "notif-action")
        override fun handle(context: Context, msg: JSONObject) {
            val mirror = NotificationMirror.instance
            when (msg.optString("t")) {
                "notif-dismiss" -> mirror?.dismiss(msg.optString("key"))
                "notif-filter" -> NotificationMirror.setMuted(msg.strings("muted").filter { it.isNotEmpty() }.toSet())
                "notif-open" -> mirror?.open(msg.optString("key"), msg.optInt("display", -1))
                "notif-action" -> mirror?.runAction(msg.optString("key"), msg.optInt("i", -1),
                    if (msg.has("text")) msg.optString("text") else null)
            }
        }
        override fun computersChanged(context: Context, connected: Boolean) {
            if (connected) NotificationMirror.macConnected()
        }
    }

    object Calls : PhoneFeature {
        override val id = "calls"
        // Placing a call ("call-place") is the helper's: calling from a computer needs Wireless debugging.
        override val types = setOf("call-action")
        override fun handle(context: Context, msg: JSONObject) {
            NotificationMirror.instance?.callAction(msg.optString("key"), msg.optString("do"))
        }
    }

    /** The computer's Calls window: contacts and recent calls (placing one is Calls' "call-place"). */
    object Dialer : PhoneFeature {
        override val id = "dialer"
        override val types = setOf("phonebook-contacts", "phonebook-calls", "phonebook-photos")
        override fun handle(context: Context, msg: JSONObject) = PhoneBook.handle(context, msg)
    }

    object Messages : PhoneFeature {
        override val id = "messages"
        override val types = setOf("sms-threads", "sms-thread", "sms-send", "sms-read", "sms-image", "sms-save")
        override fun handle(context: Context, msg: JSONObject) = SmsBridge.handle(context, msg)
    }

    object Photos : PhoneFeature {
        override val id = "recentPhotos"
        override val types = setOf("photos-watch", "photos-thumbs", "library-page", "library-thumbs", "library-close")
        override fun handle(context: Context, msg: JSONObject) { PhotoFeed.handle(context, msg) }
        override fun computersChanged(context: Context, connected: Boolean) {
            if (!connected) PhotoFeed.macDisconnected(context)
        }
    }

    object Files : PhoneFeature {
        override val id = "transfers"
        override val types = setOf("file-received", "screenshot-received", "screenshot-sent", "share-into")
        private val work = background("share-into")
        override fun handle(context: Context, msg: JSONObject) {
            when (msg.optString("t")) {
                "file-received" -> FileNotifications.received(context, msg.optString("name"), msg.optString("folder"))
                "screenshot-received" -> FileNotifications.screenshotReceived(context, msg.optString("name"))
                "screenshot-sent" -> FileNotifications.screenshotSent(context, msg.optString("name"))
                "share-into" -> {
                    val names = msg.strings("names")
                    work.execute { DroppedFiles.share(context, names, msg.optString("pkg"), msg.optInt("display", -1)) }
                }
            }
        }
    }

    /** Phone apps open in windows on a computer: the phone's "in use" notification. */
    object PhoneApps : PhoneFeature {
        override val id = "phoneApps"
        override val types = setOf("display-state")
        override fun handle(context: Context, msg: JSONObject) =
            InUseNotification.update(context, msg.optInt("open"), msg.optBoolean("camera"))
    }

    object Status : PhoneFeature {
        override val id = "phoneStatus"
        override val types = emptySet<String>()
        override fun handle(context: Context, msg: JSONObject) {}
        override fun computersChanged(context: Context, connected: Boolean) {
            PhoneStatus.macConnectionChanged(context, connected)
        }
    }
}
