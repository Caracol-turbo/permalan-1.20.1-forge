package dev.permalan.p2p

import java.net.Inet4Address
import java.net.InetAddress

/**
 * The IPv4 loopback address, used for every local socket that Minecraft dials as "127.0.0.1".
 *
 * NeoForge starts the JVM with `-Djava.net.preferIPv6Addresses=system`, which makes
 * [InetAddress.getLoopbackAddress] return `::1`. A proxy bound there refuses Minecraft's
 * connection to 127.0.0.1 ("Connection refused: getsockopt"), so never use getLoopbackAddress.
 */
internal object Loopback {
    val V4: InetAddress = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1)) as Inet4Address
}
