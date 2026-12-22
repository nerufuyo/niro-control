// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import dev.niro.phone.bridge.IslandSettings.Fullscreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FullscreenTest {
    private val min = 60_000L

    @Test fun anAppsOwnRuleWinsThenAGameThenTheGlobalOne() {
        assertEquals(Fullscreen.DOT, FullscreenApps.rule(Fullscreen.SHOW, Fullscreen.DOT, game = true))
        assertEquals(Fullscreen.URGENT, FullscreenApps.rule(Fullscreen.SHOW, null, game = true))
        assertEquals(Fullscreen.HIDE, FullscreenApps.rule(Fullscreen.HIDE, null, game = false))
    }

    @Test fun theAppInFrontIsTheLastResumedThatHasNotPaused() {
        assertEquals("b", FullscreenApps.front(listOf("a" to true, "a" to false, "b" to true)))
        // From one of its activities to another: still the same app.
        assertEquals("b", FullscreenApps.front(listOf("b" to true, "b" to false, "b" to true)))
        // Side by side, the other one pausing does not change which came last.
        assertEquals("b", FullscreenApps.front(listOf("a" to true, "b" to true, "a" to false)))
        assertNull(FullscreenApps.front(listOf("a" to true, "a" to false)))
        assertNull(FullscreenApps.front(emptyList()))
    }

    @Test fun aSessionCountsOnlyItsMeasuredStretches() {
        val s = GameSession()
        s.start("game", 0)
        s.leave(30 * min) // the screen went off
        s.start("game", 90 * min) // back an hour later: that hour is not play
        assertEquals(Played("game", 42), s.end(102 * min))
    }

    @Test fun aShortSessionIsNotSaid() {
        val s = GameSession()
        s.start("game", 0)
        assertNull(s.end(9 * min + 59_000))
        assertNull(s.end(20 * min)) // over already
    }

    @Test fun anotherGameEndsTheFirst() {
        val s = GameSession()
        s.start("one", 0)
        s.leave(12 * min)
        assertEquals(Played("one", 12), s.start("two", 13 * min))
        assertEquals(Played("two", 10), s.end(23 * min))
    }

    @Test fun startingAgainWhileItRunsChangesNothing() {
        val s = GameSession()
        s.start("game", 0)
        s.start("game", 5 * min)
        assertEquals(Played("game", 11), s.end(11 * min))
    }
}
