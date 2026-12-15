package io.github.mangi.eta.data.model

/** 模型请求的线协议，与服务商品牌、凭据及内置身份解耦。 */
internal enum class ApiProtocol(
    val wireId: String,
    val runtimeProviderType: String,
    val openAiEndpointMode: String = OpenAiEndpointMode.CHAT_COMPLETIONS,
    val geminiEndpointMode: String = GeminiEndpointMode.AI_STUDIO,
    val acpAgentMode: String = AntigravityAcpMode.HYBRID,
    val displayName: String,
    val listLabel: String,
    val shortLabel: String,
    val placeholderBaseUrl: String,
) {
    ANTHROPIC_MESSAGES(
        wireId = "anthropic_messages",
        runtimeProviderType = ProviderTypes.ANTHROPIC,
        displayName = "Anthropic Messages",
        listLabel = "Anthropic Messages",
        shortLabel = "Messages",
        placeholderBaseUrl = "https://api.example.com/v1",
    ),
    OPENAI_RESPONSES(
        wireId = "openai_responses",
        runtimeProviderType = ProviderTypes.OPENAI_COMPATIBLE,
        openAiEndpointMode = OpenAiEndpointMode.RESPONSES,
        displayName = "OpenAI Responses",
        listLabel = "OpenAI Responses",
        shortLabel = "Responses",
        placeholderBaseUrl = "https://api.example.com/v1",
    ),
    OPENAI_CHAT_COMPLETIONS(
        wireId = "openai_chat_completions",
        runtimeProviderType = ProviderTypes.OPENAI_COMPATIBLE,
        openAiEndpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS,
        displayName = "OpenAI Chat Completions",
        listLabel = "OpenAI Chat",
        shortLabel = "Chat",
        placeholderBaseUrl = "https://api.example.com/v1",
    ),
    GEMINI_INTERACTIONS(
        wireId = "gemini_interactions",
        runtimeProviderType = ProviderTypes.GEMINI,
        geminiEndpointMode = GeminiEndpointMode.AI_STUDIO,
        displayName = "Gemini Interactions",
        listLabel = "Gemini Interactions",
        shortLabel = "Gemini Interactions",
        placeholderBaseUrl = GeminiProviderSetting.DEFAULT_BASE_URL,
    ),
    GEMINI_GENERATE_CONTENT(
        wireId = "gemini_generate_content",
        runtimeProviderType = ProviderTypes.GEMINI,
        geminiEndpointMode = GeminiEndpointMode.GENERATE_CONTENT,
        displayName = "Gemini GenerateContent",
        listLabel = "Gemini GenerateContent",
        shortLabel = "Gemini",
        placeholderBaseUrl = GeminiProviderSetting.DEFAULT_BASE_URL,
    ),
    GEMINI_VERTEX_AI(
        wireId = "gemini_vertex_ai",
        runtimeProviderType = ProviderTypes.GEMINI,
        geminiEndpointMode = GeminiEndpointMode.VERTEX_AI,
        displayName = "Google Cloud Vertex AI",
        listLabel = "Vertex AI",
        shortLabel = "Vertex AI",
        placeholderBaseUrl = GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
    ),
    ANTIGRAVITY_ACP_HYBRID(
        wireId = "antigravity_acp_hybrid",
        runtimeProviderType = ProviderTypes.ANTIGRAVITY_ACP,
        acpAgentMode = AntigravityAcpMode.HYBRID,
        displayName = "Antigravity ACP (Hybrid PC + Phone)",
        listLabel = "ACP Hybrid",
        shortLabel = "ACP Hybrid",
        placeholderBaseUrl = AntigravityAcpProviderSetting.DEFAULT_BASE_URL,
    ),
    ANTIGRAVITY_ACP_MOBILE_ONLY(
        wireId = "antigravity_acp_mobile_only",
        runtimeProviderType = ProviderTypes.ANTIGRAVITY_ACP,
        acpAgentMode = AntigravityAcpMode.MOBILE_ONLY,
        displayName = "Antigravity ACP (Mobile Tools Only)",
        listLabel = "ACP Mobile",
        shortLabel = "ACP Mobile",
        placeholderBaseUrl = AntigravityAcpProviderSetting.DEFAULT_BASE_URL,
    );

    val isOpenAi: Boolean
        get() = this == OPENAI_RESPONSES || this == OPENAI_CHAT_COMPLETIONS

    val isAnthropic: Boolean
        get() = this == ANTHROPIC_MESSAGES

    val isGemini: Boolean
        get() = this == GEMINI_INTERACTIONS || this == GEMINI_GENERATE_CONTENT || this == GEMINI_VERTEX_AI

    val isVertexAi: Boolean
        get() = this == GEMINI_VERTEX_AI

    val isAntigravityAcp: Boolean
        get() = this == ANTIGRAVITY_ACP_HYBRID || this == ANTIGRAVITY_ACP_MOBILE_ONLY

    val supportsHostedWebSearch: Boolean
        get() = this == OPENAI_RESPONSES || this == GEMINI_INTERACTIONS

    companion object {
        /** 跨厂商通用的三大协议，主流协议在前，经典 Chat 协议作为兼容项保留。 */
        val UNIVERSAL: List<ApiProtocol> = listOf(
            ANTHROPIC_MESSAGES,
            OPENAI_RESPONSES,
            OPENAI_CHAT_COMPLETIONS,
        )

        val GEMINI: List<ApiProtocol> = listOf(
            GEMINI_INTERACTIONS,
            GEMINI_GENERATE_CONTENT,
            GEMINI_VERTEX_AI,
        )

        val ANTIGRAVITY_ACP: List<ApiProtocol> = listOf(
            ANTIGRAVITY_ACP_HYBRID,
            ANTIGRAVITY_ACP_MOBILE_ONLY,
        )

        /** 单模型级协议覆写与多协议网关分流开放的全部无状态标准协议。 */
        val MODEL_OVERRIDABLE: List<ApiProtocol> = UNIVERSAL + GEMINI_GENERATE_CONTENT

        fun fromWire(value: String?): ApiProtocol? {
            val normalized = value?.trim()?.lowercase().orEmpty()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { it.wireId == normalized }
        }

        /** 单模型级协议覆写开放通用三协议与标准 Gemini GenerateContent，排除依赖专属会话或地域工程的协议。 */
        fun normalizeOverride(value: String?): ApiProtocol? =
            fromWire(value)?.takeIf { it in MODEL_OVERRIDABLE }

        fun fromStorage(
            providerType: String,
            openAiEndpointMode: String = OpenAiEndpointMode.CHAT_COMPLETIONS,
            geminiEndpointMode: String = GeminiEndpointMode.AI_STUDIO,
            acpAgentMode: String = AntigravityAcpMode.HYBRID,
        ): ApiProtocol = when (providerType) {
            ProviderTypes.ANTHROPIC -> ANTHROPIC_MESSAGES
            ProviderTypes.GEMINI -> when (GeminiEndpointMode.normalize(geminiEndpointMode)) {
                GeminiEndpointMode.VERTEX_AI -> GEMINI_VERTEX_AI
                GeminiEndpointMode.GENERATE_CONTENT -> GEMINI_GENERATE_CONTENT
                else -> GEMINI_INTERACTIONS
            }
            ProviderTypes.ANTIGRAVITY_ACP -> when (AntigravityAcpMode.normalize(acpAgentMode)) {
                AntigravityAcpMode.MOBILE_ONLY -> ANTIGRAVITY_ACP_MOBILE_ONLY
                else -> ANTIGRAVITY_ACP_HYBRID
            }
            else -> if (openAiEndpointMode == OpenAiEndpointMode.RESPONSES) {
                OPENAI_RESPONSES
            } else {
                OPENAI_CHAT_COMPLETIONS
            }
        }
    }
}

internal val ProviderSetting.configuredProtocol: ApiProtocol
    get() = when (this) {
        is AnthropicProviderSetting -> ApiProtocol.ANTHROPIC_MESSAGES
        is GeminiProviderSetting -> ApiProtocol.fromStorage(ProviderTypes.GEMINI, geminiEndpointMode = endpointMode)
        is AntigravityAcpProviderSetting -> ApiProtocol.fromStorage(ProviderTypes.ANTIGRAVITY_ACP, acpAgentMode = endpointMode)
        is OpenAiCompatibleProviderSetting -> ApiProtocol.fromStorage(ProviderTypes.OPENAI_COMPATIBLE, openAiEndpointMode = endpointMode)
        is CustomProviderSetting -> ApiProtocol.fromStorage(ProviderTypes.CUSTOM, openAiEndpointMode = endpointMode)
    }
