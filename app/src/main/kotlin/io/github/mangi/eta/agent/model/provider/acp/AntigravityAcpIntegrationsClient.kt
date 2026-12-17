package io.github.mangi.eta.agent.model.provider.acp

import androidx.compose.runtime.Immutable
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.ProviderRequestHeaders
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.data.model.AntigravityAcpProviderSetting
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * AntiGravity Armor 开关模式快照（对应 `/_armor/mode` 与 `/_armor/scope`）。
 */
@Immutable
internal data class AcpArmorMode(
    val enabled: Boolean = false,
    val inject: Boolean = true,
    val policy: Boolean = true,
    val rewrite: Boolean = false,
    val splitForkSummary: Boolean = true,
    val trimGuidelines: Boolean = true,
    val toolInput: Boolean = false,
)

@Immutable
internal data class AcpArmorStats(
    val requests: Long = 0L,
    val shaped: Long = 0L,
    val fastPassthrough: Long = 0L,
    val injected: Long = 0L,
    val splitForks: Long = 0L,
    val toolInputs: Long = 0L,
    val inboxCount: Long = 0L,
    val rules: Long = 0L,
    val overrides: Long = 0L,
    val uptimeS: Long = 0L,
)

@Immutable
internal data class AcpArmorState(
    val configured: Boolean = false,
    val online: Boolean = false,
    val baseUrl: String = "",
    val agentId: String? = null,
    val upstreamCloudCode: String? = null,
    val globalMode: AcpArmorMode? = null,
    val effectiveMode: AcpArmorMode? = null,
    val hasSessionOverride: Boolean = false,
    val overrideTtlLeftS: Long? = null,
    val stats: AcpArmorStats? = null,
    val error: String? = null,
) {
    val activeMode: AcpArmorMode
        get() = effectiveMode ?: globalMode ?: AcpArmorMode()
}

@Immutable
internal data class AcpBiliSessionStats(
    val acpSessionId: String = "",
    val live: Boolean = false,
    val requests: Long = 0L,
    val contextTokens: Long = 0L,
    val contextWindow: Long = 0L,
    val tokensSaved: Long = 0L,
    val grossSaved: Long = 0L,
    val netSaved: Long = 0L,
    val repayCost: Long = 0L,
    val summaryCost: Long = 0L,
    val blocks: Int = 0,
    val foldCount: Int = 0,
    val inputTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheHitPct: Double = 0.0,
    val model: String? = null,
    val firstBlockHint: String? = null,
    val activeBlocks: Int = 0,
    val archivedBlocks: Int = 0,
    val lastSeen: String? = null,
)

@Immutable
internal data class AcpBiliGlobalStats(
    val sessions: Long = 0L,
    val live: Long = 0L,
    val requests: Long = 0L,
    val inputTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val tokensSaved: Long = 0L,
    val netSavedTotal: Long = 0L,
    val foldsTotal: Long = 0L,
    val blocks: Long = 0L,
    val hitPct: Double = 0.0,
    val savedUsdTotal: Double = 0.0,
)

@Immutable
internal data class AcpBiliState(
    val configured: Boolean = false,
    val online: Boolean = false,
    val baseUrl: String = "",
    val version: String? = null,
    val compressionEnabled: Boolean = false,
    val passthrough: Boolean = true,
    val session: AcpBiliSessionStats? = null,
    val global: AcpBiliGlobalStats? = null,
    val error: String? = null,
)

@Immutable
internal data class AcpIntegrationsState(
    val chain: String = "",
    val etaSessionId: String? = null,
    val acpSessionId: String? = null,
    val armor: AcpArmorState = AcpArmorState(),
    val bili: AcpBiliState = AcpBiliState(),
)

@Immutable
internal data class AcpArmorInboxResult(
    val ok: Boolean,
    val id: String,
    val path: String?,
    val chars: Int,
    val ttlS: Long?,
    val prompt: String,
)

/**
 * Antigravity ACP 电脑网关扩展控制客户端。
 *
 * 与 `eta-acp-bridge` 的 `/v1/integrations/state`、`/v1/armor/...`、`/v1/bili/config` 通信，
 * 用于在手机端实时查看与控制本机 AntiGravity Armor 与 billion-context 上下文压缩插件。
 */
internal object AntigravityAcpIntegrationsClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val quickClient by lazy {
        AgentHttpClient.client.newBuilder()
            .connectTimeout(6_000L, TimeUnit.MILLISECONDS)
            .readTimeout(10_000L, TimeUnit.MILLISECONDS)
            .writeTimeout(10_000L, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun fetchState(
        provider: AntigravityAcpProviderSetting,
        etaSessionId: String? = null,
    ): Result<AcpIntegrationsState> = withContext(Dispatchers.IO) {
        runCatching {
            val url = ProviderUrls.antigravityAcpIntegrationsStateUrl(provider.baseUrl, etaSessionId)
            val request = Request.Builder()
                .url(url)
                .headers(buildHeaders(provider, etaSessionId))
                .get()
                .build()
            parseIntegrationsState(executeJson(request))
        }
    }

    suspend fun updateArmorGlobalMode(
        provider: AntigravityAcpProviderSetting,
        etaSessionId: String? = null,
        enabled: Boolean? = null,
        inject: Boolean? = null,
        policy: Boolean? = null,
        rewrite: Boolean? = null,
        splitForkSummary: Boolean? = null,
        trimGuidelines: Boolean? = null,
        toolInput: Boolean? = null,
    ): Result<AcpIntegrationsState> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                etaSessionId?.trim()?.takeIf(String::isNotEmpty)?.let { put("etaSessionId", it) }
                enabled?.let { put("enabled", it) }
                inject?.let { put("inject", it) }
                policy?.let { put("policy", it) }
                rewrite?.let { put("rewrite", it) }
                splitForkSummary?.let { put("splitForkSummary", it) }
                trimGuidelines?.let { put("trimGuidelines", it) }
                toolInput?.let { put("toolInput", it) }
            }
            val request = Request.Builder()
                .url(ProviderUrls.antigravityAcpArmorModeUrl(provider.baseUrl))
                .headers(buildHeaders(provider, etaSessionId))
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            parseIntegrationsState(executeJson(request))
        }
    }

    suspend fun updateArmorSessionScope(
        provider: AntigravityAcpProviderSetting,
        etaSessionId: String,
        enabled: Boolean? = null,
        inject: Boolean? = null,
        policy: Boolean? = null,
        rewrite: Boolean? = null,
        splitForkSummary: Boolean? = null,
        trimGuidelines: Boolean? = null,
        toolInput: Boolean? = null,
        clear: Boolean = false,
    ): Result<AcpIntegrationsState> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmedSession = etaSessionId.trim()
            require(trimmedSession.isNotEmpty()) { "缺少会话 ID，无法设置会话级 Armor 作用域" }
            val payload = JSONObject().apply {
                put("etaSessionId", trimmedSession)
                if (clear) {
                    put("clear", true)
                } else {
                    enabled?.let { put("enabled", it) }
                    inject?.let { put("inject", it) }
                    policy?.let { put("policy", it) }
                    rewrite?.let { put("rewrite", it) }
                    splitForkSummary?.let { put("splitForkSummary", it) }
                    trimGuidelines?.let { put("trimGuidelines", it) }
                    toolInput?.let { put("toolInput", it) }
                }
            }
            val request = Request.Builder()
                .url(ProviderUrls.antigravityAcpArmorScopeUrl(provider.baseUrl))
                .headers(buildHeaders(provider, trimmedSession))
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            parseIntegrationsState(executeJson(request))
        }
    }

    suspend fun writeArmorInbox(
        provider: AntigravityAcpProviderSetting,
        text: String,
        hint: String? = null,
        etaSessionId: String? = null,
    ): Result<AcpArmorInboxResult> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmedText = text.trim()
            require(trimmedText.isNotEmpty()) { "工具输入内容不能为空" }
            val payload = JSONObject().apply {
                put("text", trimmedText)
                etaSessionId?.trim()?.takeIf(String::isNotEmpty)?.let { put("etaSessionId", it) }
                hint?.trim()?.takeIf(String::isNotEmpty)?.let { put("hint", it) }
            }
            val request = Request.Builder()
                .url(ProviderUrls.antigravityAcpArmorInputUrl(provider.baseUrl))
                .headers(buildHeaders(provider, etaSessionId))
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            parseInboxResult(executeJson(request))
        }
    }

    suspend fun setBiliCompression(
        provider: AntigravityAcpProviderSetting,
        compressionEnabled: Boolean,
        etaSessionId: String? = null,
    ): Result<AcpIntegrationsState> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("compressionEnabled", compressionEnabled)
                etaSessionId?.trim()?.takeIf(String::isNotEmpty)?.let { put("etaSessionId", it) }
            }
            val request = Request.Builder()
                .url(ProviderUrls.antigravityAcpBiliConfigUrl(provider.baseUrl))
                .headers(buildHeaders(provider, etaSessionId))
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            parseIntegrationsState(executeJson(request))
        }
    }

    private fun buildHeaders(
        provider: AntigravityAcpProviderSetting,
        etaSessionId: String?,
    ): Headers {
        val builder = Headers.Builder()
        ProviderRequestHeaders.mergeInto(
            builder = builder,
            baseUrl = provider.baseUrl,
            customHeaders = provider.customHeaders,
            sessionId = etaSessionId?.takeIf(String::isNotBlank) ?: "eta-integrations",
            authMode = provider.authMode,
        )
        if (provider.apiKey.isNotBlank()) {
            builder.set("Authorization", "Bearer ${provider.apiKey.trim()}")
        }
        return builder.build()
    }

    private fun executeJson(request: Request): JSONObject {
        quickClient.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val err = runCatching {
                    JSONObject(raw).optString("error").ifBlank { raw.take(240) }
                }.getOrDefault(raw.take(240))
                throw IllegalStateException("HTTP ${resp.code}: ${err.ifBlank { resp.message }}")
            }
            return if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }
    }

    internal fun parseIntegrationsState(json: JSONObject): AcpIntegrationsState {
        val armorObj = json.optJSONObject("armor")
        val biliObj = json.optJSONObject("bili")
        return AcpIntegrationsState(
            chain = json.optString("chain"),
            etaSessionId = json.optNullableString("eta_session_id"),
            acpSessionId = json.optNullableString("acp_session_id"),
            armor = armorObj?.let(::parseArmorState) ?: AcpArmorState(),
            bili = biliObj?.let(::parseBiliState) ?: AcpBiliState(),
        )
    }

    internal fun parseInboxResult(json: JSONObject): AcpArmorInboxResult {
        val id = json.optString("id").trim()
        val prompt = json.optString("prompt").trim()
        require(id.isNotEmpty() && prompt.isNotEmpty()) { "网关返回缺少信箱条目 ID 或调度提示词" }
        return AcpArmorInboxResult(
            ok = json.optBoolean("ok", true),
            id = id,
            path = json.optNullableString("path"),
            chars = json.optInt("chars", 0),
            ttlS = if (json.has("ttl_s") && !json.isNull("ttl_s")) json.optLong("ttl_s") else null,
            prompt = prompt,
        )
    }

    private fun parseArmorState(obj: JSONObject): AcpArmorState = AcpArmorState(
        configured = obj.optBoolean("configured", false),
        online = obj.optBoolean("online", false),
        baseUrl = obj.optString("base_url"),
        agentId = obj.optNullableString("agent_id"),
        upstreamCloudCode = obj.optNullableString("upstream_cloudcode"),
        globalMode = obj.optJSONObject("global_mode")?.let(::parseArmorMode),
        effectiveMode = obj.optJSONObject("effective_mode")?.let(::parseArmorMode),
        hasSessionOverride = obj.optBoolean("has_session_override", false),
        overrideTtlLeftS = if (obj.has("override_ttl_left_s") && !obj.isNull("override_ttl_left_s")) {
            obj.optLong("override_ttl_left_s")
        } else {
            null
        },
        stats = obj.optJSONObject("stats")?.let { s ->
            AcpArmorStats(
                requests = s.optLong("requests", 0L),
                shaped = s.optLong("shaped", 0L),
                fastPassthrough = s.optLong("fast_passthrough", 0L),
                injected = s.optLong("injected", 0L),
                splitForks = s.optLong("split_forks", 0L),
                toolInputs = s.optLong("tool_inputs", 0L),
                inboxCount = s.optLong("inbox_count", 0L),
                rules = s.optLong("rules", 0L),
                overrides = s.optLong("overrides", 0L),
                uptimeS = s.optLong("uptime_s", 0L),
            )
        },
        error = obj.optNullableString("error"),
    )

    private fun parseArmorMode(obj: JSONObject): AcpArmorMode = AcpArmorMode(
        enabled = obj.optBoolean("enabled", false),
        inject = obj.optBoolean("inject", true),
        policy = obj.optBoolean("policy", true),
        rewrite = obj.optBoolean("rewrite", false),
        splitForkSummary = obj.optBoolean("splitForkSummary", true),
        trimGuidelines = obj.optBoolean("trimGuidelines", true),
        toolInput = obj.optBoolean("toolInput", false),
    )

    private fun parseBiliState(obj: JSONObject): AcpBiliState = AcpBiliState(
        configured = obj.optBoolean("configured", false),
        online = obj.optBoolean("online", false),
        baseUrl = obj.optString("base_url"),
        version = obj.optNullableString("version"),
        compressionEnabled = obj.optBoolean("compression_enabled", false),
        passthrough = obj.optBoolean("passthrough", true),
        session = obj.optJSONObject("session")?.let { s ->
            AcpBiliSessionStats(
                acpSessionId = s.optString("acp_session_id"),
                live = s.optBoolean("live", false),
                requests = s.optLong("requests", 0L),
                contextTokens = s.optLong("context_tokens", 0L),
                contextWindow = s.optLong("context_window", 0L),
                tokensSaved = s.optLong("tokens_saved", 0L),
                grossSaved = s.optLong("gross_saved", 0L),
                netSaved = s.optLong("net_saved", 0L),
                repayCost = s.optLong("repay_cost", 0L),
                summaryCost = s.optLong("summary_cost", 0L),
                blocks = s.optInt("blocks", 0),
                foldCount = s.optInt("fold_count", 0),
                inputTokens = s.optLong("input_tokens", 0L),
                cachedTokens = s.optLong("cached_tokens", 0L),
                outputTokens = s.optLong("output_tokens", 0L),
                cacheHitPct = s.optDouble("cache_hit_pct", 0.0),
                model = s.optNullableString("model"),
                firstBlockHint = s.optNullableString("first_block_hint"),
                activeBlocks = s.optInt("active_blocks", 0),
                archivedBlocks = s.optInt("archived_blocks", 0),
                lastSeen = s.optNullableString("last_seen"),
            )
        },
        global = obj.optJSONObject("global")?.let { g ->
            AcpBiliGlobalStats(
                sessions = g.optLong("sessions", 0L),
                live = g.optLong("live", 0L),
                requests = g.optLong("requests", 0L),
                inputTokens = g.optLong("input_tokens", 0L),
                cachedTokens = g.optLong("cached_tokens", 0L),
                outputTokens = g.optLong("output_tokens", 0L),
                tokensSaved = g.optLong("tokens_saved", 0L),
                netSavedTotal = g.optLong("net_saved_total", 0L),
                foldsTotal = g.optLong("folds_total", 0L),
                blocks = g.optLong("blocks", 0L),
                hitPct = g.optDouble("hit_pct", 0.0),
                savedUsdTotal = g.optDouble("saved_usd_total", 0.0),
            )
        },
        error = obj.optNullableString("error"),
    )

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf(String::isNotBlank)
    }
}
