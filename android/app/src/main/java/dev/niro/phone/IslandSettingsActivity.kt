// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Switch
import dev.niro.phone.bridge.IslandSettings
import dev.niro.phone.bridge.Profile
import dev.niro.phone.bridge.Quiet
import dev.niro.phone.bridge.IslandSettings.Feature

/**
 * What the Dynamic Island shows and for which apps, and a button for each kind to see it work: the
 * sample is a real notification of Niro's own, so it takes the whole way a notification takes.
 */
class IslandSettingsActivity : NiroScreen() {
    private val settings by lazy { IslandSettings(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val manager by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dressWindow()
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(replies, IntentFilter(REPLY), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(replies, IntentFilter(REPLY))
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(32)) }

        // Header: back, the title, and which island draws.
        column.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(24f).apply {
                text = "‹"; gravity = Gravity.CENTER; background = ripple(rounded(surface, 99), 99); contentDescription = "Back"
                isClickable = true; isFocusable = true; setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(text(24f, bold = true).apply { text = "Dynamic Island"; setPadding(dp(14), 0, 0, 0) })
        })
        val mode = Island.mode(this)
        column.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(16), 0, 0)
            addView(View(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (mode == Island.Mode.OFF) 0xFFF5A623.toInt() else 0xFF34C759.toInt()) }
            }, LinearLayout.LayoutParams(dp(8), dp(8)))
            addView(text(14.5f).apply {
                setTextColor(soft); setPadding(dp(10), 0, 0, 0)
                text = when (mode) {
                    Island.Mode.NATIVE -> "Drawn by your phone's own island"
                    Island.Mode.OVERLAY -> "Drawn by Niro at the top of the screen"
                    Island.Mode.OFF -> "Off: allow it from Niro's setup first"
                }
            })
        })

        column.addView(heading("Profile"), block(top = 24))
        column.addView(profileCard(), block())

        column.addView(heading("Focus timer"), block(top = 24))
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 24)
            setPadding(dp(18), dp(14), dp(14), dp(14))
            addView(text(13.5f).apply { text = "25 minutes of focus, then 5 of rest, again and again until you stop it. The island shows the time left and says when each part ends."; setTextColor(soft); setPadding(0, 0, dp(4), dp(10)) })
            addView(LinearLayout(context).apply {
                addView(pill("Start") { NotificationMirror.instance?.pomodoro(true) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
                addView(pill("Stop") { NotificationMirror.instance?.pomodoro(false) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
        }, block())

        column.addView(heading("Look"), block(top = 24))
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 24)
            if (HyperIsland.supported()) {
                addView(row("Use the phone's own island", "HyperOS draws it: no gestures, replies or second activity.", settings.system) { settings.system = it; redraw() })
                addView(divider())
            }
            addView(row("Always show", "A small pill stays round the camera when nothing is happening.", settings.always) { settings.always = it; redraw() })
            addView(divider())
            addView(row("Below the status bar", "The closed pill sits under the bar, where it can be tapped and swiped.", settings.below) { settings.below = it; redraw() })
            addView(divider())
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(13), dp(16), dp(13))
                addView(text(16f, bold = true).apply { text = "Over the status bar" })
                addView(text(13.5f).apply {
                    text = if (IslandOnTop.instance != null) "On: the icons the pill covers are hidden, and it takes taps."
                        else "Hides only the icons the pill covers, and lets you tap it. Android allows this only to an accessibility service; Niro's reads nothing from the screen. Some bank apps refuse to run while one is on."
                    setTextColor(soft); setPadding(0, dp(2), dp(8), dp(10))
                })
                addView(pill(if (IslandOnTop.instance != null) "Turn off" else "Turn on") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            })
        }, block())
        if (!Settings.canDrawOverlays(this)) column.addView(pill("Let Niro draw the island") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }, block())

        column.addView(heading("Show"), block(top = 24))
        column.addView(card(listOf(Feature.ALERTS, Feature.CALLS, Feature.MUSIC, Feature.PROGRESS, Feature.TIMERS, Feature.NAVIGATION, Feature.DELIVERY, Feature.PROMOS, Feature.DEVICES, Feature.CHARGING)), block())
        column.addView(heading("Buttons for what a message holds"), block(top = 24))
        column.addView(card(listOf(Feature.OTP, Feature.LINKS, Feature.PHONES, Feature.TRACKING, Feature.DIRECTIONS)) {
            addView(divider())
            addView(row("Hide codes", "The code is masked in the text, and the button says \"Copy code\".", settings.hideCode) { settings.hideCode = it })
        }, block())

        column.addView(heading("While the island is on"), block(top = 24))
        column.addView(card(listOf(Feature.BANNERS), after = { applyQuiet() }), block())
        if (!Quiet.allowed(this)) column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(10), dp(6), 0)
            val command = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
            addView(text(13.5f).apply {
                text = "This needs one permission, given once from a computer with the phone plugged in (USB debugging on):\n$command"
                setTextColor(soft)
            })
            addView(pill("Copy command") {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", command))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }, block())

        column.addView(heading("Try it"), block(top = 24))
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 22)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addView(text(14f).apply { text = "Niro steps aside first: a phone draws an app's island only while the app is off screen."; setTextColor(soft); setPadding(dp(4), 0, dp(4), dp(10)) })
            listOf(listOf("Message" to ::tryMessage, "Code" to ::tryCode, "Link" to ::tryLink),
                listOf("Download" to ::tryDownload, "Timer" to ::tryTimer, "Route" to ::tryRoute), listOf("Song" to ::tryMusic, "Order" to ::tryOrder)).forEach { line ->
                addView(LinearLayout(context).apply {
                    line.forEach { (label, run) ->
                        addView(pill(label) { go(run) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
                    }
                })
            }
        }, block())

        column.addView(heading("Apps"), block(top = 24))
        column.addView(appsCard(), block())

        setContentView(page(column))
    }

    /** One row for each profile, the chosen one ticked; what it turns off wins over the switches below. */
    private fun profileCard(): LinearLayout {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(surface, 24) }
        val ticks = HashMap<Profile, TextView>()
        Profile.entries.forEachIndexed { i, p ->
            if (i > 0) card.addView(divider())
            card.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(13), dp(16), dp(13))
                isClickable = true; isFocusable = true
                background = ripple(rounded(Color.TRANSPARENT, 0), 24)
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(16f, bold = true).apply { text = p.title })
                    addView(text(13.5f).apply { text = p.about; setTextColor(soft); setPadding(0, dp(2), dp(8), 0) })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                ticks[p] = text(20f, bold = true).apply { text = "✓"; setTextColor(Brand.BRICK); visibility = if (settings.profile == p) View.VISIBLE else View.INVISIBLE }
                addView(ticks.getValue(p))
                contentDescription = "${p.title}. ${p.about}"
                setOnClickListener { settings.profile = p; ticks.forEach { (q, t) -> t.visibility = if (q == p) View.VISIBLE else View.INVISIBLE }; redraw() }
            })
        }
        return card
    }

    private fun redraw() { NotificationMirror.instance?.redrawIsland(); applyQuiet() }

    private fun heading(label: String) = text(14f, bold = true).apply { text = label.uppercase(); setTextColor(soft); letterSpacing = 0.06f; setPadding(dp(6), 0, 0, dp(8)) }

    private fun divider() = View(this).apply { setBackgroundColor(divider) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(18) } }

    private fun card(features: List<Feature>, after: () -> Unit = {}, more: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(surface, 24)
        features.forEachIndexed { i, f ->
            if (i > 0) addView(divider())
            addView(row(f.title, f.about, settings.on(f)) { settings.set(f, it); after() })
        }
        more()
    }

    /** The phone's own banner and icons follow the switches at once (only while the island is up). */
    private fun applyQuiet() = Quiet.apply(this, NotificationMirror.instance != null && Island.mode(this) != Island.Mode.OFF)

    /** A switch in Niro's colour: brick when on, a quiet grey when off. */
    private fun switch(on: Boolean, label: String, change: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = on
        contentDescription = label
        // The track is drawn here: the system's is see-through and turns any colour muddy.
        fun track(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(99).toFloat(); setSize(dp(46), dp(26)) }
        trackDrawable = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), track(Brand.BRICK))
            addState(intArrayOf(), track(if (dark) 0xFF4A4A52.toInt() else 0xFFC9CACF.toInt()))
        }
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        setOnCheckedChangeListener { _, value -> change(value) }
    }

    private fun row(title: String, about: String, on: Boolean, change: (Boolean) -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(13), dp(16), dp(13))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(16f, bold = true).apply { text = title })
            addView(text(13.5f).apply { text = about; setTextColor(soft); setPadding(0, dp(2), dp(8), 0) })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(switch(on, title, change))
    }

    /**
     * Every app with an icon on the home screen, each with its switch: off keeps its notifications off the
     * island. Folded away until asked for, since it is a long list and few ever change it.
     */
    private fun appsCard(): LinearLayout {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(surface, 22) }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val summary = text(13.5f).apply { setTextColor(soft); setPadding(0, dp(2), dp(8), 0) }
        fun count() { val n = settings.excluded.size; summary.text = if (n == 0) "Banks and wallets stay off until you turn them on" else "$n kept off, and banks until you turn them on" }
        count()
        var built = false
        val toggle = pill("Choose") {}
        toggle.setOnClickListener {
            if (!built) { built = true; fill(list, ::count) }
            val open = list.visibility != View.VISIBLE
            list.visibility = if (open) View.VISIBLE else View.GONE
            toggle.text = if (open) "Done" else "Choose"
        }
        card.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(13), dp(16), dp(13))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(16f, bold = true).apply { text = "Apps on the island" })
                addView(summary)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(toggle)
        })
        card.addView(list)
        return card
    }

    private fun fill(list: LinearLayout, changed: () -> Unit) {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }.filter { it.packageName != packageName }
            .sortedBy { packageManager.getApplicationLabel(it).toString().lowercase() }.forEach { app ->
                val name = packageManager.getApplicationLabel(app).toString()
                list.addView(divider())
                list.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(18), dp(9), dp(16), dp(9))
                    addView(ImageView(context).apply { setImageDrawable(packageManager.getApplicationIcon(app)) }, LinearLayout.LayoutParams(dp(32), dp(32)))
                    addView(text(15.5f).apply { text = name; setPadding(dp(14), 0, dp(8), 0) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(switch(settings.allows(app.packageName), "Show $name") { on ->
                        settings.allow(app.packageName, on)
                        changed()
                    })
                })
            }
    }

    // MARK: Samples

    private fun go(sample: () -> Unit) {
        moveTaskToBack(true)
        handler.postDelayed(sample, 900)
    }

    /** [loud]: a message's importance, the one a phone draws a banner for, so the sample shows what a real one does. */
    private fun builder(title: String, text: String, loud: Boolean = false): Notification.Builder {
        val channel = if (loud) TRY_LOUD else TRY
        manager.createNotificationChannel(NotificationChannel(channel, if (loud) "Island samples (messages)" else "Island samples",
            if (loud) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null); enableVibration(false) })
        return Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, IslandSettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    }

    private fun show(id: Int, notification: Notification, seconds: Long) {
        manager.notify(id, notification)
        handler.postDelayed({ manager.cancel(id) }, seconds * 1000)
    }

    private fun message(text: String) = builder("Alex", text, loud = true).setCategory(Notification.CATEGORY_MESSAGE).addAction(
        Notification.Action.Builder(null, "Reply", PendingIntent.getBroadcast(this, 0, Intent(REPLY).setPackage(packageName),
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0) or PendingIntent.FLAG_UPDATE_CURRENT))
            .addRemoteInput(RemoteInput.Builder("text").setLabel("Reply").build()).build()).build()

    private fun tryMessage() = show(TRY_ID, message("Are we still on for lunch?"), 60)

    /** Takes the reply to the sample message, as a chat app takes one: it goes nowhere but back into the notification. */
    private val replies = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence("text")?.let { manager.notify(TRY_ID, message("You: $it")) }
        }
    }

    private var sample: MediaSession? = null

    /** A song that is not there: a player with buttons and a bar that work, and no sound. */
    private fun tryMusic() {
        sample?.release()
        val session = MediaSession(this, "Niro sample").also { sample = it }
        fun state(playing: Boolean, at: Long) = session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, at, if (playing) 1f else 0f).build())
        fun now() = session.controller.playbackState?.let {
            it.position + if (it.state == PlaybackState.STATE_PLAYING) SystemClock.elapsedRealtime() - it.lastPositionUpdateTime else 0 } ?: 0
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = state(true, now())
            override fun onPause() = state(false, now())
            override fun onSeekTo(to: Long) = state(session.controller.playbackState?.state == PlaybackState.STATE_PLAYING, to)
        })
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Sample song")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Niro").putLong(MediaMetadata.METADATA_KEY_DURATION, 221_000).build())
        state(true, 70_000)
        session.isActive = true
        handler.postDelayed({ session.release() }, 90_000)
    }

    override fun onDestroy() {
        unregisterReceiver(replies)
        sample?.release()
        super.onDestroy()
    }

    private fun tryCode() = show(TRY_ID + 1, builder("Your bank", "Your verification code is 482913. Do not share it.", loud = true).build(), 20)

    private fun tryLink() = show(TRY_ID + 2, builder("Alex", "The menu is at https://example.com/menu, call +1 202 555 0143", loud = true).build(), 20)

    private fun tryTimer() = show(TRY_ID + 3, builder("Timer", "").setOngoing(true).setUsesChronometer(true).setChronometerCountDown(true)
        .setShowWhen(true).setWhen(System.currentTimeMillis() + 90_000).build(), 60)

    private fun tryRoute() = show(TRY_ID + 4, builder("200 m · Turn left onto Main Street", "12 min · 4.2 km").setCategory(Notification.CATEGORY_NAVIGATION)
        .setOngoing(true).setSubText("Arrive 12:45").setProgress(100, 30, false).build(), 30)

    /** An order that moves through its stages, as a delivery app's notification would say them. Niro's own sample: no delivery app is involved. */
    private fun tryOrder() {
        val says = listOf("Finding a driver for your order", "Your driver is heading to the restaurant", "Your order is being prepared",
            "Your order is on the way", "Your driver has arrived", "Order delivered")
        fun step(i: Int) {
            manager.notify(TRY_ID + 6, builder("Sample order", says[i]).setOngoing(i < says.lastIndex)
                .addExtras(Bundle().apply { putBoolean(Island.DEMO_ORDER, true) }).build())
            if (i < says.lastIndex) handler.postDelayed({ step(i + 1) }, 3000) else handler.postDelayed({ manager.cancel(TRY_ID + 6) }, 10_000)
        }
        step(0)
    }

    /** A download that fills in steps, then says it is done. */
    private fun tryDownload() {
        fun step(percent: Int) {
            val done = percent >= 100
            val sample = builder(if (done) "Download complete" else "Downloading sample.zip", if (done) "Complete" else "$percent%").setOngoing(!done)
                .apply { if (!done) setProgress(100, percent, false) }.build()
            manager.notify(TRY_ID + 5, sample)
            if (!done) handler.postDelayed({ step(percent + 10) }, 700) else handler.postDelayed({ manager.cancel(TRY_ID + 5) }, 15_000)
        }
        step(0)
    }

    private companion object {
        const val TRY = "island-samples"
        const val TRY_LOUD = "island-samples-loud"
        const val TRY_ID = 7500
        const val REPLY = "dev.niro.phone.SAMPLE_REPLY"
    }
}
