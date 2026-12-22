// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.app.ActivityManager
import android.app.usage.StorageStatsManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.storage.StorageManager
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import dev.niro.phone.direct.DirectServer
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone's battery, signal, network, memory and storage, for the computer's phones page:
 *   {"t":"phone-status","battery":82,"charging":false,"signal":3,"network":"5G","wifi":true,
 *    "temp":34,"ram":[2100,7500],"storage":[41000,128000],
 *    "watch":{"name":"Watch","connected":true,"battery":80}}
 * (`signal` 0–4 bars, absent without a SIM; `network` absent when unknown; `temp` the battery's, in °C;
 * `ram` and `storage` free and total, in MB; `watch` the one picked in the app, absent with none).
 *
 * Listens only while a computer is connected, and sends only when something it shows changes: what
 * drifts (the battery's percent and warmth, memory, storage) at most every 30 s, anything else at once.
 * Nothing runs while no computer is there, and nothing is timed: memory and storage are read when
 * Android tells of the battery.
 */
object PhoneStatus {
    private const val DRIFT_INTERVAL_MS = 30_000L

    private data class Snapshot(
        val battery: Int = -1,
        val charging: Boolean = false,
        val signal: Int? = null,
        val network: String? = null,
        val wifi: Boolean = false,
        val temp: Int? = null,
        val ram: List<Long>? = null,
        val storage: List<Long>? = null,
        val watch: Watch.State? = null,
    ) {
        /** This, with what drifts as it is in [other]. */
        fun driftedTo(other: Snapshot) = copy(battery = other.battery, temp = other.temp, ram = other.ram, storage = other.storage)
    }

    private val main = Handler(Looper.getMainLooper())
    private var context: Context? = null // main thread only, like everything here
    private var listening = false
    private var current = Snapshot()
    private var sent: Snapshot? = null
    private var sentAt = 0L
    private var displayNetwork: String? = null
    private var telephonyCallback: TelephonyCallback? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** Called whenever the Mac connects or disconnects (any thread). */
    fun macConnectionChanged(appContext: Context, connected: Boolean) = main.post {
        context = appContext
        if (connected) start(appContext) else stop(appContext)
    }

    private fun start(ctx: Context) {
        if (listening) { sent = null; publish(); return } // a new Mac session: send it all again
        listening = true
        sent = null
        ctx.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::readBattery)
        val bluetooth = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED")
        }
        // Exported, as these come from the Bluetooth app; only the system may send them.
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(watch, bluetooth, Context.RECEIVER_EXPORTED)
        else ctx.registerReceiver(watch, bluetooth)
        watchChanged()

        val telephony = ctx.getSystemService(TelephonyManager::class.java)
        if (telephony != null && Build.VERSION.SDK_INT >= 31) {
            // The network type (5G, LTE) needs READ_PHONE_STATE, which the Mac grants at setup;
            // without it only the bars are shown. Android 11 has no TelephonyCallback: neither is shown there.
            telephonyCallback = registerTelephony(telephony, withDisplayInfo = true)
                ?: registerTelephony(telephony, withDisplayInfo = false)
        }
        val connectivity = ctx.getSystemService(ConnectivityManager::class.java)
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            // Registered with the main handler, so these already run on the main thread.
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                update(current.copy(wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)))
            }

            override fun onLost(network: Network) {
                update(current.copy(wifi = false))
            }
        }.also { cb -> runCatching { connectivity?.registerDefaultNetworkCallback(cb, main) } }
        publish()
    }

    private fun stop(ctx: Context) {
        if (!listening) return
        listening = false
        main.removeCallbacks(delayedPublish)
        runCatching { ctx.unregisterReceiver(battery) }
        runCatching { ctx.unregisterReceiver(watch) }
        if (Build.VERSION.SDK_INT >= 31) telephonyCallback?.let { cb -> runCatching { ctx.getSystemService(TelephonyManager::class.java)?.unregisterTelephonyCallback(cb) } }
        networkCallback?.let { cb -> runCatching { ctx.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        telephonyCallback = null
        networkCallback = null
        sent = null
    }

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = readBattery(intent)
    }

    private val watch = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = watchChanged()
    }

    /** Also after the app's user picks another watch (main thread). */
    fun watchChanged() {
        val ctx = context ?: return
        if (listening) update(current.copy(watch = Watch.read(ctx)))
    }

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0).takeIf { it > 0 }?.let { (it + 5) / 10 }
        update(current.copy(battery = percent, charging = charging, temp = temp, ram = ram(), storage = storage()))
    }

    /** In MB, to the nearest hundred: smaller changes aren't news. */
    private fun megabytes(bytes: Long) = (bytes / 1_000_000 + 50) / 100 * 100

    private fun ram(): List<Long>? = context?.getSystemService(ActivityManager::class.java)?.let { manager ->
        val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        listOf(megabytes(info.availMem), megabytes(info.totalMem))
    }

    private fun storage(): List<Long>? = context?.getSystemService(StorageStatsManager::class.java)?.let { stats ->
        runCatching {
            listOf(megabytes(stats.getFreeBytes(StorageManager.UUID_DEFAULT)), megabytes(stats.getTotalBytes(StorageManager.UUID_DEFAULT)))
        }.getOrNull()
    }

    @android.annotation.TargetApi(31)
    private fun registerTelephony(telephony: TelephonyManager, withDisplayInfo: Boolean): TelephonyCallback? {
        val callback: TelephonyCallback = if (withDisplayInfo) {
            object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener, TelephonyCallback.DisplayInfoListener {
                override fun onSignalStrengthsChanged(strength: SignalStrength) = signalChanged(strength)
                override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) = displayInfoChanged(info)
            }
        } else {
            object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                override fun onSignalStrengthsChanged(strength: SignalStrength) = signalChanged(strength)
            }
        }
        return runCatching { telephony.registerTelephonyCallback(main::post, callback); callback }
            .onFailure { android.util.Log.i("Niro", "phone status: no ${if (withDisplayInfo) "network type" else "signal"} ($it)") }
            .getOrNull()
    }

    private fun signalChanged(strength: SignalStrength) {
        val simReady = context?.getSystemService(TelephonyManager::class.java)?.simState == TelephonyManager.SIM_STATE_READY
        update(current.copy(signal = if (simReady) strength.level.coerceIn(0, 4) else null))
    }

    private fun displayInfoChanged(info: TelephonyDisplayInfo) {
        displayNetwork = networkName(info)
        update(current.copy(network = displayNetwork))
    }

    /** What the phone's status bar would call this network. */
    private fun networkName(info: TelephonyDisplayInfo): String? = when (info.overrideNetworkType) {
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5G"
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA -> "LTE"
        else -> when (info.networkType) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G"
            TelephonyManager.NETWORK_TYPE_LTE, TelephonyManager.NETWORK_TYPE_IWLAN -> "LTE"
            TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSDPA,
            TelephonyManager.NETWORK_TYPE_HSUPA, TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
            TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_GSM -> "2G"
            else -> null
        }
    }

    private fun update(next: Snapshot) {
        if (next == current) return
        current = next
        publish()
    }

    private val delayedPublish = Runnable { publish() }

    private fun publish() {
        if (!listening || current.battery < 0) return
        val last = sent
        if (last == current) return
        // It only drifted: at most every 30 s (the rest goes out at once).
        val onlyDrift = last != null && last.driftedTo(current) == current
        val wait = sentAt + DRIFT_INTERVAL_MS - SystemClock.uptimeMillis()
        if (onlyDrift && wait > 0) {
            main.removeCallbacks(delayedPublish)
            main.postDelayed(delayedPublish, wait)
            return
        }
        main.removeCallbacks(delayedPublish)
        val msg = JSONObject().put("t", "phone-status")
            .put("battery", current.battery).put("charging", current.charging).put("wifi", current.wifi)
        current.signal?.let { msg.put("signal", it) }
        current.network?.let { msg.put("network", it) }
        current.temp?.let { msg.put("temp", it) }
        current.ram?.let { msg.put("ram", JSONArray(it)) }
        current.storage?.let { msg.put("storage", JSONArray(it)) }
        current.watch?.let { watch ->
            msg.put("watch", JSONObject().put("name", watch.name).put("connected", watch.connected).putOpt("battery", watch.battery))
        }
        if (DirectServer.send(msg)) {
            sent = current
            sentAt = SystemClock.uptimeMillis()
        }
    }
}
