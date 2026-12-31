package io.github.mangi.eta.agent.mcp.server

import org.junit.Assert.*
import org.junit.Test

class PcLinkTest {
    @Test fun screenAndPackageIsolation() {
        val pool = PcLeases()
        assertTrue(pool.screen("a", 1))
        assertTrue(pool.screen("a", 1))
        assertFalse(pool.screen("b", 1))
        assertTrue(pool.screen("b", 2))
        assertFalse(pool.screen("c", 2))
        assertTrue(pool.reserve("a", "app"))
        assertFalse(pool.reserve("b", "app"))
        pool.release("a")
        assertTrue(pool.reserve("b", "app"))
        assertTrue(pool.screen("c", 2))
        pool.release("a")
        assertFalse(pool.screen("d", 2))
    }
    @Test fun requireSecureDeviceEndpoint() {
        val token = "a".repeat(48)
        val uri = "wss://example.org/v1/devices/ws"
        assertEquals("Bearer $token", PcLink.request(uri, token).header("Authorization"))
        for (bad in listOf(uri.replace("wss", "ws"), "$uri?q=1", "$uri#test", "$uri/other")) {
            assertTrue(runCatching { PcLink.request(bad, token) }.isFailure)
        }
    }
}
