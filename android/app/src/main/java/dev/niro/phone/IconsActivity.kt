// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * The NOIR icons: which of this phone's apps have one, all of them, and how the home screen gets them. What a launcher
 * did with them Niro cannot see, so it says so; only a shortcut it added itself is told as done.
 */
class IconsActivity : NiroScreen() {
    /** One place in the grid: an app of this phone, an icon of the set, or both. */
    private class Place(val label: String, val drawable: String?, val app: NoirIcons.App?)
    private enum class Show { MINE, ALL, WITHOUT }

    private var show = Show.MINE
    private val icons by lazy { NoirIcons.icons(this) }
    private var places = emptyList<Place>()
    private lateinit var count: TextView
    private lateinit var search: EditText
    private lateinit var clear: View
    private lateinit var which: LinearLayout
    private lateinit var empty: Empty
    private lateinit var list: ListView
    private val across by lazy { resources.configuration.screenWidthDp.coerceAtMost(640) }
    private val columns by lazy { (across / (if (large) 120 else 84)).coerceIn(2, 7) }
    /** Beside the grid, so its first and last icons end where the page's words do. */
    private val side by lazy { (Ui.EDGE - ((across - 2 * Ui.EDGE - ICON) / (columns - 1) - ICON) / 2).coerceAtLeast(0) }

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
        list = ListView(this).apply {
            divider = null; isVerticalScrollBarEnabled = false; itemsCanFocus = true; clipToPadding = false; defaultFocusHighlightEnabled = false
            selector = getDrawable(android.R.color.transparent)
            setPadding(dp(side), dp(4), dp(side), dp(Ui.GAP)); adapter = grid
        }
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
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pinned, IntentFilter(PINNED), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(pinned, IntentFilter(PINNED))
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

    override fun onDestroy() {
        unregisterReceiver(pinned)
        work.shutdownNow()
        super.onDestroy()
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

    // MARK: The grid

    /** Pictures are made beside the screen, and the last screenfuls kept: a fling stays smooth on a slow phone. */
    private val work = Executors.newSingleThreadExecutor()
    private val made = LruCache<String, Bitmap>(96)

    private inner class Cell(val view: View, val picture: ImageView, val label: TextView) { var key = "" }

    private val grid = object : BaseAdapter() {
        override fun getCount() = (places.size + columns - 1) / columns
        override fun getItem(row: Int) = row
        override fun getItemId(row: Int) = row.toLong()
        override fun isEnabled(row: Int) = false // its places are pressed, not the row

        override fun getView(row: Int, old: View?, parent: ViewGroup): View {
            val view = old ?: line().apply {
                gravity = Gravity.TOP
                tag = List(columns) {
                    val picture = ImageView(context)
                    val label = text(12.5f, R.color.ink_2, 500).apply { gravity = Gravity.CENTER_HORIZONTAL; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(7), 0, 0) }
                    val cell = column().apply {
                        gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(4), dp(10), dp(4), dp(10))
                        addView(picture, LinearLayout.LayoutParams(dp(ICON), dp(ICON))); addView(label)
                    }
                    addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
                    Cell(cell, picture, label)
                }
            }
            @Suppress("UNCHECKED_CAST")
            (view.tag as List<Cell>).forEachIndexed { i, cell -> cell.show(places.getOrNull(row * columns + i)) }
            return view
        }
    }

    private fun Cell.show(place: Place?) {
        view.visibility = if (place == null) View.INVISIBLE else View.VISIBLE
        if (place == null) return
        label.text = place.label
        view.taps(listOfNotNull(place.label, about(place)).joinToString(". "), 16) { look(place) }
        val now = place.drawable ?: place.app!!.id
        if (key == now) return
        key = now
        made[now]?.let { return picture.setImageBitmap(it) }
        picture.setImageDrawable(null)
        work.execute {
            val drawn = draw(place) ?: return@execute
            runOnUiThread { made.put(now, drawn); if (key == now) picture.setImageBitmap(drawn) }
        }
    }

    private fun draw(place: Place): Bitmap? = (place.drawable?.let { NoirIcons.picture(this, it) } ?: appIcon(place))?.let { bitmap(it, dp(ICON)) }
    private fun appIcon(place: Place): Drawable? = place.app?.let { runCatching { packageManager.getActivityIcon(ComponentName(it.id, it.activity)) }.getOrNull() }
    private fun bitmap(picture: Drawable, size: Int) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { picture.setBounds(0, 0, size, size); picture.draw(Canvas(it)) }

    /** What is not as it should be with it; null when an icon pack finds it. */
    private fun about(place: Place) = when {
        place.app == null -> R.string.icons_absent
        place.drawable == null -> R.string.icons_plain
        place.app.icon?.launcher == false -> R.string.icons_by_hand
        else -> null
    }?.let(::getString)

    // MARK: One icon

    private val shortcuts by lazy { getSystemService(ShortcutManager::class.java) }
    /** Called with the app whose shortcut the launcher says it has taken, while its sheet is open. */
    private var added: ((String) -> Unit)? = null
    private val pinned = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) { intent.getStringExtra(APP)?.let { added?.invoke(it) } } }

    private fun look(place: Place) = over(place.label, about(place), place.drawable?.let { NoirIcons.picture(this, it) } ?: appIcon(place)) {
        val app = place.app ?: return@over
        val drawable = place.drawable ?: return@over
        val say = text(color = R.color.grey).apply { setLineSpacing(0f, 1.08f); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        addView(say, inset(8))
        val id = "noir:${app.id}/${app.activity}"
        if (shortcuts.pinnedShortcuts.any { it.id == id }) return@over say.setText(R.string.icons_already)
        if (!shortcuts.isRequestPinShortcutSupported) return@over say.setText(R.string.icons_no_pin)
        val xiaomi = home()?.packageName in XIAOMI
        say.text = "${s(R.string.icons_shortcut_note, app.label)} ${s(if (xiaomi) R.string.icons_themed else R.string.icons_badge)}"
        val allow = button(s(R.string.ob_allow)) { permissions() }.apply { visibility = View.GONE }
        // Xiaomi's launcher adds it at once, or says nothing at all when it may not.
        val silent = Runnable { say.setText(R.string.icons_silent); allow.visibility = View.VISIBLE }
        val add = button(s(R.string.icons_add), main = true) { pin(app, drawable, id); if (xiaomi) { say.removeCallbacks(silent); say.postDelayed(silent, 3000) } }
        addView(keys(add, allow), inset(Ui.EDGE))
        added = {
            if (it == id) {
                say.removeCallbacks(silent)
                say.text = s(R.string.icons_added, app.label); say.setTextColor(getColor(R.color.good)); add.visibility = View.GONE; allow.visibility = View.GONE
            }
        }
    }.setOnDismissListener { added = null }

    /** Xiaomi's own list of what an app may do, where "Home screen shortcuts" is; the app's settings elsewhere. */
    private fun permissions() {
        runCatching { startActivity(Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", packageName)) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) }
    }

    /** The launcher asks, and tells [pinned] when it was taken. */
    private fun pin(app: NoirIcons.App, drawable: String, id: String) {
        val picture = NoirIcons.picture(this, drawable) ?: return
        val info = ShortcutInfo.Builder(this, id).setShortLabel(app.label)
            .setIcon(whole(picture))
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.fromParts("package", app.id, null), this, OpenActivity::class.java).putExtra(OpenActivity.ENTRY, app.activity))
            .build()
        val done = PendingIntent.getBroadcast(this, id.hashCode(), Intent(PINNED).setPackage(packageName).putExtra(APP, id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        shortcuts.requestPinShortcut(info, done.intentSender)
    }

    /**
     * Black to the edges, for the launcher to cut its own shape from: a picture with a shape of its own gets a white plate
     * behind it. The middle 72 of its 108 dp are seen: all of every mark, and nothing of the tile's rim.
     */
    private fun whole(picture: Drawable): Icon {
        val size = dp(108); val out = dp(11)
        val whole = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        picture.setBounds(out, out, size - out, size - out)
        Canvas(whole).apply { drawColor(Color.BLACK); picture.draw(this) }
        return Icon.createWithAdaptiveBitmap(whole)
    }

    // MARK: How the home screen gets them

    private val homes get() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    /** The home screen in use; null while the phone asks each time which. */
    private fun home() = packageManager.resolveActivity(homes, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.takeIf { it.packageName != "android" }

    private fun opens(intent: Intent) = packageManager.resolveActivity(intent, 0) != null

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
            id in XIAOMI || id == "com.google.android.apps.nexuslauncher" -> over(title, s(R.string.use_none, called)) { dialog ->
                val other = packageManager.queryIntentActivities(homes, 0).map { it.activityInfo }.firstOrNull { it.packageName.startsWith(LAWNCHAIR) || request(it.packageName) != null }
                val how = listOfNotNull(if (other == null) s(R.string.use_other_how) else s(R.string.use_other_here, other.applicationInfo.loadLabel(packageManager)), if (id in XIAOMI) s(R.string.use_other_gestures) else null)
                addView(View(context), LinearLayout.LayoutParams(1, dp(6)))
                add(nav(s(R.string.use_other), sub = how.joinToString(" "), glyph = R.drawable.ph_house) { dialog.dismiss(); if (other == null) store() else startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) })
                add(nav(s(R.string.use_single), sub = listOfNotNull(s(R.string.use_single_how), if (id in XIAOMI) s(R.string.use_single_drawer) else null).joinToString(" "), glyph = R.drawable.ph_plus) { dialog.dismiss() })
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

        /** Xiaomi's and POCO's own home screens: they take no icon packs, and add a shortcut without asking. */
        private val XIAOMI = setOf("com.miui.home", "com.mi.android.globallauncher")
        private const val LAWNCHAIR = "app.lawnchair"
        private val LICENCES = listOf(Triple("Material Design Icons", "Apache 2.0", "Apache-2.0.txt"), Triple("Simple Icons", "CC0 1.0", "CC0-1.0-Simple-Icons.txt"), Triple("DejaVu Sans", "Bitstream Vera", "DejaVu-fonts.txt"))
        /** An icon's size in the grid, in dp: as on a home screen. */
        private const val ICON = 56
        private const val SHOW = "show"
        private const val PINNED = "dev.niro.phone.PINNED"
        private const val APP = "app"
    }
}
