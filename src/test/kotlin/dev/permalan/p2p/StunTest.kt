package dev.permalan.p2p

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StunTest {

    // RFC 5769 Section 2.1 transaction ID: b7 e7 a7 01 bc 34 d6 86 fa 87 df ae
    private val rfc5769TxId = byteArrayOf(
        0xb7.toByte(), 0xe7.toByte(), 0xa7.toByte(), 0x01,
        0xbc.toByte(), 0x34, 0xd6.toByte(), 0x86.toByte(),
        0xfa.toByte(), 0x87.toByte(), 0xdf.toByte(), 0xae.toByte()
    )

    @Test
    fun encodeBindingRequestProducesRfc5389Header() {
        val packet = Stun.encodeBindingRequest(rfc5769TxId)
        assertEquals(20, packet.size)
        val expected = byteArrayOf(
            0x00, 0x01, // Binding Request
            0x00, 0x00, // Message Length = 0
            0x21, 0x12, 0xa4.toByte(), 0x42, // Magic Cookie
            0xb7.toByte(), 0xe7.toByte(), 0xa7.toByte(), 0x01,
            0xbc.toByte(), 0x34, 0xd6.toByte(), 0x86.toByte(),
            0xfa.toByte(), 0x87.toByte(), 0xdf.toByte(), 0xae.toByte()
        )
        assertArrayEquals(expected, packet)
    }

    @Test
    fun encodeBindingRequestRejectsInvalidTxIdLength() {
        assertThrows(IllegalArgumentException::class.java) {
            Stun.encodeBindingRequest(ByteArray(11))
        }
    }

    @Test
    fun decodeRfc5769Ipv4XorMappedAddress() {
        // RFC 5769 Section 2.1 Binding Response with SOFTWARE ("test vector") + XOR-MAPPED-ADDRESS (192.0.2.1:32853)
        val response = byteArrayOf(
            0x01, 0x01, // Binding Success Response
            0x00, 0x1c, // Message Length = 28
            0x21, 0x12, 0xa4.toByte(), 0x42, // Magic Cookie
            0xb7.toByte(), 0xe7.toByte(), 0xa7.toByte(), 0x01,
            0xbc.toByte(), 0x34, 0xd6.toByte(), 0x86.toByte(),
            0xfa.toByte(), 0x87.toByte(), 0xdf.toByte(), 0xae.toByte(),
            // SOFTWARE attribute (0x8022), length 11 ("test vector") + 1 byte padding
            0x80.toByte(), 0x22, 0x00, 0x0b,
            0x74, 0x65, 0x73, 0x74, 0x20, 0x76, 0x65, 0x63, 0x74, 0x6f, 0x72, 0x00,
            // XOR-MAPPED-ADDRESS (0x0020), length 8, IPv4, port 0xa147 (^ 0x2112 = 32853), addr e1 12 a6 43 (^ cookie = 192.0.2.1)
            0x00, 0x20, 0x00, 0x08,
            0x00, 0x01, 0xa1.toByte(), 0x47,
            0xe1.toByte(), 0x12, 0xa6.toByte(), 0x43
        )

        val endpoint = Stun.decodeBindingResponse(response, rfc5769TxId)
        assertEquals(Endpoint("192.0.2.1", 32853), endpoint)
    }

    @Test
    fun decodeRfc5769Ipv6XorMappedAddress() {
        // RFC 5769 Section 2.3 Binding Response with XOR-MAPPED-ADDRESS (2001:db8:1234:5678:11:2233:4455:6677, port 32853)
        val response = byteArrayOf(
            0x01, 0x01, // Binding Success Response
            0x00, 0x18, // Message Length = 24
            0x21, 0x12, 0xa4.toByte(), 0x42, // Magic Cookie
            0xb7.toByte(), 0xe7.toByte(), 0xa7.toByte(), 0x01,
            0xbc.toByte(), 0x34, 0xd6.toByte(), 0x86.toByte(),
            0xfa.toByte(), 0x87.toByte(), 0xdf.toByte(), 0xae.toByte(),
            // XOR-MAPPED-ADDRESS (0x0020), length 20, IPv6 (0x02), port 0xa147 (^ 0x2112 = 32853)
            0x00, 0x20, 0x00, 0x14,
            0x00, 0x02, 0xa1.toByte(), 0x47,
            // X-Address = 2001:db8:1234:5678:11:2233:4455:6677 XOR (cookie + txId)
            0x01, 0x13, 0xa9.toByte(), 0xfa.toByte(),
            0xa5.toByte(), 0xd3.toByte(), 0xf1.toByte(), 0x79,
            0xbc.toByte(), 0x25, 0xf4.toByte(), 0xb5.toByte(),
            0xbe.toByte(), 0xd2.toByte(), 0xb9.toByte(), 0xd9.toByte()
        )

        val endpoint = Stun.decodeBindingResponse(response, rfc5769TxId)
        assertEquals(Endpoint("2001:db8:1234:5678:11:2233:4455:6677", 32853), endpoint)
    }

    @Test
    fun decodeFallsBackToMappedAddressAndPrefersXorMapped() {
        val mappedOnly = byteArrayOf(
            0x01, 0x01, 0x00, 0x0c,
            0x21, 0x12, 0xa4.toByte(), 0x42,
            0xb7.toByte(), 0xe7.toByte(), 0xa7.toByte(), 0x01,
            0xbc.toByte(), 0x34, 0xd6.toByte(), 0x86.toByte(),
            0xfa.toByte(), 0x87.toByte(), 0xdf.toByte(), 0xae.toByte(),
            // MAPPED-ADDRESS (0x0001): 198.51.100.2:45000 (0xafc8)
            0x00, 0x01, 0x00, 0x08,
            0x00, 0x01, 0xaf.toByte(), 0xc8.toByte(),
            0xc6.toByte(), 0x33, 0x64, 0x02
        )
        assertEquals(Endpoint("198.51.100.2", 45000), Stun.decodeBindingResponse(mappedOnly, rfc5769TxId))

        val both = byteArrayOf(
            0x01, 0x01, 0x00, 0x18,
            0x21, 0x12, 0xa4.toByte(), 0x42,
            0xb7.toByte(), 0xe7.toByte(), 0xa7.toByte(), 0x01,
            0xbc.toByte(), 0x34, 0xd6.toByte(), 0x86.toByte(),
            0xfa.toByte(), 0x87.toByte(), 0xdf.toByte(), 0xae.toByte(),
            // MAPPED-ADDRESS first: 198.51.100.2:45000
            0x00, 0x01, 0x00, 0x08,
            0x00, 0x01, 0xaf.toByte(), 0xc8.toByte(),
            0xc6.toByte(), 0x33, 0x64, 0x02,
            // XOR-MAPPED-ADDRESS second: 192.0.2.1:32853
            0x00, 0x20, 0x00, 0x08,
            0x00, 0x01, 0xa1.toByte(), 0x47,
            0xe1.toByte(), 0x12, 0xa6.toByte(), 0x43
        )
        assertEquals(Endpoint("192.0.2.1", 32853), Stun.decodeBindingResponse(both, rfc5769TxId))
    }

    @Test
    fun decodeRejectsMismatchedTxIdOrNonResponse() {
        val wrongTx = rfc5769TxId.copyOf().also { it[0] = 0x00 }
        val valid = byteArrayOf(
            0x01, 0x01, 0x00, 0x0c,
            0x21, 0x12, 0xa4.toByte(), 0x42,
            0xb7.toByte(), 0xe7.toByte(), 0xa7.toByte(), 0x01,
            0xbc.toByte(), 0x34, 0xd6.toByte(), 0x86.toByte(),
            0xfa.toByte(), 0x87.toByte(), 0xdf.toByte(), 0xae.toByte(),
            0x00, 0x20, 0x00, 0x08,
            0x00, 0x01, 0xa1.toByte(), 0x47,
            0xe1.toByte(), 0x12, 0xa6.toByte(), 0x43
        )
        assertNull(Stun.decodeBindingResponse(valid, wrongTx))

        val requestInsteadOfResponse = valid.copyOf().also { it[0] = 0x00 }
        assertNull(Stun.decodeBindingResponse(requestInsteadOfResponse, rfc5769TxId))
        assertNull(Stun.decodeBindingResponse(ByteArray(10), rfc5769TxId))
    }

    @Test
    fun hardNatDetectionFlagsDifferingMappedPorts() {
        val cone = Stun.summarizeNat(listOf(Endpoint("203.0.113.5", 40000), Endpoint("203.0.113.5", 40000)))
        assertFalse(cone.hardNat)
        assertEquals(listOf(Endpoint("203.0.113.5", 40000)), cone.mapped)

        val single = Stun.summarizeNat(listOf(Endpoint("203.0.113.5", 40000)))
        assertFalse(single.hardNat)

        val symmetric = Stun.summarizeNat(listOf(Endpoint("203.0.113.5", 40000), Endpoint("203.0.113.5", 40001)))
        assertTrue(symmetric.hardNat)
        assertEquals(2, symmetric.mapped.size)
    }

    @Test
    fun candidateOrderingAndDeduplication() {
        val v6 = Endpoint("2001:db8::1", 50000)
        val stun1 = Endpoint("203.0.113.10", 50000)
        val stun2 = Endpoint("203.0.113.10", 50000) // duplicate of stun1
        val upnp = Endpoint("203.0.113.10", 50000)  // duplicate of stun1 (stun wins over upnp)
        val local4Unique = Endpoint("192.168.1.50", 50000)
        val local4DupV6 = v6

        val candidates = Candidates.orderAndDedupe(
            local6 = listOf(v6),
            stun = listOf(stun1, stun2),
            upnp = upnp,
            local4 = listOf(local4Unique, local4DupV6)
        )

        assertEquals(
            listOf(
                Candidate("local6", v6),
                Candidate("stun", stun1),
                Candidate("local4", local4Unique)
            ),
            candidates
        )

        val withDistinctUpnp = Candidates.orderAndDedupe(
            local6 = listOf(v6),
            stun = listOf(stun1),
            upnp = Endpoint("203.0.113.10", 50001),
            local4 = listOf(local4Unique)
        )
        assertEquals(
            listOf("local6", "stun", "upnp", "local4"),
            withDistinctUpnp.map { it.kind }
        )
    }
}
