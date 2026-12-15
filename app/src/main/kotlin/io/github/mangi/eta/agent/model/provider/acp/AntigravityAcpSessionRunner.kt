package io.github.mangi.eta.agent.model.provider.acp

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentToolBatchRecovery
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.AgentUserContentPart
import io.github.mangi.eta.agent.model.AgentUserTurnOrigin
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.DataUrlImage
import io.github.mangi.eta.agent.model.provider.ProviderRequestHeaders
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

/**
 * Antigravity ACP 双向 WebSocket 运行器。
 *
 * 将手机端 Eta 的完整提示词、历史上下文回退、用户附图与全部手机本地工具注册给电脑端
 * `eta-acp-bridge`，由电脑端 `agy acp` 负责模型推理与电脑工具调度，通过同一 WebSocket
 * 实时流式回传思考、正文、电脑工具状态以及手机工具执行请求，完整复用 Eta 原生 UI 事件流。
 */
internal class AntigravityAcpSessionRunner(
    private val config: AgentModelClient.ModelConfig,
    private val sessionId: String,
    private val systemMessages: List<AgentMessage.System>,
    private val history: List<AgentModelClient.ConversationMessage>,
    private val initialUserMessage: AgentMessage.User,
    private val tools: List<AgentToolDefinition>,
    private val toolExecutor: AgentModelClient.ToolExecutor,
    private val runController: AgentRunController,
    private val traceFormatter: AgentTraceFormatter,
    private val initialSupplementIndex: Int = 0,
    private val onTranscript: (List<AgentModelClient.ConversationMessage>) -> Unit = {},
    private val onEvent: (AgentEvent) -> Unit = {},
) {
    private val stateLock = Any()
    private val transcript = mutableListOf<AgentMessage>()
    private val fullText = StringBuilder()
    private val fullReasoning = StringBuilder()

    // 当前活跃流式展示块状态（用于精确配对 Start / Delta / End）
    private var activeBlockKind: AgentEvent.AssistantBlockKind? = null
    private var activeBlockIndex: Int = -1
    private var activeBlockChars: Int = 0
    private var activeBlockStartMs: Long = 0L
    private val nextBlockIndex = AtomicInteger(0)

    // 当前回合内累积的思考/文本，用于写入持久 transcript
    private val segmentText = StringBuilder()
    private val segmentReasoning = StringBuilder()

    // 已广播过 ToolStarted 的电脑端工具调用 ID，防止重复开卡
    private val startedPcTools = mutableSetOf<String>()

    private val finished = AtomicBoolean(false)
    private val completion = CompletableFuture<AgentModelClient.ModelResponse.Text>()
    private var supplementIndex = initialSupplementIndex

    @Volatile
    private var activeWebSocket: WebSocket? = null

    fun run(): AgentModelClient.ModelResponse.Text {
        runController.throwIfCancelled()

        val wsUrl = ProviderUrls.antigravityAcpWsUrl(config.baseUrl)
        val headersBuilder = Headers.Builder()
        ProviderRequestHeaders.mergeInto(
            builder = headersBuilder,
            baseUrl = config.baseUrl,
            customHeaders = config.customHeaders,
            sessionId = sessionId,
            authMode = config.authMode,
            model = config.model,
        )
        if (config.apiKey.isNotBlank()) {
            headersBuilder.set("Authorization", "Bearer ${config.apiKey.trim()}")
        }

        val wsRequest = Request.Builder()
            .url(wsUrl)
            .headers(headersBuilder.build())
            .build()

        val wsClient = AgentHttpClient.modelClient.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(WS_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
            .build()

        // 独立并发池执行手机工具，支持同回合多工具并行（如电量+截图）
        val toolPool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "eta-acp-tool").apply { isDaemon = true }
        }
        val steerScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "eta-acp-steer").apply { isDaemon = true }
        }

        onEvent(AgentEvent.RoundStarted(round = 1, messageCount = history.size + 1))
        onEvent(AgentEvent.ProviderRequestStarted(round = 1))

        val cancelRegistration = runController.register {
            sendJson(JSONObject().put("type", "cancel"))
            activeWebSocket?.close(1000, "cancelled_by_user")
            failRun(AgentRunCancelledException())
        }

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                activeWebSocket = webSocket
                onEvent(AgentEvent.ProviderResponseStarted(round = 1, httpCode = response.code))
                if (runController.isCancelled) {
                    webSocket.close(1000, "cancelled")
                    failRun(AgentRunCancelledException())
                    return
                }
                val startPayload = buildRunStartPayload()
                val sent = webSocket.send(startPayload.toString())
                if (!sent) {
                    failRun(
                        AgentModelFailure(
                            code = "ACP_WS_SEND_FAILED",
                            retryable = true,
                            message = "向 Antigravity ACP 电脑网关发送启动指令失败",
                        ),
                    )
                    return
                }
                // 轮询用户运行中插话（steering），即时推送至电脑端 ACP 会话
                steerScheduler.scheduleWithFixedDelay(
                    {
                        if (finished.get() || runController.isCancelled) return@scheduleWithFixedDelay
                        val text = runController.pollSteeringMessage()?.trim()
                        if (!text.isNullOrEmpty()) {
                            val idx = synchronized(stateLock) {
                                supplementIndex += 1
                                transcript.add(
                                    AgentMessage.userText(
                                        text = text,
                                        origin = AgentUserTurnOrigin.STEERING,
                                    ),
                                )
                                publishTranscriptLocked()
                                supplementIndex
                            }
                            onEvent(AgentEvent.UserSupplementReceived(index = idx, text = text))
                            sendJson(JSONObject().put("type", "steer").put("text", text))
                        }
                    },
                    STEER_POLL_MS,
                    STEER_POLL_MS,
                    TimeUnit.MILLISECONDS,
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (finished.get()) return
                val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                handleServerMessage(msg, toolPool)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!finished.get()) {
                    if (runController.isCancelled) {
                        failRun(AgentRunCancelledException())
                    } else {
                        failRun(
                            AgentModelFailure(
                                code = "ACP_WS_CLOSED",
                                retryable = true,
                                message = "与 Antigravity ACP 电脑网关的连接提前断开（code=$code ${reason.ifBlank { "" }}）".trim(),
                            ),
                        )
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (finished.get()) return
                if (runController.isCancelled) {
                    failRun(AgentRunCancelledException())
                    return
                }
                val codeSuffix = response?.code?.let { " (HTTP $it)" }.orEmpty()
                failRun(
                    AgentModelFailure(
                        code = "ACP_WS_FAILURE",
                        retryable = true,
                        message = "连接 Antigravity ACP 电脑网关失败$codeSuffix：${t.message ?: t.javaClass.simpleName}",
                        cause = t,
                    ),
                )
            }
        }

        val ws = wsClient.newWebSocket(wsRequest, listener)
        activeWebSocket = ws

        return try {
            completion.get()
        } catch (exec: ExecutionException) {
            val cause = exec.cause ?: exec
            if (cause is AgentRunCancelledException || runController.isCancelled) {
                throw AgentRunCancelledException()
            }
            throw wrapExecutionException(cause)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            ws.close(1000, "interrupted")
            throw AgentRunCancelledException()
        } finally {
            finished.set(true)
            cancelRegistration.close()
            steerScheduler.shutdownNow()
            toolPool.shutdownNow()
            runCatching { ws.close(1000, "done") }
        }
    }

    private fun buildRunStartPayload(): JSONObject {
        val systemPrompt = systemMessages
            .joinToString("\n\n") { it.content.trim() }
            .trim()

        val promptParts = buildString {
            val body = initialUserMessage.plainText("\n").trim()
            if (body.isNotEmpty()) append(body)
            val screenCtx = initialUserMessage.screenContext.trim()
            if (screenCtx.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(screenCtx)
            }
        }.ifBlank { "请查看附图并回答。" }

        val imagesJson = JSONArray()
        initialUserMessage.parts.filterIsInstance<AgentUserContentPart.Image>().forEach { part ->
            val parsed = DataUrlImage.parseBase64(part.reference, requireImageMediaType = true)
            if (parsed != null) {
                imagesJson.put(
                    JSONObject()
                        .put("mime_type", parsed.mimeType)
                        .put("data", parsed.base64Data),
                )
            }
        }

        val toolsJson = JSONArray()
        tools.forEach { def ->
            toolsJson.put(
                JSONObject()
                    .put("name", def.name)
                    .put("description", def.description)
                    .put("input_schema", def.parametersObject()),
            )
        }

        val fallbackHistoryJson = JSONArray()
        history.takeLast(MAX_FALLBACK_HISTORY_ITEMS).forEach { item ->
            val role = item.role.trim().lowercase()
            if (role != "user" && role != "assistant") return@forEach
            val content = item.content.trim().take(MAX_FALLBACK_ITEM_CHARS)
            if (content.isNotEmpty()) {
                fallbackHistoryJson.put(
                    JSONObject()
                        .put("role", role)
                        .put("content", content),
                )
            }
        }

        return JSONObject().apply {
            put("type", "run_start")
            put("run_id", UUID.randomUUID().toString())
            put("eta_session_id", sessionId)
            put("agent_mode", config.acpAgentMode)
            put("model_id", config.model.trim())
            acpReasoningEffort(config.effectiveReasoningEffort)?.let { put("reasoning_effort", it) }
            if (systemPrompt.isNotEmpty()) put("system_prompt", systemPrompt)
            put("prompt", promptParts)
            put("images", imagesJson)
            put("tools", toolsJson)
            put("history_fallback", fallbackHistoryJson)
            put("purpose", "chat")
            put("auto_approve_computer_tools", true)
        }
    }

    private fun handleServerMessage(
        msg: JSONObject,
        toolPool: java.util.concurrent.ExecutorService,
    ) {
        when (msg.optString("type")) {
            "run_accepted", "pong" -> Unit

            "thinking_delta" -> {
                val delta = msg.optString("delta", "")
                if (delta.isEmpty()) return
                synchronized(stateLock) {
                    ensureBlockOpenLocked(AgentEvent.AssistantBlockKind.THINKING)
                    activeBlockChars += delta.length
                    fullReasoning.append(delta)
                    segmentReasoning.append(delta)
                    onEvent(
                        AgentEvent.AssistantBlockDelta(
                            round = 1,
                            kind = AgentEvent.AssistantBlockKind.THINKING,
                            index = activeBlockIndex,
                            deltaChars = delta.length,
                            delta = delta,
                        ),
                    )
                }
            }

            "text_delta" -> {
                val delta = msg.optString("delta", "")
                if (delta.isEmpty()) return
                synchronized(stateLock) {
                    ensureBlockOpenLocked(AgentEvent.AssistantBlockKind.TEXT)
                    activeBlockChars += delta.length
                    fullText.append(delta)
                    segmentText.append(delta)
                    onEvent(
                        AgentEvent.AssistantBlockDelta(
                            round = 1,
                            kind = AgentEvent.AssistantBlockKind.TEXT,
                            index = activeBlockIndex,
                            deltaChars = delta.length,
                            delta = delta,
                        ),
                    )
                }
            }

            "tool_call" -> {
                val callId = msg.optString("call_id").trim()
                val name = msg.optString("name").trim()
                val argsJson = msg.optString("arguments_json").ifBlank { "{}" }
                if (callId.isEmpty() || name.isEmpty()) return

                val toolCall = AgentModelClient.ToolCall(
                    id = callId,
                    name = name,
                    argumentsJson = argsJson,
                    round = 1,
                )

                synchronized(stateLock) {
                    closeActiveBlockLocked()
                    flushAssistantSegmentLocked(toolCall = toolCall)
                }

                val argsPreview = runCatching { traceFormatter.summarizeArguments(toolCall) }
                    .getOrDefault(name)
                onEvent(
                    AgentEvent.ToolStarted(
                        round = 1,
                        toolCallId = callId,
                        name = name,
                        argsPreview = argsPreview,
                    ),
                )

                toolPool.execute {
                    executePhoneToolAndReply(toolCall)
                }
            }

            "computer_tool_event" -> {
                val rawCallId = msg.optString("call_id").trim()
                val name = msg.optString("name").trim().ifEmpty { "computer_tool" }
                val title = msg.optString("title").trim()
                val status = msg.optString("status").trim().lowercase()
                val summary = msg.optString("summary").trim()
                if (rawCallId.isEmpty()) return

                val uiCallId = "pc:$rawCallId"
                val displayName = "PC·$name"
                synchronized(stateLock) {
                    closeActiveBlockLocked()
                    val firstTime = startedPcTools.add(uiCallId)
                    if (firstTime || status == "running" || status == "pending") {
                        if (firstTime) {
                            onEvent(
                                AgentEvent.ToolStarted(
                                    round = 1,
                                    toolCallId = uiCallId,
                                    name = displayName,
                                    argsPreview = title.ifEmpty { name },
                                ),
                            )
                        }
                    }
                    if (status == "completed" || status == "failed" || status == "error") {
                        val ok = status == "completed"
                        onEvent(
                            AgentEvent.ToolFinished(
                                round = 1,
                                toolCallId = uiCallId,
                                name = displayName,
                                resultSummary = summary.ifEmpty {
                                    if (ok) "电脑端工具执行完成" else "电脑端工具执行失败"
                                },
                                imageCount = 0,
                                imageBytes = 0,
                                success = ok,
                            ),
                        )
                    }
                }
            }

            "usage" -> {
                parseUsage(msg)?.let { usage ->
                    onEvent(AgentEvent.UsageReceived(round = 1, usage = usage))
                }
            }

            "run_completed" -> {
                val finalContentFromServer = msg.optString("final_text", "")
                val stopReason = msg.optString("stop_reason", "end_turn")
                msg.optJSONObject("usage")?.let(::parseUsage)?.let { usage ->
                    onEvent(AgentEvent.UsageReceived(round = 1, usage = usage))
                }

                val response = synchronized(stateLock) {
                    closeActiveBlockLocked()
                    if (fullText.isEmpty() && finalContentFromServer.isNotBlank()) {
                        fullText.append(finalContentFromServer)
                        segmentText.append(finalContentFromServer)
                    }
                    flushAssistantSegmentLocked(toolCall = null, rawStopReason = stopReason)
                    publishTranscriptLocked()

                    val finalText = fullText.toString().trim()
                    val finalReasoning = fullReasoning.toString()
                    onEvent(
                        AgentEvent.AssistantReceived(
                            round = 1,
                            contentChars = finalText.length,
                            reasoningContent = finalReasoning,
                            toolNames = emptyList(),
                        ),
                    )
                    onEvent(AgentEvent.RunFinished(round = 1, contentChars = finalText.length))
                    AgentModelClient.ModelResponse.Text(
                        content = finalText,
                        reasoningContent = finalReasoning,
                        transcript = AgentConversationCodec.transcript(transcript, 0),
                        stopReason = SubagentActivitySnapshot.STOP_COMPLETED,
                    )
                }

                if (finished.compareAndSet(false, true)) {
                    completion.complete(response)
                }
            }

            "run_error" -> {
                val message = msg.optString("message").ifBlank { "Antigravity ACP 运行出错" }
                val code = msg.optString("code").ifBlank { "ACP_RUN_ERROR" }
                synchronized(stateLock) {
                    closeActiveBlockLocked()
                }
                failRun(
                    AgentModelFailure(
                        code = code,
                        retryable = false,
                        message = message,
                    ),
                )
            }
        }
    }

    private fun executePhoneToolAndReply(toolCall: AgentModelClient.ToolCall) {
        if (finished.get() || runController.isCancelled) return

        var ok = true
        val result: AgentModelClient.ToolResult = try {
            toolExecutor.execute(toolCall)
        } catch (cancelled: AgentRunCancelledException) {
            failRun(cancelled)
            return
        } catch (throwable: Throwable) {
            ok = false
            AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", false)
                    .put("error", throwable.message ?: throwable.javaClass.simpleName)
                    .toString(),
            )
        }

        if (ok && AgentMessage.isStructuredErrorPayload(result.content)) {
            ok = false
        }

        val imagesJson = JSONArray()
        var totalImageBytes = 0
        result.images.forEach { image ->
            totalImageBytes += image.bytes
            val parsed = DataUrlImage.parseBase64(image.reference, requireImageMediaType = true)
            if (parsed != null) {
                imagesJson.put(
                    JSONObject()
                        .put("mime_type", parsed.mimeType)
                        .put("data", parsed.base64Data),
                )
            }
        }

        if (result.images.isNotEmpty()) {
            onEvent(
                AgentEvent.ToolImagesAttached(
                    round = 1,
                    toolName = toolCall.name,
                    imageCount = result.images.size,
                    imageBytes = totalImageBytes,
                ),
            )
        }

        val summary = runCatching { traceFormatter.summarizeResult(toolCall.name, result) }
            .getOrDefault(result.content.take(200))

        synchronized(stateLock) {
            transcript.add(AgentMessage.toolResult(toolCall, result))
            publishTranscriptLocked()
        }

        onEvent(
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = toolCall.id,
                name = toolCall.name,
                resultSummary = summary,
                imageCount = result.images.size,
                imageBytes = totalImageBytes,
                success = ok,
                command = result.command,
            ),
        )

        val replyJson = JSONObject()
            .put("type", "tool_result")
            .put("call_id", toolCall.id)
            .put("ok", ok)
            .put("content", result.content)
            .put("images", imagesJson)
        sendJson(replyJson)
    }

    private fun ensureBlockOpenLocked(kind: AgentEvent.AssistantBlockKind) {
        if (activeBlockKind == kind) return
        closeActiveBlockLocked()
        val idx = nextBlockIndex.getAndIncrement()
        val now = System.currentTimeMillis()
        activeBlockKind = kind
        activeBlockIndex = idx
        activeBlockChars = 0
        activeBlockStartMs = now
        onEvent(
            AgentEvent.AssistantBlockStart(
                round = 1,
                kind = kind,
                index = idx,
                startedAtEpochMs = now,
            ),
        )
    }

    private fun closeActiveBlockLocked() {
        val kind = activeBlockKind ?: return
        val elapsed = (System.currentTimeMillis() - activeBlockStartMs).coerceAtLeast(0L)
        onEvent(
            AgentEvent.AssistantBlockEnd(
                round = 1,
                kind = kind,
                index = activeBlockIndex,
                contentChars = activeBlockChars,
                elapsedMs = if (kind == AgentEvent.AssistantBlockKind.THINKING) elapsed else null,
            ),
        )
        activeBlockKind = null
        activeBlockIndex = -1
        activeBlockChars = 0
        activeBlockStartMs = 0L
    }

    private fun flushAssistantSegmentLocked(
        toolCall: AgentModelClient.ToolCall?,
        rawStopReason: String = "",
    ) {
        val text = segmentText.toString()
        val reasoning = segmentReasoning.toString()
        if (text.isEmpty() && reasoning.isEmpty() && toolCall == null) return
        segmentText.setLength(0)
        segmentReasoning.setLength(0)
        transcript.add(
            AgentMessage.assistant(
                content = text,
                reasoningContent = reasoning,
                toolCalls = listOfNotNull(toolCall),
                stopReason = if (toolCall != null) {
                    AssistantStopReason.TOOL_USE
                } else {
                    AssistantStopReason.fromWireValue(rawStopReason)
                },
                rawStopReason = rawStopReason,
            ),
        )
        publishTranscriptLocked()
    }

    private fun publishTranscriptLocked() {
        onTranscript(AgentConversationCodec.transcript(transcript, 0))
    }

    private fun parseUsage(obj: JSONObject): AgentTokenUsage? {
        val input = obj.optInt("input_tokens", -1).takeIf { it >= 0 }
        val output = obj.optInt("output_tokens", -1).takeIf { it >= 0 }
        val cached = obj.optInt("cached_tokens", -1).takeIf { it >= 0 }
        val cacheWrite = obj.optInt("cache_write_tokens", -1).takeIf { it >= 0 }
        val reasoning = obj.optInt("reasoning_tokens", -1).takeIf { it >= 0 }
        val context = obj.optInt("context_tokens", -1).takeIf { it > 0 } ?: input
        val usage = AgentTokenUsage(
            contextTokens = context,
            inputTokens = input,
            outputTokens = output,
            reasoningTokens = reasoning,
            cachedTokens = cached,
            cacheWriteTokens = cacheWrite,
            requestKind = AgentTokenUsage.REQUEST_KIND_CHAT,
        )
        return usage.takeUnless { it.isEmpty }
    }

    private fun sendJson(payload: JSONObject) {
        val ws = activeWebSocket ?: return
        runCatching { ws.send(payload.toString()) }
    }

    private fun failRun(error: Throwable) {
        if (finished.compareAndSet(false, true)) {
            completion.completeExceptionally(error)
        }
    }

    private fun wrapExecutionException(cause: Throwable): AgentModelExecutionException {
        val snapshot = synchronized(stateLock) {
            closeActiveBlockLocked()
            flushAssistantSegmentLocked(toolCall = null)
            Pair(
                fullReasoning.toString(),
                AgentToolBatchRecovery.completeInterrupted(
                    AgentConversationCodec.transcript(transcript, 0),
                ),
            )
        }
        return AgentModelExecutionException(
            cause = cause,
            reasoningContent = snapshot.first,
            transcript = snapshot.second,
        )
    }

    companion object {
        private const val WS_PING_INTERVAL_SECONDS = 20L
        private const val STEER_POLL_MS = 150L
        private const val MAX_FALLBACK_HISTORY_ITEMS = 24
        private const val MAX_FALLBACK_ITEM_CHARS = 2000
    }
}
