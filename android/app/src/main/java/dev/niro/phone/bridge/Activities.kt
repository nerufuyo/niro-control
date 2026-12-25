// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

/** Which of the things going on the island shows first, and which beside it. */
object Activities {
    /** The higher, the more it matters. An alert is not here: it shows over all of them, and they come back after it. */
    enum class Weight(val value: Int) { CALL(95), NAVIGATION(70), TIMER(65), POMODORO(60), DELIVERY(60), MUSIC(55), PROGRESS(50), TORCH(45), MESSAGE(40) }

    class Item<T>(val key: String, val weight: Weight, val at: Long, val card: T)

    /** [items] as the island takes them: the one the person swiped to ([chosen]) while it lasts, then by weight, the newest of a kind first. */
    fun <T> order(items: List<Item<T>>, chosen: String?): List<Item<T>> =
        items.sortedWith(compareBy<Item<T>>({ it.key != chosen || it.weight == Weight.CALL }, { -it.weight.value }, { -it.at }))
            .sortedBy { it.weight != Weight.CALL } // a call is never swiped behind

    /** The key [step] places after the first of [ordered], going round; null when there is nothing else. */
    fun <T> next(ordered: List<Item<T>>, step: Int): String? =
        if (ordered.size < 2) null else ordered.sortedWith(compareBy({ -it.weight.value }, { -it.at })).let { ring ->
            ring[Math.floorMod(ring.indexOfFirst { it.key == ordered[0].key } + step, ring.size)].key
        }
}
