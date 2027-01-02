// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.direct

import android.content.Context
import dev.niro.phone.Work
import org.json.JSONObject

/**
 * Orca's agents on the computer (island-daemon's orca.rs), for its owner's phone: asked for while one of the
 * screens that show them is open, so nothing of them comes otherwise.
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

    /** The agents Orca lists, as last told; none while their computer is away. */
    fun list(context: Context): List<JSONObject> {
        val list = (if (reachable(context)) view?.optJSONArray("list") else null) ?: return emptyList()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it) }.filter { it.optBoolean("listed", true) }.distinctBy { it.optString("pane") }
    }

    /** How many of them wait for the person. */
    fun waiting(context: Context) = list(context).count(::waits)

    /** It waits for the person: held at a tool it may not use yet, or done with its turn. */
    fun waits(agent: JSONObject) = agent.optString("state") in listOf("blocked", "waiting")

    fun state(agent: JSONObject) = if (waits(agent)) Work.State.ASKS else if (agent.optString("state") == "working") Work.State.RUNS else Work.State.DONE

    /** What it uses now or asks to use; empty when nothing. */
    fun tool(agent: JSONObject) = if (agent.isNull("tool")) "" else listOf(agent.optString("tool"), agent.optString("input")).filter { it.isNotBlank() }.joinToString(": ")

    /** What one that waits asks: for the tool it is held at, else what it said last. */
    fun asks(agent: JSONObject): String {
        val said = agent.optString("snippet")
        return if (agent.optString("state") == "blocked") tool(agent).ifEmpty { said } else said.ifEmpty { tool(agent) }
    }

    fun ask(context: Context, pane: String) {
        computer(context)?.send(JSONObject().put("t", "agents-get").put("pane", pane))
    }

    /** A prompt ([field] "text") or a key by name ([field] "key"); false if no computer is there to take it. */
    fun send(context: Context, pane: String, field: String, value: String): Boolean {
        sent = null
        return computer(context)?.send(JSONObject().put("t", "agent-send").put("pane", pane).put(field, value)) == true
    }
}
