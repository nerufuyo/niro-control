// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.direct

import android.content.Context
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/**
 * A computer's screen on this phone, through its remote desktop (GNOME's RDP): after `niro-phone
 * screen on` there, its {"t":"relay"} names the screen's room at the relay and the desktop's port.
 * Each such computer gets a port here, 127.0.0.1:13389 for the first, that a remote desktop app
 * (Windows App) opens; Niro passes the bytes straight to the computer while it's linked on this
 * network, else through the relay. Unused, it costs nothing: one blocked accept() per computer.
 */
object DirectScreen {
    private const val TAG = "Niro"
    private const val FIRST_PORT = 13389

    /** A computer sharing its screen: its room at the relay, its desktop's port, and the port here. */
    data class Shared(val fingerprint: String, val room: String, val port: Int, val local: Int)

    private val servers = ConcurrentHashMap<Int, ServerSocket>()

    private fun prefs(context: Context) = context.getSharedPreferences("screen", Context.MODE_PRIVATE)

    /** Each paired computer sharing its screen, the ports here in the order of their keys. */
    fun all(context: Context): List<Shared> {
        val prefs = prefs(context)
        return DirectKeys.paired(context).keys.sorted().mapNotNull { fingerprint ->
            val (room, port) = prefs.getString(fingerprint, null)?.split(':')?.takeIf { it.size == 2 } ?: return@mapNotNull null
            port.toIntOrNull()?.let { Triple(fingerprint, room, it) }
        }.mapIndexed { i, (fingerprint, room, port) -> Shared(fingerprint, room, port, FIRST_PORT + i) }
    }

    /** From a computer's {"t":"relay"}: its screen ({"room","port"}), or none. */
    fun set(context: Context, fingerprint: String, screen: JSONObject?) {
        val room = screen?.optString("room").orEmpty()
        val port = screen?.optInt("port") ?: 0
        val given = "$room:$port".takeIf { room.length == 32 && room.all { it in '0'..'9' || it in 'a'..'f' } && port in 1..65535 }
        if (prefs(context).getString(fingerprint, null) == given) return
        prefs(context).edit().apply { if (given == null) remove(fingerprint) else putString(fingerprint, given) }.apply()
        Log.i(TAG, "direct: screen ${if (given == null) "off" else "on"} for ${fingerprint.take(8)}")
        stop()
        start(context)
    }

    fun start(context: Context) {
        val app = context.applicationContext
        for (shared in all(app)) {
            if (servers.containsKey(shared.local)) continue
            val server = try {
                // 127.0.0.1 itself: the loopback Android gives may be ::1, where the rdp: link doesn't look.
                ServerSocket(shared.local, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
            } catch (e: IOException) {
                Log.i(TAG, "direct: screen: port ${shared.local} is taken")
                continue
            }
            servers[shared.local] = server
            Thread({ accept(app, shared, server) }, "direct-screen").apply { isDaemon = true; start() }
        }
    }

    fun stop() {
        servers.values.forEach { runCatching { it.close() } }
        servers.clear()
    }

    private fun accept(context: Context, shared: Shared, server: ServerSocket) {
        while (true) {
            val app = try { server.accept() } catch (e: IOException) { return }
            Thread({ pass(context, shared, app) }, "direct-screen-pass").apply { isDaemon = true; start() }
        }
    }

    /** The desktop app's bytes to the computer and back, until either end closes. */
    private fun pass(context: Context, shared: Shared, app: Socket) {
        val far = reach(context, shared) ?: return app.close()
        Thread({ copy(far, app) }, "direct-screen-back").apply { isDaemon = true; start() }
        copy(app, far)
    }

    /** Straight to the computer while it's linked on this network; through the relay otherwise. */
    private fun reach(context: Context, shared: Shared): Socket? {
        val near = DirectServer.sessions.firstOrNull { it.fingerprint == shared.fingerprint && !it.relayed }
        if (near != null) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(near.socket.inetAddress, shared.port), 3_000)
                s.tcpNoDelay = true
                return s
            } catch (e: IOException) {
                runCatching { s.close() } // its firewall, say: the relay, then
            }
        }
        return DirectRelay.dial(context, shared.room)
    }

    private fun copy(from: Socket, to: Socket) {
        try { from.getInputStream().copyTo(to.getOutputStream(), 16 * 1024) } catch (_: IOException) {}
        runCatching { from.close() }
        runCatching { to.close() }
    }
}
