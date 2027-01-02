// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread

/** After a reboot or an update: back to waiting for the paired computers. An update also brings the icons on the home screen up to date. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Both are protected broadcasts only the system can send; ignore anything else.
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (dev.niro.phone.direct.DirectKeys.isOn(context) && dev.niro.phone.direct.DirectKeys.paired(context).isNotEmpty()) {
            dev.niro.phone.direct.DirectServer.start(context)
        }
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val work = goAsync()
            thread { runCatching { NoirIcons.refresh(context) }; work.finish() }
        }
    }
}
