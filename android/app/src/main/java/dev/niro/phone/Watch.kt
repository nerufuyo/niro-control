// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.niro.phone

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * The watch the user picked among the phone's paired Bluetooth devices: Android can't tell reliably
 * which one is a watch. It stays connected to the phone; only its name, link and battery go on.
 */
@android.annotation.SuppressLint("MissingPermission") // each call is in runCatching: without the permission there is no watch
object Watch {
    data class State(val name: String, val connected: Boolean, val battery: Int?)

    private fun prefs(context: Context) = context.getSharedPreferences("watch", Context.MODE_PRIVATE)

    fun allowed(context: Context) = Build.VERSION.SDK_INT < 31 ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun choose(context: Context, address: String?) = prefs(context).edit().putString("address", address).apply()

    fun paired(context: Context): List<BluetoothDevice> = runCatching {
        context.getSystemService(BluetoothManager::class.java).adapter.bondedDevices.toList()
    }.getOrDefault(emptyList())

    fun chosen(context: Context): BluetoothDevice? {
        val address = prefs(context).getString("address", null) ?: return null
        return paired(context).firstOrNull { it.address == address }
    }

    /** What a paired device is called; null when it does not say, or may not be asked. */
    fun name(device: BluetoothDevice): String? = runCatching { device.name }.getOrNull()

    fun read(context: Context): State? = runCatching {
        val device = chosen(context) ?: return null
        // isConnected and getBatteryLevel are hidden APIs: without them, the GATT list and no battery.
        val connected = hidden(device, "isConnected") as? Boolean
            ?: context.getSystemService(BluetoothManager::class.java).getConnectedDevices(BluetoothProfile.GATT)
                .any { it.address == device.address }
        val battery = battery(device).takeIf { connected }
        State(device.name ?: device.address, connected, battery)
    }.getOrNull()

    /** How full a connected device says it is; null when it does not say. Earbuds give one figure: left, right and case are for system apps only. */
    fun battery(device: BluetoothDevice): Int? = (hidden(device, "getBatteryLevel") as? Int)?.takeIf { it in 0..100 }

    /** The paired devices that say how full they are now: name and level, by address. */
    fun levels(context: Context): Map<String, Pair<String, Int>> =
        paired(context).mapNotNull { d -> battery(d)?.let { d.address to (name(d).orEmpty() to it) } }.toMap()

    private fun hidden(device: BluetoothDevice, method: String): Any? =
        runCatching { BluetoothDevice::class.java.getMethod(method).invoke(device) }.getOrNull()
}
