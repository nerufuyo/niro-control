// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import dev.niro.phone.Work.Kind
import dev.niro.phone.Work.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** What the Activity page and Home show of it, and in which order. */
class WorkTest {
    private val works = listOf(
        Work("runs", Kind.AGENT, State.RUNS, "", since = 50), Work("asks", Kind.AGENT, State.ASKS, "", since = 10), Work("done", Kind.AGENT, State.DONE, "", since = 90),
        Work("meeting", Kind.MEETING, State.RECORDS, "", since = 70), Work("fine", Kind.SERVER, State.FINE, ""), Work("down", Kind.SERVER, State.DOWN, ""),
        Work("sent", Kind.FILES, State.FAILED, "", since = 95),
    )
    private fun ids(of: List<Work>) = of.map { it.id }

    @Test fun whatWaitsForThePersonComesFirstThenTheNewest() = assertEquals(listOf("asks", "down", "sent", "done", "meeting", "runs", "fine"), ids(works.ordered()))

    @Test fun aListHoldsWhatGoesOnOrWhatIsOver() {
        assertEquals("servers have a line of their own", listOf("asks", "meeting", "runs"), ids(works.part(over = false)))
        assertEquals(listOf("sent", "done"), ids(works.part(over = true)))
        assertEquals(listOf("down", "fine"), ids(works.part(over = false, kind = Kind.SERVER)))
        assertEquals(listOf("asks"), ids(works.part(over = false, waits = true)))
        assertEquals(listOf("meeting", "runs"), ids(works.part(over = false, waits = false)))
        assertEquals(emptyList<String>(), ids(works.part(over = true, kind = Kind.MEETING)))
    }

    @Test fun aDayEndsAtMidnightWhereThePhoneIs() {
        val zone = ZoneId.of("Asia/Jakarta")
        fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2027, 1, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
        val now = at(2, 0, 5)
        assertEquals(Day.TODAY, day(at(2, 0), now, zone))
        assertEquals(Day.YESTERDAY, day(at(1, 23, 59), now, zone))
        assertEquals(Day.EARLIER, day(at(1, 0) - 1, now, zone))
    }

    @Test fun onlyXiaomisPhonesAreAskedAboutTheirAutostart() {
        assertTrue(Autostart.applies("Xiaomi")); assertTrue(Autostart.applies("xiaomi"))
        assertFalse(Autostart.applies("Google")); assertFalse(Autostart.applies(""))
    }
}
