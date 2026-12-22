// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.health.connect.AggregateRecordsRequest
import android.health.connect.AggregateRecordsResponse
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.HealthPermissions
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.StepsRecord
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.OutcomeReceiver
import android.os.PowerManager
import android.os.SystemClock
import dev.niro.phone.bridge.IslandSettings
import dev.niro.phone.bridge.IslandSettings.Feature
import dev.niro.phone.bridge.Prayer
import dev.niro.phone.bridge.Reminder
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Prayer times, water and stand-up reminders, and today's steps: each off until turned on in Island settings. All
 * of it is worked out or read on the phone and only shown on the island: the place and the steps are never sent
 * or logged. Each time is posted for when it comes, not polled; a Handler's clock stops while the phone sleeps, so
 * the plan is made again when the screen comes on, the clock or the zone changes, or a setting does.
 */
internal class IslandWellness(
    private val service: NotificationMirror,
    /** [Island]'s alert: dropped with the screen off, during a call or in full screen. */
    private val say: (IslandCard) -> Unit,
    /** Takes a said card away by its key. */
    private val drop: (String) -> Unit,
    private val changed: () -> Unit,
) {
    companion object {
        private const val LEAD = 10 * 60_000L
        private const val LATER = 15 * 60_000L
        private const val STEPS_EVERY = 15 * 60_000L
        /** Settings keys this plan depends on, by their first word. */
        private val KEYS = setOf("prayer", "water", "stand", "steps", "wake", "profile")

        /** Health Connect is in the system from Android 14; before it only its app (and its library) has it. */
        fun healthConnect(context: Context) = Build.VERSION.SDK_INT >= 34 && context.getSystemService(HealthConnectManager::class.java) != null
    }

    private val main = Handler(Looper.getMainLooper())
    /** "Later": kept when the plan is made again. */
    private val later = Handler(Looper.getMainLooper())
    private val settings = IslandSettings(service)
    private val prefs = service.getSharedPreferences("island-settings", Context.MODE_PRIVATE)
    private val wake = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) = plan() }
    // A field: the preferences hold their listeners only weakly.
    private val edited = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key?.substringBefore('-') in KEYS) plan() }

    fun start() {
        runCatching { service.registerReceiver(wake, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED) }) }
        prefs.registerOnSharedPreferenceChangeListener(edited)
        plan()
    }

    fun stop() {
        runCatching { service.unregisterReceiver(wake) }
        prefs.unregisterOnSharedPreferenceChangeListener(edited)
        main.removeCallbacksAndMessages(null)
        later.removeCallbacksAndMessages(null)
    }

    /** Everything posted again from now. */
    private fun plan() {
        val now = System.currentTimeMillis()
        prayer(now)
        remind(Feature.WATER, now)
        remind(Feature.STAND, now)
        main.removeCallbacks(readSteps)
        if (stepsOn()) main.postDelayed(readSteps, (stepsAt + STEPS_EVERY - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        changed()
    }

    /**
     * Runs [run] at [time] (wall clock) under [kind], whose next step only it posts again, from the time it was for:
     * a run a moment early is then not said twice, and two kinds due at once both come.
     */
    private fun at(kind: Feature, time: Long, run: () -> Unit) {
        main.postAtTime(run, kind, SystemClock.uptimeMillis() + (time - System.currentTimeMillis()).coerceAtLeast(0))
    }

    // MARK: Prayer times

    /** The prayer counted down to, in its last 10 minutes, and its time; the time last said, so it is said once. */
    private var countdown: Pair<Prayer.Name, Long>? = null
    private var said = 0L

    private fun prayer(after: Long) {
        main.removeCallbacksAndMessages(Feature.PRAYER)
        countdown = null
        if (!settings.on(Feature.PRAYER)) return
        val (lat, lon) = settings.prayerPlace ?: return
        val (name, at) = Prayer.next(Instant.ofEpochMilli(after), ZoneId.systemDefault(), lat, lon, settings.prayerMethod) ?: return
        val time = at.toEpochMilli()
        if (after < time - LEAD) return at(Feature.PRAYER, time - LEAD) { prayer(time - LEAD); changed() }
        countdown = name to time
        if (said != time) { said = time; card()?.let(say) }
        at(Feature.PRAYER, time) {
            say(IslandCard("prayer-now", icon(R.drawable.ic_island_prayer), name(name), s(R.string.prayer_now), app = s(R.string.feat_prayer), accent = IslandTokens.WARNING))
            prayer(time); changed()
        }
    }

    /** The countdown to the next prayer, while there is one: a thing going on, beside the others. */
    fun card(): IslandCard? = countdown?.let { (name, at) ->
        IslandCard("prayer", icon(R.drawable.ic_island_prayer), name(name), service.getString(R.string.prayer_at, clock(at)), app = s(R.string.feat_prayer), from = at - LEAD, until = at,
            kind = HyperIsland.Kind.TIMER, persistent = true, accent = IslandTokens.WARNING)
    }

    private fun name(n: Prayer.Name) = s(when (n) {
        Prayer.Name.FAJR -> R.string.prayer_fajr; Prayer.Name.DHUHR -> R.string.prayer_dhuhr; Prayer.Name.ASR -> R.string.prayer_asr
        Prayer.Name.MAGHRIB -> R.string.prayer_maghrib; Prayer.Name.ISHA -> R.string.prayer_isha
    })

    private fun clock(at: Long) = android.text.format.DateFormat.getTimeFormat(service).format(java.util.Date(at))

    // MARK: Water and standing up

    private fun remind(f: Feature, after: Long) {
        main.removeCallbacksAndMessages(f)
        if (!settings.on(f)) return
        val zone = ZoneId.systemDefault()
        val next = Reminder.next(LocalDateTime.ofInstant(Instant.ofEpochMilli(after), zone), settings.every(f), settings.wakeFrom, settings.wakeUntil) ?: return
        val time = next.atZone(zone).toInstant().toEpochMilli()
        at(f, time) { say(reminder(f)); remind(f, time) }
    }

    /** A short card with Done and Later; a [sample]'s buttons do nothing. */
    private fun reminder(f: Feature, sample: Boolean = false): IslandCard {
        val water = f == Feature.WATER
        val key = if (sample) "sample-${f.key}" else f.key
        fun button(label: Int, run: () -> Unit) = IslandButton(s(label), IslandTokens.ELEVATED) { if (!sample) run() }
        return IslandCard(key, icon(if (water) R.drawable.ic_island_water else R.drawable.ic_island_stand),
            s(if (water) R.string.water_title else R.string.stand_title), s(if (sample) R.string.sample else if (water) R.string.water_short else R.string.stand_short),
            accent = IslandTokens.INFO, buttons = listOf(
                button(R.string.reminder_done) { drop(key) },
                button(R.string.reminder_later) { drop(key); later.postDelayed({ if (settings.on(f)) say(reminder(f)) }, LATER) },
            ))
    }

    // MARK: Steps

    /** Today's steps as last read (-1: not yet), when (elapsed time), and the day the goal was said. */
    private var steps = -1L
    private var stepsAt = -STEPS_EVERY
    // shortcut: kept in memory, so a restart of the service may say a reached goal once more that day; store it if that annoys.
    private var goalSaid: LocalDate? = null

    private fun stepsOn() = healthConnect(service) && settings.on(Feature.STEPS) &&
        service.checkSelfPermission(HealthPermissions.READ_STEPS) == PackageManager.PERMISSION_GRANTED

    /** Every 15 minutes while the screen is on; it starts again when the screen does. */
    private val readSteps: Runnable = Runnable {
        if (Build.VERSION.SDK_INT < 34 || !stepsOn() || !service.getSystemService(PowerManager::class.java).isInteractive) return@Runnable
        stepsAt = SystemClock.elapsedRealtime()
        val today = LocalDate.now()
        val request = AggregateRecordsRequest.Builder<Long>(TimeInstantRangeFilter.Builder()
            .setStartTime(today.atStartOfDay(ZoneId.systemDefault()).toInstant()).setEndTime(Instant.now()).build())
            .addAggregationType(StepsRecord.STEPS_COUNT_TOTAL).build()
        service.getSystemService(HealthConnectManager::class.java).aggregate(request, service.mainExecutor,
            object : OutcomeReceiver<AggregateRecordsResponse<Long>, HealthConnectException> {
                override fun onResult(result: AggregateRecordsResponse<Long>) {
                    steps = result.get(StepsRecord.STEPS_COUNT_TOTAL) ?: 0L
                    if (steps >= settings.stepsGoal && goalSaid != today) { goalSaid = today; say(goal(steps, false)) }
                }
                // Refused (no longer allowed, or not while Niro is in the background): the last figure stays.
                override fun onError(error: HealthConnectException) = Unit
            })
        main.postDelayed(readSteps, STEPS_EVERY)
    }

    private fun goal(n: Long, sample: Boolean) = IslandCard(if (sample) "sample-steps" else "steps", icon(R.drawable.ic_island_steps),
        s(R.string.steps_goal), if (sample) s(R.string.sample) else "", app = s(R.string.feat_steps), figure = count(n), fraction = 1f,
        glyph = icon(R.drawable.ic_set_check), accent = IslandTokens.SUCCESS)

    /** Today's steps toward the goal, for the quick panel; empty while off or not read yet. */
    fun stepsLine(): String = if (!stepsOn() || steps < 0) "" else service.getString(R.string.steps_of, count(steps), count(settings.stepsGoal.toLong()))

    private fun count(n: Long) = NumberFormat.getIntegerInstance().format(n)

    // MARK: Samples

    /** Debug samples for [Island.sample]: each says it is one, and its buttons do nothing. */
    fun sample(kind: String): IslandCard? = when (kind) {
        "prayer" -> IslandCard("sample-prayer", icon(R.drawable.ic_island_prayer), name(Prayer.Name.ASR), s(R.string.sample), app = s(R.string.feat_prayer),
            from = System.currentTimeMillis() - LEAD / 3, until = System.currentTimeMillis() + LEAD * 2 / 3, kind = HyperIsland.Kind.TIMER, accent = IslandTokens.WARNING)
        "water" -> reminder(Feature.WATER, sample = true)
        "stand" -> reminder(Feature.STAND, sample = true)
        "steps" -> goal(settings.stepsGoal.toLong(), sample = true)
        else -> null
    }

    private fun s(id: Int) = service.getString(id)
    private fun icon(id: Int) = service.getDrawable(id)
}
