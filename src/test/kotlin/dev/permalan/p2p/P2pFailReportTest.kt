package dev.permalan.p2p

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class P2pFailReportTest {

    @Test
    fun `fail report round trip`() {
        val report = P2pFailReport(id = "guest-1", name = "Alex", t = 1_700_000_000_000L)
        val decoded = P2pSignal.decodeFailReport(P2pSignal.encodeFailReport(report))
        assertNotNull(decoded)
        assertEquals("p2pfail", decoded.kind)
        assertEquals(report.id, decoded.id)
        assertEquals(report.name, decoded.name)
        assertEquals(report.t, decoded.t)
    }

    @Test
    fun `decodeFailReport returns null for a normal ClientRequest`() {
        val request = ClientRequest(
            id = "client-1",
            eph = P2pSignal.encodeBase64(ByteArray(Crypto.PUBLIC_KEY_SIZE) { 1 }),
            token = P2pSignal.encodeBase64(ByteArray(Crypto.TOKEN_SIZE) { 2 }),
            sid = 42,
            cands = emptyList(),
            t = 1_700_000_000_000L,
            name = "Alex",
        )
        val bytes = P2pSignal.encodeRequest(request)
        assertNull(P2pSignal.decodeFailReport(bytes))
        assertNotNull(P2pSignal.decodeRequest(bytes))
    }

    @Test
    fun `decodeRequest returns null without crashing on a fail report`() {
        val report = P2pFailReport(id = "guest-1", name = "Alex", t = 1_700_000_000_000L)
        val bytes = P2pSignal.encodeFailReport(report)
        assertNull(P2pSignal.decodeRequest(bytes))
    }
}
