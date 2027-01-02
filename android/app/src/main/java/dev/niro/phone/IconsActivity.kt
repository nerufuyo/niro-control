// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
    private lateinit var chips: Map<Show, TextView>
    private lateinit var notice: Notice
    private lateinit var list: ListView
    private val columns by lazy { (resources.configuration.screenWidthDp.coerceAtMost(640) / (if (large) 120 else 84)).coerceIn(2, 7) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        show = Show.entries[savedInstanceState?.getInt(SHOW) ?: 0]
        count = text(Noir.SMALL, Noir.GREY).apply { text = s(R.string.icons_looking); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        search = field(s(R.string.icons_search)).apply {
            id = android.R.id.input
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_SEARCH; maxLines = 1
            setPadding(dp(48), dp(12), dp(48), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(words: Editable) = fill()
                override fun beforeTextChanged(words: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(words: CharSequence, start: Int, before: Int, count: Int) = Unit
            })
        }
        clear = icon(R.drawable.ic_set_close, Noir.GREY).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14)); visibility = View.GONE
            taps(s(R.string.icons_clear), Tile(context, 99, 0, rim = false)) { search.text.clear() }.button()
        }
        chips = mapOf(Show.MINE to s(R.string.icons_mine), Show.ALL to s(R.string.icons_all, icons.size), Show.WITHOUT to s(R.string.icons_without))
            .mapValues { (which, name) -> chip(name, which == show) { show = which; fill(); list.setSelection(0) } }
        notice = Notice().apply { setPadding(dp(Noir.EDGE), dp(Noir.GAP), dp(Noir.EDGE), 0) }
        list = ListView(this).apply {
            divider = null; isVerticalScrollBarEnabled = false; itemsCanFocus = true; clipToPadding = false
            selector = getDrawable(android.R.color.transparent)
            setPadding(dp(8), 0, dp(8), dp(Noir.GAP))
            adapter = grid
        }
        val head = column().apply {
            addView(top(name(s(R.string.key_icons), Noir.TITLE), count))
            addView(FrameLayout(context).apply {
                addView(search, FrameLayout.LayoutParams(-1, -2))
                addView(icon(R.drawable.ic_set_search, Noir.GREY), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = dp(18) })
                addView(clear, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER_VERTICAL or Gravity.END))
            }, wide(top = 4).apply { marginStart = dp(Noir.EDGE); marginEnd = dp(Noir.EDGE) })
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false; clipToPadding = false; setPadding(dp(Noir.EDGE), dp(4), dp(8), dp(4))
                addView(line().apply { chips.values.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }) } })
            })
        }
        val foot = line().apply {
            setPadding(dp(Noir.EDGE), dp(4), dp(Noir.EDGE), dp(8))
            addView(button(s(R.string.icons_use), main = true) { use() }, rest())
            addView(icon(R.drawable.ic_set_info, Noir.GREY).apply { setPadding(dp(12), dp(12), dp(12), dp(12)); taps(s(R.string.icons_credit), Tile(context, 99, 0, rim = false)) { credits() }.button() },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        }
        val middle = FrameLayout(this).apply { addView(notice); addView(list) }
        frame = frame(head, middle, foot)
        setContentView(frame)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pinned, IntentFilter(PINNED), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(pinned, IntentFilter(PINNED))
        fill()
        pass(frame as ViewGroup)
    }

    private lateinit var frame: View
    private lateinit var clear: View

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
        chips.forEach { (which, chip) -> dress(chip, which == show) }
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
            places.isNotEmpty() -> notice.visibility = View.GONE
            apps == null && show != Show.ALL -> notice.say(s(R.string.icons_looking), Light.RUNNING, Drop.Mood.WATCHING)
            words.isNotEmpty() -> notice.say(s(R.string.icons_nothing, words), Light.REST, Drop.Mood.CURIOUS)
            else -> notice.say(s(R.string.icons_every), Light.ON, Drop.Mood.HAPPY)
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
                    val label = text(Noir.SMALL).apply { gravity = Gravity.CENTER_HORIZONTAL; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1f); setPadding(0, dp(8), 0, 0) }
                    val cell = column().apply {
                        gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(4), dp(10), dp(4), dp(10))
                        addView(picture, LinearLayout.LayoutParams(dp(56), dp(56))); addView(label)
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
        view.taps(if (place.app?.icon?.launcher == true) place.label else "${place.label}. ${about(place)}", view.background ?: Tile(view.context, 20, 0, rim = false)) { look(place) }.button()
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

    private fun draw(place: Place): Bitmap? = (place.drawable?.let { NoirIcons.picture(this, it) } ?: appIcon(place))?.let { bitmap(it, dp(56)) }
    private fun appIcon(place: Place): Drawable? = place.app?.let { runCatching { packageManager.getActivityIcon(ComponentName(it.id, it.activity)) }.getOrNull() }
    private fun bitmap(picture: Drawable, size: Int) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { picture.setBounds(0, 0, size, size); picture.draw(Canvas(it)) }

    private fun about(place: Place) = s(when {
        place.app == null -> R.string.icons_absent
        place.drawable == null -> R.string.icons_plain
        place.app.icon?.launcher == false -> R.string.icons_by_hand
        else -> R.string.icons_found
    })

    // MARK: One icon

    private val shortcuts by lazy { getSystemService(ShortcutManager::class.java) }
    /** Called with the app whose shortcut the launcher says it has taken, while its sheet is open. */
    private var added: ((String) -> Unit)? = null
    private val pinned = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) { intent.getStringExtra(APP)?.let { added?.invoke(it) } } }

    private fun look(place: Place) = over(place.label, about(place)) {
        addView(ImageView(context).apply { setImageDrawable(place.drawable?.let { NoirIcons.picture(context, it) } ?: appIcon(place)) },
            LinearLayout.LayoutParams(dp(112), dp(112)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8); bottomMargin = dp(Noir.EDGE) })
        val app = place.app ?: return@over
        val drawable = place.drawable ?: return@over
        val say = text(Noir.SMALL, Noir.GREY).apply { setPadding(dp(20), 0, dp(20), dp(Noir.GAP)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        addView(say)
        val id = "noir:${app.id}/${app.activity}"
        if (shortcuts.pinnedShortcuts.any { it.id == id }) return@over say.setText(R.string.icons_already)
        if (!shortcuts.isRequestPinShortcutSupported) return@over say.setText(R.string.icons_no_pin)
        say.setText(R.string.icons_shortcut_note)
        val add = button(s(R.string.icons_add), main = true) { pin(app, drawable, id) }
        addView(add, wide().apply { marginStart = dp(20); marginEnd = dp(20) })
        added = { if (it == id) { say.text = s(R.string.icons_added, app.label); say.setTextColor(Noir.WHITE); add.visibility = View.GONE } }
    }.setOnDismissListener { added = null }

    /** The launcher asks, and tells [pinned] when it was taken. */
    private fun pin(app: NoirIcons.App, drawable: String, id: String) {
        val size = shortcuts.iconMaxWidth.coerceIn(dp(48), 432)
        val picture = NoirIcons.picture(this, drawable) ?: return
        val info = ShortcutInfo.Builder(this, id).setShortLabel(app.label)
            .setIcon(Icon.createWithBitmap(bitmap(picture, size)))
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.fromParts("package", app.id, null), this, OpenActivity::class.java).putExtra(OpenActivity.ENTRY, app.activity))
            .build()
        val done = PendingIntent.getBroadcast(this, id.hashCode(), Intent(PINNED).setPackage(packageName).putExtra(APP, id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        shortcuts.requestPinShortcut(info, done.intentSender)
    }

    // MARK: How the home screen gets them

    private fun use() {
        val now = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo
        over(s(R.string.use_title), now?.let { s(R.string.use_now, it.loadLabel(packageManager)) }) { }
    }

    private fun credits() = over(s(R.string.icons_credit), s(R.string.icons_credit_text)) { }

    private companion object {
        const val SHOW = "show"
        const val PINNED = "dev.niro.phone.PINNED"
        const val APP = "app"
    }
}
