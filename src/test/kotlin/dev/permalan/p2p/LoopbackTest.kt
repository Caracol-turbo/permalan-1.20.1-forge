package dev.permalan.p2p

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LoopbackTest {
    @Test
    fun `loopback is always IPv4 127_0_0_1`() {
        assertTrue(Loopback.V4 is Inet4Address)
        assertEquals("127.0.0.1", Loopback.V4.hostAddress)
        assertEquals(Loopback.V4, VoiceChat.LOOPBACK)
    }

    @Test
    fun `a proxy bound on Loopback V4 accepts a dial to 127_0_0_1`() {
        ServerSocket(0, 50, Loopback.V4).use { ss ->
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", ss.localPort), 2000)
                ss.accept().use { assertTrue(it.isConnected) }
            }
        }
    }
}
