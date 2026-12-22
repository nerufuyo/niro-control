// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * Prayer times from the sun's place, worked out on the phone: no network, the place never leaves it. The usual
 * method (as praytimes.org): the sun's declination and the equation of time for the day, then the hour angle at
 * which the sun stands at each prayer's angle below the horizon, or casts the shadow of Asr.
 */
object Prayer {
    enum class Name { FAJR, DHUHR, ASR, MAGHRIB, ISHA }

    /**
     * Fajr and Isha angles below the horizon (or Isha [ishaAfter] minutes after Maghrib), and minutes added to each
     * of [Name] before rounding up to the minute. Asr is the shadow as long as the thing (factor 1) in all three.
     */
    enum class Method(val fajr: Double, val isha: Double, val ishaAfter: Int = 0, val extra: IntArray = IntArray(5)) {
        // Kemenag: 2 minutes of ihtiyat; Dhuhr and Maghrib one more (the sun's disk past the meridian, the horizon's
        // dip), which is what its published tables come to.
        KEMENAG(20.0, 18.0, extra = intArrayOf(2, 3, 2, 3, 2)),
        MWL(18.0, 17.0),
        // shortcut: Umm al-Qura's Isha is 120 minutes after Maghrib in Ramadan; 90 all year here, until a Hijri calendar is needed.
        UMM_AL_QURA(18.5, 0.0, ishaAfter = 90),
    }

    /** The five prayers of the place's [date] at [lat], [lon], rounded up to the minute; one the sun never reaches (far north or south) is left out. */
    fun day(date: LocalDate, lat: Double, lon: Double, method: Method): List<Pair<Name, Instant>> {
        val jd = julian(date) - lon / (15 * 24)
        fun sun(t: Double): Pair<Double, Double> { // declination (degrees), equation of time (hours), at day fraction t
            val d = jd + t - 2451545.0
            val g = rad(357.529 + 0.98560028 * d)
            val q = 280.459 + 0.98564736 * d
            val l = rad(q + 1.915 * sin(g) + 0.020 * sin(2 * g))
            val e = rad(23.439 - 0.00000036 * d)
            val ra = deg(atan2(cos(e) * sin(l), cos(l))) / 15
            val eqt = q / 15 - ra
            return deg(asin(sin(e) * sin(l))) to eqt - 24 * floor((eqt + 12) / 24)
        }
        fun noon(t: Double) = 12 - sun(t).second
        fun below(angle: Double, t: Double, before: Boolean): Double {
            val decl = rad(sun(t).first)
            val h = deg(acos((-sin(rad(angle)) - sin(decl) * sin(rad(lat))) / (cos(decl) * cos(rad(lat))))) / 15
            return noon(t) + if (before) -h else h
        }
        val asrDecl = sun(13 / 24.0).first
        val asr = below(-deg(atan(1 / (1 + tan(rad(abs(lat - asrDecl)))))), 13 / 24.0, false)
        val maghrib = below(0.833, 18 / 24.0, false)
        val hours = doubleArrayOf(below(method.fajr, 5 / 24.0, true), noon(0.5), asr, maghrib,
            if (method.ishaAfter > 0) maghrib + method.ishaAfter / 60.0 else below(method.isha, 18 / 24.0, false))
        val midnight = date.atStartOfDay().toInstant(ZoneOffset.UTC).epochSecond
        // Each in hours of the place's mean solar time, so UTC is that less the longitude's hours. NaN: the sun does not get there.
        return Name.entries.mapIndexedNotNull { i, name ->
            hours[i].takeUnless { it.isNaN() }?.let { name to Instant.ofEpochSecond(midnight + 60 * ceil((it - lon / 15) * 60 + method.extra[i]).toLong()) }
        }
    }

    /** The first prayer after [now], today's or tomorrow's. */
    fun next(now: Instant, zone: ZoneId, lat: Double, lon: Double, method: Method): Pair<Name, Instant>? {
        val today = now.atZone(zone).toLocalDate()
        return (day(today, lat, lon, method) + day(today.plusDays(1), lat, lon, method)).firstOrNull { it.second > now }
    }

    private fun julian(date: LocalDate): Double {
        var y = date.year; var m = date.monthValue
        if (m <= 2) { y -= 1; m += 12 }
        val a = y / 100
        return floor(365.25 * (y + 4716)) + floor(30.6001 * (m + 1)) + date.dayOfMonth + 2 - a + a / 4 - 1524.5
    }

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
}

/** A reminder every few hours, on the hour, within the waking hours. */
object Reminder {
    /** The first time after [now] at [from] + k × [every] hours (k ≥ 1) up to [until]; null when no such hour fits in a day. */
    fun next(now: LocalDateTime, every: Int, from: Int, until: Int): LocalDateTime? {
        if (every < 1 || from + every > until || until > 23) return null
        val today = now.toLocalDate()
        return listOf(today, today.plusDays(1)).flatMap { day -> (from + every..until step every).map { day.atTime(it, 0) } }.first { it > now }
    }
}
