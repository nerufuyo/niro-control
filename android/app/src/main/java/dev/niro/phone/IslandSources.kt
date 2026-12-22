// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.Manifest
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Size
import dev.niro.phone.bridge.Activities
import dev.niro.phone.bridge.IslandSettings
import dev.niro.phone.bridge.IslandSettings.Feature
import dev.niro.phone.bridge.Sources
import java.util.concurrent.Executors

/**
 * What the island shows from the phone itself, each off until the person turns it on: the network's speed while it
 * is fast, the volume as it changes, a new screenshot, and the next meeting. Read on the phone and shown; nothing is
 * kept, logged or sent. Main thread only, like [Island]; the queries run on one thread of their own.
 */
internal class IslandSources(
    private val service: NotificationMirror, private val settings: IslandSettings,
    private val alert: (IslandCard) -> Unit, private val changed: () -> Unit,
) {
    companion object {
        private const val TICK_MS = 2000L
        private const val DAY_MS = 24 * 3600_000L
        val FEATURES = setOf(Feature.SPEED, Feature.VOLUME, Feature.SCREENSHOT, Feature.CALENDAR)

        /** The runtime permission [f] needs, asked when it is turned on; null for none. */
        fun permission(f: Feature) = when (f) {
            Feature.SCREENSHOT -> if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
            Feature.CALENDAR -> Manifest.permission.READ_CALENDAR
            else -> null
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var running = true

    private fun s(id: Int, vararg args: Any) = service.getString(id, *args)
    private fun granted(f: Feature) = permission(f)?.let { service.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } ?: true

    /** The words under a card's title, with "Sample" in front for the settings' preview. */
    private fun line(sample: Boolean, vararg parts: String) = (listOf(if (sample) s(R.string.isl_sample) else "") + parts).filter { it.isNotBlank() }.joinToString(" · ")

    private fun pending(intent: Intent) = PendingIntent.getActivity(service, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** A button that starts [intent] (nothing for a sample's, [intent] null), also as the activity the system's island starts. */
    private fun button(label: Int, intent: Intent?, color: Int = IslandTokens.ELEVATED) =
        IslandButton(s(label), color, open = intent?.let(::pending)) { intent?.let { runCatching { service.startActivity(it) } } }

    // MARK: Watching

    private val watching = HashSet<ContentObserver>()

    /** True when it has just started watching. Some providers refuse an observer without their permission: then it does not watch. */
    private fun observe(o: ContentObserver, uri: Uri, on: Boolean): Boolean {
        if (on == o in watching) return false
        if (!on) { service.contentResolver.unregisterContentObserver(o); watching -= o; return false }
        if (runCatching { service.contentResolver.registerContentObserver(uri, true, o) }.isFailure) return false
        watching += o
        return true
    }

    /** Starts and stops each source as the settings, the permissions and the screen say now. */
    fun watch() {
        if (!running) return
        val count = settings.on(Feature.SPEED) && service.getSystemService(PowerManager::class.java).isInteractive
        if (count != sampling) {
            sampling = count
            main.removeCallbacks(tick)
            val was = speed.on
            speed = Sources.Speed()
            if (count) tick.run() else if (was) changed()
        }
        if (observe(volumes, Settings.System.CONTENT_URI, settings.on(Feature.VOLUME))) heard = levels()
        observe(shots, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, settings.on(Feature.SCREENSHOT) && granted(Feature.SCREENSHOT))
        observe(calendar, CalendarContract.CONTENT_URI, settings.on(Feature.CALENDAR) && granted(Feature.CALENDAR))
        // Also each time the screen comes on: a timer of the main thread stands still while the phone sleeps.
        checkCalendar()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        watching.toList().forEach { observe(it, Uri.EMPTY, false) }
        io.shutdownNow()
    }

    /** What goes on now, for [Island]'s order: a meeting about to start counts down like a timer; a fast network is like a download. */
    fun items(): List<Activities.Item<IslandCard>> = listOfNotNull(
        meetingCard?.let { Activities.Item(it.key, Activities.Weight.TIMER, 0, it) },
        if (speed.on) Activities.Item("speed", Activities.Weight.PROGRESS, speedSince, speedCard(speed.rx, speed.tx)) else null,
    )

    // MARK: Network speed

    private var speed = Sources.Speed()
    private var sampling = false
    private var speedSince = 0L
    /** Every 2 s while on and the screen is on: the phone's byte counters, all apps together. */
    private val tick: Runnable = object : Runnable {
        override fun run() {
            val was = speed.on
            speed.feed(TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes(), SystemClock.elapsedRealtime())
            if (speed.on && !was) speedSince = SystemClock.uptimeMillis()
            if (speed.on || was) changed()
            main.postDelayed(this, TICK_MS)
        }
    }

    /** The faster way as the large figure, the other under it. */
    fun speedCard(rx: Long, tx: Long, sample: Boolean = false): IslandCard {
        val up = tx > rx
        val names = listOf(s(R.string.isl_download), s(R.string.isl_upload)).let { if (up) it.reversed() else it }
        return IslandCard("speed", service.getDrawable(R.drawable.ic_island_speed), names[0], line(sample, "${names[1]} ${Sources.rate(minOf(rx, tx))}"),
            app = s(R.string.feat_speed), figure = Sources.rate(maxOf(rx, tx)), pill = Sources.pill(rx, tx), accent = IslandTokens.INFO)
    }

    // MARK: Volume

    private val audio = service.getSystemService(AudioManager::class.java)
    /** Media volume, ring volume and the ringer's mode as last heard. */
    private var heard = listOf(-1, -1, -1)
    private fun levels() = listOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC), audio.getStreamVolume(AudioManager.STREAM_RING), audio.ringerMode)

    /** The system keeps each volume in its settings: a change there is a volume moved, read back from the audio service. */
    private val volumes = object : ContentObserver(main) {
        override fun onChange(self: Boolean) {
            val now = levels()
            val was = heard.also { heard = now }
            // A ringer moved to silent or vibrate mutes the ring: the ringer's own card says that.
            val stream = when {
                now[0] != was[0] -> AudioManager.STREAM_MUSIC
                now[1] != was[1] && now[2] == was[2] && now[2] == AudioManager.RINGER_MODE_NORMAL -> AudioManager.STREAM_RING
                else -> return
            }
            if (!settings.on(Feature.VOLUME)) return
            alert(volumeCard(stream == AudioManager.STREAM_RING, Sources.percent(audio.getStreamVolume(stream), audio.getStreamMaxVolume(stream))))
        }
    }

    fun volumeCard(ring: Boolean, percent: Int, sample: Boolean = false) = IslandCard("volume", service.getDrawable(R.drawable.ic_island_volume),
        s(if (ring) R.string.isl_volume_ring else R.string.isl_volume_media), line(sample), app = s(R.string.feat_volume), figure = "$percent%", percent = percent, fraction = percent / 100f,
        accent = IslandTokens.ACCENT)

    // MARK: Screenshots

    /** The last screenshot said, so its later updates in MediaStore are not said again. Touched on [io] only. */
    private var lastShot = -1L

    private val shots = object : ContentObserver(main) {
        override fun onChange(self: Boolean) {
            if (!running || !settings.on(Feature.SCREENSHOT)) return
            io.execute {
                val uri = runCatching { newestShot() }.getOrNull() ?: return@execute
                val thumb = runCatching { service.contentResolver.loadThumbnail(uri, Size(240, 240), null) }.getOrNull()
                main.post { if (running) alert(shotCard(thumb?.let { BitmapDrawable(service.resources, it) }, uri)) }
            }
        }
    }

    /** The newest picture of the last few seconds, when it is a screenshot not said yet. Published ones only (MediaStore's default). */
    private fun newestShot(): Uri? {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val args = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DATE_ADDED} >= ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("${System.currentTimeMillis() / 1000 - 15}"))
            putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED))
            putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 1)
        }
        service.contentResolver.query(images, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH), args, null)?.use { c ->
            if (!c.moveToFirst()) return null
            val id = c.getLong(0)
            if (id == lastShot || !Sources.screenshot(c.getString(1))) return null
            lastShot = id
            return ContentUris.withAppendedId(images, id)
        }
        return null
    }

    /** [uri] null: the settings' sample, whose buttons do nothing. */
    fun shotCard(thumb: Drawable?, uri: Uri?): IslandCard {
        val view = uri?.let { Intent(Intent.ACTION_VIEW).setDataAndType(it, "image/*").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val share = uri?.let {
            Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return IslandCard("screenshot", thumb ?: service.getDrawable(R.drawable.ic_island_screenshot), s(R.string.isl_screenshot), line(uri == null),
            open = view?.let(::pending), buttons = listOf(button(R.string.isl_share, share), button(R.string.isl_open, view)))
    }

    // MARK: Calendar

    /** The card of the event starting within [Sources.LEAD], made once: its button holds a PendingIntent. */
    private var meetingCard: IslandCard? = null
    private val recheck = Runnable { checkCalendar() }

    /** Any change to the calendars (a sync brings many at once): checked again a second later. */
    private val calendar = object : ContentObserver(main) {
        override fun onChange(self: Boolean) { main.removeCallbacks(recheck); main.postDelayed(recheck, 1000) }
    }

    private fun checkCalendar() {
        main.removeCallbacks(recheck)
        if (!settings.on(Feature.CALENDAR) || !granted(Feature.CALENDAR)) { if (meetingCard != null) { meetingCard = null; changed() }; return }
        io.execute {
            val now = System.currentTimeMillis()
            val next = runCatching { Sources.next(events(now), now) }.getOrNull()
            main.post { if (running) planned(next, now) }
        }
    }

    /** Shows [next] when it starts soon; then checks again when it starts, or when the next one comes within reach. */
    private fun planned(next: Sources.Event?, now: Long) {
        val soon = next?.takeIf { Sources.soon(it, now) }
        val was = meetingCard
        meetingCard = soon?.let { meetingCard(it) }
        if (meetingCard != null && meetingCard?.key != was?.key) alert(meetingCard!!) else if (was != null || soon != null) changed()
        val at = when { soon != null -> soon.begin; next != null -> next.begin - Sources.LEAD; else -> now + DAY_MS / 2 }
        main.postDelayed(recheck, (at - now).coerceAtLeast(1000))
    }

    /** The day ahead's instances in the calendars shown, read on [io]. Titles stay in memory, never in the log. */
    private fun events(now: Long): List<Sources.Event> {
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.STATUS, CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION)
        return CalendarContract.Instances.query(service.contentResolver, cols, now, now + DAY_MS)?.use { c ->
            buildList {
                while (c.moveToNext()) add(Sources.Event(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2), c.getInt(3) != 0,
                    c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED || c.getInt(5) == CalendarContract.Events.STATUS_CANCELED,
                    Sources.meetingLink(c.getString(6), c.getString(7))))
            }
        }.orEmpty()
    }

    fun meetingCard(e: Sources.Event, sample: Boolean = false): IslandCard {
        val join = e.link?.takeIf { !sample }?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val at = android.text.format.DateFormat.getTimeFormat(service).format(java.util.Date(e.begin))
        // The privacy profile shows no titles, as it shows no notification's words.
        val title = if (settings.profile.hideContent) "" else e.title
        return IslandCard("meeting:${e.id}:${e.begin}", service.getDrawable(R.drawable.ic_island_calendar), title.ifBlank { s(R.string.isl_event) },
            line(sample, s(R.string.isl_starts_at, at)), app = s(R.string.feat_calendar), from = e.begin - Sources.LEAD, until = e.begin, kind = HyperIsland.Kind.TIMER, persistent = true, accent = IslandTokens.WARNING,
            buttons = if (e.link == null) emptyList() else listOf(button(R.string.isl_join, join)))
    }
}
