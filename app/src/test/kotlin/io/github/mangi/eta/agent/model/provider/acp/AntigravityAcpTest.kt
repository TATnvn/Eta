package io.github.mangi.eta.agent.model.provider.acp

import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.data.db.ProviderWithModels
import io.github.mangi.eta.data.db.toDomain
import io.github.mangi.eta.data.db.toEntity
import io.github.mangi.eta.data.model.AntigravityAcpMode
import io.github.mangi.eta.data.model.AntigravityAcpProviderSetting
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.configuredProtocol
import io.github.mangi.eta.data.model.withEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravityAcpTest {
    @Test
    fun buildsWebSocketAndCompleteUrlsFromBaseUrl() {
        assertEquals(
            "wss://eta.example.com:22225/v1/acp/ws",
            ProviderUrls.antigravityAcpWsUrl("https://eta.example.com:22225/v1"),
        )
        assertEquals(
            "wss://eta.example.com:22225/acp/ws",
            ProviderUrls.antigravityAcpWsUrl("https://eta.example.com:22225/"),
        )
        assertEquals(
            "ws://127.0.0.1:18791/v1/acp/ws",
            ProviderUrls.antigravityAcpWsUrl("http://127.0.0.1:18791/v1/"),
        )
        assertEquals(
            "https://eta.example.com:22225/v1/complete",
            ProviderUrls.antigravityAcpCompleteUrl("https://eta.example.com:22225/v1"),
        )
        assertEquals(
            "https://eta.example.com:22225/v1/models",
            ProviderUrls.openAiModelsUrl("https://eta.example.com:22225/v1"),
        )
    }

    @Test
    fun togglingProviderKeepsAcpConfiguration() {
        val provider = AntigravityAcpProviderSetting(
            id = "acp",
            name = "Antigravity ACP",
            endpointMode = AntigravityAcpMode.MOBILE_ONLY,
        )
        val disabled = provider.withEnabled(false)
        assertEquals(provider.copy(isEnabled = false), disabled)
        assertEquals(provider, disabled.withEnabled(true))
    }

    @Test
    fun providerEntityRoundTripPreservesModeAndProtocol() {
        val mobileOnly = AntigravityAcpProviderSetting(
            id = "builtin-antigravity-acp",
            name = "Antigravity ACP",
            baseUrl = "https://eta.example.com:22225/v1",
            apiKey = "secret-token",
            endpointMode = AntigravityAcpMode.MOBILE_ONLY,
        )
        assertEquals(ApiProtocol.ANTIGRAVITY_ACP_MOBILE_ONLY, mobileOnly.configuredProtocol)

        val entity = mobileOnly.toEntity()
        assertEquals(ProviderTypes.ANTIGRAVITY_ACP, entity.type)
        assertEquals(AntigravityAcpMode.MOBILE_ONLY, entity.endpointMode)

        val restored = ProviderWithModels(entity, emptyList()).toDomain()
        assertTrue(restored is AntigravityAcpProviderSetting)
        restored as AntigravityAcpProviderSetting
        assertEquals(AntigravityAcpMode.MOBILE_ONLY, restored.endpointMode)
        assertEquals("https://eta.example.com:22225/v1", restored.baseUrl)
        assertEquals("secret-token", restored.apiKey)
    }
}
