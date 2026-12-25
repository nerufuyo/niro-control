// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
//
// The payloads are built the way HyperBridge's translators (Progress, Timer, Nav, Message, Media) and the
// HyperIsland-ToolKit build them, both Apache License 2.0 (android/LICENSES/Apache-2.0.txt):
// https://github.com/D4vidDf/HyperBridge and https://github.com/D4vidDf/HyperIsland-ToolKit
package dev.niro.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Xiaomi's own Dynamic Island (HyperIsland), for the phones that have it: the island is a notification
 * with a "focus" payload, and the system draws it, so it moves like the system's own, sits where the
 * camera is, and needs no "Display over other apps". [Island] uses this when [ready], and its own window otherwise.
 *
 * The system lets an app post one only when its owner allows "Focus notifications" for it.
 */
object HyperIsland {
    /** The template the system draws: plain words, a message, a bar, a timer, or a route. */
    enum class Kind { TEXT, MESSAGE, PROGRESS, TIMER, NAV }

    /** A button of the card: its words, colour, and where it goes (an activity or nothing: then a tap comes back as [onButton]). */
    class Button(val label: String, val color: Int, val open: PendingIntent? = null, val type: Int = if (open != null) ACTIVITY else BROADCAST)

    /** What to show: the same things [Island] draws itself. */
    class Spec(
        val title: String, val sub: String, val icon: Drawable?, val buttons: List<Button>,
        /** Only the small pill, no words. */
        val compact: Boolean,
        /** What tapping it opens; without one a tap comes back as [onButton] with -1, if [tappable]. */
        val open: PendingIntent?, val tappable: Boolean,
        /** A song with its progress: the system's expanded island shows a card with a cover, a bar and the buttons. */
        val music: Music? = null,
        val kind: Kind = Kind.TEXT,
        /** PROGRESS: 0..100, or -1 when nothing says how far. */
        val percent: Int = -1,
        val finished: Boolean = false,
        /** TIMER: counting up from [since], or down to [until] (milliseconds since the epoch). */
        val since: Long = 0, val until: Long = 0,
        /** NAV: how far to the next turn, and when you arrive. */
        val distance: String = "", val eta: String = "",
        /** Stays for as long as its source does (a route, a timer), not for the system's default hour. */
        val persistent: Boolean = false,
        /** The same card as the last, changed (a tick of a bar): it does not open wide again. */
        val again: Boolean = false,
    )

    /** Where a song is, in milliseconds (a [duration] of 0 when unknown), and the three buttons' icons: previous, play or pause, next. */
    class Music(val position: Long, val duration: Long, val icons: List<Int>)

    /** The one notification of the island: a new card replaces the last under it. [NotificationMirror] ignores it. */
    const val ID = 7400
    const val ACTIVITY = 1
    const val BROADCAST = 2
    const val SERVICE = 3
    private const val CHANNEL = "island"
    private const val PIC = "miui.focus.pic_icon"
    private const val HIDDEN = "miui.focus.pic_hidden"
    private const val TICK = "miui.focus.pic_tick"
    private const val ACTION = "miui.focus.action_"
    private const val BLUE = "#007AFF"
    private const val GREEN = "#52CFA0" // IslandTokens.SUCCESS
    /** The island of a route or a timer outlives the system's default hour (HyperBridge's own value for these). */
    private const val PERSISTENT = 86_400_000

    /** A button's index, or -1 for the card itself. Set by [Island] while it runs. */
    @Volatile var onButton: ((Int) -> Unit)? = null

    /** A Xiaomi phone with the island on (HyperOS 3 and up): the hardware, whatever the app is allowed. */
    fun supported(): Boolean = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) && runCatching {
        Class.forName("android.os.SystemProperties").getDeclaredMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
            .invoke(null, "persist.sys.feature.island", false) as Boolean
    }.getOrDefault(false)

    /** Whether the system lets this app post an island: "Focus notifications" is on for it. */
    fun allowed(context: Context): Boolean = runCatching {
        context.contentResolver.call(Uri.parse("content://miui.statusbar.notification.public"), "canShowFocus", null,
            Bundle().apply { putString("package", context.packageName) })?.getBoolean("canShowFocus", false) ?: false
    }.getOrDefault(false)

    fun ready(context: Context) = supported() && allowed(context)

    /** What kind of intent a pending intent starts, as the island wants it told. */
    fun typeOf(intent: PendingIntent): Int = if (Build.VERSION.SDK_INT < 31) BROADCAST else when {
        intent.isActivity -> ACTIVITY
        intent.isService || intent.isForegroundService -> SERVICE
        else -> BROADCAST
    }

    fun post(context: Context, spec: Spec) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Dynamic Island", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
        val pics = Bundle().apply {
            putParcelable(PIC, Icon.createWithBitmap(bitmap(spec.icon ?: appIcon(context))))
            putParcelable(HIDDEN, Icon.createWithBitmap(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)))
            if (spec.finished) putParcelable(TICK, Icon.createWithBitmap(tick()))
        }
        val actions = Bundle()
        val refs = JSONArray()
        val music = spec.music
        if (music != null) music.icons.forEachIndexed { i, icon -> // previous, play or pause, next: just the icon
            actions.putParcelable(ACTION + i, Notification.Action.Builder(Icon.createWithResource(context, icon), "", broadcast(context, i)).build())
            refs.put(JSONObject().put("type", 0).put("action", ACTION + i).put("actionIntentType", BROADCAST))
        } else spec.buttons.take(1).forEachIndexed { i, b -> // shortcut: HyperOS draws one text button and drops the first of two, so only the main one is sent
            actions.putParcelable(ACTION + i, Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.screen_background_light_transparent), b.label, b.open ?: broadcast(context, i)).build())
            refs.put(JSONObject().put("type", 2).put("action", ACTION + i).put("actionIntentType", b.type).put("actionTitle", b.label)
                .apply { if (b.color ushr 24 == 0xFF) put("actionBgColor", "#%06X".format(b.color and 0xFFFFFF)) })
        }
        val content = spec.sub.ifBlank { "Niro" }
        val island = JSONObject().put("islandProperty", 1).put("islandPriority", 2)
            .put("smallIslandArea", JSONObject().put("picInfo", pic(PIC)))
            .apply { if (spec.persistent) put("islandTimeout", PERSISTENT) }
            // Open long enough to reach its button; in seconds, as HyperBridge gives it (5 when left out).
            .apply { if (spec.buttons.isNotEmpty() && !spec.persistent) put("expandedTime", 8) }
        val v2 = JSONObject().put("protocol", 3).put("business", "niro").put("updatable", true).put("ticker", spec.title)
            .put("tickerPic", PIC)
            // A change to a card that is showing does not open it wide again.
            .put("enableFloat", !spec.again).put("islandFirstFloat", !spec.again)
            // Not a row in the shade and no icon in the status bar: the island is the whole of it.
            .put("isShowNotification", false).put("showSmallIcon", false)
            .put("param_island", island)
        val now = System.currentTimeMillis()
        when (spec.kind) {
            Kind.TEXT, Kind.MESSAGE -> {
                // The song's card is the base one (its bar sits under it); every other says the title first and the words under it.
                if (music != null) v2.put("baseInfo", JSONObject().put("type", 1).put("title", spec.title).put("picFunction", PIC).put("content", content))
                else v2.put("chatInfo", JSONObject().put("type", 1).put("title", spec.title).put("content", content).put("picProfile", PIC))
                if (!spec.compact || spec.kind == Kind.MESSAGE) island.put("bigIslandArea", words(spec.title, spec.sub))
            }
            Kind.PROGRESS -> {
                val bar = spec.percent >= 0 && !spec.finished
                v2.put("chatInfo", JSONObject().put("type", 1).put("title", spec.title).put("picProfile", PIC)
                    .put("content", if (spec.finished) "Complete" else content))
                if (bar) v2.put("progressInfo", JSONObject().put("progress", spec.percent).put("colorProgress", BLUE))
                when {
                    spec.finished -> {
                        island.put("bigIslandArea", JSONObject()
                            .put("imageTextInfoLeft", JSONObject().put("type", 1).put("picInfo", pic(HIDDEN)))
                            .put("imageTextInfoRight", JSONObject().put("type", 2).put("picInfo", pic(TICK))))
                        island.put("smallIslandArea", JSONObject().put("picInfo", pic(TICK)))
                        v2.put("tickerPic", TICK)
                    }
                    bar -> {
                        val ring = JSONObject().put("progress", spec.percent).put("colorReach", BLUE).put("isCCW", true)
                        island.put("bigIslandArea", JSONObject()
                            .put("imageTextInfoLeft", JSONObject().put("type", 1).put("picInfo", pic(PIC)).put("textInfo", text("")))
                            .put("progressTextInfo", JSONObject().put("progressInfo", ring)))
                        island.put("smallIslandArea", JSONObject().put("combinePicInfo", JSONObject().put("picInfo", pic(PIC)).put("progressInfo", ring)))
                    }
                    else -> island.put("bigIslandArea", JSONObject() // nothing says how far
                        .put("imageTextInfoLeft", JSONObject().put("type", 1).put("picInfo", pic(PIC)).put("textInfo", text("")))
                        .put("imageTextInfoRight", JSONObject().put("type", 1).put("picInfo", pic(HIDDEN)).put("textInfo", text(spec.title, "Working…"))))
                }
            }
            Kind.TIMER -> {
                val down = spec.until > 0
                val at = if (down) spec.until else spec.since
                val timer = JSONObject().put("timerType", if (down) -1 else 1).put("timerWhen", at)
                    .put("timerTotal", if (down) at - now else now - at).put("timerSystemCurrent", now)
                v2.put("chatInfo", JSONObject().put("type", 1).put("title", spec.title).put("picProfile", PIC).put("timerInfo", timer))
                island.put("bigIslandArea", JSONObject()
                    .put("imageTextInfoLeft", JSONObject().put("type", 1).put("picInfo", pic(PIC)))
                    .put("sameWidthDigitInfo", JSONObject().put("timerInfo", timer).put("showHighlightColor", true)))
            }
            Kind.NAV -> {
                val line = listOf(spec.distance, spec.eta).filter { it.isNotEmpty() }.joinToString(" • ")
                v2.put("baseInfo", JSONObject().put("type", 1).put("title", spec.title).put("picFunction", PIC).put("content", line.ifEmpty { content }))
                if (spec.percent >= 0) v2.put("progressInfo", JSONObject().put("progress", spec.percent).put("colorProgress", GREEN))
                island.put("bigIslandArea", JSONObject()
                    .put("imageTextInfoLeft", JSONObject().put("type", 1).put("picInfo", pic(PIC)).put("textInfo", text(spec.distance.ifEmpty { spec.title })))
                    .put("imageTextInfoRight", JSONObject().put("type", 2).put("picInfo", pic(HIDDEN)).put("textInfo", text(spec.eta.ifEmpty { spec.title }))))
            }
        }
        // A song: how far it is, as a bar and as times.
        if (music != null && music.duration > 0) {
            v2.put("progressInfo", JSONObject().put("progress", (music.position * 100 / music.duration).toInt().coerceIn(0, 100)))
            v2.getJSONObject("baseInfo").put("content", "${spec.sub.ifBlank { "Niro" }} · ${clock(music.position)}")
        }
        if (refs.length() > 0) v2.put("actions", refs)
        val extras = Bundle().apply {
            putString("miui.focus.param", JSONObject().put("param_v2", v2).toString())
            putBundle("miui.focus.pics", pics)
            putBundle("miui.focus.actions", actions)
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(spec.title).setContentText(content)
            .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_STATUS)
            .apply { (spec.open ?: if (spec.tappable) broadcast(context, -1) else null)?.let(::setContentIntent) }
            .addExtras(extras).build()
        manager.notify(ID, notification)
    }

    private fun pic(key: String) = JSONObject().put("type", 1).put("pic", key)
    private fun text(title: String, content: String? = null) = JSONObject().put("title", title).apply { content?.let { put("content", it) } }

    /** The pill's two halves: the title by the picture, the second line on the right. */
    private fun words(title: String, sub: String) = JSONObject()
        .put("imageTextInfoLeft", JSONObject().put("type", 1).put("picInfo", pic(PIC)).put("textInfo", text(title)))
        .apply { if (sub.isNotBlank()) put("imageTextInfoRight", JSONObject().put("type", 2).put("textInfo", text(sub))) }

    private fun clock(ms: Long) = (ms / 1000).coerceAtLeast(0).let { "%d:%02d".format(it / 60, it % 60) }

    fun cancel(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)

    private fun broadcast(context: Context, index: Int): PendingIntent = PendingIntent.getBroadcast(
        context, index + 1, Intent(context, IslandAction::class.java).putExtra("i", index),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun appIcon(context: Context) = context.packageManager.getApplicationIcon(context.packageName)

    private fun bitmap(drawable: Drawable): Bitmap {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    /** A green disc with a white tick: a download that is done. */
    private fun tick(): Bitmap {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(GREEN) }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = size / 9f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        canvas.drawPath(Path().apply { moveTo(size * 0.28f, size * 0.52f); lineTo(size * 0.44f, size * 0.67f); lineTo(size * 0.73f, size * 0.36f) }, paint)
        return bitmap
    }
}

/** A button (or the card) of the island, pressed: [Island] knows which. */
class IslandAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        HyperIsland.onButton?.invoke(intent.getIntExtra("i", -1))
    }
}
