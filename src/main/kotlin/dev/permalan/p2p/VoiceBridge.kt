package dev.permalan.p2p

import dev.permalan.PermaLan
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Simple Voice Chat (mod id "voicechat") talks over its own UDP port, which the P2P bridge and the
 * relay would not carry. The host names that port in its P2P offer; a guest connected over P2P
 * listens on the same port on 127.0.0.1 (where its game thinks the server is) and both sides pass
 * the voice packets as encrypted datagrams of the P2P session.
 */
object VoiceChat {
    const val MOD_ID = "voicechat"

    // Test hooks: pretend the mod is there, and pick the ports (host and guest share one machine).
    @Volatile internal var testInstalled: Boolean? = null
    @Volatile internal var testHostPort: Int? = null
    @Volatile internal var testGuestPort: Int? = null

    fun installed(): Boolean = testInstalled ?: try {
        PermaLan.modListProvider().any { it.substringBefore('@') == MOD_ID }
    } catch (_: Exception) {
        false
    }

    /**
     * The UDP port of the host's voice server, or null without Simple Voice Chat. In a world
     * opened to LAN (always the case with PermaLAN) Simple Voice Chat moves its server to the
     * game's port number, whatever its config says.
     */
    fun hostPort(gamePort: Int): Int? {
        if (!installed()) return null
        return testHostPort ?: gamePort
    }

    internal val LOOPBACK: InetAddress = InetAddress.getLoopbackAddress()
}

/** Host side: one local socket per guest session, between the session and the voice server. */
class HostVoiceBridge(private val engine: P2pEngine, private val voicePort: Int) : AutoCloseable {
    private val sockets = ConcurrentHashMap<Int, DatagramSocket>()
    private val lastUse = ConcurrentHashMap<Int, Long>()

    @Volatile
    private var closed = false

    init {
        engine.datagramHandler = { sessionId, data -> fromGuest(sessionId, data) }
        PermaLan.LOG.info("Voice chat: P2P guests reach the voice server on UDP port {}", voicePort)
    }

    private fun fromGuest(sessionId: Int, data: ByteArray) {
        if (closed) return
        val socket = sockets[sessionId] ?: open(sessionId) ?: return
        lastUse[sessionId] = System.currentTimeMillis()
        try {
            socket.send(DatagramPacket(data, data.size, VoiceChat.LOOPBACK, voicePort))
        } catch (_: IOException) {
        }
    }

    private fun open(sessionId: Int): DatagramSocket? = try {
        val socket = DatagramSocket(InetSocketAddress(VoiceChat.LOOPBACK, 0))
        socket.soTimeout = IDLE_CHECK_MILLIS
        sockets[sessionId] = socket
        Thread({ pump(sessionId, socket) }, "PermaLAN-Voice-$sessionId").apply { isDaemon = true }.start()
        socket
    } catch (e: IOException) {
        PermaLan.LOG.warn("Voice chat: no local socket for a P2P guest: {}", e.message)
        null
    }

    private fun pump(sessionId: Int, socket: DatagramSocket) {
        val buf = ByteArray(BUFFER_SIZE)
        while (!closed && !socket.isClosed) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                lastUse[sessionId] = System.currentTimeMillis()
                engine.sendDatagram(sessionId, packet.data.copyOf(packet.length))
            } catch (_: SocketTimeoutException) {
                val idle = System.currentTimeMillis() - (lastUse[sessionId] ?: 0L)
                if (idle > IDLE_CLOSE_MILLIS) break
            } catch (_: IOException) {
                break
            }
        }
        sockets.remove(sessionId, socket)
        lastUse.remove(sessionId)
        socket.close()
    }

    override fun close() {
        closed = true
        engine.datagramHandler = null
        sockets.values.forEach { it.close() }
        sockets.clear()
    }

    private companion object {
        const val BUFFER_SIZE = 4096
        const val IDLE_CHECK_MILLIS = 10_000
        const val IDLE_CLOSE_MILLIS = 120_000L
    }
}

/** Guest side: stands in for the host's voice server on 127.0.0.1. */
class GuestVoiceBridge private constructor(
    private val engine: P2pEngine,
    private val sessionId: Int,
    private val socket: DatagramSocket,
) : AutoCloseable {
    @Volatile
    private var voiceClient: SocketAddress? = null

    init {
        engine.datagramHandler = { sid, data ->
            val to = voiceClient
            if (sid == sessionId && to != null) {
                try {
                    socket.send(DatagramPacket(data, data.size, to))
                } catch (_: IOException) {
                }
            }
        }
        Thread({ pump() }, "PermaLAN-Voice").apply { isDaemon = true }.start()
    }

    private fun pump() {
        val buf = ByteArray(4096)
        while (!socket.isClosed) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                voiceClient = packet.socketAddress
                engine.sendDatagram(sessionId, packet.data.copyOf(packet.length))
            } catch (_: IOException) {
                break
            }
        }
    }

    override fun close() {
        engine.datagramHandler = null
        socket.close()
    }

    companion object {
        /** Listens on 127.0.0.1:[port]; null (and voice chat stays off) when the port is taken. */
        fun start(engine: P2pEngine, sessionId: Int, hostPort: Int): GuestVoiceBridge? = try {
            val port = VoiceChat.testGuestPort ?: hostPort
            val socket = DatagramSocket(InetSocketAddress(VoiceChat.LOOPBACK, port))
            PermaLan.LOG.info("Voice chat: carried over P2P (local UDP port {})", port)
            GuestVoiceBridge(engine, sessionId, socket)
        } catch (e: IOException) {
            PermaLan.LOG.warn("Voice chat: cannot listen on local UDP port {}: {}", hostPort, e.message)
            null
        }
    }
}
