// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.niro.phone.direct.DirectRelay

/** The account: the computer, what the phone still has to allow, and everything that is set once. */
class AccountActivity : PcScreen() {
    private val pcs by lazy { Part() }
    private val todo by lazy { Part() }
    private val rows by lazy { Part() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hills = Hills(this)
        val top = top(s(R.string.account)).apply { background = ColorDrawable(getColor(R.color.hill_sky)).apply { alpha = 0 } }
        // Niro stands on the computer's card.
        val head = FrameLayout(this).apply {
            clipChildren = false
            addView(Drop(context, 100), FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { marginEnd = dp(44); bottomMargin = -dp(3) })
        }
        val page = column().apply {
            background = hills; clipChildren = false; setPadding(0, 0, 0, dp(28))
            addView(head, wide()); addView(pcs, inset()); addView(todo, wide(20)); addView(rows, wide(2))
        }
        val scroll = scroll(page)
        // The way back stays in reach, and nothing is read through it or through the clock.
        scroll.setOnScrollChangeListener { _, _, y, _, _ -> top.translationY = -minOf(y, dp(LOW)).toFloat(); top.background.alpha = ((y - dp(LOW)) * 255 / dp(16)).coerceIn(0, 255) }
        setContentView(frame(null, FrameLayout(this).apply { addView(scroll); addView(top, FrameLayout.LayoutParams(-1, -2)) }, ground = R.color.ground) { clock ->
            hills.high = clock + dp(196); head.layoutParams.height = clock + dp(106); top.setPadding(top.paddingLeft, clock + dp(LOW + 4), top.paddingRight, 0); head.requestLayout()
        })
    }

    override fun render() {
        val now = pcs()
        pcs.show(now) { column().apply {
            clipChildren = false
            now.ifEmpty { listOf(null) }.forEachIndexed { i, pc -> addView(computer(pc), wide(if (i == 0) 0 else 10)) }
        } }
        val steps = steps(all = true)
        todo.show(steps.map { it.id }) { steps(steps) }

        val watch = if (Watch.allowed(this)) Watch.chosen(this)?.let { runCatching { it.name }.getOrNull() } else null
        val away = s(if (now.isNotEmpty() && DirectRelay.relay(this) != null) R.string.set_on else R.string.set_off)
        val island = s(if (NotificationMirror.instance != null && Island.mode(this) != Island.Mode.OFF) R.string.set_on else R.string.set_off)
        val asked = Access.entries.filter { it.there }; val given = s(R.string.set_count, asked.count { it.given(this) }, asked.size)
        val new = IconsActivity.isNew(this)
        rows.show(listOf(now, watch, away, island, given, new)) { column().apply {
            addView(group(s(R.string.account_pc),
                nav(s(if (now.isEmpty()) R.string.pc_connect else R.string.pc_other), glyph = R.drawable.ph_qr) { pair() },
                nav(s(R.string.do_away), away, glyph = R.drawable.ph_broadcast) { act(Do.AWAY) },
                nav(s(R.string.more_watch), watch ?: s(R.string.more_watch_none), glyph = R.drawable.ph_watch) { act(Do.WATCH) },
            ))
            addView(group(s(R.string.account_phone),
                nav(s(R.string.tab_island), island, glyph = R.drawable.ph_island) { open(Tab.ISLAND) },
                nav(s(R.string.icons_name), badge = if (new) s(R.string.tag_new) else null, glyph = R.drawable.ph_squares_four) { open(Tab.ICONS) },
                nav(s(R.string.set_permissions), given, glyph = R.drawable.ph_shield) { act(Do.ACCESS) },
            ))
            addView(group(s(R.string.account_help),
                // Niro's issues, not Nearside's: problems with this fork go to its own repository.
                nav(s(R.string.more_problem), glyph = R.drawable.ph_bug) { web("https://github.com/nerufuyo/niro-control/issues") },
                nav(s(R.string.about), version(), glyph = R.drawable.ph_info) { credits("${applicationInfo.loadLabel(packageManager)} ${version()}", s(R.string.about_text), LICENCES) },
            ))
        } }
    }

    private fun version() = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()

    private fun computer(pc: Pc?): View = line().apply {
        background = box(R.color.card, 16); minimumHeight = dp(100); pad(Ui.EDGE, 14)
        addView(tile(R.drawable.pic_pc, R.color.round, 66, 42, 33), square(66))
        val name = pc?.name ?: s(R.string.pc_none); val how = if (pc == null) s(R.string.pc_none_how) else how(pc)
        addView(column().apply {
            addView(words(name, 20f, weight = 700).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(line().apply {
                if (pc?.connected == true) addView(glyph(R.drawable.ph_check_circle, R.color.good), square(16).apply { marginEnd = dp(5) })
                addView(words(how, 14f, R.color.ink_2), rest())
            }, wide(4))
        }, rest().apply { marginStart = dp(14); marginEnd = dp(8) })
        addView(glyph(R.drawable.ph_right), square(18))
        taps("$name. $how", 16) { if (pc == null) pair() else look(pc) }
    }

    private companion object {
        /** How much lower the page's name begins than it stays. */
        const val LOW = 24
        /** Whose work the screens are made with. (The icon set has its own list, in Icons.) */
        val LICENCES = listOf(Triple("Fluent Emoji", "MIT", "MIT-Fluent-Emoji.txt"), Triple("Phosphor Icons", "MIT", "MIT-Phosphor.txt"), Triple("Hanken Grotesk", "OFL 1.1", "OFL-1.1-Hanken-Grotesk.txt"))
    }
}
