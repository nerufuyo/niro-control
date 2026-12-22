// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.direct

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The way in from another network: the relay a paired computer named (niro-relay, on a server of
 * its owner's). While no computer is connected, the phone waits there in its room on one quiet
 * connection; the relay says "p" every four minutes, which keeps the mobile network from dropping
 * it, and "go" when the computer asks for the room. The computer's TLS then runs on that same
 * socket, exactly as on the local network: the relay sees no content.
 *
 * Kept light on the battery:
 * - nothing at all while a computer is connected (at home, over Wi-Fi), and nothing without a network;
 * - waiting is a blocked read, no polling: the phone never sends while it waits;
 * - failures back off from 5 seconds to 10 minutes, and a new network starts afresh at once.
 */
object DirectRelay {
    private const val TAG = "Niro"
    /** The relay pings every 4 minutes: twice that and more in silence, the connection is gone. */
    private const val SILENT_MS = 9 * 60_000
    private const val FIRST_BACKOFF_MS = 5_000L
    private const val LAST_BACKOFF_MS = 10 * 60_000L

    private val wake = LinkedBlockingQueue<Unit>()
    @Volatile private var running = false
    @Volatile private var thread: Thread? = null
    @Volatile private var socket: Socket? = null

    private fun prefs(context: Context) = context.getSharedPreferences("direct", Context.MODE_PRIVATE)

    /** "host:port" and its token, or null: none was given, or it was taken back. */
    fun relay(context: Context): Pair<String, String>? {
        val address = prefs(context).getString("relay", null) ?: return null
        val token = prefs(context).getString("relay_token", null) ?: return null
        return (address to token).takeIf { valid(address, token) }
    }

    private fun valid(address: String, token: String): Boolean {
        val port = address.substringAfterLast(':', "").toIntOrNull() ?: return false
        val host = address.substringBeforeLast(':')
        return port in 1..65535 && host.isNotEmpty() && host.all { it.isLetterOrDigit() || it == '.' || it == '-' } &&
            token.length in 16..64 && token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
    }

    /** From a computer's {"t":"relay"}: where to wait, or (no address) nowhere. */
    fun set(context: Context, address: String, token: String) {
        val now = relay(context)
        val given = (address to token).takeIf { valid(address, token) }
        if (given == now) return
        prefs(context).edit().apply {
            if (given == null) remove("relay").remove("relay_token") else putString("relay", address).putString("relay_token", token)
        }.apply()
        Log.i(TAG, "direct: relay ${given?.first ?: "off"}")
        reconnect()
    }

    fun start(context: Context) {
        running = true
        if (thread?.isAlive == true) return kick()
        val app = context.applicationContext
        thread = Thread({ loop(app) }, "direct-relay").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        reconnect()
    }

    /** Something changed (a computer left, a network came): look again. */
    fun kick() { wake.offer(Unit) }

    /** The connection in hand is not wanted or no longer good (a computer connected, the network changed). */
    fun reconnect() {
        runCatching { socket?.close() }
        kick()
    }

    /** The phone's room at the relay: from its key, which the computer pins too (niro-phone's relay::room). */
    fun room(): String = DirectKeys.sha256Hex("niro-relay-room:${DirectKeys.fingerprint()}".toByteArray()).take(32)

    private fun loop(context: Context) {
        var backoff = FIRST_BACKOFF_MS
        while (running) {
            val relay = relay(context)
            val online = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null
            if (relay == null || DirectServer.hasComputers || !online) {
                // Woken by a change; the timeout is only a safety net.
                wake.poll(30, TimeUnit.MINUTES)
                continue
            }
            if (waitThere(context, relay.first, relay.second)) {
                backoff = FIRST_BACKOFF_MS
            } else {
                wake.poll(backoff, TimeUnit.MILLISECONDS)
                backoff = (backoff * 2).coerceAtMost(LAST_BACKOFF_MS)
            }
            wake.clear()
        }
    }

    /** One connection to the relay, until it ends or hands a computer over. True if the relay answered. */
    private fun waitThere(context: Context, address: String, token: String): Boolean {
        val s = Socket()
        socket = s
        var heard = false
        try {
            s.connect(InetSocketAddress(address.substringBeforeLast(':'), address.substringAfterLast(':').toInt()), 10_000)
            s.tcpNoDelay = true
            val input = greet(s, "niro-relay 2 listen ${room()}", token) ?: return false
            s.soTimeout = SILENT_MS
            while (true) {
                when (readLine(input)) {
                    "p" -> heard = true
                    "go" -> {
                        socket = null
                        DirectServer.relayed(context, s)
                        return true
                    }
                    else -> return heard
                }
            }
        } catch (e: IOException) {
            if (running) Log.i(TAG, "direct: relay: ${e.javaClass.simpleName}")
            return heard
        } finally {
            if (socket === s) {
                runCatching { s.close() }
                socket = null
            }
        }
    }

    /**
     * A connection to whoever shares [room] at the relay (a computer's screen, see DirectScreen), or null.
     * "none" is tried twice more, half a second apart: a remote desktop app opens a second connection
     * right after its first, before the computer waits again.
     */
    fun dial(context: Context, room: String): Socket? {
        val (address, token) = relay(context) ?: return null
        repeat(3) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(address.substringBeforeLast(':'), address.substringAfterLast(':').toInt()), 10_000)
                s.tcpNoDelay = true
                when (greet(s, "niro-relay 2 dial $room", token)?.let(::readLine)) {
                    "ok" -> { s.soTimeout = 0; return s }
                    "none" -> { s.close(); Thread.sleep(500) }
                    else -> { s.close(); return null }
                }
            } catch (e: IOException) {
                runCatching { s.close() }
                Log.i(TAG, "direct: screen: ${e.javaClass.simpleName}")
                return null
            }
        }
        return null
    }

    /**
     * Says [line] and shows the relay that this phone has the token, without sending it. Null when the relay closes:
     * one older than this app (it takes only the token itself, which anyone on the way could read).
     */
    internal fun greet(s: Socket, line: String, token: String): InputStream? {
        s.soTimeout = 10_000
        val out = s.getOutputStream()
        out.write("$line\n".toByteArray()); out.flush()
        val input = s.getInputStream()
        val nonce = readLine(input) ?: return null.also { Log.i(TAG, "direct: relay: closed at once (an older niro-relay?)") }
        out.write("${proof(token, line, nonce)}\n".toByteArray()); out.flush()
        return input
    }

    /** As niro-relay's `proof`: its first line and the relay's random characters, keyed with the token. */
    internal fun proof(token: String, line: String, nonce: String): String =
        DirectKeys.hmacHex(token.toByteArray().joinToString("") { "%02x".format(it) }, "$line $nonce")

    /** A byte at a time: what follows "go" is the computer's TLS, not ours to read. */
    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (line.length < 64) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return line.toString()
            line.append(b.toChar())
        }
        return null
    }
}
