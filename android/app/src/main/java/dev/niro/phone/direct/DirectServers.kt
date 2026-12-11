// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.direct

import org.json.JSONArray
import org.json.JSONObject

/**
 * The computer's servers (island-daemon's servers.rs: each {name, ok, warn, line}), read there every
 * minute. They come only while the main screen is open, so a phone in a pocket hears nothing of them.
 */
object DirectServers {
    @Volatile var list = JSONArray()
    @Volatile private var watching = false

    /** The main screen opened (true) or closed: each connected computer is told. */
    fun watch(on: Boolean) {
        watching = on
        DirectServer.sessions.forEach { tell(it) }
    }

    /** A computer just connected: told if the main screen is open. */
    fun greet(session: DirectServer.Session) { if (watching) tell(session) }

    private fun tell(session: DirectServer.Session) = session.send(JSONObject().put("t", "servers-watch").put("on", watching))
}
