// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.niro.phone.direct.DirectAgents
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.PendingPairing

/**
 * Home: how the computer is, what Niro has, then what waits for the person, what the phone still has to allow, what goes on
 * now, and the icons. All of it is so at this moment; a part with nothing to say is not there.
 */
class MainActivity : PcScreen() {
    private lateinit var page: ScrollView
    private lateinit var title: TextView
    private lateinit var said: TextView
    private lateinit var niro: Drop
    private val pc by lazy { Part() }
    private val tiles by lazy { Part() }
    private val asks by lazy { Part() }
    private val todo by lazy { Part() }
    private val now by lazy { Part() }
    private val icons by lazy { Part() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        under(window, white = true)
        title = text(25f, weight = 800).heading()
        said = text(14f, weight = 600)
        niro = Drop(this, if (large || narrow) 84 else 108)
        val head = column().apply {
            clipChildren = false; clipToPadding = false
            addView(line().apply {
                setPadding(dp(18), 0, dp(if (narrow) Ui.EDGE else 26), 0); gravity = Gravity.TOP
                addView(column().apply { addView(words(s(R.string.hello), 15f, weight = 600)); addView(title, wide(2)); addView(said, wide(4)) }, rest().apply { topMargin = dp(2) })
                addView(niro)
            }, wide())
            addView(pc, inset(Ui.GAP))
        }
        // Red at the top, the page's own colour where the computer's card lies over its end. Larger words make it all higher, not the red they would lie on.
        val red = 1 / resources.configuration.fontScale.coerceAtLeast(1f)
        val hill = capped(head).apply {
            background = LayerDrawable(arrayOf(GradientDrawable().apply {
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setColors(listOf(R.color.head_1, R.color.head_2, R.color.head_3, R.color.head_4, R.color.page).map(::getColor).toIntArray(), floatArrayOf(0f, 0.32f * red, 0.58f * red, 0.84f * red, 1f))
            })).apply { setLayerInsetBottom(0, dp(20)) }
        }
        asks.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        page = scroll(column().apply {
            clipChildren = false; setPadding(0, 0, 0, dp(28))
            addView(hill, wide())
            addView(capped(column().apply { addView(tiles, wide(15)); addView(asks, inset(10)); addView(todo, wide(Ui.GAP)); addView(now, wide(9)); addView(icons, wide(9)) }), wide())
        })
        val find = line().apply {
            addView(line().apply {
                background = within(box(R.color.card, 21), 3); setPadding(dp(14), 0, dp(14), 0); minimumHeight = dp(48)
                addView(glyph(R.drawable.ph_search), square(20))
                addView(words(s(R.string.find_icon), 15f, R.color.grey).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, rest().apply { marginStart = dp(Ui.GAP) })
                taps(s(R.string.icons_search), 21, 3) { startActivity(Intent(context, IconsActivity::class.java).putExtra(IconsActivity.FIND, true)) }
            }, rest().apply { marginEnd = dp(9) })
            addView(glyph(R.drawable.ph_user, R.color.accent).apply {
                background = within(box(R.color.card, 21), 3, 3); pad(12, 12)
                taps(s(R.string.account), 24) { startActivity(Intent(context, AccountActivity::class.java)) }
            }, square(48))
        }
        val over = capped(find).apply { background = ColorDrawable(getColor(R.color.head_1)).apply { alpha = 0 } }
        // Solid before the greeting gets to it: nothing is read through it.
        page.setOnScrollChangeListener { _, _, y, _, _ -> over.background.alpha = (y * 255 / dp(16)).coerceIn(0, 255) }
        setContentView(frame(null, FrameLayout(this).apply { addView(page); addView(over, FrameLayout.LayoutParams(-1, -2)) }, tab = Tab.HOME) { clock ->
            find.setPadding(dp(Ui.EDGE), clock + dp(3), dp(Ui.EDGE - 3), dp(3)); head.setPadding(0, clock + dp(68), 0, 0)
        })
        // Android 13 and later hide Niro's own notifications (the link's, Xiaomi's island) until this is allowed.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        if (savedInstanceState == null) lead(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); lead(intent) }

    /** On to what a notification is about. */
    private fun lead(intent: Intent) { if (intent.getBooleanExtra(WORK, false)) open(Tab.WORK) }

    override fun onResume() {
        super.onResume()
        Thread { runCatching { NoirIcons.look(applicationContext) } }.start()
    }

    override fun again() = page.smoothScrollTo(0, 0)

    override fun render() {
        val pcs = pcs(); val here = pcs.any { it.connected }
        // A pairing link opened while a computer is connected waits behind it: what is connected comes first.
        val pairing = PendingPairing.current?.takeUnless { here || it.expired }?.name
        val works = works().ordered()
        val down = works.count { it.state == Work.State.DOWN }

        title.say(s(if (pairing != null) R.string.home_pairing else if (pcs.isEmpty()) R.string.home_pair else if (here) R.string.home_on else R.string.home_away))
        said.say(if (pairing != null) s(R.string.home_pairing_how) else if (pcs.isEmpty()) s(R.string.home_pair_how) else if (here) sum(works) else joins())
        niro.mood = if (pairing != null) Drop.Mood.LOOKING else if (pcs.isEmpty()) Drop.Mood.CALM else if (!here) Drop.Mood.ASLEEP else if (down > 0) Drop.Mood.SAD else Drop.Mood.HAPPY
        pc.show(pcs to pairing) { computer(pcs, pairing) }

        val asking = works.count { it.state == Work.State.ASKS }
        val watch = if (Watch.allowed(this)) Watch.read(this)?.takeIf { it.connected }?.battery else null
        val says = listOfNotNull(
            if (asking > 0) Do.AGENTS to many(R.plurals.tag_asks, asking) else null,
            if (works.any { it.state == Work.State.RECORDS }) Do.MEETING to s(R.string.tag_live) else null,
            if (down > 0) Do.SERVERS to s(R.string.tag_down, down) else null,
            if (IconsActivity.isNew(this)) Do.ICONS to s(R.string.tag_new) else null,
            watch?.let { Do.WATCH to "$it%" },
        ).toMap()
        tiles.show(says) { grid(Do.entries.take(8), says) }

        // What waits comes first, then a meeting that gave no notes: also something to see to.
        val first = works.firstOrNull { it.waits } ?: works.firstOrNull { it.kind == Work.Kind.MEETING && it.state == Work.State.FAILED }
        asks.show(first) { first?.let(::waiting) }
        val steps = steps(all = pcs.isEmpty())
        todo.show(steps.map { it.id }) { steps(steps) }

        val music = player()?.metadata?.let { Work("music", Work.Kind.MUSIC, Work.State.RUNS, it.getString(android.media.MediaMetadata.METADATA_KEY_TITLE), it.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST).orEmpty()) }
        val going = works.part(over = false).filter { it != first } + listOfNotNull(music)
        now.show(going) { if (going.isEmpty()) null else column().apply {
            addView(section(s(R.string.home_now), s(R.string.see_all)) { open(Tab.WORK) })
            addView(strip(going.map { work -> { card(work) } }, 262)!!, wide(-2))
        } }

        // Those of the apps here; the first of the set until the phone has been looked at.
        val some = NoirIcons.apps?.mapNotNull { it.icon?.drawable }?.distinct()?.take(12)?.ifEmpty { null } ?: SOME
        icons.show(some) { column().apply {
            addView(section(s(R.string.home_icons)))
            addView(sideways(line().apply {
                some.forEachIndexed { i, name -> addView(ImageView(context).apply { setImageDrawable(NoirIcons.picture(context, name)) }, square(60).apply { if (i > 0) marginStart = dp(14) }) }
                taps(s(R.string.home_icons), Ui.CORNER) { open(Tab.ICONS) }
            }), wide(-2))
        } }
    }

    /** The computer in a few words: its servers, its agents, its meeting. */
    private fun sum(works: List<Work>): String {
        if (pcs().none { it.connected && it.owner }) return s(R.string.pc_guest)
        if (DirectAgents.available && DirectAgents.view == null) return s(R.string.checking)
        fun count(state: Work.State, kind: Work.Kind) = works.count { it.state == state && it.kind == kind }
        val servers = works.count { it.kind == Work.Kind.SERVER }; val down = count(Work.State.DOWN, Work.Kind.SERVER); val asks = count(Work.State.ASKS, Work.Kind.AGENT); val busy = count(Work.State.RUNS, Work.Kind.AGENT)
        return listOfNotNull(
            if (down > 0) many(R.plurals.sum_down, down) else if (servers > 0) many(R.plurals.sum_servers, servers) else null,
            if (asks > 0) many(R.plurals.sub_asks, asks) else if (busy > 0) many(R.plurals.sum_busy, busy) else null,
            if (count(Work.State.RECORDS, Work.Kind.MEETING) > 0) s(R.string.sum_meeting) else null,
        ).joinToString(", ").ifEmpty { s(R.string.home_quiet) }
    }

    /** The computer's own card, with what is done with it most; before there is one, the way to it. */
    private fun computer(pcs: List<Pc>, pairing: String?): View {
        val pc = pcs.firstOrNull()
        val name = pairing ?: pc?.name ?: s(R.string.pc_none)
        val how = s(if (pairing != null) R.string.pc_joining else if (pc == null) R.string.pc_none_how else if (!pc.connected) R.string.pc_away else if (pc.relayed) R.string.pc_relay else R.string.pc_here)
        val who = line().apply {
            setPadding(dp(14), dp(12), dp(4), dp(12)); minimumHeight = dp(66)
            if (!narrow) addView(tile(R.drawable.pic_pc, R.color.round, 38, 26, 19), square(38).apply { marginEnd = dp(10) })
            addView(column().apply {
                addView(line().apply {
                    addView(words(name, Ui.NAME, weight = 700).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-2, -2, 0f))
                    if (pc?.connected == true) addView(glyph(R.drawable.ph_check_circle, R.color.good), square(16).apply { marginStart = dp(5) })
                })
                addView(words(how, Ui.SMALL, R.color.grey).apply { maxLines = if (large) 2 else 1; ellipsize = TextUtils.TruncateAt.END }, wide(1))
            }, rest())
            taps("$name. $how", Ui.CORNER) { startActivity(Intent(context, AccountActivity::class.java)) }
        }
        fun LinearLayout.key(glyph: Int, label: Int, spoken: String, go: () -> Unit) = addView(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL; minimumWidth = dp(54); minimumHeight = dp(64); setPadding(dp(3), dp(11), dp(3), dp(6))
            addView(glyph(glyph, R.color.on_main).apply { background = box(R.color.main, 7); pad(4, 4) }, square(24))
            addView(words(s(label), 12f, R.color.ink_2, 500).apply { maxLines = 1 }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(5) })
            taps(spoken, 10) { go() }
        }, if (large) rest() else LinearLayout.LayoutParams(-2, -2))
        val keys = line().apply {
            setPadding(if (large) dp(8) else 0, 0, dp(8), 0); if (large) gravity = Gravity.CENTER
            if (pc == null) { if (pairing == null) addView(button(s(R.string.pair_go), main = true) { pair() }) }
            else {
                key(R.drawable.ph_monitor, R.string.pc_screen, s(R.string.do_screen)) { screen() }
                key(R.drawable.ph_send, R.string.pc_send, s(R.string.do_send)) { act(Do.SEND) }
                key(R.drawable.ph_more, R.string.pc_more, s(R.string.pc_more_of, pc.name)) { if (pcs.size == 1) look(pc) else sheet(s(R.string.pc_which), null, pcs, null, { it!!.name }, { how(it!!) }) { look(it!!) } }
            }
        }
        return (if (large) column() else line()).apply {
            background = box(R.color.card, Ui.CORNER, R.color.edge); elevation = dp(3).toFloat(); outlineAmbientShadowColor = getColor(R.color.shade); outlineSpotShadowColor = getColor(R.color.shade)
            addView(who, if (large) wide() else rest()); addView(keys, if (large) wide().apply { bottomMargin = dp(8) } else LinearLayout.LayoutParams(-2, -2))
        }
    }

    /** What waits for the person, with the way to it. */
    private fun waiting(work: Work): View {
        val agent = work.kind == Work.Kind.AGENT
        val name = s(if (agent) R.string.asks_title else if (work.kind == Work.Kind.MEETING) R.string.failed_title else R.string.down_title, work.title)
        return notice(if (agent) R.drawable.pic_asks else picture(work.kind), name, work.line, button(s(if (agent) R.string.answer else R.string.view), main = true) { open(work) }.apply { contentDescription = "$text. $name. ${work.line}" })
    }

    /** One thing that goes on now. */
    private fun card(work: Work): View {
        val (kind, color) = when (work.kind) {
            Work.Kind.AGENT -> R.string.kind_agent to R.color.lilac; Work.Kind.MEETING -> R.string.kind_meeting to R.color.busy; Work.Kind.SERVER -> R.string.kind_server to R.color.lilac
            Work.Kind.FILES -> R.string.kind_files to R.color.good; Work.Kind.MUSIC -> R.string.kind_music to R.color.warn
        }
        val line = if (work.kind == Work.Kind.MEETING || work.line.isBlank()) said(work) else work.line
        return line().apply {
            background = box(R.color.card, Ui.CORNER, R.color.edge); minimumHeight = dp(104); pad(14, Ui.GAP)
            addView(column().apply {
                addView(words(s(kind), 14f, color, 800))
                addView(words(work.title, 15.5f, weight = 700).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, wide(8))
                addView(words(line, Ui.SMALL, R.color.grey).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, wide(5))
            }, rest().apply { gravity = Gravity.TOP })
            addView(picture(picture(work.kind)), square(50).apply { marginStart = dp(Ui.GAP) })
            taps(listOf(s(kind), work.title, said(work), work.line).filter { it.isNotBlank() }.distinct().joinToString(". "), Ui.CORNER) { open(work) }
        }
    }

    companion object {
        private const val WORK = "work"
        private val SOME = listOf("noir_whatsapp", "noir_instagram", "noir_spotify", "noir_gmail", "noir_maps", "noir_youtube")

        /** Home with Activity over it, for a notification. */
        fun work(context: Context): Intent = Intent(context, MainActivity::class.java).putExtra(WORK, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
