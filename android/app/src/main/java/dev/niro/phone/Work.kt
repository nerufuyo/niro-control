// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import java.time.Instant
import java.time.ZoneId

/** One thing that goes on with the computer or is done, as the app's lists show it. Plain values, so they are tested without a phone. */
data class Work(
    val id: String,
    val kind: Kind,
    val state: State,
    val title: String,
    /** What is said of it: an agent's question, a server's reading, why it failed. */
    val line: String = "",
    /** When it began to be so, in ms since 1970; 0 when nobody says. */
    val since: Long = 0,
    /** How much of it is there, of 100. */
    val percent: Int? = null,
) {
    enum class Kind { AGENT, MEETING, SERVER, FILES, MUSIC }
    /** In the order they matter: each with its words, its small picture and that one's colour. */
    enum class State(val words: Int, val glyph: Int, val color: Int) {
        ASKS(R.string.is_asking, R.drawable.ph_warning, R.color.warn), DOWN(R.string.is_down, R.drawable.ph_warning, R.color.bad),
        RECORDS(R.string.meeting_recording, R.drawable.ph_record, R.color.bad), WRITES(R.string.meeting_writing, R.drawable.ph_busy, R.color.busy),
        SENDS(R.string.is_sending, R.drawable.ph_busy, R.color.busy), RUNS(R.string.is_working, R.drawable.ph_busy, R.color.busy),
        CHECK(R.string.is_close, R.drawable.ph_warning, R.color.warn), FINE(R.string.is_up, R.drawable.ph_check_circle, R.color.good),
        FAILED(R.string.is_failed, R.drawable.ph_warning, R.color.bad), CANCELLED(R.string.is_cancelled, R.drawable.ph_close, R.color.grey),
        DONE(R.string.is_done, R.drawable.ph_check_circle, R.color.good),
    }

    /** It is for the person to do something about it. */
    val waits get() = state == State.ASKS || state == State.DOWN
    val over get() = state >= State.FAILED
}

/** What waits first, then the newest. */
fun List<Work>.ordered(): List<Work> = sortedWith(compareBy({ !it.waits }, { -it.since }, { it.state }))

/**
 * What one list of the Activity page holds: what goes on, or what is [over]; of one [kind], or of all but the servers, which
 * have a line of their own there; only what [waits] for the person, or only what does not.
 */
fun List<Work>.part(over: Boolean, kind: Work.Kind? = null, waits: Boolean? = null): List<Work> = filter {
    it.over == over && (if (kind == null) it.kind != Work.Kind.SERVER else it.kind == kind) && (waits == null || it.waits == waits)
}.ordered()

enum class Day { TODAY, YESTERDAY, EARLIER }

fun day(at: Long, now: Long, zone: ZoneId): Day {
    val that = Instant.ofEpochMilli(at).atZone(zone).toLocalDate(); val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (that) { today -> Day.TODAY; today.minusDays(1) -> Day.YESTERDAY; else -> Day.EARLIER }
}
