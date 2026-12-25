// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

/** The messages whose cards closed before they were read: they wait on the closed pill, the newest first, at most [max] of them. */
class Waiting<T>(private val max: Int, private val at: (T) -> Long) {
    private val kept = HashMap<String, T>()
    private val read = HashSet<String>()

    /** From the oldest to the newest. */
    val all get() = kept.entries.sortedBy { at(it.value) }.map { it.key to it.value }
    val newest get() = kept.values.maxByOrNull(at)
    val size get() = kept.size
    operator fun contains(key: String?) = key in kept

    fun add(key: String, message: T) {
        kept[key] = message
        if (kept.size > max) kept.remove(all.first().first)
    }

    /** The message was opened, or put away: it does not wait again when its card closes. */
    fun seen(key: String) { read += key }

    /** The cards closed: those of [messages] not [seen] wait, the others are done with. */
    fun closed(messages: List<Pair<String, T>>) {
        messages.forEach { (key, message) -> if (key !in read) add(key, message) }
        read.forEach(kept::remove); read.clear()
    }

    /** Its words changed while it waits. True when it does wait. */
    fun update(key: String, message: T) = (key in kept).also { if (it) kept[key] = message }

    /** Read, answered or taken back elsewhere. True when it waited. */
    fun remove(key: String) = kept.remove(key) != null
}
