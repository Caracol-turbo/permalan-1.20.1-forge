package dev.permalan.transport

import dev.permalan.PermaLan
import dev.permalan.lease.Transport
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

class HostTransports(
    private val port: Int,
    private val onChange: (List<Transport>) -> Unit,
) {
    private val stateLock = Any()

    private var lanTransports: List<Transport> = emptyList()
    private var tailscaleTransports: List<Transport> = emptyList()
    private var upnpTransport: Transport? = null
    private var upnpMapping: UpnpMapping? = null
    private var voiceMapping: UpnpMapping? = null
    private var stopped = false
    private var started = false
    private var lastPublished: List<Transport>? = null

    @Volatile
    var onUpnpFinished: (() -> Unit)? = null

    fun start() {
        val initial: List<Transport>
        synchronized(stateLock) {
            if (stopped || started) return
            started = true

            val (lan, tailscale) = discoverLocalInterfaces(port)
            lanTransports = lan
            tailscaleTransports = tailscale

            initial = buildSortedSnapshotLocked()
            lastPublished = initial
        }
        onChange(initial)

        Thread({
            runUpnpDiscovery()
        }, "PermaLAN-UPnP").apply { isDaemon = true }.start()
    }

    fun current(): List<Transport> = synchronized(stateLock) {
        buildSortedSnapshotLocked()
    }

    fun best(): Transport? = current().firstOrNull()

    fun stop() {
        val mappingToUnmap: UpnpMapping?
        synchronized(stateLock) {
            if (stopped) return
            stopped = true
            mappingToUnmap = upnpMapping
            upnpMapping = null
            voiceMapping?.let { v -> Thread({ safeUnmap(v) }, "PermaLAN-UPnP-Unmap").apply { isDaemon = true }.start() }
            voiceMapping = null
            upnpTransport = null
        }
        if (mappingToUnmap != null) {
            Thread({
                try {
                    UpnpClient.unmap(mappingToUnmap)
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Failed to unmap UPnP port {}: {}", mappingToUnmap.externalPort, e.message)
                }
            }, "PermaLAN-UPnP-Unmap").apply { isDaemon = true }.start()
        }
    }

    private fun runUpnpDiscovery() {
        try {
            if (isStopped()) return
            val gateway = UpnpClient.discover() ?: return
            if (isStopped()) return

            val mapping = UpnpClient.map(gateway, port, "PermaLAN $port") ?: return
            if (isStopped()) {
                safeUnmap(mapping)
                return
            }

            if (!UpnpClient.isPublicIpv4(mapping.externalIp)) {
                PermaLan.LOG.warn("double NAT / CGNAT, UPnP address not reachable ({})", mapping.externalIp)
                safeUnmap(mapping)
                return
            }

            var toPublish: List<Transport>? = null
            var unmapLate = false
            synchronized(stateLock) {
                if (stopped) {
                    unmapLate = true
                } else {
                    upnpMapping = mapping
                    upnpTransport = Transport("upnp", "${mapping.externalIp}:${mapping.externalPort}")
                    val snap = buildSortedSnapshotLocked()
                    if (snap != lastPublished) {
                        lastPublished = snap
                        toPublish = snap
                    }
                }
            }
            if (unmapLate) {
                safeUnmap(mapping)
                return
            }
            PermaLan.LOG.info("UPnP mapped {}:{} -> local port {}", mapping.externalIp, mapping.externalPort, port)
            toPublish?.let { onChange(it) }
            mapVoicePort(gateway)
        } catch (e: Exception) {
            PermaLan.LOG.warn("UPnP transport setup failed: {}", e.message)
        } finally {
            if (!isStopped()) {
                onUpnpFinished?.invoke()
            }
        }
    }

    /**
     * Simple Voice Chat listens on a UDP port, and its clients use the port number the server
     * tells them: open the same external port, or leave voice chat to the P2P bridge.
     */
    private fun mapVoicePort(gateway: UpnpGateway) {
        // Usually the same number as the game's TCP port, but UDP needs its own mapping.
        val voicePort = dev.permalan.p2p.VoiceChat.hostPort(port) ?: return
        val mapping = try {
            UpnpClient.map(gateway, voicePort, "PermaLAN voice $voicePort", protocol = "UDP")
        } catch (e: Exception) {
            PermaLan.LOG.warn("UPnP voice chat port {} not mapped: {}", voicePort, e.message)
            null
        } ?: return
        if (mapping.externalPort != voicePort) {
            PermaLan.LOG.warn("UPnP voice chat port {} is taken on the router", voicePort)
            safeUnmap(mapping)
            return
        }
        val keep = synchronized(stateLock) {
            if (stopped) false else { voiceMapping = mapping; true }
        }
        if (!keep) safeUnmap(mapping) else PermaLan.LOG.info("UPnP mapped voice chat UDP port {}", voicePort)
    }

    private fun isStopped(): Boolean = synchronized(stateLock) { stopped }

    private fun safeUnmap(mapping: UpnpMapping) {
        try {
            UpnpClient.unmap(mapping)
        } catch (_: Exception) {
        }
    }

    private fun buildSortedSnapshotLocked(): List<Transport> {
        val combined = ArrayList<Transport>(lanTransports.size + tailscaleTransports.size + 2)
        upnpTransport?.let { combined.add(it) }
        combined.addAll(tailscaleTransports)
        combined.addAll(lanTransports)
        val only = dev.permalan.DevFlags.typeList(dev.permalan.DevFlags.HOST_TRANSPORTS)
        return combined
            .distinct()
            .filter { only == null || it.type in only }
            .sortedBy { PREFERENCE_ORDER[it.type] ?: Int.MAX_VALUE }
    }

    companion object {
        private val PREFERENCE_ORDER = mapOf(
            "upnp" to 0,
            "tailscale" to 1,
            "lan" to 2,
        )

        private val SKIPPED_INTERFACE_KEYWORDS = listOf(
            "vmware",
            "virtualbox",
            "vethernet",
            "hyper-v",
            "docker",
            "wsl",
            "loopback",
        )

        private fun discoverLocalInterfaces(port: Int): Pair<List<Transport>, List<Transport>> {
            val lan = ArrayList<Transport>()
            val tailscale = ArrayList<Transport>()
            val interfaces = try {
                NetworkInterface.getNetworkInterfaces()
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to enumerate network interfaces: {}", e.message)
                return emptyList<Transport>() to emptyList()
            } ?: return emptyList<Transport>() to emptyList()

            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val up = try {
                    iface.isUp && !iface.isLoopback
                } catch (_: Exception) {
                    false
                }
                if (!up) continue

                val displayLower = (iface.displayName ?: iface.name ?: "").lowercase(Locale.ROOT)
                val isTailscaleIface = displayLower.contains("tailscale")
                val isVirtual = try {
                    iface.isVirtual
                } catch (_: Exception) {
                    false
                }
                val skipLan = isVirtual || SKIPPED_INTERFACE_KEYWORDS.any { displayLower.contains(it) }

                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement() as? Inet4Address ?: continue
                    val host = addr.hostAddress ?: continue
                    if (isTailscaleIface && isTailscaleIpv4(addr)) {
                        tailscale.add(Transport("tailscale", "$host:$port"))
                    } else if (!skipLan && addr.isSiteLocalAddress) {
                        lan.add(Transport("lan", "$host:$port"))
                    }
                }
            }

            return lan.distinct().take(3) to tailscale.distinct()
        }

        private fun isTailscaleIpv4(addr: Inet4Address): Boolean {
            val b = addr.address
            if (b.size != 4) return false
            val first = b[0].toInt() and 0xFF
            val second = b[1].toInt() and 0xFF
            return first == 100 && (second and 0xC0) == 64
        }
    }
}
