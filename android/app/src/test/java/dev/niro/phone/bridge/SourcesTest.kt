// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesTest {
    @Test fun speedsReadAsAStatusBarWritesThem() {
        assertEquals("0 KB/s", Sources.rate(0))
        assertEquals("350 KB/s", Sources.rate(350_999))
        assertEquals("1.2 MB/s", Sources.rate(1_234_567))
        assertEquals("99.9 MB/s", Sources.rate(99_999_999))
        assertEquals("150 MB/s", Sources.rate(150_000_000))
        assertEquals(listOf("↓ 1.2 MB/s", "↓1.2M", "1.2M"), Sources.pill(1_234_567, 40_000))
        assertEquals(listOf("↑ 350 KB/s", "↑350K", "350K"), Sources.pill(10_000, 350_000))
    }

    /** Counts every 2 s, as the island does: [perSecond] bytes a second for each count after the first. */
    private fun Sources.Speed.run(vararg perSecond: Long): List<Boolean> {
        var total = 0L
        feed(0, 0, 0)
        return perSecond.mapIndexed { i, b -> total += b * 2; feed(total, 0, (i + 1) * 2000L) }
    }

    @Test fun speedShowsOnlyWhenItStaysFastAndGoesWhenItStaysSlow() {
        assertEquals(listOf(false, true, true), Sources.Speed().run(300_000, 300_000, 300_000))
        assertEquals(listOf(false, false, false), Sources.Speed().run(300_000, 10_000, 300_000)) // a spike is not a download
        assertEquals(listOf(false, true, true, true, false), Sources.Speed().run(300_000, 300_000, 0, 0, 0))
        val speed = Sources.Speed()
        speed.run(300_000)
        assertEquals(300_000, speed.rx)
        assertFalse(speed.feed(-1, -1, 6000)) // no counters on this phone: no speed, no card
        assertEquals(0, speed.rx)
    }

    @Test fun volumeIsAShareOfItsRange() {
        assertEquals(47, Sources.percent(7, 15))
        assertEquals(100, Sources.percent(20, 15))
        assertEquals(0, Sources.percent(3, 0))
    }

    @Test fun screenshotsAreToldByTheirFolder() {
        assertTrue(Sources.screenshot("Pictures/Screenshots/"))
        assertTrue(Sources.screenshot("DCIM/Screenshots/"))
        assertFalse(Sources.screenshot("DCIM/Camera/"))
        assertFalse(Sources.screenshot("Pictures/MyScreenshotsApp/"))
        assertFalse(Sources.screenshot(null))
    }

    @Test fun meetingLinksAreFoundAndOthersAreNot() {
        assertEquals("https://meet.google.com/abc-defg-hij", Sources.meetingLink("Room 4", "Join: meet.google.com/abc-defg-hij."))
        assertEquals("https://us02web.zoom.us/j/123?pwd=x&y=1", Sources.meetingLink(null, "<a href=\"https://us02web.zoom.us/j/123?pwd=x&amp;y=1\">Zoom</a>"))
        assertEquals("https://teams.microsoft.com/l/meetup-join/19%3a1", Sources.meetingLink("(https://teams.microsoft.com/l/meetup-join/19%3a1)"))
        assertNull(Sources.meetingLink("https://notzoom.us/j/1", "https://meet.google.com.example.com/x", "meet.google.com", "https://example.com/zoom"))
    }

    @Test fun theNextEventIsTheFirstToStartThatIsNotAllDayOrDeclined() {
        val now = 1_000_000L
        val events = listOf(
            Sources.Event(1, "Started", now - 60_000),
            Sources.Event(2, "Holiday", now + 1000, allDay = true),
            Sources.Event(3, "Declined", now + 2000, skip = true),
            Sources.Event(4, "Later", now + 3_600_000),
            Sources.Event(5, "Next", now + 9 * 60_000),
        )
        val next = Sources.next(events, now)!!
        assertEquals(5L, next.id)
        assertTrue(Sources.soon(next, now))
        assertFalse(Sources.soon(events[3], now))
        assertNull(Sources.next(events.take(3), now))
    }
}
