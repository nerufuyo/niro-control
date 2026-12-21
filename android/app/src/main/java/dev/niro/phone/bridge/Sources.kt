// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

/** The pure part of what the island shows from the phone itself: network speed, volume, screenshots, the next meeting. */
object Sources {
    /** About 200 KB/s, in bytes: slower is browsing, not worth a card. */
    const val FAST = 200_000L
    /** How long the speed stays fast before it shows, and slow before it goes. */
    const val UP = 4000L
    const val DOWN = 6000L
    /** A meeting shows this long before it starts. */
    const val LEAD = 10 * 60_000L

    /** A speed as a status bar writes one: "350 KB/s", "1.2 MB/s" (1000 to a kilo, as Android counts sizes); cut, not rounded. */
    fun rate(b: Long): String = when {
        b < 1_000_000 -> "${b / 1000} KB/s"
        b < 100_000_000 -> "${b / 1_000_000}.${b / 100_000 % 10} MB/s"
        else -> "${b / 1_000_000} MB/s"
    }

    private fun tight(b: Long): String = when {
        b < 1_000_000 -> "${b / 1000}K"
        b < 10_000_000 -> "${b / 1_000_000}.${b / 100_000 % 10}M"
        else -> "${b / 1_000_000}M"
    }

    /** What the closed pill says, the faster way first, longest form first: beside a camera there is room for about four figures. */
    fun pill(rx: Long, tx: Long): List<String> {
        val (arrow, b) = if (tx > rx) "↑" to tx else "↓" to rx
        return listOf("$arrow ${rate(b)}", "$arrow${tight(b)}", tight(b))
    }

    /**
     * Download and upload speed from the phone's byte counters, counted every few seconds, and whether it shows: once
     * either way stays at [FAST] or more for [UP] ms, until both stay under it for [DOWN] ms.
     */
    class Speed {
        /** Bytes a second since the last count. */
        var rx = 0L; private set
        var tx = 0L; private set
        var on = false; private set
        private var last: LongArray? = null
        private var since = -1L

        fun feed(rxTotal: Long, txTotal: Long, at: Long): Boolean {
            val prev = last
            last = longArrayOf(rxTotal, txTotal, at)
            // The first count, or counters that went back (reset, or -1: none on this phone): no speed yet.
            if (prev == null || at <= prev[2] || rxTotal < prev[0] || txTotal < prev[1]) { rx = 0; tx = 0; return on }
            rx = (rxTotal - prev[0]) * 1000 / (at - prev[2])
            tx = (txTotal - prev[1]) * 1000 / (at - prev[2])
            val fast = maxOf(rx, tx) >= FAST
            if (fast == on) since = -1
            else {
                if (since < 0) since = prev[2] // it has been so since the last count
                if (at - since >= if (fast) UP else DOWN) { on = fast; since = -1 }
            }
            return on
        }
    }

    /** A volume as a share of its stream's range, 0..100. */
    fun percent(volume: Int, max: Int) = if (max <= 0) 0 else (volume.coerceIn(0, max) * 100 + max / 2) / max

    /** Whether a picture's folder (MediaStore's RELATIVE_PATH: "Pictures/Screenshots/", "DCIM/Screenshots/") is where screenshots go. */
    fun screenshot(relativePath: String?) = relativePath.orEmpty().split('/').any { it.equals("Screenshots", ignoreCase = true) }

    // A meeting app's host, after nothing that would make it part of another name, and followed by a path.
    private val MEETING = Regex("""(?<![\w.@-])(?:https?://)?(?:[\w-]+\.)*(?:meet\.google\.com|zoom\.us|teams\.microsoft\.com|teams\.live\.com)/[^\s"'<>]+""", RegexOption.IGNORE_CASE)

    /** The first Google Meet, Zoom or Teams link in [texts] (an event's place, then its notes, which may be HTML), as https. */
    fun meetingLink(vararg texts: String?): String? {
        val found = texts.firstNotNullOfOrNull { MEETING.find(it.orEmpty())?.value } ?: return null
        val link = found.replace("&amp;", "&").trimEnd('.', ',', ';', ':', ')', ']')
        return if (link.startsWith("http", ignoreCase = true)) link else "https://$link"
    }

    /** One calendar event's instance. [skip]: declined or cancelled. */
    class Event(val id: Long, val title: String, val begin: Long, val allDay: Boolean = false, val skip: Boolean = false, val link: String? = null)

    /** The next event the island may say: the first to start after [now], not all day, not declined or cancelled. */
    fun next(events: List<Event>, now: Long): Event? = events.filter { it.begin > now && !it.allDay && !it.skip }.minByOrNull { it.begin }

    /** Whether [e] starts within [LEAD] of [now]. */
    fun soon(e: Event, now: Long) = e.begin - now <= LEAD
}
