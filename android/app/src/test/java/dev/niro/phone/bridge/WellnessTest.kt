// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import dev.niro.phone.bridge.Prayer.Method
import dev.niro.phone.bridge.Prayer.Name
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class WellnessTest {
    private val zone = ZoneId.of("Asia/Makassar")
    // Fort Rotterdam, Makassar: a public landmark.
    private val lat = -5.1336
    private val lon = 119.4053

    private fun local(date: LocalDate, method: Method = Method.KEMENAG) =
        Prayer.day(date, lat, lon, method).associate { (name, at) -> name to at.atZone(zone).toLocalTime() }

    private fun near(expected: String, actual: LocalTime?) {
        val off = Duration.between(LocalTime.parse(expected), actual!!).toMinutes()
        assertTrue("$actual is not within 2 minutes of $expected", off in -2..2)
    }

    /** Kemenag's (Bimas Islam) schedule for KOTA MAKASSAR, as served by its mirror https://api.myquran.com/v2/sholat/jadwal/2622/2024/06/21 and .../2024/12/21. */
    @Test fun kemenagTimesForMakassar() {
        val june = local(LocalDate.of(2024, 6, 21))
        listOf(Name.FAJR to "04:48", Name.DHUHR to "12:08", Name.ASR to "15:29", Name.MAGHRIB to "18:02", Name.ISHA to "19:16").forEach { (n, t) -> near(t, june[n]) }
        val december = local(LocalDate.of(2024, 12, 21))
        listOf(Name.FAJR to "04:25", Name.DHUHR to "12:04", Name.ASR to "15:30", Name.MAGHRIB to "18:16", Name.ISHA to "19:32").forEach { (n, t) -> near(t, december[n]) }
    }

    @Test fun ummAlQuraIshaIsNinetyMinutesAfterMaghrib() {
        val day = local(LocalDate.of(2024, 6, 21), Method.UMM_AL_QURA)
        assertEquals(90, Duration.between(day[Name.MAGHRIB], day[Name.ISHA]).toMinutes())
    }

    @Test fun afterIshaTheNextIsTomorrowsFajr() {
        val late = LocalDateTime.of(2024, 6, 21, 23, 0).atZone(zone).toInstant()
        val (name, at) = Prayer.next(late, zone, lat, lon, Method.KEMENAG)!!
        assertEquals(Name.FAJR, name)
        assertEquals(LocalDate.of(2024, 6, 22), at.atZone(zone).toLocalDate())
    }

    @Test fun noFajrWhereTheSunNeverGoesThatLow() {
        // Tromsø at midsummer: the sun stays above 20° below the horizon all night.
        assertTrue(Prayer.day(LocalDate.of(2024, 6, 21), 69.65, 18.96, Method.KEMENAG).none { it.first == Name.FAJR })
    }

    @Test fun remindersKeepToTheHourGridAndTheWakingHours() {
        val at = { h: Int, m: Int -> LocalDateTime.of(2024, 6, 21, h, m) }
        assertEquals(at(9, 0), Reminder.next(at(7, 30), 1, 8, 22))
        assertEquals(at(12, 0), Reminder.next(at(10, 0), 2, 8, 22)) // 10:00 is now, not after it
        assertEquals(at(9, 0).plusDays(1), Reminder.next(at(22, 0), 1, 8, 22))
        assertNull(Reminder.next(at(9, 0), 2, 21, 22))
    }
}
