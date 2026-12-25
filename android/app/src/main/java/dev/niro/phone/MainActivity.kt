// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import dev.niro.phone.direct.DirectKeys
import dev.niro.phone.direct.DirectServer
import dev.niro.phone.direct.PendingPairing

/**
 * The app's one screen: whether the computer is connected, and a checklist of what Niro needs,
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
    private data class Computer(val name: String, val connected: Boolean, val relayed: Boolean, val screen: Int?, val fingerprint: String, val owner: Boolean)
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
    /** The card of the two rows above, gone when both are. */
    private lateinit var doors: LinearLayout
    private lateinit var footer: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dressWindow()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(28))
        }
        column.addView(header())
        connection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), 0, dp(22), dp(28)) // the slime has air of its own above it
            background = rounded(surface, 28)
        }
        slime = Slime(this)
        connection.addView(slime, LinearLayout.LayoutParams(dp(128), dp(128)))
        connectionTitle = text(22f, bold = true).apply { gravity = Gravity.CENTER }
        connectionDetail = text(13f).apply { gravity = Gravity.CENTER; setTextColor(soft); setPadding(0, dp(6), 0, 0) }
        connection.addView(connectionTitle)
        connection.addView(connectionDetail)
        primary = pill("Scan the code", main = true) { scan() }.apply { setPadding(dp(24), dp(12), dp(24), dp(12)) }
        connection.addView(primary, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(18) })
        column.addView(connection, block(top = 20))
        computersTitle = text(13f, bold = true).apply { text = "Your computer"; setTextColor(soft); setPadding(dp(16), 0, 0, dp(8)) }
        column.addView(computersTitle, block(top = 20))
        computerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(surface, 20) }
        column.addView(computerList, block())
        agentsRow = door("Agents", "Orca on your computer", AgentsActivity::class.java)
        meetingRow = door("Meeting", "Transcript, answers and notes from your computer", MeetingActivity::class.java)
        doors = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(surface, 20); clipToOutline = true; addView(agentsRow); addView(meetingRow) }
        column.addView(doors, block(top = 12))
        serversTitle = text(13f, bold = true).apply { text = "Servers"; setTextColor(soft); setPadding(dp(16), 0, 0, dp(8)); visibility = View.GONE }
        column.addView(serversTitle, block(top = 20))
        serverList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(surface, 20); visibility = View.GONE }
        column.addView(serverList, block())
        setupTitle = text(13f, bold = true).apply { text = "Setup"; setTextColor(soft); setPadding(dp(16), 0, 0, dp(8)) }
        column.addView(setupTitle, block(top = 20))
        checklist = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 20)
        }
        column.addView(checklist, block())
        column.addView(text(13f, bold = true).apply { text = "Help"; setTextColor(soft); setPadding(dp(16), 0, 0, dp(8)) }, block(top = 20))
        column.addView(help(), block())
        footer = text(13f).apply { setTextColor(soft); setPadding(dp(6), 0, dp(6), 0) }
        column.addView(footer, block(top = 20))

        setContentView(page(column))
        // Android 13 and later hide Niro's own notifications (the link's, Xiaomi's island) until this is allowed.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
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

    /** A row that opens another of Niro's screens. */
    private fun door(title: String, about: String, screen: Class<*>) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = ripple(rounded(0, 0), 0)
        isClickable = true; isFocusable = true; visibility = View.GONE
        contentDescription = "$title. $about"
        setOnClickListener { startActivity(Intent(this@MainActivity, screen)) }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(15f, bold = true).apply { text = title })
            addView(text(13f).apply { text = about; setTextColor(soft) })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(ImageView(context).apply { setImageResource(R.drawable.ic_set_chevron); imageTintList = android.content.res.ColorStateList.valueOf(soft) }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = -dp(6) }) // the arrow itself at the edge, not its box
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
            addView(text(22f, bold = true).apply { text = applicationInfo.loadLabel(packageManager) })
            addView(text(13f).apply { text = "Your phone, on your computer"; setTextColor(soft) })
        })
    }

    private fun render() {
        val connected = DirectServer.hasComputers
        val computers = computers()
        showComputers(computers)
        showServers()
        agentsRow.visibility = if (dev.niro.phone.direct.DirectAgents.available && dev.niro.phone.direct.DirectAgents.reachable(this)) View.VISIBLE else View.GONE
        meetingRow.visibility = if (dev.niro.phone.direct.DirectMeeting.live && dev.niro.phone.direct.DirectAgents.reachable(this)) View.VISIBLE else View.GONE
        doors.visibility = if (agentsRow.visibility == View.VISIBLE || meetingRow.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        // A pairing link opened while a computer is connected waits behind it: what's connected comes first.
        val pairing = PendingPairing.current?.takeUnless { it.expired }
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
        if (paired.isEmpty() && pairing == null) {
            mood = Slime.Mood.CURIOUS
            connectionTitle.text = "Pair with your computer"
            connectionDetail.text = "On your computer: Niro Devices in the island, then Pair a phone. " +
                "Scan the code it shows with this phone, on the same Wi-Fi."
            primary.visibility = View.VISIBLE
        } else if (pairing != null && !connected) {
            mood = Slime.Mood.LISTENING
            connectionTitle.text = "Pairing with ${pairing.name}…"
            connectionDetail.text = "Waiting for ${pairing.name} to connect. It takes a few seconds with both on the same Wi-Fi."
        } else if (connected) {
            mood = Slime.Mood.IDLE
            connectionTitle.text = when (now.size) {
                0 -> "Connected to your computer"
                1 -> "Connected to ${now[0].name}"
                else -> "Connected to ${now.size} computers"
            }
            val how = if (now.any { it.relayed }) "through your relay" else "on this network"
            connectionDetail.text = "Connected $how. Your notifications, what's playing, the clipboard and this phone's status are shared with it."
        } else {
            mood = Slime.Mood.SAD
            connectionTitle.text = paired.values.singleOrNull()?.let { "Waiting for $it" } ?: "Waiting for your computer"
            connectionDetail.text = if (dev.niro.phone.direct.DirectRelay.relay(this) != null)
                    "It connects by itself: on the same Wi-Fi as your computer, or from anywhere through your relay."
                else "Open Niro on your computer, with this phone on the same Wi-Fi. It connects by itself."
        }
        slime.mood = if (SystemClock.uptimeMillis() < greetUntil) greeting else mood
        val battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        row("Paired", paired.isNotEmpty(), "With ${paired.values.joinToString()}.", "Scan the code your computer shows to pair.")
        // Allowed, but the phone won't start it: Xiaomi's Autostart, off for every new app.
        val held = NotificationMirror.instance == null && NotificationMirror.allowed(this)
        row("Notifications", NotificationMirror.instance != null,
            "Your notifications and what's playing show on your computer.",
            if (held) "Allowed, but this phone stopped it. Turn on Autostart for Niro." else "Allow notification access so they can.",
            action = if (held) "Open" to ::openAutostart
                else "Allow" to { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        islandRow()
        val relay = dev.niro.phone.direct.DirectRelay.relay(this)
        // A scanned code is a link to Niro's website: Android opens it here only once the user allows it.
        if (Build.VERSION.SDK_INT >= 31) {
            val links = getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
                .getDomainVerificationUserState(packageName)?.hostToStateMap.orEmpty()
            val opens = links.values.any { it != android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE }
            row("Opens pairing codes", opens, "A code scanned from your computer opens Niro.",
                "Let Niro open your computer's pairing codes: Add link, then tick ${links.keys.firstOrNull() ?: "the site"}.",
                action = "Allow" to { startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:$packageName"))) })
        }
        row("Away from home", relay != null,
            "Reachable from other networks through your relay.",
            "Only on the same Wi-Fi. A relay set on your computer (niro-phone relay set) reaches it from anywhere.")
        watchRow()
        row("Runs in the background", battery,
            "Android won't pause Niro.", "Android may pause Niro, and your computer loses touch with it.",
            action = "Allow" to {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            })
        showRows()
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        footer.text = "Version $version · Based on Nearside, © The Nearside contributors · AGPL-3.0"
    }

    /** Every computer paired with this phone, the connected ones first. */
    private fun computers(): List<Computer> {
        val online = DirectServer.sessions.associate { it.fingerprint to it.relayed }
        val screens = dev.niro.phone.direct.DirectScreen.all(this).associate { it.fingerprint to it.local }
        return DirectKeys.paired(this).map { (fingerprint, name) ->
            Computer(name, connected = fingerprint in online, relayed = online[fingerprint] == true, screen = screens[fingerprint],
                fingerprint = fingerprint, owner = DirectKeys.isOwner(this, fingerprint))
        }.sortedWith(compareBy({ !it.connected }, { it.name.lowercase() }))
    }

    /** Niro's issues, not Nearside's: problems with this fork go to its own repository. */
    private fun help() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(surface, 20)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        isClickable = true
        isFocusable = true
        contentDescription = "Report a problem. Open an issue for Niro Control on GitHub. Opens in your browser."
        setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/nerufuyo/niro-control/issues"))) }
        addView(text(15f, bold = true).apply { text = "Report a problem" })
        addView(text(13f).apply { text = "Open an issue for Niro Control on GitHub."; setTextColor(soft) })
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
            val colour = when { !server.optBoolean("ok") -> IslandTokens.ERROR; server.optBoolean("warn") -> IslandTokens.WARNING; else -> IslandTokens.SUCCESS }
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                contentDescription = "${server.optString("name")}: ${server.optString("line")}"
            }
            line.addView(View(this).apply { background = rounded(colour, 5) }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { topMargin = dp(6) })
            line.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
                addView(text(15f, bold = true).apply { text = server.optString("name") })
                addView(text(13f).apply { text = server.optString("line"); setTextColor(soft) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            serverList.addView(line)
            if (i < list.length() - 1) serverList.addView(View(this).apply { setBackgroundColor(divider) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(40); marginEnd = dp(16) })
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
                !computer.connected -> "Paired"
                computer.relayed -> "Connected through your relay"
                else -> "Connected on this network"
            }
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                contentDescription = "${computer.name}, ${setup.lowercase()}, ${if (computer.connected) "connected" else "not connected right now"}"
            }
            line.addView(ImageView(this).apply { setImageResource(if (computer.connected) R.drawable.ic_status_ok else R.drawable.ic_status_off) },
                LinearLayout.LayoutParams(dp(22), dp(22)))
            line.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
                addView(text(15f, bold = true).apply { text = if (computer.owner) "${computer.name} · Owner" else computer.name })
                addView(text(13f).apply {
                    text = if (computer.connected) setup else "$setup. Not connected right now."
                    setTextColor(soft)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            computerList.addView(line)
            // What can be done with it: its screen, if it shares it, and unpairing.
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(52), 0, dp(16), dp(16)) }
            computer.screen?.let { port ->
                actions.addView(pill("Open screen", main = true) { openScreen(port) }.apply { contentDescription = "Open ${computer.name}'s screen" },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
            }
            actions.addView(pill("Unpair", quiet = true) { unpair(computer.fingerprint, computer.name) })
            computerList.addView(actions)
            if (i < computers.size - 1) computerList.addView(View(this).apply { setBackgroundColor(divider) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(52); marginEnd = dp(16) })
        }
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
    @android.annotation.SuppressLint("MissingPermission") // the name: in runCatching
    private fun watchRow() {
        val watch = if (Watch.allowed(this)) Watch.chosen(this) else null
        row("Watch", watch != null,
            "${runCatching { watch?.name }.getOrNull()} shows on your computer.", "Pick your watch to see its battery on your computer.",
            action = (if (watch != null) "Change" else "Choose") to ::chooseWatch, keepAction = true)
    }

    @android.annotation.SuppressLint("MissingPermission") // the names: in runCatching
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
            setPadding(dp(16), dp(if (quiet) 12 else 16), dp(16), dp(if (quiet) 12 else 16))
            contentDescription = "$title: ${if (ok) okText else todoText}"
        }
        line.addView(ImageView(this).apply { setImageResource(if (ok) R.drawable.ic_status_ok else R.drawable.ic_status_todo) },
            LinearLayout.LayoutParams(dp(26), dp(26)))
        line.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
            addView(text(15f, bold = true).apply { text = title; if (quiet) setTextColor(soft) })
            if (!quiet) addView(text(13f).apply { text = if (ok) okText else todoText; setTextColor(soft); setPadding(0, dp(2), 0, 0) })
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
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(56); marginEnd = dp(16) })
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

}
