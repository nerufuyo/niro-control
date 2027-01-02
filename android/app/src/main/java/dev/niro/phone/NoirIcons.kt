// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon as Picture
import android.net.Uri
import org.xmlpull.v1.XmlPullParser

/**
 * Which NOIR icon an app gets. [names]: a launcher entry, "package/activity", to its drawable, as launchers read it
 * (res/xml/appfilter.xml). [packages]: apps whose entry nobody knows, by package only.
 */
class IconMap(private val names: Map<String, String>, packages: Map<String, String>) {
    /** [launcher]: an icon pack finds it too, by the very name of the entry. */
    data class Found(val drawable: String, val launcher: Boolean)

    /** The package alone is enough when all its known entries have one icon: apps rename their entries between versions. */
    private val byPackage: Map<String, String> = packages + names.entries.groupBy({ it.key.substringBefore('/') }, { it.value })
        .mapNotNull { (app, icons) -> icons.distinct().singleOrNull()?.let { app to it } }

    fun find(app: String, activity: String): Found? =
        names["$app/$activity"]?.let { Found(it, true) } ?: byPackage[app]?.let { Found(it, false) }

    companion object {
        /** "ComponentInfo{package/activity}" to "package/activity"; null for anything else an appfilter may hold. */
        fun entry(component: String?): String? = component?.removeSurrounding("ComponentInfo{", "}")?.takeIf { it != component && '/' in it }
    }
}

/** The set the app carries, and how it fits this phone. */
object NoirIcons {
    data class Icon(val drawable: String, val name: String)
    /** An app with an entry on the home screen; [icon] null when the set has none for it. */
    data class App(val id: String, val activity: String, val label: String, val icon: IconMap.Found?) {
        /** What its shortcut on the home screen is called. */
        val shortcut get() = "$SHORTCUT$id/$activity"
    }

    /** What this phone had when it was last looked at; the main screen shows the count from it. */
    @Volatile var apps: List<App>? = null
        private set

    /** Every icon, by name. */
    fun icons(context: Context): List<Icon> = ArrayList<Icon>().also { all ->
        items(context, R.xml.drawable) { all += Icon(it.getAttributeValue(null, "drawable"), it.getAttributeValue(null, "name")) }
        all.sortBy { it.name.lowercase() }
    }

    private fun map(context: Context): IconMap {
        val names = HashMap<String, String>(); val packages = HashMap<String, String>()
        items(context, R.xml.appfilter) { item -> IconMap.entry(item.getAttributeValue(null, "component"))?.let { names[it] = item.getAttributeValue(null, "drawable") } }
        items(context, R.xml.drawable) { item -> item.getAttributeValue(null, "package")?.let { packages[it] = item.getAttributeValue(null, "drawable") } }
        return IconMap(names, packages)
    }

    private fun items(context: Context, id: Int, each: (XmlPullParser) -> Unit) = context.resources.getXml(id).use {
        while (it.next() != XmlPullParser.END_DOCUMENT) if (it.eventType == XmlPullParser.START_TAG && it.name == "item") each(it)
    }

    /** Looks at the phone's home-screen apps. Takes a moment: not on the main thread. */
    fun look(context: Context): List<App> {
        val map = map(context)
        val manager = context.packageManager
        @Suppress("DEPRECATION")
        return manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo }
            .map { App(it.packageName, it.name, it.loadLabel(manager).toString(), map.find(it.packageName, it.name)) }
            .sortedBy { it.label.lowercase() }.also { apps = it }
    }

    @android.annotation.SuppressLint("DiscouragedApi") // the names come from the same files launchers read
    fun id(context: Context, drawable: String) = context.resources.getIdentifier(drawable, "drawable", context.packageName)

    fun picture(context: Context, drawable: String): Drawable? = id(context, drawable).takeIf { it != 0 }?.let(context::getDrawable)

    // MARK: On the home screen

    const val SHORTCUT = "noir:"
    /** Xiaomi's and POCO's own home screens: they take no icon packs, and add a shortcut without asking. */
    val XIAOMI = setOf("com.miui.home", "com.mi.android.globallauncher")

    /** The home screen in use; null while the phone asks each time which. */
    fun home(context: Context) = context.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.takeIf { it.packageName != "android" }

    /** Opens [app], with its NOIR icon; null when the set has none. */
    fun shortcut(context: Context, app: App): ShortcutInfo? {
        val picture = app.icon?.let { picture(context, it.drawable) } ?: return null
        return ShortcutInfo.Builder(context, app.shortcut).setShortLabel(app.label)
            .setIcon(whole(context, picture))
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.fromParts("package", app.id, null), context, OpenActivity::class.java).putExtra(OpenActivity.ENTRY, app.activity))
            .build()
    }

    /**
     * Black to the edges, for the home screen to cut its own shape from; of the tile's 86 dp the middle 72 are seen, all of
     * every mark and nothing of the rim. Android has adaptive pictures for that. Xiaomi cuts one of those round first, then
     * takes the cut corners for a shape of the app's own and puts a white plate behind it: a plain square fills its tile.
     */
    private fun whole(context: Context, picture: Drawable): Picture {
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        val plain = home(context)?.packageName in XIAOMI
        val size = dp(if (plain) 72 else 108); val out = (size - dp(86)) / 2
        val whole = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        picture.setBounds(out, out, size - out, size - out)
        Canvas(whole).apply { drawColor(Color.BLACK); picture.draw(this) }
        return if (plain) Picture.createWithBitmap(whole) else Picture.createWithAdaptiveBitmap(whole)
    }

    /** An update may draw icons anew: those on the home screen follow, each in its place. Takes a moment: not on the main thread. */
    fun refresh(context: Context) {
        val shortcuts = context.getSystemService(ShortcutManager::class.java)
        val there = shortcuts.pinnedShortcuts.map { it.id }.filter { it.startsWith(SHORTCUT) }.ifEmpty { return }
        shortcuts.updateShortcuts(look(context).filter { it.shortcut in there }.mapNotNull { shortcut(context, it) })
    }
}
