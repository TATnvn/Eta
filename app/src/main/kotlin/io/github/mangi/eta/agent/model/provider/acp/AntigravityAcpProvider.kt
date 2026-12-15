package io.github.mangi.eta.agent.model.provider.acp

import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentUserContentPart
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.DataUrlImage
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestHeaders
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.ReasoningEffort
import java.io.IOException
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Antigravity ACP 电脑网关轻量单轮客户端。
 *
 * 用于标题生成、回复改写、上下文压缩摘要等无需双向工具回传的无状态调用；
 * 常规多轮 Agent 运行则由 [AntigravityAcpSessionRunner] 通过 WebSocket 双向通道承载。
 */
internal object AntigravityAcpProvider : AgentProviderClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    override val id: String = "antigravity_acp"

    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        endpoint = EndpointKind.ANTIGRAVITY_ACP,
        toolResultImages = true,
    )

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        runController.throwIfCancelled()
        val config = request.effectiveConfig
        val url = ProviderUrls.antigravityAcpCompleteUrl(config.baseUrl)

        val systemPrompt = request.messages
            .filterIsInstance<AgentMessage.System>()
            .joinToString("\n\n") { it.content.trim() }
            .trim()

        val imagesJson = JSONArray()
        val promptText = buildPromptFromMessages(request.messages, imagesJson)

        val bodyJson = JSONObject().apply {
            put("model_id", config.model.trim())
            acpReasoningEffort(config.effectiveReasoningEffort)?.let { put("reasoning_effort", it) }
            if (systemPrompt.isNotEmpty()) put("system_prompt", systemPrompt)
            put("prompt", promptText)
            if (imagesJson.length() > 0) put("images", imagesJson)
        }

        val headersBuilder = Headers.Builder()
        ProviderRequestHeaders.mergeInto(
            builder = headersBuilder,
            baseUrl = config.baseUrl,
            customHeaders = config.customHeaders,
            sessionId = request.sessionId,
            authMode = config.authMode,
            model = config.model,
        )
        if (config.apiKey.isNotBlank()) {
            headersBuilder.set("Authorization", "Bearer ${config.apiKey.trim()}")
        }

        val httpRequest = Request.Builder()
            .url(url)
            .headers(headersBuilder.build())
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        onEvent(ProviderEvent.RequestStarted)
        val call = AgentHttpClient.modelClient(request.purpose).newCall(httpRequest)
        val registration = runController.register { call.cancel() }
        try {
            val response = call.execute()
            response.use { resp ->
                onEvent(ProviderEvent.ResponseHeaders(resp.code))
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errDetail = runCatching {
                        JSONObject(rawBody).optString("error").ifBlank { rawBody.take(300) }
                    }.getOrDefault(rawBody.take(300))
                    throw AgentModelFailure(
                        code = "ACP_HTTP_${resp.code}",
                        retryable = resp.code == 429 || resp.code >= 500,
                        message = "Antigravity ACP 网关返回 HTTP ${resp.code}：${errDetail.ifBlank { resp.message }}",
                    )
                }

                val parsed = JSONObject(rawBody)
                val content = parsed.optString("content", "")
                val reasoning = parsed.optString("reasoning_content", "")
                val rawStop = parsed.optString("stop_reason", "end_turn")
                val stopReason = AssistantStopReason.fromWireValue(rawStop)

                var blockIndex = 0
                if (reasoning.isNotEmpty()) {
                    onEvent(ProviderEvent.BlockStart(AssistantBlockKind.THINKING, blockIndex))
                    onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.THINKING, blockIndex, reasoning))
                    onEvent(ProviderEvent.BlockEnd(AssistantBlockKind.THINKING, blockIndex, content = reasoning))
                    blockIndex += 1
                }
                if (content.isNotEmpty()) {
                    onEvent(ProviderEvent.BlockStart(AssistantBlockKind.TEXT, blockIndex))
                    onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, blockIndex, content))
                    onEvent(ProviderEvent.BlockEnd(AssistantBlockKind.TEXT, blockIndex, content = content))
                }
                onEvent(ProviderEvent.Completed(rawStop))

                return ProviderResponse(
                    assistantMessage = AgentMessage.assistant(
                        content = content,
                        reasoningContent = reasoning,
                        stopReason = stopReason,
                        rawStopReason = rawStop,
                    ),
                )
            }
        } catch (io: IOException) {
            if (runController.isCancelled) {
                throw AgentRunCancelledException()
            }
            throw AgentModelFailure(
                code = "ACP_NETWORK_ERROR",
                retryable = true,
                message = "连接 Antigravity ACP 电脑网关失败：${io.message ?: io.javaClass.simpleName}",
                cause = io,
            )
        } finally {
            registration.close()
        }
    }

    private fun buildPromptFromMessages(
        messages: List<AgentMessage>,
        imagesOut: JSONArray,
    ): String {
        val nonSystem = messages.filterNot { it is AgentMessage.System }
        if (nonSystem.size == 1 && nonSystem.first() is AgentMessage.User) {
            val user = nonSystem.first() as AgentMessage.User
            collectUserImages(user, imagesOut)
            return user.plainText("\n").ifBlank {
                if (imagesOut.length() > 0) "请分析附图。" else ""
            }
        }
        return buildString {
            nonSystem.forEach { msg ->
                when (msg) {
                    is AgentMessage.User -> {
                        collectUserImages(msg, imagesOut)
                        val text = msg.plainText("\n").trim()
                        if (text.isNotEmpty()) {
                            append("[user]\n").append(text).append("\n\n")
                        }
                    }
                    is AgentMessage.Assistant -> {
                        val text = msg.textContent.trim()
                        if (text.isNotEmpty()) {
                            append("[assistant]\n").append(text).append("\n\n")
                        }
                    }
                    is AgentMessage.ToolResult -> {
                        val text = msg.content.trim()
                        if (text.isNotEmpty()) {
                            append("[tool:${msg.toolName.ifBlank { msg.toolCallId }}]\n")
                                .append(text.take(2000))
                                .append("\n\n")
                        }
                    }
                    is AgentMessage.System -> Unit
                }
            }
        }.trim()
    }

    private fun collectUserImages(user: AgentMessage.User, out: JSONArray) {
        user.parts.filterIsInstance<AgentUserContentPart.Image>().forEach { part ->
            val parsed = DataUrlImage.parseBase64(part.reference, requireImageMediaType = true)
            if (parsed != null) {
                out.put(
                    JSONObject()
                        .put("mime_type", parsed.mimeType)
                        .put("data", parsed.base64Data),
                )
            }
        }
    }
}

internal fun acpReasoningEffort(effort: ReasoningEffort): String? = when (effort) {
    ReasoningEffort.OFF -> null
    ReasoningEffort.DEFAULT -> null
    ReasoningEffort.MINIMAL -> "low"
    ReasoningEffort.LOW -> "low"
    ReasoningEffort.MEDIUM -> "medium"
    ReasoningEffort.HIGH -> "high"
    ReasoningEffort.XHIGH -> "xhigh"
    ReasoningEffort.MAX -> "xhigh"
}
