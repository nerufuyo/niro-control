// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import dev.niro.phone.bridge.IslandSettings.Fullscreen

/** Which full-screen rule holds for the app in front, and which app that is. */
object FullscreenApps {
    /** The app's own rule; else a game's default (calls and alarms only); else the rule for all apps. */
    fun rule(global: Fullscreen, own: Fullscreen?, game: Boolean): Fullscreen = own ?: if (game) Fullscreen.URGENT else global

    /**
     * The app whose activity was resumed last and has not paused since, from the system's record in time order
     * (package, true for resumed, false for paused); null when none is.
     */
    fun front(events: List<Pair<String, Boolean>>): String? {
        var front: String? = null
        for ((pkg, resumed) in events) if (resumed) front = pkg else if (pkg == front) front = null
        return front
    }
}

/** A session that ended: the game and the whole minutes it was played. */
data class Played(val pkg: String, val minutes: Int)

/**
 * One game's time in front and full screen, with the screen on: only the stretches measured add up. Leaving and
 * coming back counts as one session until the caller ends it ([end]), or another game starts.
 */
class GameSession {
    companion object {
        /** Out of full screen this long (the screen on), the session is over. */
        const val GAP_MS = 15_000L
        /** Shorter sessions are not said. */
        const val MIN_MINUTES = 10
    }

    private var pkg: String? = null
    private var total = 0L
    /** When the stretch going now began; -1 while none goes. */
    private var from = -1L

    /** [game] is full screen in front at [now]: a stretch begins. The session this ends (another game's), if worth saying. */
    fun start(game: String, now: Long): Played? {
        if (game == pkg) { if (from < 0) from = now; return null }
        val ended = end(now)
        pkg = game; total = 0; from = now
        return ended
    }

    /** Full screen went, or the screen went off: the stretch ends at [now]. */
    fun leave(now: Long) {
        if (from >= 0) { total += now - from; from = -1 }
    }

    /** The session is over: what it played, when it was at least [MIN_MINUTES]. */
    fun end(now: Long): Played? {
        leave(now)
        val game = pkg ?: return null
        val minutes = (total / 60_000).toInt()
        pkg = null; total = 0
        return if (minutes >= MIN_MINUTES) Played(game, minutes) else null
    }
}
