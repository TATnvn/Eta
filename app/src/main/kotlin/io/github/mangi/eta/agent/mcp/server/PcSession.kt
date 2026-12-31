package io.github.mangi.eta.agent.mcp.server

import android.content.Context
import android.os.SystemClock
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityKeeper
import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.imagegen.ImageGenToolExecutor
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentRuntimePolicy
import io.github.mangi.eta.agent.runtime.GuiControlCoordinator
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolExecutor
import io.github.mangi.eta.agent.skill.PublicGitHubSkillSource
import io.github.mangi.eta.agent.skill.SkillCompatibilityChecker
import io.github.mangi.eta.agent.skill.SkillRuntime
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.AgentLocalTools
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.agent.virtualdisplay.CanvasRoutingPolicy.RequestedDisplay
import io.github.mangi.eta.agent.virtualdisplay.DisplayCanvas
import io.github.mangi.eta.agent.virtualdisplay.DisplayLeases
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

internal fun pcError(code: String) = JSONObject().put("isError", true).put("content",
    JSONArray().put(JSONObject().put("type", "text").put("text", code)))

// A disabled or lost background canvas must never turn a background request into a main-screen action.
internal fun pcLaunchVirtual(raw: String, enabled: Boolean, wasBackground: Boolean): Boolean? =
    when (RequestedDisplay.parse(raw)) {
        RequestedDisplay.MAIN -> false
        RequestedDisplay.VIRTUAL -> true.takeIf { enabled }
        RequestedDisplay.AUTO -> enabled.takeIf { enabled || !wasBackground }
        null -> null
    }

private val leases = DisplayLeases.shared
private fun permissions() = AgentRuntimePolicy.permissions(Prefs.localAgentPreferences())

internal fun pcFunctions(context: Context): Map<String, JSONObject> {
    val p = permissions()
    val catalog = AgentToolCatalog.build(
        terminalTools = p.terminalTools, browserTools = p.browserTools,
        deviceDirectTools = p.deviceDirectTools, deviceSensitiveReadTools = p.deviceSensitiveReadTools,
        deviceSensitiveActionTools = p.deviceSensitiveActionTools,
        skillGitHubDiscovery = true, skillGitHubInstall = true,
        memoryTools = runBlocking { AgentMemoryRepository.isEnabled() },
        capabilities = AgentToolCapabilities.capture(context), disabledTools = Prefs.disabledTools(),
    )
    ScheduledTaskToolCatalog.appendManageTool(catalog)
    if (Prefs.isToolEnabled(ImageGenToolCatalog.TOOL_NAME) && runBlocking {
        runCatching { ImageGenSettingsRepository.settings().enabled }.getOrDefault(false)
    }) ImageGenToolCatalog.appendTo(catalog)
    return (0 until catalog.length()).map { catalog.getJSONObject(it).getJSONObject("function") }
        .filter { Prefs.isToolEnabled(it.getString("name")) }.associateBy { it.getString("name") }
}

internal fun pcList(context: Context) = JSONObject().put("tools", JSONArray().also { out ->
    pcFunctions(context).forEach { (name, function) ->
        out.put(JSONObject().put("name", name).put("description", function.optString("description"))
            .put("inputSchema", function.optJSONObject("parameters") ?: JSONObject().put("type", "object")))
    }
})

internal class PcSession(private val context: Context, val label: String, private val limit: Int) {
    private val id = "pc-${UUID.randomUUID()}"
    private val controller = AgentRunController()
    private val main = GuiControlCoordinator.shared.openRun(id, controller)
    private val gui = GuiControlCoordinator().openRun(id, controller)
    private val lock = ReentrantLock(true)
    val canvas = DisplayCanvas { pkg ->
        VirtualDisplayController.snapshots.value.packageName != pkg && leases.reserve(id, pkg)
    }
    @Volatile var lastUse = SystemClock.elapsedRealtime()
    @Volatile var active = ""
    private var lastGui = 0L
    private var background = false
    private var needsLaunch = false
    private var virtualEnabled = false
    private val local = lazy {
        val index = SkillRuntime.createIndexService(context)
        AgentLocalTools(
            context, AndroidAgentLogger, browserRunId = id, guiControl = gui, canvas = canvas,
            virtualDisplayEnabled = { virtualEnabled },
            skillIndexService = index, skillLoader = SkillRuntime.createLoader(context),
            skillResourceReader = SkillRuntime.createResourceReader(context),
            skillPackageInstaller = SkillRuntime.createPackageInstaller(context),
            runAvailableSkillIds = runCatching { index.listInstalledSkills()
                .filter { it.enabled && SkillCompatibilityChecker.evaluate(it).available }.map { it.id }.toSet() }.getOrDefault(emptySet()),
            githubSkillSource = PublicGitHubSkillSource(cacheRoot = context.cacheDir,
                baseClient = AgentHttpClient.client, sharedCache = PublicGitHubSkillSource.processCache),
            beforeToolExecution = { name ->
                controller.throwIfCancelled()
                when {
                    McpServerConfirmation.hasPending() && AgentToolRequirements.requiresGuiControl(name) ->
                        ToolExecutionDecision.Reject("CONFIRMATION_PENDING", "等待手机确认")
                    !AgentToolRequirements.requiresAccessibility(name) -> ToolExecutionDecision.Allow
                    else -> AgentAccessibilityKeeper.ensureEnabledForGuiOperation(context).let {
                        if (it.available) ToolExecutionDecision.Allow else ToolExecutionDecision.Reject(it.code, it.message)
                    }
                }
            },
        )
    }

    fun execute(name: String, args: JSONObject): JSONObject {
        lock.lockInterruptibly()
        try {
            controller.throwIfCancelled()
            active = name
            val exposed = pcFunctions(context)[name] ?: return pcError("TOOL_NOT_AVAILABLE")
            val op = AgentConsolidatedTools.resolve(name, args) as? AgentConsolidatedTools.Resolution.Matched
                ?: return pcError("INVALID_ARGUMENT")
            if (op.selector != null && op.selector !in AgentConsolidatedTools.activeSelectors(exposed)) {
                return pcError("TOOL_NOT_AVAILABLE")
            }
            val call = AgentModelClient.ToolCall(UUID.randomUUID().toString(), name, args.toString())
            val result = when {
                name in ScheduledTaskToolCatalog.manageNames -> ScheduledTaskToolExecutor(context).executeManage(call)
                name == ImageGenToolCatalog.TOOL_NAME -> ImageGenToolExecutor(context, null, id, { emptyList() }, controller).execute(call)
                op.legacyName == "release_gui" -> local.value.execute(call).also { releaseScreen() }
                AgentToolRequirements.requiresGuiControl(name) || AgentToolRequirements.hasForegroundIntentFallback(op.legacyName) -> {
                    val launch = op.legacyName == "launch_app" || op.legacyName == "open_uri"
                    val handoff = op.legacyName == "present_to_user" || op.legacyName == "open_system_panel"
                    virtualEnabled = permissions().virtualDisplay
                    val useVirtual = when {
                        launch -> pcLaunchVirtual(
                            if (op.legacyName == "launch_app") op.legacyArgs.optString("display", "auto") else "auto",
                            virtualEnabled, background || needsLaunch,
                        ) ?: return pcError("DISPLAY_UNAVAILABLE: enable virtual display or explicitly select main")
                        handoff -> false
                        else -> background
                    }
                    if (!launch && !handoff && (needsLaunch || (background && (!virtualEnabled || !canvas.snapshots.value.active)))) {
                        return pcError("DISPLAY_UNAVAILABLE: launch_app required")
                    }
                    if (launch || handoff) needsLaunch = true
                    if (useVirtual && !leases.screen(id, limit)) return pcError("DISPLAY_BUSY")
                    lastGui = SystemClock.elapsedRealtime()
                    try {
                        val tool = local.value
                        val response = if (useVirtual && !AgentToolRequirements.hasForegroundIntentFallback(op.legacyName)) {
                            main.release()
                            tool.execute(call)
                        } else main.withAction { tool.execute(call) }
                        if (launch || handoff) {
                            val ok = runCatching { JSONObject(response.content).optBoolean("ok") }.getOrDefault(false)
                            needsLaunch = !ok
                            if (ok) background = useVirtual
                            if (!ok && !background) {
                                releaseScreen()
                            } else if (ok && !background) {
                                canvas.release(context)
                                leases.releaseScreen(id)
                            }
                        }
                        response
                    } finally { lastGui = SystemClock.elapsedRealtime() }
                }
                else -> local.value.execute(call)
            }
            return McpServerToolBridge.toCallToolResult(result)
        } finally {
            lastUse = SystemClock.elapsedRealtime()
            active = ""
            lock.unlock()
        }
    }

    private fun releaseScreen() {
        if (local.isInitialized()) local.value.resetCanvas()
        main.release()
        canvas.release(context)
        leases.release(id)
        needsLaunch = needsLaunch || background
        background = false
        lastGui = 0
    }

    fun reap(now: Long) {
        if (!lock.tryLock()) return
        try { if (lastGui != 0L && now - lastGui > 90_000) releaseScreen() } finally { lock.unlock() }
    }
    fun cancel() = controller.cancel()
    fun close() {
        cancel()
        try {
            if (local.isInitialized()) local.value.close()
        } finally {
            lock.withLock {
                try { releaseScreen() } finally { if (local.isInitialized()) local.value.close() }
            }
        }
    }
}
