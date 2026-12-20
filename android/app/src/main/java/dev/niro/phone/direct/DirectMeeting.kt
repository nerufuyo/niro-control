// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.direct

import org.json.JSONObject

/** The meeting the computer is recording (island-daemon's scribe.rs), pushed to the owner's phone as it changes. */
object DirectMeeting {
    /** The last "meeting" message: its transcript, the answer to the last question, and the notes once it ended. */
    @Volatile var view: JSONObject? = null

    /** Something is recording, being written up or waiting to be read. */
    val live get() = view?.optString("phase")?.let { it != "idle" && it.isNotEmpty() } == true
}
