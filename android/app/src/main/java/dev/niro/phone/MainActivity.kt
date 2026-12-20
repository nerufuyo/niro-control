// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectServer
import dev.niro.phone.direct.PendingPairing
import dev.niro.phone.direct.PhoneUpdate
import dev.niro.phone.link.HelperConnection

/**
 * The app's one screen: whether the Mac is connected, and a checklist of what Niro needs,
 * with a button wherever the user has something to do. Follows light and dark mode and keeps
 * clear of the system bars (the app draws edge to edge).
 */
class MainActivity : NiroScreen() {
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    private lateinit var connection: LinearLayout
    private lateinit var connectionTitle: TextView
    private lateinit var connectionDetail: TextView
    /** Every computer set up with this phone: name, setup, and whether it's connected now. */
    private lateinit var computersTitle: TextView
    private lateinit var setupTitle: TextView
    private lateinit var computerList: LinearLayout
    private var shownComputers: List<Computer> = emptyList()
    /** [screen]: the port here for its shared screen (DirectScreen), if it shares it. */
    private data class Computer(val name: String, val full: Boolean, val connected: Boolean, val relayed: Boolean = false, val screen: Int? = null,
                                val fingerprint: String? = null, val owner: Boolean = false)
    private lateinit var slime: Slime
    /** The one thing to do, under the slime: scan a computer's code while none is paired. */
    private lateinit var primary: TextView
    /** Paired and connected computers last time: one more of either greets for a moment. */
    private var before: Pair<Int, Int>? = null
    private var greeting = Slime.Mood.IDLE
    private var greetUntil = 0L
    private lateinit var checklist: LinearLayout
    /** The computer's servers (DirectServers), rebuilt when a reading changes. */
    private lateinit var serversTitle: TextView
    private lateinit var serverList: LinearLayout
    private var shownServers = ""
    private lateinit var agentsRow: LinearLayout
    private lateinit var meetingRow: LinearLayout
    /** Nearside's guides are about Wireless debugging: the setup without it shows Niro's own help instead. */
    private lateinit var guides: List<View>
    private lateinit var help: List<View>
    private lateinit var footer: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dressWindow()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        column.addView(header())
        connection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(6), dp(22), dp(24))
            background = rounded(surface, 28)
        }
        slime = Slime(this)
        connection.addView(slime, LinearLayout.LayoutParams(dp(156), dp(156)))
        connectionTitle = text(22f, bold = true).apply { gravity = Gravity.CENTER }
        connectionDetail = text(15f).apply { gravity = Gravity.CENTER; setTextColor(soft); setPadding(0, dp(6), 0, 0) }
        connection.addView(connectionTitle)
        connection.addView(connectionDetail)
        primary = pill("Scan the code", brick = true) { scan() }.apply { setPadding(dp(24), dp(12), dp(24), dp(12)) }
        connection.addView(primary, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(18) })
        column.addView(connection, block(top = 20))
        computersTitle = text(15f, bold = true).apply { text = "Your computer"; setTextColor(soft); setPadding(dp(6), 0, 0, dp(8)) }
        column.addView(computersTitle, block(top = 28))
        computerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(surface, 22) }
        column.addView(computerList, block())
        agentsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(surface, 22)
            setPadding(dp(18), dp(12), dp(16), dp(12))
            visibility = View.GONE
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(16f, bold = true).apply { text = "Agents" })
                addView(text(13.5f).apply { text = "Orca on your computer"; setTextColor(soft) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(pill("Open") { startActivity(Intent(this@MainActivity, AgentsActivity::class.java)) })
        }
        column.addView(agentsRow, block(top = 28))
        meetingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(surface, 22)
            setPadding(dp(18), dp(12), dp(16), dp(12))
            visibility = View.GONE
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(16f, bold = true).apply { text = "Meeting" })
                addView(text(13.5f).apply { text = "Transcript, answers and notes from your computer"; setTextColor(soft) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(pill("Open") { startActivity(Intent(this@MainActivity, MeetingActivity::class.java)) })
        }
        column.addView(meetingRow, block(top = 12))
        serversTitle = text(15f, bold = true).apply { text = "Servers"; setTextColor(soft); setPadding(dp(6), 0, 0, dp(8)); visibility = View.GONE }
        column.addView(serversTitle, block(top = 28))
        serverList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(surface, 22); visibility = View.GONE }
        column.addView(serverList, block())
        setupTitle = text(15f, bold = true).apply { text = "Setup"; setTextColor(soft); setPadding(dp(6), 0, 0, dp(8)) }
        column.addView(setupTitle, block(top = 28))
        checklist = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 22)
        }
        column.addView(checklist, block())
        // Guides on the website (the same list as the computers' Settings): opened in the browser.
        guides = listOf(text(15f, bold = true).apply { text = "Guides"; setTextColor(soft); setPadding(dp(6), 0, 0, dp(8)) }, guideList(Guides.all))
        help = listOf(text(15f, bold = true).apply { text = "Help"; setTextColor(soft); setPadding(dp(6), 0, 0, dp(8)) },
            guideList(listOf(NIRO_HELP)))
        for (views in listOf(guides, help)) {
            column.addView(views[0], block(top = 28))
            column.addView(views[1], block())
        }
        footer = text(13f).apply { setTextColor(soft); setPadding(dp(6), 0, dp(6), 0) }
        column.addView(footer, block(top = 20))

        setContentView(page(column))
    }

    override fun onResume() {
        super.onResume()
        // Some phones (Xiaomi's Autostart) drop the boot and update broadcasts: opening the app
        // puts the listener back for its paired computers.
        if (dev.niro.phone.direct.DirectKeys.isOn(this) && dev.niro.phone.direct.DirectKeys.paired(this).isNotEmpty()) {
            dev.niro.phone.direct.DirectServer.start(this)
        }
        NotificationMirror.wake(this)
        dev.niro.phone.direct.DirectServers.watch(true)
        handler.post(refresh)
    }

    override fun onPause() {
        dev.niro.phone.direct.DirectServers.watch(false)
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun header() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            background = rounded(0xFF1C1C1F.toInt(), 14)
            if (dark) (background as GradientDrawable).setStroke(dp(1), 0xFF3A3A40.toInt())
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(-dp(6), -dp(6), -dp(6), -dp(6))
            clipToOutline = true
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(text(20f, bold = true).apply { text = applicationInfo.loadLabel(packageManager) })
            addView(text(13.5f).apply { text = "Your phone, on your ${Desktop.name(this@MainActivity)}"; setTextColor(soft) })
        })
    }

    /** The setup without Wireless debugging: the user allows each part here (nothing grants it over adb). */
    private val simple get() = DirectKeys.isOn(this) && HelperConnection.helper == null

    private fun render() {
        val linked = HelperConnection.helper != null
        val connected = HelperConnection.macConnected
        // Every computer by name: through the helper (Wireless debugging) and directly.
        val computers = computers()
        showComputers(computers)
        showServers()
        agentsRow.visibility = if (dev.niro.phone.direct.DirectAgents.available && dev.niro.phone.direct.DirectAgents.reachable(this)) View.VISIBLE else View.GONE
        meetingRow.visibility = if (dev.niro.phone.direct.DirectMeeting.live && dev.niro.phone.direct.DirectAgents.reachable(this)) View.VISIBLE else View.GONE
        // A pairing link opened while a computer is connected waits behind it: what's connected comes first.
        val pairing = PendingPairing.current?.takeUnless { it.expired }
        guides.forEach { it.visibility = if (simple) View.GONE else View.VISIBLE }
        help.forEach { it.visibility = if (simple) View.VISIBLE else View.GONE }
        val paired = DirectKeys.paired(this)
        val now = computers.filter { it.connected }
        val counts = paired.size to now.size
        before?.let { (pairedBefore, onlineBefore) ->
            val greet = if (counts.first > pairedBefore) Slime.Mood.LOVE else if (counts.second > onlineBefore) Slime.Mood.HAPPY else null
            if (greet != null) { greeting = greet; greetUntil = SystemClock.uptimeMillis() + 4000 }
        }
        before = counts
        primary.visibility = View.GONE
        val mood: Slime.Mood
        if (simple && paired.isEmpty() && pairing == null) {
            mood = Slime.Mood.CURIOUS
            connectionTitle.text = "Pair with your ${Desktop.name(this@MainActivity)}"
            connectionDetail.text = "On your ${Desktop.name(this@MainActivity)}: Niro Devices in the island, then Pair a phone. " +
                "Scan the code it shows with this phone, on the same Wi-Fi."
            primary.visibility = View.VISIBLE
        } else if (pairing != null && !connected) {
            mood = Slime.Mood.LISTENING
            connectionTitle.text = "Pairing with ${pairing.name}…"
            connectionDetail.text = "Waiting for ${pairing.name} to connect. It takes a few seconds with both on the same Wi-Fi."
        } else if (connected) {
            mood = Slime.Mood.IDLE
            connectionTitle.text = when (now.size) {
                0 -> "Connected to your ${Desktop.name(this@MainActivity)}"
                1 -> "Connected to ${now[0].name}"
                else -> "Connected to ${now.size} computers"
            }
            connectionDetail.text = if (simple) {
                val how = if (now.any { it.relayed }) "through your relay" else "on this network"
                "Connected $how. Your notifications, what's playing, the clipboard and this phone's status are shared with it."
            } else "Your clipboard, notifications, messages and apps are shared with it. There's nothing to do here."
        } else {
            mood = Slime.Mood.SAD
            connectionTitle.text = paired.values.singleOrNull()?.let { "Waiting for $it" } ?: "Waiting for your ${Desktop.name(this@MainActivity)}"
            connectionDetail.text = if (simple && dev.niro.phone.direct.DirectRelay.relay(this) != null)
                    "It connects by itself: on the same Wi-Fi as your ${Desktop.name(this@MainActivity)}, or from anywhere through your relay."
                else if (simple) "Open Niro on your ${Desktop.name(this@MainActivity)}, with this phone on the same Wi-Fi. It connects by itself."
                else "Open Niro on your ${Desktop.name(this@MainActivity)}, with this phone on the same Wi-Fi or plugged in by USB. It connects by itself."
        }
        slime.mood = if (SystemClock.uptimeMillis() < greetUntil) greeting else mood
        if (simple) return renderSimple()

        val battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val wireless = AdbWifi.isEnabled()
        row("Set up by your ${Desktop.name(this@MainActivity)}", AdbWifi.canWrite(this),
            "Your ${Desktop.name(this@MainActivity)} gave Niro what it needs.", "Pair with Niro on your ${Desktop.name(this@MainActivity)} to finish setup.")
        row("Wireless debugging", wireless ?: false,
            "On, so your ${Desktop.name(this@MainActivity)} can reach this phone over Wi-Fi.",
            if (wireless == null) "Shown once your ${Desktop.name(this@MainActivity)} has connected." else "Off. Your ${Desktop.name(this@MainActivity)} reconnects over USB, or turn it on in Developer options.")
        row("Linked to the helper", linked,
            "The helper started by your ${Desktop.name(this@MainActivity)} is running on this phone.", "It starts when your ${Desktop.name(this@MainActivity)} connects.")
        row("Notifications", NotificationMirror.instance != null,
            "Your notifications show on your ${Desktop.name(this@MainActivity)}.", "Allow notification access so they can.",
            action = "Allow" to { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        islandRow()
        // An update a computer sent that hasn't been installed yet (refused, or not now).
        PhoneUpdate.ready(this)?.let { _ ->
            row("Update ready", false, "", PhoneUpdate.HELP, action = "Install" to { PhoneUpdate.install(this) })
        }
        watchRow(Desktop.name(this))
        row("Runs in the background", battery,
            "Android won't pause Niro.", "Android may pause Niro, and your ${Desktop.name(this@MainActivity)} loses touch with it.",
            action = "Allow" to {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            })
        showRows()

        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        footer.text = "Last event: ${Status.lastEvent}\nVersion $version · Based on Nearside, © The Nearside contributors · AGPL-3.0"
    }

    /**
     * Every computer set up with this phone: those connected through the helper (Wireless
     * debugging) and directly, and those paired but away. Computers seen through the helper are
     * remembered by name (the app learns of them only while they're connected).
     */
    private fun computers(): List<Computer> {
        val prefs = getSharedPreferences("computers", MODE_PRIVATE)
        val viaHelper = runCatching {
            val list = org.json.JSONArray(HelperConnection.helper!!.computers())
            (0 until list.length()).map { list.getJSONObject(it).optString("name") }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
        val known = prefs.getStringSet("helper", emptySet()).orEmpty()
        if (!known.containsAll(viaHelper)) prefs.edit().putStringSet("helper", known + viaHelper).apply()
        val direct = DirectServer.sessions.associate { it.fingerprint to it.relayed }
        val screens = dev.niro.phone.direct.DirectScreen.all(this).associate { it.fingerprint to it.local }
        val all = (known + viaHelper).map { Computer(it, full = true, connected = it in viaHelper) } +
            DirectKeys.paired(this).map { (fingerprint, name) ->
                Computer(name, full = false, connected = fingerprint in direct, relayed = direct[fingerprint] == true, screen = screens[fingerprint],
                    fingerprint = fingerprint, owner = DirectKeys.isOwner(this, fingerprint))
            }
        // One row per name: the way it's connected now, if it is.
        return all.groupBy { it.name }.map { (_, same) -> same.firstOrNull { it.connected } ?: same.first() }
            .sortedWith(compareBy({ !it.connected }, { it.name.lowercase() }))
    }

    /** Each guide as a line, title and summary, opening it in the browser. */
    private fun guideList(all: List<Guides.Guide>): LinearLayout {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(surface, 22) }
        all.forEachIndexed { i, guide ->
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(12), dp(16), dp(12))
                isClickable = true
                isFocusable = true
                contentDescription = "${guide.title}. ${guide.summary} Opens in your browser."
                setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(guide.url))) }
            }
            line.addView(text(15f, bold = true).apply { text = guide.title })
            line.addView(text(13.5f).apply { text = guide.summary; setTextColor(soft) })
            list.addView(line)
            if (i < all.size - 1) list.addView(View(this).apply { setBackgroundColor(divider) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(18) })
        }
        return list
    }

    /** Each server: a dot (green fine, amber nearly full, red unreachable), its name and its reading. */
    private fun showServers() {
        val list = dev.niro.phone.direct.DirectServers.list
        if (list.toString() == shownServers) return
        shownServers = list.toString()
        serversTitle.visibility = if (list.length() == 0) View.GONE else View.VISIBLE
        serverList.visibility = serversTitle.visibility
        serverList.removeAllViews()
        for (i in 0 until list.length()) {
            val server = list.optJSONObject(i) ?: continue
            val colour = when { !server.optBoolean("ok") -> 0xFFFF453A.toInt(); server.optBoolean("warn") -> 0xFFFF9F0A.toInt(); else -> 0xFF30D158.toInt() }
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(18), dp(12), dp(16), dp(12))
                contentDescription = "${server.optString("name")}: ${server.optString("line")}"
            }
            line.addView(View(this).apply { background = rounded(colour, 5) }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { topMargin = dp(6) })
            line.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
                addView(text(15f, bold = true).apply { text = server.optString("name") })
                addView(text(13.5f).apply { text = server.optString("line"); setTextColor(soft) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            serverList.addView(line)
            if (i < list.length() - 1) serverList.addView(View(this).apply { setBackgroundColor(divider) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(42) })
        }
    }

    /** The computers, each with its setup and a check (connected) or a cross (away); rebuilt only on a change. */
    private fun showComputers(computers: List<Computer>) {
        computersTitle.visibility = if (computers.isEmpty()) View.GONE else View.VISIBLE
        computerList.visibility = computersTitle.visibility
        if (computers == shownComputers) return
        shownComputers = computers
        computerList.removeAllViews()
        computers.forEachIndexed { i, computer ->
            val setup = when {
                computer.full -> "With Wireless debugging"
                !computer.connected -> "Paired"
                computer.relayed -> "Connected through your relay"
                else -> "Connected on this network"
            }
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(12), dp(16), dp(12))
                contentDescription = "${computer.name}, ${setup.lowercase()}, ${if (computer.connected) "connected" else "not connected right now"}"
            }
            line.addView(ImageView(this).apply { setImageResource(if (computer.connected) R.drawable.ic_status_ok else R.drawable.ic_status_off) },
                LinearLayout.LayoutParams(dp(22), dp(22)))
            line.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
                addView(text(15f, bold = true).apply { text = if (computer.owner) "${computer.name} · Owner" else computer.name })
                addView(text(13.5f).apply {
                    text = if (computer.connected) setup else "$setup. Not connected right now."
                    setTextColor(soft)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            computerList.addView(line)
            // What can be done with it: its screen, if it shares it, and unpairing.
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(54), 0, dp(16), dp(14)) }
            computer.screen?.let { port ->
                actions.addView(pill("Open screen", brick = true) { openScreen(port) }.apply { contentDescription = "Open ${computer.name}'s screen" },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
            }
            computer.fingerprint?.let { fingerprint -> actions.addView(pill("Unpair", quiet = true) { unpair(fingerprint, computer.name) }) }
            if (actions.childCount > 0) computerList.addView(actions)
            if (i < computers.size - 1) computerList.addView(View(this).apply { setBackgroundColor(divider) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(54) })
        }
    }

    private fun renderSimple() {
        val computer = Desktop.name(this)
        val battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val paired = DirectKeys.paired(this).values
        row("Paired", paired.isNotEmpty(), "With ${paired.joinToString()}.", "Scan the code your $computer shows to pair.")
        if (PhoneUpdate.ready(this) != null) row("Update ready", false, "", PhoneUpdate.HELP,
            action = "Install" to { PhoneUpdate.install(this) })
        // Allowed, but the phone won't start it: Xiaomi's Autostart, off for every new app.
        val held = NotificationMirror.instance == null && NotificationMirror.allowed(this)
        row("Notifications", NotificationMirror.instance != null,
            "Your notifications, calls and what's playing show on your $computer.",
            if (held) "Allowed, but this phone stopped it. Turn on Autostart for Niro." else "Allow notification access so they can.",
            action = if (held) "Open" to ::openAutostart
                else "Allow" to { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        islandRow()
        // Texts, photos, calls and files are Nearside's Mac features: Niro's computer side doesn't take them, so
        // nothing is asked for them here.
        val relay = dev.niro.phone.direct.DirectRelay.relay(this)
        // A scanned code is a link to Niro's website: Android opens it here only once the user allows it.
        if (Build.VERSION.SDK_INT >= 31) {
            val links = getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
                .getDomainVerificationUserState(packageName)?.hostToStateMap.orEmpty()
            val opens = links.values.any { it != android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE }
            row("Opens pairing codes", opens, "A code scanned from your $computer opens Niro.",
                "Let Niro open your $computer's pairing codes: Add link, then tick ${links.keys.firstOrNull() ?: "the site"}.",
                action = "Allow" to { startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:$packageName"))) })
        }
        row("Away from home", relay != null,
            "Reachable from other networks through your relay.",
            "Only on the same Wi-Fi. A relay set on your $computer (niro-phone relay set) reaches it from anywhere.")
        watchRow(computer)
        row("Runs in the background", battery,
            "Android won't pause Niro.", "Android may pause Niro, and your $computer loses touch with it.",
            action = "Allow" to {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            })
        showRows()
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        footer.text = "Version $version · Based on Nearside, © The Nearside contributors · AGPL-3.0"
    }

    /**
     * The Dynamic Island on this phone's own screen. On Xiaomi's it is the system's island ("Focus
     * notifications" allowed for Niro); elsewhere a window of ours ("Display over other apps").
     */
    private fun islandRow() {
        val listening = NotificationMirror.instance != null
        val mode = Island.mode(this)
        row("Dynamic Island", listening && mode != Island.Mode.OFF,
            if (mode == Island.Mode.NATIVE) "Your phone's own island shows calls, notifications and music."
                else "Calls, notifications and music show at the top of this screen.",
            when {
                !listening -> "Allow notification access first."
                else -> "Allow \"Display over other apps\" to show calls, notifications and music at the top of this screen."
            },
            action = if (!listening) null else if (mode == Island.Mode.OFF) "Allow" to {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else "Settings" to { startActivity(Intent(this, IslandSettingsActivity::class.java)) }, keepAction = true)
    }

    /** Optional: the watch whose link and battery the computer shows. */
    private fun watchRow(computer: String) {
        val watch = if (Watch.allowed(this)) Watch.chosen(this) else null
        row("Watch", watch != null,
            "${runCatching { watch?.name }.getOrNull()} shows on your $computer.", "Pick your watch to see its battery on your $computer.",
            action = (if (watch != null) "Change" else "Choose") to ::chooseWatch, keepAction = true)
    }

    private fun chooseWatch() {
        if (!Watch.allowed(this)) return requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 1)
        val devices = Watch.paired(this)
        val names = devices.map { runCatching { it.name }.getOrNull() ?: it.address }
        AlertDialog.Builder(this).setTitle("Your watch")
            .setItems((names + "None").toTypedArray()) { _, i ->
                Watch.choose(this, devices.getOrNull(i)?.address)
                PhoneStatus.watchChanged()
                render()
            }.show()
    }

    /** Xiaomi's list of apps that may start by themselves; the app's own settings on other phones. */
    private fun openAutostart() {
        val xiaomi = Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        runCatching { startActivity(xiaomi) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    /** The checklist lines of this render: [showRows] puts what needs doing first. */
    private val lines = mutableListOf<Pair<Boolean, View>>()

    /**
     * One checklist line: its state, what it means, and a button when there's something to do. A line that
     * is done stays quiet (its name only) unless it keeps a button.
     */
    private fun row(title: String, ok: Boolean, okText: String, todoText: String,
                    action: Pair<String, () -> Unit>? = null, keepAction: Boolean = false) {
        val quiet = ok && !(keepAction && action != null)
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(if (quiet) 12 else 16), dp(16), dp(if (quiet) 12 else 16))
            contentDescription = "$title: ${if (ok) okText else todoText}"
        }
        line.addView(ImageView(this).apply { setImageResource(if (ok) R.drawable.ic_status_ok else R.drawable.ic_status_todo) },
            LinearLayout.LayoutParams(dp(26), dp(26)))
        line.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
            addView(text(16f, bold = true).apply { text = title; if (quiet) setTextColor(soft) })
            if (!quiet) addView(text(14f).apply { text = if (ok) okText else todoText; setTextColor(soft); setPadding(0, dp(2), 0, 0) })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if ((!ok || keepAction) && action != null) line.addView(pill(action.first, onClick = action.second))
        lines += ok to line
    }

    /** What needs doing first, then what's done; the heading says how many are left. */
    private fun showRows() {
        val todo = lines.count { !it.first }
        setupTitle.text = if (todo == 0) "Setup · all set" else "Setup · $todo to do"
        checklist.removeAllViews()
        lines.sortedBy { it.first }.forEachIndexed { i, (_, line) ->
            if (i > 0) checklist.addView(View(this).apply { setBackgroundColor(divider) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(58) })
            checklist.addView(line)
        }
        lines.clear()
    }

    /** The phone's own code scanner, then its camera (which reads codes on most phones), then Google Lens. */
    private fun scan() {
        val launch = { pkg: String -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg) }
        for (intent in listOf(launch("com.xiaomi.scanner"), Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), launch("com.google.ar.lens"))) {
            if (runCatching { startActivity(intent) }.isSuccess) return
        }
    }

    /** Asks first: the computer can't reach this phone afterwards until it pairs again. */
    private fun unpair(fingerprint: String, name: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Unpair $name?")
            .setMessage("$name stops reaching this phone, and forgets it too if the two are connected now. " +
                "To use it again, pair from its Niro Devices page.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Unpair") { _, _ ->
                DirectServer.unpair(this, fingerprint)
                render()
            }
            .show()
    }

    /** The computer's screen in a remote desktop app (Windows App takes rdp: links), at DirectScreen's port. */
    private fun openScreen(port: Int) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("rdp://full%20address=s:127.0.0.1:$port"))) }.onFailure {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.microsoft.rdc.androidx"))) }
        }
    }

    private companion object {
        /** Niro's issues, not Nearside's: problems with this fork go to its own repository. */
        val NIRO_HELP = Guides.Guide("niro", "Report a problem", "Open an issue for Niro Control on GitHub.",
            "https://github.com/nerufuyo/niro-control/issues")
    }
}
