package dev.permalan.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpnpClientTest {

    @Test
    fun parseSsdpLocationLowercaseHeader() {
        val response = listOf(
            "HTTP/1.1 200 OK",
            "CACHE-CONTROL: max-age=120",
            "location:   http://192.168.1.1:5000/rootDesc.xml  ",
            "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1",
            "",
            "",
        ).joinToString("\r\n")

        assertEquals("http://192.168.1.1:5000/rootDesc.xml", UpnpClient.parseSsdpLocation(response))
    }

    @Test
    fun parseSsdpLocationMissingReturnsNull() {
        val response = "HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\n\r\n"
        assertNull(UpnpClient.parseSsdpLocation(response))
    }

    @Test
    fun parseIgd1WithUrlBaseAndRelativeControlUrl() {
        val xml = """
            <?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <URLBase>http://192.168.1.1:5431/</URLBase>
              <device>
                <deviceType>urn:schemas-upnp-org:device:InternetGatewayDevice:1</deviceType>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:Layer3Forwarding:1</serviceType>
                    <controlURL>/ctl/L3F</controlURL>
                  </service>
                </serviceList>
                <deviceList>
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:WANDevice:1</deviceType>
                    <deviceList>
                      <device>
                        <deviceType>urn:schemas-upnp-org:device:WANConnectionDevice:1</deviceType>
                        <serviceList>
                          <service>
                            <serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType>
                            <controlURL>/ctl/IPConn</controlURL>
                          </service>
                        </serviceList>
                      </device>
                    </deviceList>
                  </device>
                </deviceList>
              </device>
            </root>
        """.trimIndent()

        val parsed = UpnpClient.parseIgdDescription(xml, "http://192.168.1.1:5431/dyndev/uuid:1234")
        assertEquals(
            "http://192.168.1.1:5431/ctl/IPConn" to "urn:schemas-upnp-org:service:WANIPConnection:1",
            parsed,
        )
    }

    @Test
    fun parseIgdWithWanPppConnectionOnlyAndLocationFallback() {
        val xml = """
            <?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <deviceType>urn:schemas-upnp-org:device:InternetGatewayDevice:2</deviceType>
                <deviceList>
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:WANConnectionDevice:2</deviceType>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:WANPPPConnection:1</serviceType>
                        <controlURL>upnp/control/WANPPPConn1</controlURL>
                      </service>
                    </serviceList>
                  </device>
                </deviceList>
              </device>
            </root>
        """.trimIndent()

        val parsed = UpnpClient.parseIgdDescription(xml, "http://192.168.0.1:49152/igd/desc.xml")
        assertEquals(
            "http://192.168.0.1:49152/igd/upnp/control/WANPPPConn1" to "urn:schemas-upnp-org:service:WANPPPConnection:1",
            parsed,
        )
    }

    @Test
    fun doctypePayloadRejectedAsNull() {
        val xxeIgd = """
            <?xml version="1.0"?>
            <!DOCTYPE root [
              <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <root>
              <device>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType>
                    <controlURL>/ctl/IPConn</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        assertNull(UpnpClient.parseIgdDescription(xxeIgd, "http://192.168.1.1:5000/desc.xml"))

        val xxeSoap = """
            <?xml version="1.0"?>
            <!DOCTYPE Envelope [<!ENTITY e "203.0.113.5">]>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:GetExternalIPAddressResponse xmlns:u="urn:schemas-upnp-org:service:WANIPConnection:1">
                  <NewExternalIPAddress>&e;</NewExternalIPAddress>
                </u:GetExternalIPAddressResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        assertNull(UpnpClient.parseSoapValue(xxeSoap, "NewExternalIPAddress"))
    }

    @Test
    fun soapEnvelopeBuildsValidXmlAndEscapesValues() {
        val envelope = UpnpClient.soapEnvelope(
            "urn:schemas-upnp-org:service:WANIPConnection:1",
            "AddPortMapping",
            listOf(
                "NewRemoteHost" to "",
                "NewExternalPort" to "25565",
                "NewPortMappingDescription" to "PermaLAN & <test>",
            ),
        )
        assertTrue(envelope.contains("<u:AddPortMapping xmlns:u=\"urn:schemas-upnp-org:service:WANIPConnection:1\">"))
        assertTrue(envelope.contains("<NewRemoteHost></NewRemoteHost>"))
        assertTrue(envelope.contains("<NewExternalPort>25565</NewExternalPort>"))
        assertTrue(envelope.contains("<NewPortMappingDescription>PermaLAN &amp; &lt;test&gt;</NewPortMappingDescription>"))
    }

    @Test
    fun soapSuccessValueAndFaultErrorCode() {
        val successXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:GetExternalIPAddressResponse xmlns:u="urn:schemas-upnp-org:service:WANIPConnection:1">
                  <NewExternalIPAddress>203.0.113.42</NewExternalIPAddress>
                </u:GetExternalIPAddressResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        assertEquals("203.0.113.42", UpnpClient.parseSoapValue(successXml, "NewExternalIPAddress"))
        assertNull(UpnpClient.parseSoapErrorCode(successXml))

        val faultXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <s:Fault>
                  <faultcode>s:Client</faultcode>
                  <faultstring>UPnPError</faultstring>
                  <detail>
                    <UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
                      <errorCode>718</errorCode>
                      <errorDescription>ConflictInMappingEntry</errorDescription>
                    </UPnPError>
                  </detail>
                </s:Fault>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        assertEquals(718, UpnpClient.parseSoapErrorCode(faultXml))
    }

    @Test
    fun isPublicIpv4Table() {
        val nonPublic = listOf(
            "10.0.0.1",
            "10.255.255.254",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.0.1",
            "192.168.1.100",
            "100.64.0.1",
            "100.127.255.254",
            "127.0.0.1",
            "169.254.1.1",
            "0.0.0.0",
            "0.1.2.3",
            "224.0.0.1",
            "255.255.255.255",
            "not-an-ip",
            "256.1.1.1",
            "1.2.3",
            "::1",
            "",
        )
        for (ip in nonPublic) {
            assertFalse(UpnpClient.isPublicIpv4(ip), "Expected $ip to be non-public")
        }

        val publicIps = listOf(
            "1.1.1.1",
            "8.8.8.8",
            "172.15.255.254",
            "172.32.0.1",
            "100.63.255.254",
            "100.128.0.1",
            "192.167.1.1",
            "203.0.113.5",
        )
        for (ip in publicIps) {
            assertTrue(UpnpClient.isPublicIpv4(ip), "Expected $ip to be public")
        }
    }
}
