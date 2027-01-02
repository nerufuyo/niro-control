// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.app.AppOpsManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * One after the other: a launcher puts each icon where the last one ended, so the next is asked for only when this one is
 * answered. An answer that comes late still counts.
 */
class InARow(wanted: List<String>) {
    val all = wanted.distinct()
    val done = LinkedHashSet<String>()
    val failed = LinkedHashSet<String>()
    /** Asked for, and not answered yet; null when it is over. */
    var now = all.firstOrNull()
        private set
    /** Not done: without an answer, or not tried. */
    val rest get() = all - done

    fun answered(id: String) {
        if (id !in all) return
        failed -= id; done += id
        if (id == now) next()
    }

    /** No answer for [now]. When nothing was answered before it, nothing would be after it either. */
    fun silent() { failed += now ?: return; if (done.isEmpty()) stop() else next() }
    fun stop() { now = null }
    private fun next() { now = all.firstOrNull { it !in done && it !in failed } }
}

/**
 * All the icons on the home screen in one go, and all of them off it again, for Xiaomi's own launchers: they take no icon
 * pack, but add a shortcut without a question. Counted is only what Android says is there.
 */
class AllIconsActivity : IconScreen() {
    /** The apps whose icon is not on the home screen yet, and how many are; null until the phone was looked at. */
    private var free: List<Place>? = null
    private var has = 0
    /** Of those, the ones the person does not want. */
    private val skipped = HashSet<String>()
    /** What is being added, or taken [away], and what came of it; null while the person chooses. */
    private var row: InARow? = null
    private var away = false

    private val result by lazy { words("", Ui.HEAD, weight = 700).heading().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE } }
    private val how by lazy { words("", color = R.color.grey).apply { setLineSpacing(0f, 1.08f); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE } }
    private val more by lazy { card().apply { background = box(R.color.card, 16, R.color.edge) } }
    private val chosen by lazy { words("", Ui.NAME, weight = 700) }
    private val pick by lazy { words("", 14f, R.color.link, 700).apply { gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48); taps(null, 8) { if (skipped.isEmpty()) skipped += free.orEmpty().map { it.id!! } else skipped.clear(); show() } } }
    private val choice by lazy { (if (large) column() else line()).apply { addView(chosen, if (large) wide() else rest()); addView(pick) } }
    private val doing by lazy { words("", weight = 600).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END } }
    private val far by lazy { words("", color = R.color.grey) }
    private val bar by lazy { progress() }
    private val busy by lazy {
        column().apply {
            pad(2, 6, 8)
            addView((if (large) column() else line()).apply { addView(doing, if (large) wide() else rest().apply { marginEnd = dp(Ui.GAP) }); addView(far) })
            addView(bar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(8) })
        }
    }
    private val go by lazy { button("", main = true) { go() } }
    private val empty by lazy { Empty() }
    private val list by lazy { list() }

    /** The phone turned, or became dark, in the middle of it. */
    private class Kept(val row: InARow?, val away: Boolean, val places: List<Place>, val asked: String?)
    override fun onRetainNonConfigurationInstance(): Any = Kept(row, away, places, asked)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getStringArrayList(SKIPPED)?.let(skipped::addAll)
        (lastNonConfigurationInstance as? Kept)?.let { row = it.row; away = it.away; places = it.places; asked = it.asked }
        val head = column().apply {
            pad(Ui.EDGE - side, 0, 6)
            addView(result, wide(4)); addView(how, wide(4)); addView(more, wide(14)); addView(choice, wide(10))
        }
        list.addHeaderView(head, null, false)
        list.adapter = grid
        setContentView(frame(top(s(R.string.all_title)), capped(FrameLayout(this).apply { addView(list); addView(empty) }),
            capped(column().apply { pad(Ui.EDGE, 6); addView(busy); addView(keys(go)) })))
        show()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putStringArrayList(SKIPPED, ArrayList(skipped)) }

    /** An app or an icon may have come or gone since; while icons are added the launcher is in front for a moment with each. */
    override fun onResume() {
        super.onResume()
        if (row == null) look()
    }

    private fun look() = work.execute {
        val apps = NoirIcons.look(applicationContext).filter { it.icon != null }.map { Place(it.label, it.icon!!.drawable, it) }
        val there = there()
        runOnUiThread { if (row == null) { free = apps.filter { it.id !in there }; has = there.size; places = free!!; show() } }
    }

    // MARK: One after the other

    private val main = Handler(Looper.getMainLooper())
    private var seen = false
    private var asked: String? = null
    private var waited = 0

    /** What came of it was there to read before the page was left: back from the home screen it starts afresh. */
    private var read = false
    override fun onRestart() { super.onRestart(); if (read) row = null }
    override fun onStart() { super.onStart(); seen = true; next() }
    override fun onStop() { read = row?.now == null; seen = false; main.removeCallbacks(turn); super.onStop() }

    private fun start(these: List<Place>, away: Boolean) {
        if (these.isEmpty()) return
        this.away = away; places = these; row = InARow(these.map { it.id!! }); asked = null
        show(); up(); next()
    }

    /** Goes on while the page is in sight: nobody wants icons to come while they do something else. */
    private fun next(after: Long = 0) { main.removeCallbacks(turn); if (seen && row?.now != null) main.postDelayed(turn, after) }

    private val turn = Runnable {
        val row = row ?: return@Runnable
        val id = row.now ?: return@Runnable
        when {
            id != asked -> { asked = id; waited = 0; val place = places.first { it.id == id }; work.execute { runCatching { ask(place) } } }
            (id in there()) != away -> row.answered(id)
            hasWindowFocus() && ++waited >= PATIENCE -> row.silent() // a question of the phone takes as long as it takes
        }
        went(row, id)
    }

    private fun ask(place: Place) {
        if (away) sendBroadcast(Intent("com.miui.home.launcher.action.UNINSTALL_SHORTCUT").setPackage(home()?.packageName).putExtra("shortcut_id", place.id))
        else pin(place)
    }

    override fun added(id: String) { val row = row ?: return; if (away) return; val was = row.now; row.answered(id); went(row, was) }

    private fun went(row: InARow, was: String?) {
        if (row.now == was && was != null) return next(TICK)
        // The launcher did not even answer for the first: it may not take any from Niro.
        if (row.now == null && row.done.isEmpty() && row.failed.isNotEmpty() && !away) { this.row = null; look(); permit(R.string.icons_silent) }
        show()
        if (row.now == null) up() else next()
    }

    /** After the next layout: the list keeps its place when its height changes, and that comes with the progress below it. */
    private fun up() { list.post { list.setSelection(0) } }

    // MARK: What is seen

    private fun show() {
        val row = row; val free = free
        val works = row?.now != null
        val wanted = free.orEmpty().count { it.id !in skipped }
        fun View.seen(on: Boolean) { visibility = if (on) View.VISIBLE else View.GONE }
        list.keepScreenOn = works

        result.say(when {
            works -> ""
            row != null -> s(if (away) R.string.all_removed else R.string.all_added, row.done.size, row.all.size)
            free?.isEmpty() == true && has > 0 -> s(R.string.all_every)
            else -> ""
        })
        how.say(when {
            works -> s(R.string.all_stay)
            row != null -> listOfNotNull(
                row.failed.size.takeIf { it > 0 }?.let { s(R.string.all_silent, it) },
                (row.rest.size - row.failed.size).takeIf { it > 0 }?.let { s(R.string.all_left, it) },
                if (away && row.failed.isNotEmpty()) s(R.string.away_by_hand) else if (!away && row.rest.isEmpty()) s(R.string.all_last) else null,
            ).joinToString(" ")
            wanted + skipped.size > 0 -> listOfNotNull(s(R.string.all_how), if (has > 0) s(R.string.all_there, has) else null).joinToString(" ")
            else -> ""
        })
        for (words in listOf(result, how)) words.seen(words.text.isNotEmpty())

        more.seen(!works)
        if (!works) more.apply {
            val now = there().size
            removeAllViews()
            add(nav(s(R.string.old_title), sub = s(R.string.old_sub), glyph = R.drawable.ph_house) { old() })
            if (now > 0) add(nav(s(R.string.away_title), "$now", glyph = R.drawable.ph_close) { takeAway() })
        }
        choice.seen(row == null && !free.isNullOrEmpty())
        chosen.say(s(R.string.all_chosen, wanted))
        pick.say(s(if (skipped.isEmpty()) R.string.all_clear else R.string.all_choose))

        busy.seen(works)
        if (works) {
            val gone = row!!.done.size + row.failed.size
            doing.say(s(if (away) R.string.all_removing else R.string.all_adding, places.first { it.id == row.now }.label))
            far.say(s(R.string.all_of, gone + 1, row.all.size))
            bar.setProgress(gone * 100 / row.all.size, Ui.moves)
            val at = list.headerViewsCount + gone / columns // its line of the grid, and the next one
            if (gone > 0) { if (Ui.moves) list.smoothScrollToPosition(at + 1, at) else list.setSelection(at) }
        }
        go.main(!works)
        go.say(when {
            works -> s(R.string.all_stop)
            row == null -> many(R.plurals.all_add, wanted)
            row.rest.isNotEmpty() -> s(if (away) R.string.all_remove_more else R.string.all_add_more, row.rest.size)
            else -> s(R.string.all_see)
        })
        go.isEnabled = row != null || wanted > 0
        go.alpha = if (go.isEnabled) 1f else 0.5f
        go.seen(row != null || !free.isNullOrEmpty())

        when {
            row != null || !free.isNullOrEmpty() || has > 0 -> { empty.seen(false); list.seen(true) }
            free == null -> { list.seen(false); empty.say(s(R.string.icons_looking), mood = Drop.Mood.LOOKING) }
            else -> { list.seen(false); empty.say(s(R.string.all_nothing)) }
        }
        grid.notifyDataSetChanged()
    }

    /** Bright: on the home screen, or chosen for it. */
    override fun dress(cell: Cell, place: Place) {
        val row = row; val id = place.id!!
        val done = row != null && id in row.done; val failed = row != null && id in row.failed
        val bright = if (row == null) id !in skipped else done != away
        val now = listOf(id, row == null, done, failed, bright)
        if (cell.dressed == now) return // the rest of the screen stays as it is while one icon after the other comes
        cell.dressed = now
        val alpha = if (bright) 1f else 0.38f
        if (cell.key == place.drawable && Ui.moves) cell.picture.animate().alpha(alpha).setDuration(220) else { cell.picture.animate().cancel(); cell.picture.alpha = alpha }
        cell.mark.apply {
            visibility = if (row == null || done || failed) View.VISIBLE else View.GONE
            background = box(R.color.page, 12, if (row == null && !bright) R.color.grey else 0)
            val (picture, color) = when {
                done -> R.drawable.ph_check_circle to R.color.good
                failed -> R.drawable.ph_warning to R.color.bad
                bright -> R.drawable.ph_check_circle to R.color.accent
                else -> 0 to R.color.grey
            }
            setImageResource(picture); setColorFilter(getColor(color))
        }
        cell.view.taps(listOfNotNull(place.label, if (done) s(R.string.is_done) else if (failed) s(R.string.is_failed) else null).joinToString(". "), 16) {
            if (!skipped.remove(id)) skipped += id
            show()
        }
        cell.view.isClickable = row == null
        cell.view.accessibilityDelegate = if (row != null) null else object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = CheckBox::class.java.name; info.isCheckable = true; info.isChecked = id !in skipped
            }
        }
    }

    // MARK: What is pressed

    private fun go() {
        val row = row
        when {
            row == null && !told -> tell()
            row == null -> if (allowed() == false && !opened) permit(R.string.all_permit_how) else start(free.orEmpty().filter { it.id !in skipped }, away = false)
            row.now != null -> { row.stop(); went(row, null) }
            row.rest.isNotEmpty() -> start(places.filter { it.id in row.rest }, away)
            else -> startActivity(homes.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Said before the first icon, once a visit and on every phone: which of its two ways the home screen is in, no app can read. */
    private var told = false
    private fun tell() = over(s(R.string.twice_title), s(R.string.twice_how)) { dialog ->
        val settings = settings()
        addView(keys(settings?.let { page -> button(s(R.string.use_open), main = true) { told = true; dialog.dismiss(); start(page) } },
            button(s(R.string.twice_go), main = settings == null) { told = true; dialog.dismiss(); go() }), inset(Ui.EDGE))
    }
    private fun settings() = listOf("com.miui.home.Setting", "com.mi.android.globallauncher.Setting").map(::Intent).firstOrNull(::opens)

    /** Xiaomi's switch "Home screen shortcuts" for Niro, which Android has no name for; null where it can't be read. */
    @android.annotation.SuppressLint("DiscouragedPrivateApi")
    private fun allowed() = runCatching {
        AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.java, Int::class.java, String::class.java)
            .invoke(getSystemService(AppOpsManager::class.java), 10017, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrNull()

    /** Its page was opened from here. From then on the launcher's answer counts: a phone may give that switch another number. */
    private var opened = false
    private fun permit(how: Int) { ask(s(R.string.all_permit), s(how), s(R.string.step_open)) { opened = true; permissions() } }

    private fun old() = over(s(R.string.old_title), s(R.string.old_how)) { dialog ->
        val settings = settings() ?: return@over
        addView(keys(button(s(R.string.old_open), main = true) { dialog.dismiss(); start(settings) }), inset(Ui.EDGE))
    }

    private fun takeAway() = ask(s(R.string.away_title), s(R.string.away_how), s(R.string.away_yes)) {
        val known = NoirIcons.apps.orEmpty().map { Place(it.label, it.icon?.drawable, it) }.associateBy { it.id }
        start(there().map { known[it] ?: Place(it.substringAfter(':').substringBefore('/'), null, null, it) }.sortedBy { it.label.lowercase() }, away = true)
    }

    private companion object {
        const val SKIPPED = "skipped"
        const val TICK = 250L
        /** Ticks without an answer: 5 seconds, as a slow phone needs its time. */
        const val PATIENCE = 20
    }
}
