// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

/** What a charge did, from the level and the time it was plugged in to those it was unplugged at. */
object Charge {
    /** "+35% in 48 min", "+2% in 3 min", or empty when it gained nothing or the times make no sense. */
    fun gained(fromLevel: Int, toLevel: Int, ms: Long): String {
        val gain = toLevel - fromLevel
        if (gain <= 0 || ms <= 0) return ""
        val minutes = ms / 60_000
        val time = if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "${minutes.coerceAtLeast(1)} min"
        return "+$gain% in $time"
    }

    /** Whether [level] has just reached [limit] (0 is off): said once a charge, from below it. */
    /** Android's estimate of the time to a full battery, in [ms] (less than 0: none yet), as "Full in 52 min". */
    fun full(ms: Long): String {
        if (ms <= 0) return ""
        val minutes = (ms / 60_000).coerceAtLeast(1)
        return if (minutes >= 60) "Full in ${minutes / 60} h ${minutes % 60} min" else "Full in $minutes min"
    }

    fun reached(limit: Int, before: Int, level: Int) = limit > 0 && before in 0 until limit && level >= limit
}
