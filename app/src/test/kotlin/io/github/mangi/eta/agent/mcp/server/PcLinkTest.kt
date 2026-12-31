package io.github.mangi.eta.agent.mcp.server

import io.github.mangi.eta.agent.virtualdisplay.DisplayLeases
import org.junit.Assert.*
import org.junit.Test

class PcLinkTest {
    @Test fun neverFallBackToMainForBackgroundLaunch() {
        for (mode in listOf("virtual", " Background ")) {
            assertNull(pcLaunchVirtual(mode, enabled = false, wasBackground = false))
            assertEquals(true, pcLaunchVirtual(mode, enabled = true, wasBackground = false))
        }
        for (mode in listOf(" main ", "FOREGROUND", "physical")) {
            assertEquals(false, pcLaunchVirtual(mode, enabled = true, wasBackground = true))
        }
        assertNull(pcLaunchVirtual("auto", enabled = false, wasBackground = true))
        assertNull(pcLaunchVirtual("invalid", enabled = true, wasBackground = false))
        assertEquals(false, pcLaunchVirtual("auto", enabled = false, wasBackground = false))
        assertEquals(true, pcLaunchVirtual("auto", enabled = true, wasBackground = false))
    }
    @Test fun screenAndPackageIsolation() {
        val pool = DisplayLeases()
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
