// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/**
 * The NOIR icons: which of this phone's apps have one, all of them, and how the home screen gets them. What a launcher
 * did with them Niro cannot see, so it says so; only a shortcut it added itself is told as done.
 */
class IconsActivity : IconScreen() {
    private enum class Show { MINE, ALL, WITHOUT }

    private var show = Show.MINE
    private val icons by lazy { NoirIcons.icons(this) }
    private lateinit var count: TextView
    private lateinit var search: EditText
    private lateinit var clear: View
    private lateinit var which: LinearLayout
    private lateinit var empty: Empty
    private lateinit var list: ListView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        show = Show.entries[savedInstanceState?.getInt(SHOW) ?: 0]
        count = words(s(R.string.icons_looking), Ui.SMALL, R.color.grey).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        search = field(s(R.string.icons_search)).apply {
            id = android.R.id.input
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_SEARCH; maxLines = 1
            setPaddingRelative(dp(44), dp(12), dp(48), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(words: Editable) = fill()
                override fun beforeTextChanged(words: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(words: CharSequence, start: Int, before: Int, count: Int) = Unit
            })
        }
        clear = key(R.drawable.ph_close, s(R.string.icons_clear)) { search.text.clear() }.apply { pad(16, 16); visibility = View.GONE }
        which = choice(listOf(Show.MINE to s(R.string.icons_mine), Show.ALL to s(R.string.icons_all, icons.size), Show.WITHOUT to s(R.string.icons_without)), show) { show = it; fill(); list.setSelection(0) }
        empty = Empty()
        list = list().apply { adapter = grid }
        val find = FrameLayout(this).apply {
            addView(search, FrameLayout.LayoutParams(-1, -2))
            addView(glyph(R.drawable.ph_search), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER_VERTICAL).apply { marginStart = dp(15) })
            addView(clear, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER_VERTICAL or Gravity.END))
        }
        val about = key(R.drawable.ph_info, s(R.string.icons_credit)) { credits() }
        val use = button(s(R.string.icons_use), main = true) { use() }
        // A phone on its side: all of it on one line, or no icon would be in sight.
        val low = resources.configuration.screenHeightDp < 480
        val head = column().apply {
            if (low) addView(line().apply { setPadding(dp(Ui.EDGE), dp(8), dp(Ui.EDGE - 12), 0); addView(find, rest()); addView(use, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) }); addView(about, square(48)) })
            else { addView(title(s(R.string.tab_icons), about)); addView(find, inset()) }
            addView(sideways(which), wide(if (low) 2 else 6))
            if (!low) addView(count, inset(4).apply { bottomMargin = dp(8) })
        }
        setContentView(frame(head, capped(FrameLayout(this).apply { addView(list); addView(empty) }), if (low) null else capped(keys(use).apply { pad(Ui.EDGE, 6) }), tab = Tab.ICONS))
        if (savedInstanceState == null && intent.getBooleanExtra(FIND, false)) { search.requestFocus(); window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) }
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean(SEEN, true).apply()
        fill()
    }

    override fun again() = list.smoothScrollToPosition(0)

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt(SHOW, show.ordinal) }

    /** An app may have come or gone since. */
    override fun onResume() {
        super.onResume()
        work.execute { val apps = NoirIcons.look(applicationContext); runOnUiThread { if (!isDestroyed) { count.text = s(R.string.icons_have, apps.count { it.icon != null }, apps.size); fill() } } }
    }

    private fun fill() {
        which.chosen(show)
        val words = search.text.toString().trim()
        clear.visibility = if (search.text.isEmpty()) View.GONE else View.VISIBLE
        val apps = NoirIcons.apps
        val of = apps.orEmpty().filter { it.icon != null }.groupBy { it.icon!!.drawable }
        places = when (show) {
            Show.MINE -> apps.orEmpty().filter { it.icon != null }.map { Place(it.label, it.icon!!.drawable, it) }
            Show.ALL -> icons.map { Place(it.name, it.drawable, of[it.drawable]?.first()) }
            Show.WITHOUT -> apps.orEmpty().filter { it.icon == null }.map { Place(it.label, null, it) }
        }.filter { it.label.contains(words, ignoreCase = true) }
        grid.notifyDataSetChanged()
        list.visibility = if (places.isEmpty()) View.GONE else View.VISIBLE
        when {
            places.isNotEmpty() -> empty.visibility = View.GONE
            apps == null && show != Show.ALL -> empty.say(s(R.string.icons_looking), mood = Drop.Mood.LOOKING)
            words.isNotEmpty() -> empty.say(s(R.string.icons_nothing, words))
            else -> empty.say(s(R.string.icons_every), mood = Drop.Mood.HAPPY)
        }
    }

    override fun dress(cell: Cell, place: Place) { cell.view.taps(listOfNotNull(place.label, about(place)).joinToString(". "), 16) { look(place) } }

    /** What is not as it should be with it; null when an icon pack finds it. */
    private fun about(place: Place) = when {
        place.app == null -> R.string.icons_absent
        place.drawable == null -> R.string.icons_plain
        place.app.icon?.launcher == false -> R.string.icons_by_hand
        else -> null
    }?.let(::getString)

    // MARK: One icon

    /** The sheet that is open waits for it. */
    private var waits: ((String) -> Unit)? = null
    override fun added(id: String) { waits?.invoke(id) }

    private fun look(place: Place) = over(place.label, about(place), place.drawable?.let { NoirIcons.picture(this, it) } ?: appIcon(place)) {
        val app = place.app ?: return@over
        if (place.drawable == null) return@over
        val say = text(color = R.color.grey).apply { setLineSpacing(0f, 1.08f); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        addView(say, inset(8))
        if (place.id in there()) return@over say.setText(R.string.icons_already)
        if (!shortcuts.isRequestPinShortcutSupported) return@over say.setText(R.string.icons_no_pin)
        val xiaomi = home()?.packageName in NoirIcons.XIAOMI
        say.text = "${s(R.string.icons_shortcut_note, app.label)} ${s(if (xiaomi) R.string.icons_themed else R.string.icons_badge)}"
        val allow = button(s(R.string.ob_allow)) { permissions() }.apply { visibility = View.GONE }
        // Xiaomi's launcher adds it at once, or says nothing at all when it may not.
        val silent = Runnable { say.setText(R.string.icons_silent); allow.visibility = View.VISIBLE }
        val add = button(s(R.string.icons_add), main = true) { pin(place); if (xiaomi) { say.removeCallbacks(silent); say.postDelayed(silent, 3000) } }
        addView(keys(add, allow), inset(Ui.EDGE))
        waits = {
            if (it == place.id) {
                say.removeCallbacks(silent)
                say.text = s(R.string.icons_added, app.label); say.setTextColor(getColor(R.color.good)); add.visibility = View.GONE; allow.visibility = View.GONE
            }
        }
    }.setOnDismissListener { waits = null }

    // MARK: How the home screen gets them

    /** What asks a launcher to take a whole icon pack, for those that can be asked (docs/phone-icons.md says where each is from). */
    private fun request(launcher: String): Intent? = when (launcher) {
        "com.teslacoilsw.launcher" -> Intent("com.teslacoilsw.launcher.APPLY_ICON_THEME").putExtra("com.teslacoilsw.launcher.extra.ICON_THEME_TYPE", "GO").putExtra("com.teslacoilsw.launcher.extra.ICON_THEME_PACKAGE", packageName)
        "bitpit.launcher" -> Intent("bitpit.launcher.APPLY_ICONS").putExtra("packageName", packageName)
        "ginlemon.flowerfree", "ginlemon.flowerpro" -> Intent("ginlemon.smartlauncher.setGSLTHEME").putExtra("package", packageName)
        "com.actionlauncher.playstore" -> packageManager.getLaunchIntentForPackage(launcher)?.putExtra("apply_icon_pack", packageName)
        else -> null
    }?.setPackage(launcher)?.takeIf(::opens)

    /** The way that works with this phone's home screen. Niro cannot see what a launcher did with the icons, so it never says that it is done. */
    private fun use() {
        val title = s(R.string.use_title)
        val home = home() ?: return ask(title, s(R.string.use_choose), s(R.string.step_open)) { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }.let {}
        val id = home.packageName; val called = home.applicationInfo.loadLabel(packageManager).toString()
        val request = request(id)
        val settings = Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(id).takeIf(::opens)
        when {
            request != null -> over(title, s(R.string.use_ask, called)) {
                val said = text(weight = 600).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
                addView(said, inset(10))
                addView(keys(button(s(R.string.use_apply, called), main = true) {
                    runCatching { startActivity(request) }.onSuccess { said.text = s(R.string.use_sent, called); said.visibility = View.VISIBLE }
                }), inset(Ui.EDGE))
            }
            id in NoirIcons.XIAOMI -> startActivity(Intent(this, AllIconsActivity::class.java))
            id == "com.google.android.apps.nexuslauncher" -> over(title, s(R.string.use_none, called)) { dialog ->
                val other = packageManager.queryIntentActivities(homes, 0).map { it.activityInfo }.firstOrNull { it.packageName.startsWith(LAWNCHAIR) || request(it.packageName) != null }
                val how = if (other == null) s(R.string.use_other_how) else s(R.string.use_other_here, other.applicationInfo.loadLabel(packageManager))
                addView(View(context), LinearLayout.LayoutParams(1, dp(6)))
                add(nav(s(R.string.use_other), sub = how, glyph = R.drawable.ph_house) { dialog.dismiss(); if (other == null) store() else startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) })
                add(nav(s(R.string.use_single), sub = s(R.string.use_single_how), glyph = R.drawable.ph_plus) { dialog.dismiss() })
            }
            else -> over(title, listOfNotNull(s(if (id.startsWith(LAWNCHAIR)) R.string.use_lawnchair else R.string.use_steps, called), if (settings == null) s(R.string.use_hold) else null).joinToString(" ")) { dialog ->
                if (settings != null) addView(keys(button(s(R.string.use_open), main = true) { dialog.dismiss(); runCatching { startActivity(settings) } }), inset(Ui.EDGE))
            }
        }
    }

    private fun store() {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$LAWNCHAIR.play"))) }
            .onFailure { web("https://play.google.com/store/apps/details?id=$LAWNCHAIR.play") }
    }

    private fun credits() = credits(s(R.string.icons_credit), s(R.string.icons_credit_text), LICENCES) {
        add(nav(s(R.string.icons_credit_names), "Arcticons, GPL 3.0") { web("https://github.com/Arcticons-Team/Arcticons") })
    }

    companion object {
        /** Opened to look for one: in the search field at once. */
        const val FIND = "find"
        private const val SEEN = "icons-seen"
        /** The person has not been here yet. */
        fun isNew(context: Context) = !context.getSharedPreferences("app", MODE_PRIVATE).getBoolean(SEEN, false)

        private const val LAWNCHAIR = "app.lawnchair"
        private val LICENCES = listOf(Triple("Material Design Icons", "Apache 2.0", "Apache-2.0.txt"), Triple("Simple Icons", "CC0 1.0", "CC0-1.0-Simple-Icons.txt"), Triple("DejaVu Sans", "Bitstream Vera", "DejaVu-fonts.txt"))
        private const val SHOW = "show"
    }
}
