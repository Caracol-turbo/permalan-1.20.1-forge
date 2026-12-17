package dev.permalan.transport

import dev.permalan.PermaLan
import dev.permalan.lease.Transport
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

object E4mcWatcher {
    private val DOMAIN_REGEX = Regex("([a-z0-9-]+\\.)+e4mc\\.link", RegexOption.IGNORE_CASE)
    private val listeners = CopyOnWriteArraySet<(String) -> Unit>()

    @Volatile
    private var lastSeenDomain: String? = null

    @JvmStatic
    fun onChatText(text: String) {
        val match = DOMAIN_REGEX.find(text) ?: return
        val domain = match.value.lowercase(Locale.ROOT)
        lastSeenDomain = domain
        for (listener in listeners) {
            try {
                listener(domain)
            } catch (e: Exception) {
                PermaLan.LOG.warn("E4mcWatcher listener error: {}", e.message)
            }
        }
    }

    @JvmStatic
    fun lastDomain(): String? = lastSeenDomain

    @JvmStatic
    fun clear() {
        lastSeenDomain = null
    }

    internal fun addListener(listener: (String) -> Unit) {
        listeners.add(listener)
    }

    internal fun removeListener(listener: (String) -> Unit) {
        listeners.remove(listener)
    }
}

class HostTransports(
    private val port: Int,
    private val onChange: (List<Transport>) -> Unit,
) {
    private val stateLock = Any()

    private var lanTransports: List<Transport> = emptyList()
    private var tailscaleTransports: List<Transport> = emptyList()
    private var upnpTransport: Transport? = null
    private var upnpMapping: UpnpMapping? = null
    private var e4mcDomain: String? = null
    private var stopped = false
    private var started = false
    private var lastPublished: List<Transport>? = null

    @Volatile
    var onUpnpFinished: (() -> Unit)? = null

    private val e4mcListener: (String) -> Unit = { domain ->
        var toPublish: List<Transport>? = null
        synchronized(stateLock) {
            if (!stopped && e4mcDomain != domain) {
                e4mcDomain = domain
                val snap = buildSortedSnapshotLocked()
                if (snap != lastPublished) {
                    lastPublished = snap
                    toPublish = snap
                }
            }
        }
        toPublish?.let { onChange(it) }
    }

    fun start() {
        val initial: List<Transport>
        synchronized(stateLock) {
            if (stopped || started) return
            started = true
            E4mcWatcher.addListener(e4mcListener)
            E4mcWatcher.lastDomain()?.let { e4mcDomain = it }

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
            upnpTransport = null
        }
        E4mcWatcher.removeListener(e4mcListener)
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
        } catch (e: Exception) {
            PermaLan.LOG.warn("UPnP transport setup failed: {}", e.message)
        } finally {
            if (!isStopped()) {
                onUpnpFinished?.invoke()
            }
        }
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
        e4mcDomain?.let { combined.add(Transport("e4mc", it)) }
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
            "e4mc" to 0,
            "upnp" to 1,
            "tailscale" to 2,
            "lan" to 3,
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
