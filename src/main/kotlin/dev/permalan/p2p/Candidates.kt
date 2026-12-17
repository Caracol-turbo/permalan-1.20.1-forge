package dev.permalan.p2p

import dev.permalan.PermaLan
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.nio.channels.DatagramChannel

object Candidates {
    val DEFAULT_STUN_SERVERS = listOf(
        Endpoint("stun.cloudflare.com", 3478),
        Endpoint("stun.l.google.com", 19302)
    )

    fun gather(channel: DatagramChannel, localPort: Int, upnp: Endpoint?): List<Candidate> =
        gather(channel, localPort, upnp, DEFAULT_STUN_SERVERS)

    fun gather(
        channel: DatagramChannel,
        localPort: Int,
        upnp: Endpoint?,
        stunServers: List<Endpoint>,
    ): List<Candidate> {
        val local6 = mutableListOf<Endpoint>()
        val local4 = mutableListOf<Endpoint>()

        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            if (ifaces != null) {
                for (iface in ifaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.inetAddresses) {
                        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) {
                            continue
                        }
                        when (addr) {
                            is Inet6Address -> {
                                if (!addr.isSiteLocalAddress && !isUniqueLocalIpv6(addr)) {
                                    val host = addr.hostAddress.substringBefore('%')
                                    local6.add(Endpoint(host, localPort))
                                }
                            }
                            is Inet4Address -> {
                                local4.add(Endpoint(addr.hostAddress, localPort))
                            }
                            else -> Unit
                        }
                    }
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to enumerate network interfaces: {}", e.message)
        }

        val nat = Stun.query(channel, stunServers)
        if (stunServers.size > 1) {
            val natKey = when {
                nat.mapped.isEmpty() -> "unknown"
                nat.mapped.map { it.port }.distinct().size > 1 -> "varies"
                else -> "consistent"
            }
            P2pDiagnostics.natMapping = natKey
            val verdict = when (natKey) {
                "unknown" -> "unknown (STUN failed)"
                "varies" -> "varies (symmetric NAT likely: direct P2P will probably fail)"
                else -> "consistent"
            }
            PermaLan.LOG.info("P2P NAT mapping: {}", verdict)
        }
        return orderAndDedupe(local6 = local6, stun = nat.mapped, upnp = upnp, local4 = local4)
    }

    fun formatKindCounts(candidates: List<Candidate>): String {
        val counts = LinkedHashMap<String, Int>()
        for (kind in KNOWN_KINDS) counts[kind] = 0
        for (c in candidates) counts[c.kind] = (counts[c.kind] ?: 0) + 1
        return counts.entries.joinToString(", ") { "${it.key}=${it.value}" }
    }

    private val KNOWN_KINDS = listOf("local4", "local6", "stun", "upnp")

    internal fun orderAndDedupe(
        local6: List<Endpoint>,
        stun: List<Endpoint>,
        upnp: Endpoint?,
        local4: List<Endpoint>
    ): List<Candidate> {
        val ordered = ArrayList<Candidate>(local6.size + stun.size + local4.size + 1)
        for (ep in local6) ordered.add(Candidate("local6", ep))
        for (ep in stun) ordered.add(Candidate("stun", ep))
        if (upnp != null) ordered.add(Candidate("upnp", upnp))
        for (ep in local4) ordered.add(Candidate("local4", ep))
        return ordered.distinctBy { it.endpoint }
    }

    private fun isUniqueLocalIpv6(addr: Inet6Address): Boolean {
        val bytes = addr.address
        return bytes.isNotEmpty() && (bytes[0].toInt() and 0xFE) == 0xFC
    }
}
