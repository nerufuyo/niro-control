// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.direct

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import dev.niro.phone.NotificationMirror
import dev.niro.phone.R
import dev.niro.phone.feature.AppFeatures
import dev.niro.phone.feature.Features
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * The phone app itself is what computers connect to.
 *
 * - TLS 1.3 on the local network, advertised over NSD as `_niro._tcp`. Both sides show a
 *   certificate: the phone's key lives in the Android Keystore (DirectKeys), and a computer is
 *   only taken if its key is one paired here, or the one a pairing link named a moment ago.
 * - Frames: a 4-byte big-endian length, a kind byte (0: a JSON message, 1: a piece of a file, its
 *   stream's 4-byte number and the bytes), then that many bytes.
 *   Anything over [MAX_FRAME] ends the connection.
 * - Runs as a foreground service ("connected device"), only while a computer is paired or pairing.
 * - From another network, through the relay a paired computer named (DirectRelay): the same TLS,
 *   on a socket the relay joined with that computer's.
 * - Pairing: the computer proves it knows the link's secret first, bound to both keys; the
 *   phone answers with its own proof. Neither key is trusted before that.
 */
class DirectServer : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION, notification(this, sessions.size), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (server == null) Thread({ serve(applicationContext) }, "direct-server").start()
        if (networks == null) {
            // A new network (Wi-Fi to mobile data, say): the relay connection on the old one is dead.
            networks = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = DirectRelay.reconnect()
                override fun onLost(network: Network) = DirectRelay.reconnect()
            }.also { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(it) }
        }
        DirectRelay.start(this)
        DirectScreen.start(this)
        return START_STICKY
    }

    override fun onDestroy() {
        DirectRelay.stop()
        DirectScreen.stop()
        networks?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        networks = null
        runCatching { server?.close() }
        server = null
        nsd?.let { n -> registration?.let { runCatching { n.unregisterService(it) } } }
        registration = null
        sessions.forEach { it.close() }
        super.onDestroy()
    }

    /** One computer's connection; [relayed] when it came through the relay, from another network. */
    class Session(val socket: SSLSocket, val fingerprint: String, val name: String, val relayed: Boolean = false) {
        val id = fingerprint.take(16)
        /** The computer takes files: one from before they came doesn't say so. */
        @Volatile var files = false
        /** Files it is sending, by stream (DirectFiles). */
        val puts = java.util.concurrent.ConcurrentHashMap<Int, DirectFiles.Put>()
        private val out = DataOutputStream(socket.outputStream.buffered())

        val label = "direct:${id.take(8)}"
        /**
         * Everything to this computer is written here, in order: callers are on any thread,
         * the main one included, where Android forbids network writes.
         */
        private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "direct-writer").apply { isDaemon = true } }
        @Volatile private var open = true

        /** Queued; false once the connection is gone. */
        fun send(msg: JSONObject): Boolean {
            if (!open) { dev.niro.phone.Trace.dropped(msg, "$label: closed"); return false }
            val bytes = msg.toString().toByteArray()
            return runCatching {
                writer.execute {
                    runCatching {
                        out.writeInt(bytes.size)
                        out.writeByte(0)
                        out.write(bytes)
                        out.flush()
                        dev.niro.phone.Trace.sent(label, msg, bytes.size)
                    }.onFailure { dev.niro.phone.Trace.dropped(msg, "$label: ${it.javaClass.simpleName}"); close() }
                }
            }.isSuccess
        }

        /** A piece of a file, written before this returns: a slow link holds the file up, not the phone's memory. */
        fun sendData(stream: Int, bytes: ByteArray, length: Int): Boolean = open && runCatching {
            writer.submit {
                out.writeInt(length + 4)
                out.writeByte(1)
                out.writeInt(stream)
                out.write(bytes, 0, length)
                out.flush()
            }.get()
        }.onFailure { close() }.isSuccess

        /** [msg] goes first, then the connection closes. */
        fun bye(msg: JSONObject) {
            send(msg)
            runCatching { writer.execute { close() } }
        }

        fun close() {
            open = false
            runCatching { socket.close() }
            writer.shutdown()
        }
    }

    companion object {
        private const val TAG = "Niro"
        private const val NOTIFICATION = 7301
        private const val CHANNEL = "direct"
        const val SERVICE_TYPE = "_niro._tcp"
        /** Where the phone listens when it can: niro-phone tries it on the addresses it remembers. */
        const val PORT = 47821
        const val MAX_FRAME = 16 * 1024 * 1024
        /** Connections that haven't proven a paired key yet: more wait their turn by being refused. */
        private const val UNVERIFIED = 4
        private val unverified = java.util.concurrent.Semaphore(UNVERIFIED)
        /** What such a connection gets to prove itself: this long in all, and one small message ("pair" or "relay"). */
        private const val PROOF_MS = 10_000
        private const val PROOF_BYTES = 4 * 1024
        private val deadlines = java.util.Timer("direct-deadlines", true)

        val sessions = CopyOnWriteArrayList<Session>()
        @Volatile private var server: ServerSocket? = null
        /** The server's TLS, for connections the relay hands over too. */
        @Volatile private var tls: SSLContext? = null
        private var networks: ConnectivityManager.NetworkCallback? = null
        private var nsd: NsdManager? = null
        private var registration: NsdManager.RegistrationListener? = null

        val hasComputers get() = sessions.isNotEmpty()
        /** The app's, once the server has started. */
        @Volatile var context: Context? = null
            private set

        fun start(context: Context) {
            DirectKeys.setOn(context, true)
            context.startForegroundService(Intent(context, DirectServer::class.java))
        }

        fun stop(context: Context) {
            DirectKeys.setOn(context, false)
            context.stopService(Intent(context, DirectServer::class.java))
        }

        /** To the computer named by "to", or to all of them. */
        fun send(msg: JSONObject): Boolean {
            val to = msg.optString("to").takeIf { it.isNotEmpty() }
            if (to != null) msg.remove("to")
            val targets = sessions.filter { to == null || it.id == to }
            if (targets.isEmpty()) dev.niro.phone.Trace.dropped(msg, "no computer to send it to")
            return targets.map { it.send(msg) }.any { it }
        }

        private fun notification(context: Context, connected: Int): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Connection to your computer", NotificationManager.IMPORTANCE_MIN))
            val names = sessions.map { it.name }
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(if (connected > 0) "Connected to ${names.joinToString()}" else "Waiting for your computer")
                .setContentText(if (DirectRelay.relay(context) != null) "Niro, on this Wi-Fi and through your relay" else "Niro, on this Wi-Fi only")
                .setOngoing(true)
                .build()
        }

        private fun refreshNotification(context: Context) {
            context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(context, sessions.size))
        }

        private fun serve(context: Context) {
            this.context = context
            dev.niro.phone.Trace.start(context)
            DirectKeys.ensure()
            val tls = SSLContext.getInstance("TLS").apply {
                val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(DirectKeys.keyStore(), null) }
                // Any certificate is let through the handshake; the computer's key is checked
                // right after, against the paired ones (or the pending pairing).
                val anyClient = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                        if (chain.isNullOrEmpty()) throw java.security.cert.CertificateException("no certificate")
                    }
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw java.security.cert.CertificateException()
                    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                }
                init(keys.keyManagers, arrayOf(anyClient), SecureRandom())
            }
            this.tls = tls
            // A fixed port first, so a paired computer can reach the phone without mDNS (over Tailscale,
            // say); any free one if it's taken.
            val socket = ((runCatching { tls.serverSocketFactory.createServerSocket(PORT) }.getOrNull()
                ?: tls.serverSocketFactory.createServerSocket(0)) as SSLServerSocket).apply {
                needClientAuth = true
                enabledProtocols = arrayOf("TLSv1.3")
            }
            server = socket
            advertise(context, socket.localPort)
            Log.i(TAG, "direct: listening on ${socket.localPort}")
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() as SSLSocket }.getOrNull() ?: break
                // Anything on the network may connect: only a few at a time until they've proven
                // a paired key, so a flood can't wear the app down.
                if (!unverified.tryAcquire()) {
                    Log.i(TAG, "direct: too many connections proving themselves; refused one")
                    runCatching { client.close() }
                    continue
                }
                Thread({ connection(context, client) }, "direct-client").start()
            }
        }

        /**
         * A computer through the relay (DirectRelay): the phone is the TLS server on that socket, as
         * on the local network, and the computer proves a paired key the same way.
         */
        fun relayed(context: Context, plain: java.net.Socket) {
            val server = this.tls
            if (server == null || !unverified.tryAcquire()) {
                runCatching { plain.close() }
                return
            }
            val socket = runCatching {
                (server.socketFactory.createSocket(plain, plain.inetAddress.hostAddress, plain.port, true) as SSLSocket).apply {
                    useClientMode = false
                    needClientAuth = true
                    enabledProtocols = arrayOf("TLSv1.3")
                }
            }.getOrElse {
                unverified.release()
                runCatching { plain.close() }
                return
            }
            Thread({ connection(context, socket, relayed = true) }, "direct-relayed").start()
        }

        /**
         * Pair was tapped, but no computer has paired by the time the link expires: stop
         * listening (nothing on the network should find a phone with nothing paired).
         */
        fun stopIfUnpaired(context: Context, pending: PendingPairing) {
            val wait = (pending.until - System.currentTimeMillis()).coerceAtLeast(0) + 1_000
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (PendingPairing.current === pending) PendingPairing.current = null
                stopIfUnpaired(context)
            }, wait)
        }

        private fun stopIfUnpaired(context: Context) {
            if (DirectKeys.paired(context).isNotEmpty() || PendingPairing.current != null) return
            Log.i(TAG, "direct: nothing is paired; stopped listening")
            stop(context)
        }

        private fun advertise(context: Context, port: Int) {
            val manager = context.getSystemService(NsdManager::class.java)
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "direct: advertised as ${info.serviceName}") }
                override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { Log.i(TAG, "direct: advertising failed ($error)") }
                override fun onServiceUnregistered(info: NsdServiceInfo) {}
                override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
            }
            val info = NsdServiceInfo().apply {
                // The fingerprint's start: a paired computer finds its phone by it.
                serviceName = "niro-${DirectKeys.fingerprint().take(16)}"
                serviceType = SERVICE_TYPE
                setPort(port)
            }
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            nsd = manager
            registration = listener
        }

        private fun connection(context: Context, socket: SSLSocket, relayed: Boolean = false) {
            var session: Session? = null
            // The read timeout starts again with every byte, so by itself it lets a stranger hold a place for good.
            val late = kotlin.concurrent.timerTask { runCatching { socket.close() } }
            deadlines.schedule(late, PROOF_MS.toLong())
            var proving = true
            fun proven() { if (proving) { proving = false; late.cancel(); unverified.release() } }
            try {
                socket.soTimeout = PROOF_MS // until it's proven itself
                socket.startHandshake()
                val peer = socket.session.peerCertificates.firstOrNull() as? X509Certificate ?: return socket.close()
                val fingerprint = DirectKeys.sha256Hex(peer.publicKey.encoded)
                val input = DataInputStream(socket.inputStream.buffered())
                // The computer speaks first: "pair" while its code is open (it asks every phone around), else
                // "relay" as a link starts. A pairing is only for a phone that scanned that computer's code, paired
                // before or not; any other is closed at once, and a link already up is left alone.
                val first = read(input, max = PROOF_BYTES) ?: return socket.close()
                val name = if (first.optString("t") == "pair") pair(context, socket, first, fingerprint)
                    else DirectKeys.paired(context)[fingerprint]
                if (name == null) {
                    if (first.optString("t") != "pair") Log.i(TAG, "direct: refused a computer that isn't paired (${fingerprint.take(8)})")
                    return socket.close()
                }
                var unread = first.takeIf { it.optString("t") != "pair" }
                socket.soTimeout = 0
                proven()
                session = Session(socket, fingerprint, name, relayed)
                start(context, session)
                val current = session
                while (true) {
                    val msg = unread?.also { unread = null } ?: read(input, current.label) { stream, bytes -> DirectFiles.data(current, stream, bytes, 4) } ?: break
                    if (msg.optString("t") in DirectFiles.types) { DirectFiles.handle(context, current, msg); continue }
                    if (msg.optString("t") == "servers") {
                        DirectServers.list = msg.optJSONArray("list") ?: org.json.JSONArray()
                        if (msg.has("orca")) DirectAgents.available = msg.optBoolean("orca")
                        continue
                    }
                    if (msg.optString("t") == "agents") { DirectAgents.view = msg; continue }
                    if (msg.optString("t") == "agent-sent") { DirectAgents.sent = msg; continue }
                    if (msg.optString("t") == "meeting") { DirectMeeting.view = msg; continue }
                    if (msg.optString("t") == "relay") {
                        DirectRelay.set(context, msg.optString("address"), msg.optString("token"))
                        DirectKeys.setOwner(context, current.fingerprint, msg.optBoolean("owner"))
                        current.files = msg.optBoolean("files")
                        DirectScreen.set(context, current.fingerprint, msg.optJSONObject("screen"))
                        continue
                    }
                    msg.put("from", session.id)
                    if (!Features.dispatch(context, msg)) dev.niro.phone.Trace.dropped(msg, "no feature takes it")
                }
            } catch (e: IOException) {
                Log.i(TAG, "direct: connection ended: ${e.javaClass.simpleName}")
            } finally {
                proven()
                runCatching { socket.close() }
                session?.close()
                session?.let { DirectFiles.closed(context, it) }
                if (session != null && sessions.remove(session)) {
                    refreshNotification(context)
                    if (sessions.isEmpty()) {
                        DirectServers.list = org.json.JSONArray() // its readings are not news any more, and its agents neither
                        DirectAgents.view = null
                        Features.computersChanged(context, false)
                        // No computer left: wait at the relay, if one was named.
                        DirectRelay.kick()
                        stopIfUnpaired(context)
                    }
                }
            }
        }

        /**
         * A computer the phone doesn't know: only the one the pairing link named, and only if it
         * proves it knows the link's secret. Its name, once paired; null otherwise.
         */
        private fun pair(context: Context, socket: SSLSocket, ask: JSONObject, fingerprint: String): String? {
            // Not a word in the log for each phone around that scanned nothing: the computer asks them all.
            val pending = PendingPairing.current ?: return null
            if (pending.expired || pending.computerFingerprint != fingerprint) {
                Log.i(TAG, "direct: pairing ${if (pending.expired) "expired" else "is for another computer"}")
                return null
            }
            val phone = DirectKeys.fingerprint()
            val expected = DirectKeys.hmacHex(pending.secretHex, "niro-pair-computer:$phone:$fingerprint")
            if (ask.optString("t") != "pair" || !java.security.MessageDigest.isEqual(ask.optString("proof").toByteArray(), expected.toByteArray())) {
                Log.i(TAG, "direct: a pairing attempt with the wrong proof")
                return null
            }
            PendingPairing.current = null // once
            val name = ask.optString("name").ifEmpty { pending.name }.take(100)
            val answer = JSONObject().put("t", "paired")
                .put("proof", DirectKeys.hmacHex(pending.secretHex, "niro-pair-phone:$phone:$fingerprint"))
                .put("model", Build.MODEL).put("name", phoneName(context))
            val out = DataOutputStream(socket.outputStream)
            val bytes = answer.toString().toByteArray()
            out.writeInt(bytes.size); out.writeByte(0); out.write(bytes); out.flush()
            // One computer per phone: one paired before hears it is no longer, and forgets this phone.
            sessions.filter { it.fingerprint != fingerprint }.forEach { it.bye(UNPAIRED) }
            DirectKeys.pair(context, fingerprint, name)
            DirectRelay.set(context, "", "") // its relay was the last computer's; the new one names its own
            Log.i(TAG, "direct: paired with $name")
            return name
        }

        private val UNPAIRED get() = JSONObject().put("t", "unpaired")

        /** Unpaired here (MainActivity): the computer, if connected, hears it and forgets this phone too. */
        fun unpair(context: Context, fingerprint: String) {
            DirectKeys.forget(context, fingerprint) // first: its connection, as it ends, looks whether anything is still paired
            sessions.filter { it.fingerprint == fingerprint }.forEach { it.bye(UNPAIRED) }
            if (DirectKeys.paired(context).isEmpty()) DirectRelay.set(context, "", "") // nobody to wait for at the relay
            DirectScreen.stop()
            DirectScreen.start(context)
            Log.i(TAG, "direct: unpaired ${fingerprint.take(8)}")
            if (sessions.isEmpty()) stopIfUnpaired(context) // else once it has heard it
        }

        private fun start(context: Context, session: Session) {
            // The same computer again: its last connection died without a word, and only looked open.
            sessions.filter { it.fingerprint == session.fingerprint }.forEach { it.close() }
            sessions += session
            // A computer is here: the relay connection is not needed while it stays.
            DirectRelay.reconnect()
            refreshNotification(context)
            session.send(JSONObject().put("t", "hello").put("sdk", Build.VERSION.SDK_INT).put("shared", true).put("direct", true).put("files", true)
                .put("model", Build.MODEL).put("name", phoneName(context)).put("android", Build.VERSION.RELEASE).put("proto", 1)
                .put("version", runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrDefault(0L)))
            session.send(JSONObject().put("t", "app").put("linked", true))
            DirectServers.greet(session)
            AppFeatures.registerAll()
            // Each time, not only the first: what is told on a change (status, notifications) this computer hasn't had.
            Features.computersChanged(context, true)
            NotificationMirror.wake(context)
        }

        /** What its owner calls the phone ("Redmi 12"); its model otherwise. */
        private fun phoneName(context: Context): String =
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.take(100)?.ifBlank { null } ?: Build.MODEL

        /** The next message; pieces of files before it go to [piece], each with its stream's number in its first 4 bytes. */
        private fun read(input: DataInputStream, label: String = "direct", max: Int = MAX_FRAME, piece: ((Int, ByteArray) -> Unit)? = null): JSONObject? {
            while (true) {
                val length = input.readInt()
                if (length < 0 || length > max) throw IOException("frame of $length bytes")
                val kind = input.readByte().toInt()
                val bytes = ByteArray(length)
                input.readFully(bytes)
                if (kind == 1 && length >= 4) piece?.invoke(java.nio.ByteBuffer.wrap(bytes).int, bytes)
                if (kind != 0) continue // a kind this app doesn't take
                return (runCatching { JSONObject(String(bytes)) }.getOrNull() ?: JSONObject())
                    .also { dev.niro.phone.Trace.received(label, it, length) }
            }
        }
    }
}
