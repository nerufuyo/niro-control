// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * After a reboot, try to make sure wireless debugging is on so the Mac can restart the helper.
 * Android 17 restores it by itself and denies this write (MANAGE_DEBUGGING); the attempt is
 * kept for older versions, where WRITE_SECURE_SETTINGS is enough. No service, no notification:
 * the helper runs independently of the app.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Both are protected broadcasts only the system can send; ignore anything else.
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        AdbWifi.ensureEnabled(context)
        // The setup without Wireless debugging: back to waiting for its computers.
        if (dev.niro.phone.direct.DirectKeys.isOn(context) && dev.niro.phone.direct.DirectKeys.paired(context).isNotEmpty()) {
            dev.niro.phone.direct.DirectServer.start(context)
        }
    }
}
