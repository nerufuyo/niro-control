// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.Executors

/** What the pages of icons share: their grid, and the way of one icon to the home screen. */
abstract class IconScreen : NiroScreen() {
    /** One place in the grid: an app of this phone, an icon of the set, or both. [id]: what its shortcut is called. */
    protected class Place(val label: String, val drawable: String?, val app: NoirIcons.App?, val id: String? = app?.shortcut)

    protected var places = emptyList<Place>()
    private val across by lazy { resources.configuration.screenWidthDp.coerceAtMost(640) }
    protected val columns by lazy { (across / (if (large) 120 else 84)).coerceIn(2, 7) }
    /** Beside the grid, so its first and last icons end where the page's words do. */
    protected val side by lazy { (Ui.EDGE - ((across - 2 * Ui.EDGE - ICON) / (columns - 1) - ICON) / 2).coerceAtLeast(0) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pinned, IntentFilter(PINNED), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(pinned, IntentFilter(PINNED))
    }

    override fun onDestroy() {
        unregisterReceiver(pinned)
        work.shutdownNow()
        super.onDestroy()
    }

    // MARK: The grid

    /** Pictures are made beside the screen, and the last screenfuls kept: a fling stays smooth on a slow phone. */
    protected val work = Executors.newSingleThreadExecutor()
    private val made = LruCache<String, Bitmap>(96)

    /** [mark]: over the icon's corner, for a page that has something to say there. */
    protected class Cell(val view: View, val picture: ImageView, val mark: ImageView, val label: TextView) { var key = ""; var dressed: Any? = null }

    protected fun list() = ListView(this).apply {
        divider = null; isVerticalScrollBarEnabled = false; itemsCanFocus = true; clipToPadding = false; defaultFocusHighlightEnabled = false
        selector = getDrawable(android.R.color.transparent)
        setPadding(dp(side), dp(4), dp(side), dp(Ui.GAP))
    }

    protected val grid = object : BaseAdapter() {
        override fun getCount() = (places.size + columns - 1) / columns
        override fun getItem(row: Int) = row
        override fun getItemId(row: Int) = row.toLong()
        override fun isEnabled(row: Int) = false // its places are pressed, not the row

        override fun getView(row: Int, old: View?, parent: ViewGroup): View {
            val view = old ?: line().apply {
                gravity = Gravity.TOP; clipChildren = false
                tag = List(columns) {
                    val picture = ImageView(context)
                    val mark = ImageView(context).apply { visibility = View.GONE }
                    val label = text(12.5f, R.color.ink_2, 500).apply { gravity = Gravity.CENTER_HORIZONTAL; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(7), 0, 0) }
                    val cell = column().apply {
                        gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(4), dp(10), dp(4), dp(10)); clipChildren = false; clipToPadding = false
                        addView(FrameLayout(context).apply {
                            clipChildren = false
                            addView(picture, FrameLayout.LayoutParams(dp(ICON), dp(ICON)))
                            addView(mark, FrameLayout.LayoutParams(dp(MARK), dp(MARK), Gravity.TOP or Gravity.END).apply { topMargin = -dp(6); marginEnd = -dp(6) })
                        }, LinearLayout.LayoutParams(-2, -2))
                        addView(label)
                    }
                    addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
                    Cell(cell, picture, mark, label)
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
        label.say(place.label)
        dress(this, place)
        val now = place.drawable ?: place.id!!
        if (key == now) return
        key = now
        made[now]?.let { return picture.setImageBitmap(it) }
        picture.setImageDrawable(null)
        work.execute {
            val drawn = draw(place) ?: return@execute
            runOnUiThread { made.put(now, drawn); if (key == now) picture.setImageBitmap(drawn) }
        }
    }

    /** What a press on [place] does, and what is said and marked there. */
    protected abstract fun dress(cell: Cell, place: Place)

    private fun draw(place: Place): Bitmap? = (place.drawable?.let { NoirIcons.picture(this, it) } ?: appIcon(place))?.let { bitmap(it, dp(ICON)) }
    protected fun appIcon(place: Place): Drawable? = place.app?.let { runCatching { packageManager.getActivityIcon(ComponentName(it.id, it.activity)) }.getOrNull() }
    private fun bitmap(picture: Drawable, size: Int) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { picture.setBounds(0, 0, size, size); picture.draw(Canvas(it)) }

    // MARK: To the home screen

    protected val shortcuts: ShortcutManager by lazy { getSystemService(ShortcutManager::class.java) }
    /** The shortcuts with a NOIR icon that are on the home screen. */
    protected fun there() = shortcuts.pinnedShortcuts.map { it.id }.filter { it.startsWith(NoirIcons.SHORTCUT) }

    /** The launcher says it has taken the shortcut [id]. */
    protected abstract fun added(id: String)
    private val pinned = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) { intent.getStringExtra(APP)?.let(::added) } }

    /** The home screen in use; null while the phone asks each time which. */
    protected fun home() = NoirIcons.home(this)
    protected val homes get() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    protected fun opens(intent: Intent) = packageManager.resolveActivity(intent, 0) != null

    /** Xiaomi's own list of what an app may do, where "Home screen shortcuts" is; the app's settings elsewhere. */
    protected fun permissions() {
        runCatching { startActivity(Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", packageName)) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) }
    }

    /** Asks the launcher to take the shortcut of [place]; [added] hears when it did. */
    protected fun pin(place: Place) {
        val info = NoirIcons.shortcut(this, place.app ?: return) ?: return
        val done = PendingIntent.getBroadcast(this, info.id.hashCode(), Intent(PINNED).setPackage(packageName).putExtra(APP, info.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        shortcuts.requestPinShortcut(info, done.intentSender)
    }

    protected companion object {
        /** An icon's size in the grid, in dp: as on a home screen. */
        const val ICON = 56
        private const val MARK = 22
        private const val PINNED = "dev.niro.phone.PINNED"
        private const val APP = "app"
    }
}
