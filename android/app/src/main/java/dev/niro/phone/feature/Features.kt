// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.feature

import android.content.Context
import org.json.JSONObject

/**
 * A feature's part of the phone app: the messages it takes from a computer, and what it does when
 * computers come and go.
 */
interface PhoneFeature {
    /** The message types ("t") it handles; each type belongs to one feature. */
    val types: Set<String>
    fun handle(context: Context, msg: JSONObject)
    /** A computer connected (true) or the last one left (false). */
    fun computersChanged(context: Context, connected: Boolean) {}
}

/** Routes computers' messages to their features, whatever link they came over. */
object Features {
    private val byType = HashMap<String, PhoneFeature>()
    private val all = ArrayList<PhoneFeature>()

    @Synchronized
    fun register(vararg features: PhoneFeature) {
        for (feature in features) {
            for (type in feature.types) {
                check(byType[type] == null) { "message type $type has two features" }
                byType[type] = feature
            }
            all += feature
        }
    }

    /** True when a feature took it. */
    fun dispatch(context: Context, msg: JSONObject): Boolean {
        val feature = synchronized(this) { byType[msg.optString("t")] } ?: return false
        feature.handle(context, msg)
        return true
    }

    fun computersChanged(context: Context, connected: Boolean) {
        for (feature in synchronized(this) { all.toList() }) feature.computersChanged(context, connected)
    }
}
