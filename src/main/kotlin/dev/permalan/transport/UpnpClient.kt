package dev.permalan.transport

import dev.permalan.PermaLan
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.InputStream
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

data class UpnpGateway(val controlUrl: String, val serviceType: String, val localAddress: InetAddress)

data class UpnpMapping(
    val gateway: UpnpGateway,
    val externalIp: String,
    val externalPort: Int,
    val internalPort: Int,
    val protocol: String = "TCP",
)

object UpnpClient {
    private const val SSDP_ADDRESS = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val HTTP_TIMEOUT_MS = 2000
    private const val MAX_TOTAL_MS = 9500L
    private const val MAX_RESPONSE_BYTES = 512 * 1024

    private val SEARCH_TARGETS = listOf(
        "urn:schemas-upnp-org:device:InternetGatewayDevice:1",
        "urn:schemas-upnp-org:device:InternetGatewayDevice:2",
        "urn:schemas-upnp-org:service:WANIPConnection:1",
    )

    private val WAN_SERVICE_PREFIXES = listOf(
        "urn:schemas-upnp-org:service:WANIPConnection:",
        "urn:schemas-upnp-org:service:WANPPPConnection:",
    )

    fun discover(timeoutMillis: Int = 3000): UpnpGateway? {
        if (timeoutMillis <= 0) return null
        return try {
            val startNs = System.nanoTime()
            val ssdpBudgetMs = timeoutMillis.coerceIn(100, 5000).toLong()
            val overallDeadlineNs = startNs + minOf(ssdpBudgetMs + 5000L, MAX_TOTAL_MS) * 1_000_000L
            val ssdpDeadlineNs = startNs + ssdpBudgetMs * 1_000_000L

            val locations = linkedSetOf<String>()
            DatagramSocket().use { socket ->
                val group = InetAddress.getByName(SSDP_ADDRESS)
                for (st in SEARCH_TARGETS) {
                    val payload = buildMSearch(st)
                    socket.send(DatagramPacket(payload, payload.size, group, SSDP_PORT))
                }

                val buffer = ByteArray(4096)
                while (true) {
                    val remainingMs = ((ssdpDeadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                    if (remainingMs <= 0) break
                    socket.soTimeout = remainingMs
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val response = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                    parseSsdpLocation(response)?.let { locations.add(it) }
                }
            }

            for (location in locations) {
                val remainingMs = ((overallDeadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                if (remainingMs <= 0) break

                val uri = try {
                    URI(location)
                } catch (_: Exception) {
                    continue
                }
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") continue
                val host = uri.host ?: continue

                val xml = try {
                    httpGet(uri, minOf(HTTP_TIMEOUT_MS, remainingMs))
                } catch (e: Exception) {
                    PermaLan.LOG.debug("UPnP description fetch failed for {}: {}", location, e.message)
                    continue
                } ?: continue

                val (controlUrl, serviceType) = parseIgdDescription(xml, location) ?: continue
                val probePort = if (uri.port > 0) uri.port else 80
                val localAddress = try {
                    DatagramSocket().use { probe ->
                        probe.connect(InetAddress.getByName(host), probePort)
                        probe.localAddress
                    }
                } catch (e: Exception) {
                    PermaLan.LOG.debug("UPnP localAddress probe failed for {}: {}", host, e.message)
                    continue
                }
                if (localAddress == null || localAddress.isAnyLocalAddress) continue

                return UpnpGateway(controlUrl, serviceType, localAddress)
            }
            null
        } catch (e: Exception) {
            PermaLan.LOG.warn("UPnP discover failed: {}", e.message)
            null
        }
    }

    fun map(gateway: UpnpGateway, internalPort: Int, description: String, protocol: String = "TCP"): UpnpMapping? {
        if (internalPort !in 1..65535) return null
        return try {
            val deadlineNs = System.nanoTime() + MAX_TOTAL_MS * 1_000_000L
            for (offset in 0..4) {
                val externalPort = internalPort + offset
                if (externalPort !in 1..65535) continue
                val remainingMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                if (remainingMs <= 0) {
                    PermaLan.LOG.warn("UPnP AddPortMapping timed out")
                    return null
                }

                val args = listOf(
                    "NewRemoteHost" to "",
                    "NewExternalPort" to externalPort.toString(),
                    "NewProtocol" to protocol,
                    "NewInternalPort" to internalPort.toString(),
                    "NewInternalClient" to gateway.localAddress.hostAddress,
                    "NewEnabled" to "1",
                    "NewPortMappingDescription" to description,
                    "NewLeaseDuration" to "0",
                )
                val (status, body) = soapPost(
                    gateway.controlUrl,
                    gateway.serviceType,
                    "AddPortMapping",
                    args,
                    minOf(HTTP_TIMEOUT_MS, remainingMs),
                )
                val errorCode = parseSoapErrorCode(body)
                if (status in 200..299 && errorCode == null) {
                    val ipRemainingMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                    if (ipRemainingMs <= 0) {
                        PermaLan.LOG.warn("UPnP GetExternalIPAddress timed out")
                        return null
                    }
                    val (ipStatus, ipBody) = soapPost(
                        gateway.controlUrl,
                        gateway.serviceType,
                        "GetExternalIPAddress",
                        emptyList(),
                        minOf(HTTP_TIMEOUT_MS, ipRemainingMs),
                    )
                    if (ipStatus !in 200..299 || parseSoapErrorCode(ipBody) != null) {
                        PermaLan.LOG.warn("UPnP GetExternalIPAddress failed with HTTP {} (error={})", ipStatus, parseSoapErrorCode(ipBody))
                        return null
                    }
                    val externalIp = parseSoapValue(ipBody, "NewExternalIPAddress")
                    if (externalIp == null) {
                        PermaLan.LOG.warn("UPnP GetExternalIPAddress missing NewExternalIPAddress")
                        return null
                    }
                    return UpnpMapping(gateway, externalIp, externalPort, internalPort, protocol)
                }

                if (errorCode == 718) {
                    continue
                }

                PermaLan.LOG.warn("UPnP AddPortMapping failed on port {} with HTTP {} (error={})", externalPort, status, errorCode)
                return null
            }

            PermaLan.LOG.warn("UPnP AddPortMapping failed: all candidate external ports conflicted")
            null
        } catch (e: Exception) {
            PermaLan.LOG.warn("UPnP map failed: {}", e.message)
            null
        }
    }

    fun unmap(mapping: UpnpMapping) {
        try {
            val args = listOf(
                "NewRemoteHost" to "",
                "NewExternalPort" to mapping.externalPort.toString(),
                "NewProtocol" to mapping.protocol,
            )
            soapPost(
                mapping.gateway.controlUrl,
                mapping.gateway.serviceType,
                "DeletePortMapping",
                args,
                HTTP_TIMEOUT_MS,
            )
        } catch (_: Exception) {
            // Best-effort cleanup; ignore errors.
        }
    }

    internal fun parseSsdpLocation(response: String): String? {
        for (line in response.lineSequence()) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            if (line.substring(0, colon).trim().equals("LOCATION", ignoreCase = true)) {
                val value = line.substring(colon + 1).trim()
                if (value.isNotEmpty()) return value
            }
        }
        return null
    }

    internal fun parseIgdDescription(xml: String, locationUrl: String): Pair<String, String>? {
        val doc = parseXml(xml) ?: return null
        val urlBase = findFirstElementByLocalName(doc, "URLBase")
            ?.textContent
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: locationUrl

        val elements = doc.getElementsByTagName("*")
        for (i in 0 until elements.length) {
            val node = elements.item(i) as? Element ?: continue
            if (localName(node) != "service") continue

            val serviceType = findDirectChildText(node, "serviceType") ?: continue
            if (WAN_SERVICE_PREFIXES.none { serviceType.startsWith(it) }) continue

            val controlUrl = findDirectChildText(node, "controlURL") ?: continue
            val resolved = try {
                URI(urlBase).resolve(controlUrl).toString()
            } catch (_: Exception) {
                return null
            }
            return resolved to serviceType
        }
        return null
    }

    internal fun soapEnvelope(serviceType: String, action: String, args: List<Pair<String, String>>): String {
        val argsXml = args.joinToString("") { (key, value) ->
            "<$key>${escapeXml(value)}</$key>"
        }
        return """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$action xmlns:u="${escapeXml(serviceType)}">$argsXml</u:$action>
  </s:Body>
</s:Envelope>"""
    }

    internal fun parseSoapValue(xml: String, tag: String): String? {
        val doc = parseXml(xml) ?: return null
        return findFirstElementByLocalName(doc, tag)
            ?.textContent
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    internal fun parseSoapErrorCode(xml: String): Int? {
        return parseSoapValue(xml, "errorCode")?.toIntOrNull()
    }

    fun isPublicIpv4(ip: String): Boolean {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.any { it !in '0'..'9' }) return false
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255) return false
            octets[i] = value
        }
        val a = octets[0]
        val b = octets[1]
        if (a == 0) return false                        // 0.0.0.0/8
        if (a == 10) return false                       // 10.0.0.0/8
        if (a == 100 && b in 64..127) return false      // 100.64.0.0/10 (CGNAT)
        if (a == 127) return false                      // 127.0.0.0/8
        if (a == 169 && b == 254) return false          // 169.254.0.0/16 (link-local)
        if (a == 172 && b in 16..31) return false       // 172.16.0.0/12
        if (a == 192 && b == 168) return false          // 192.168.0.0/16
        if (a >= 224) return false                      // multicast / reserved / broadcast
        return true
    }

    private fun buildMSearch(st: String): ByteArray {
        val msg = "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: $st\r\n" +
            "\r\n"
        return msg.toByteArray(StandardCharsets.UTF_8)
    }

    private fun httpGet(uri: URI, timeoutMs: Int): String? {
        val conn = uri.toURL().openConnection() as HttpURLConnection
        return try {
            val t = timeoutMs.coerceIn(100, HTTP_TIMEOUT_MS)
            conn.requestMethod = "GET"
            conn.connectTimeout = t
            conn.readTimeout = t
            val status = conn.responseCode
            if (status !in 200..299) return null
            readBoundedUtf8(conn.inputStream)
        } finally {
            conn.disconnect()
        }
    }

    private fun soapPost(
        controlUrl: String,
        serviceType: String,
        action: String,
        args: List<Pair<String, String>>,
        timeoutMs: Int,
    ): Pair<Int, String> {
        val uri = URI(controlUrl)
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") { "Unsupported UPnP control URL scheme: $scheme" }
        val conn = uri.toURL().openConnection() as HttpURLConnection
        return try {
            val t = timeoutMs.coerceIn(100, HTTP_TIMEOUT_MS)
            val bodyBytes = soapEnvelope(serviceType, action, args).toByteArray(StandardCharsets.UTF_8)
            conn.requestMethod = "POST"
            conn.connectTimeout = t
            conn.readTimeout = t
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPAction", "\"$serviceType#$action\"")
            conn.setFixedLengthStreamingMode(bodyBytes.size)
            conn.outputStream.use { it.write(bodyBytes) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = if (stream != null) readBoundedUtf8(stream) else ""
            status to body
        } finally {
            conn.disconnect()
        }
    }

    private fun readBoundedUtf8(stream: InputStream): String {
        stream.use { input ->
            val buf = ByteArray(4096)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (total < MAX_RESPONSE_BYTES) {
                val read = input.read(buf, 0, minOf(buf.size, MAX_RESPONSE_BYTES - total))
                if (read < 0) break
                out.write(buf, 0, read)
                total += read
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }
    }

    private fun parseXml(xml: String): Document? {
        if (xml.isBlank()) return null
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                isXIncludeAware = false
                isExpandEntityReferences = false
            }
            val builder = factory.newDocumentBuilder().apply {
                setErrorHandler(object : ErrorHandler {
                    override fun warning(e: SAXParseException) {}
                    override fun error(e: SAXParseException) { throw e }
                    override fun fatalError(e: SAXParseException) { throw e }
                })
            }
            builder.parse(InputSource(StringReader(xml)))
        } catch (_: Exception) {
            null
        }
    }

    private fun localName(node: Node): String {
        val raw = node.localName ?: node.nodeName
        return raw.substringAfter(':')
    }

    private fun findFirstElementByLocalName(doc: Document, targetLocalName: String): Element? {
        val elements = doc.getElementsByTagName("*")
        for (i in 0 until elements.length) {
            val el = elements.item(i) as? Element ?: continue
            if (localName(el) == targetLocalName) return el
        }
        return null
    }

    private fun findDirectChildText(parent: Element, targetLocalName: String): String? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localName(child) == targetLocalName) {
                return child.textContent?.trim()?.takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun escapeXml(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
}
