package io.github.mangi.eta.agent.model.provider.acp

import io.github.mangi.eta.agent.model.provider.ProviderUrls
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravityAcpIntegrationsClientTest {

    @Test
    fun `integration endpoint urls normalize base url and query parameters`() {
        val base = "https://eta.home.ywy.moe:22225/v1/"
        assertEquals(
            "https://eta.home.ywy.moe:22225/v1/integrations/state?eta_session_id=conv-123",
            ProviderUrls.antigravityAcpIntegrationsStateUrl(base, "conv-123"),
        )
        assertEquals(
            "https://eta.home.ywy.moe:22225/v1/integrations/state",
            ProviderUrls.antigravityAcpIntegrationsStateUrl(base, null),
        )
        assertEquals(
            "https://eta.home.ywy.moe:22225/v1/armor/mode",
            ProviderUrls.antigravityAcpArmorModeUrl(base),
        )
        assertEquals(
            "https://eta.home.ywy.moe:22225/v1/armor/scope",
            ProviderUrls.antigravityAcpArmorScopeUrl(base),
        )
        assertEquals(
            "https://eta.home.ywy.moe:22225/v1/armor/input",
            ProviderUrls.antigravityAcpArmorInputUrl(base),
        )
        assertEquals(
            "https://eta.home.ywy.moe:22225/v1/bili/config",
            ProviderUrls.antigravityAcpBiliConfigUrl(base),
        )
    }

    @Test
    fun `parseIntegrationsState parses full Armor and billion-context snapshot`() {
        val json = JSONObject(
            """
            {
              "chain": "Armor → billion-context → CloudCode",
              "eta_session_id": "conv-abc",
              "acp_session_id": "1c4ba734-fd22-45a4-b1c0-cb85155b6667",
              "armor": {
                "configured": true,
                "online": true,
                "base_url": "http://127.0.0.1:50100",
                "agent_id": "eta:conv-abc",
                "upstream_cloudcode": "http://127.0.0.1:18792/bili/https://daily-cloudcode-pa.googleapis.com",
                "global_mode": {
                  "enabled": false,
                  "inject": true,
                  "policy": true,
                  "rewrite": false,
                  "splitForkSummary": true,
                  "trimGuidelines": true,
                  "toolInput": true
                },
                "effective_mode": {
                  "enabled": true,
                  "inject": true,
                  "policy": true,
                  "rewrite": true,
                  "splitForkSummary": true,
                  "trimGuidelines": true,
                  "toolInput": true
                },
                "has_session_override": true,
                "override_ttl_left_s": 3590,
                "stats": {
                  "requests": 14422,
                  "shaped": 2918,
                  "fast_passthrough": 6481,
                  "injected": 1710,
                  "split_forks": 649,
                  "tool_inputs": 19481,
                  "inbox_count": 2,
                  "rules": 67,
                  "overrides": 10,
                  "uptime_s": 181292
                }
              },
              "bili": {
                "configured": true,
                "online": true,
                "base_url": "http://127.0.0.1:18792",
                "version": "0.1.218",
                "compression_enabled": true,
                "passthrough": false,
                "session": {
                  "acp_session_id": "1c4ba734-fd22-45a4-b1c0-cb85155b6667",
                  "live": true,
                  "requests": 18,
                  "context_tokens": 124500,
                  "context_window": 1048576,
                  "tokens_saved": 48200,
                  "gross_saved": 55000,
                  "net_saved": 48200,
                  "repay_cost": 4200,
                  "summary_cost": 2600,
                  "blocks": 3,
                  "fold_count": 4,
                  "input_tokens": 920000,
                  "cached_tokens": 710000,
                  "output_tokens": 22000,
                  "cache_hit_pct": 77.2,
                  "model": "gemini-4-neon",
                  "active_blocks": 2,
                  "archived_blocks": 1
                },
                "global": {
                  "sessions": 7198,
                  "live": 19,
                  "requests": 48127,
                  "input_tokens": 4642203379,
                  "cached_tokens": 3477679746,
                  "output_tokens": 89867618,
                  "tokens_saved": 66646649,
                  "net_saved_total": 8568608354,
                  "folds_total": 1291,
                  "blocks": 1248,
                  "hit_pct": 75.0,
                  "saved_usd_total": 22.13
                }
              }
            }
            """.trimIndent(),
        )

        val state = AntigravityAcpIntegrationsClient.parseIntegrationsState(json)
        assertEquals("Armor → billion-context → CloudCode", state.chain)
        assertEquals("conv-abc", state.etaSessionId)
        assertEquals("1c4ba734-fd22-45a4-b1c0-cb85155b6667", state.acpSessionId)

        assertTrue(state.armor.online)
        assertTrue(state.armor.hasSessionOverride)
        assertEquals(3590L, state.armor.overrideTtlLeftS)
        assertFalse(state.armor.globalMode!!.enabled)
        assertTrue(state.armor.activeMode.enabled)
        assertTrue(state.armor.activeMode.rewrite)
        assertEquals(67L, state.armor.stats!!.rules)

        assertTrue(state.bili.online)
        assertTrue(state.bili.compressionEnabled)
        assertFalse(state.bili.passthrough)
        assertEquals("0.1.218", state.bili.version)
        assertNotNull(state.bili.session)
        assertEquals(48200L, state.bili.session!!.tokensSaved)
        assertEquals(2, state.bili.session!!.activeBlocks)
        assertEquals(1, state.bili.session!!.archivedBlocks)
        assertEquals(77.2, state.bili.session!!.cacheHitPct, 0.01)
        assertEquals(8568608354L, state.bili.global!!.netSavedTotal)
        assertEquals(22.13, state.bili.global!!.savedUsdTotal, 0.001)
    }

    @Test
    fun `parseIntegrationsState handles offline degraded response cleanly`() {
        val json = JSONObject(
            """
            {
              "chain": "CloudCode (直连)",
              "armor": { "configured": true, "online": false, "error": "connection refused" },
              "bili": { "configured": true, "online": false, "passthrough": true, "compression_enabled": false }
            }
            """.trimIndent(),
        )
        val state = AntigravityAcpIntegrationsClient.parseIntegrationsState(json)
        assertFalse(state.armor.online)
        assertEquals("connection refused", state.armor.error)
        assertNull(state.armor.globalMode)
        assertFalse(state.armor.activeMode.toolInput)
        assertFalse(state.bili.online)
        assertFalse(state.bili.compressionEnabled)
        assertNull(state.bili.session)
    }

    @Test
    fun `armor mode default toolInput matches Armor server default false`() {
        val parsed = AntigravityAcpIntegrationsClient.parseIntegrationsState(
            JSONObject("""{"armor":{"online":true,"effective_mode":{"enabled":true}}}"""),
        )
        assertTrue(parsed.armor.activeMode.enabled)
        assertFalse(parsed.armor.activeMode.toolInput)
        assertFalse(AcpArmorMode().toolInput)
    }

    @Test
    fun `parseInboxResult parses one-shot tool input response`() {
        val json = JSONObject(
            """
            {
              "ok": true,
              "id": "in_13979e",
              "path": "/tmp/in_13979e.txt",
              "chars": 42,
              "prompt": "请先调用工具 armor_read_input(id=\"in_13979e\") 获取本次任务的完整输入规格。"
            }
            """.trimIndent(),
        )
        val res = AntigravityAcpIntegrationsClient.parseInboxResult(json)
        assertTrue(res.ok)
        assertEquals("in_13979e", res.id)
        assertEquals(42, res.chars)
        assertTrue(res.prompt.contains("armor_read_input"))
    }
}
