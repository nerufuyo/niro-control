// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
// The phone's temperature, as Android grades it, for the encoder budget.
package dev.niro.phone.helper.display

import android.os.PowerManager
import dev.niro.phone.helper.FakeContext
import dev.niro.phone.helper.Log
import java.util.concurrent.Executors

object Thermal {
    /** PowerManager.THERMAL_STATUS_*: 0 none … 2 moderate, 3 severe, 4+ critical. */
    @Volatile var status = PowerManager.THERMAL_STATUS_NONE
        private set

    /** Called on a change (sessions re-apply their budget and tell the Mac). */
    @Volatile var onChange: (() -> Unit)? = null

    val moderate get() = status >= PowerManager.THERMAL_STATUS_MODERATE
    val severe get() = status >= PowerManager.THERMAL_STATUS_SEVERE

    fun start() = runCatching {
        val power = FakeContext.instance.getSystemService(PowerManager::class.java)!!
        status = power.currentThermalStatus
        power.addThermalStatusListener(Executors.newSingleThreadExecutor { Thread(it, "thermal") }) { new ->
            if (new == status) return@addThermalStatusListener
            Log.d("thermal status $status → $new")
            status = new
            onChange?.invoke()
        }
        Log.d("thermal status $status")
    }.onFailure { Log.d("thermal status unavailable: ${it.cause ?: it}") }
}
