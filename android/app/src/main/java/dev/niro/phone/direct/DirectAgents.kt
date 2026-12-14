// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.direct

import android.content.Context
import org.json.JSONObject

/**
 * Orca's agents on the computer (island-daemon's orca.rs), for its owner's phone: asked for while the
 * Agents screen is open, so nothing of them comes otherwise.
 */
object DirectAgents {
    /** The computer has Orca (told with its servers). */
    @Volatile var available = false
    /** The last "agents" answer: the list, and the asked agent's reply and terminal. */
    @Volatile var view: JSONObject? = null
    /** The answer to the last prompt or key. */
    @Volatile var sent: JSONObject? = null

    private fun computer(context: Context) = DirectServer.sessions.firstOrNull { DirectKeys.isOwner(context, it.fingerprint) }

    fun reachable(context: Context) = computer(context) != null

    fun ask(context: Context, pane: String) {
        computer(context)?.send(JSONObject().put("t", "agents-get").put("pane", pane))
    }

    /** A prompt ([field] "text") or a key by name ([field] "key"); false if no computer is there to take it. */
    fun send(context: Context, pane: String, field: String, value: String): Boolean {
        sent = null
        return computer(context)?.send(JSONObject().put("t", "agent-send").put("pane", pane).put(field, value)) == true
    }
}
