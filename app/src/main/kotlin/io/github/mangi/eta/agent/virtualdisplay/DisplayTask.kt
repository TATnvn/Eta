package io.github.mangi.eta.agent.virtualdisplay

import android.content.*
import android.os.SystemClock
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.*
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.model.provider.AgentModelClient.ToolResult
import io.github.mangi.eta.config.Prefs
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

internal object DisplayPool {
    private const val COUNT = "agent_virtual_display_count"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val tasks = MutableStateFlow<List<DisplayTask>>(emptyList())
    val selected = MutableStateFlow<DisplayTask?>(null)
    val expand = MutableStateFlow<DisplayTask?>(null)
    val visible = MutableStateFlow(false)
    val limit = MutableStateFlow(1)
    @Synchronized fun capacity(context: Context): Int {
        val prefs = Prefs.localAgentPreferences() ?: return 1
        if (!prefs.contains(COUNT)) {
            val old = context.getSharedPreferences("eta-pc-link", Context.MODE_PRIVATE)
            setCapacity(if (old.getBoolean("dual", false)) 2 else 1)
        }
        return prefs.getInt(COUNT, 1).coerceIn(1, 2).also { limit.value = it }
    }
    @Synchronized fun setCapacity(value: Int) {
        require(value in 1..2)
        Prefs.localAgentPreferences()?.edit()?.putInt(COUNT, value)?.apply()
        limit.value = value
    }
    fun select(task: DisplayTask, open: Boolean = false) {
        if (task !in tasks.value) return
        selected.value = task
        if (open) expand.value = task
    }
    // A single runtime binding keeps the native overlay alive even without an open chat.
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: android.os.IBinder) = Unit
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }
    private var bound = false
    fun watch(context: Context, task: DisplayTask): Job = scope.launch {
        try {
            task.canvas.snapshots.map { it.active }.distinctUntilChanged().collect { active ->
                if (active && task !in tasks.value) {
                    tasks.value += task
                    if (selected.value == null) selected.value = task
                    if (!bound) bound = runCatching {
                        context.bindService(Intent(context, AgentRuntimeService::class.java).setAction(AgentRuntimeWire.ACTION_BIND),
                            connection, Context.BIND_AUTO_CREATE)
                    }.getOrDefault(false)
                } else if (!active) remove(context, task)
            }
        } finally { remove(context, task) }
    }
    private fun remove(context: Context, task: DisplayTask) {
        if (task !in tasks.value) return
        val rest = tasks.value - task
        if (expand.value === task) expand.value = null
        if (selected.value === task) selected.value = rest.firstOrNull { it.manual } ?: rest.firstOrNull()
        tasks.value = rest
        if (rest.isEmpty() && bound) {
            context.unbindService(connection)
            bound = false
        }
    }
}

internal enum class DisplaySource { LOCAL, LAN, REMOTE }

/** One tool executor owns one canvas. Only physical actions enter the shared GUI queue. */
internal class DisplayTask(
    private val context: Context,
    private val main: GuiControlCoordinator.RunControl,
    val source: DisplaySource,
    val label: String,
    private val root: () -> Boolean,
    private val invalidate: () -> Unit,
    val endSession: () -> Unit,
) {
    val id = main.runId
    private val leases = DisplayLeases.shared
    val canvas = DisplayCanvas { pkg -> leases.reserve(id, pkg) }
    private val lock = ReentrantLock(true)
    private val privateGui = GuiControlCoordinator().openRun(id, main.controller, main::notifyStatus)
    private val watcher = DisplayPool.watch(context.applicationContext, this)
    private var background = false
    private var needsLaunch = false
    @Volatile private var closed = false
    @Volatile var manual = false
        private set
    @Volatile var lastUse = 0L
        private set
    val mainActive = MutableStateFlow(false)
    var virtual = false
        private set
    private fun fail(code: String) = ToolResult(content = JSONObject().put("ok", false).put("code", code).put("message", code).toString())

    fun execute(name: String, display: String, enabled: Boolean, action: (Long) -> ToolResult): ToolResult {
        if (manual) return fail("USER_CONTROLLING")
        lock.lockInterruptibly()
        try {
            if (manual) return fail("USER_CONTROLLING")
            if (closed) return fail("SESSION_CLOSED")
            if (name == "release_gui") {
                val result = action(-1L)
                releaseLocked()
                return result
            }
            val launch = name == "launch_app" || name == "open_uri"
            val present = name == "present_to_user"
            val target = if (launch) {
                io.github.mangi.eta.agent.mcp.server.pcLaunchVirtual(display, enabled, background || needsLaunch)
                    ?: return fail("DISPLAY_UNAVAILABLE")
            } else {
                if (needsLaunch || background && (!canvas.snapshots.value.active || !enabled && !present)) return fail("DISPLAY_UNAVAILABLE")
                if (background && name == "open_system_panel") return fail("DISPLAY_UNAVAILABLE")
                background && !present
            }
            if (target && !leases.screen(id, DisplayPool.capacity(context))) {
                if (!background) needsLaunch = true
                return fail("DISPLAY_BUSY")
            }
            virtual = target
            lastUse = SystemClock.elapsedRealtime()
            if (launch || present) needsLaunch = true
            val result = try {
                if (target) {
                    main.release()
                    mainActive.value = false
                    privateGui.withAction { action(-it) }
                } else main.withAction { mainActive.value = true; action(it) }
            } catch (failure: Throwable) {
                if (launch || present) releaseLocked()
                throw failure
            }
            if (launch || present) {
                val ok = runCatching { JSONObject(result.content).optBoolean("ok") }.getOrDefault(false)
                if (ok) {
                    needsLaunch = false
                    background = target
                    if (!target) {
                        privateGui.release()
                        canvas.release(context, root)
                        leases.releaseScreen(id)
                    }
                } else if (!background) releaseLocked()
                else if (!target) { main.release(); mainActive.value = false }
            }
            return result
        } finally {
            lastUse = SystemClock.elapsedRealtime()
            lock.unlock()
        }
    }

    private fun valid(display: Int) = !closed && canvas.snapshots.value.let { it.active && it.displayId == display && !it.materializingToMain }
    private val commands = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private fun message(res: Int) = android.os.Handler(context.mainLooper).post {
        android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_SHORT).show()
    }
    fun take(display: Int, frame: Long = canvas.snapshots.value.frameSequence, touch: ((DisplayCanvas) -> Unit)? = null) {
        if (!valid(display)) return
        manual = true
        commands.launch {
            lock.withLock {
                if (!valid(display)) {
                    if (!canvas.snapshots.value.userControlling) manual = false
                    return@withLock
                }
                if (source == DisplaySource.LOCAL) main.controller.pause()
                canvas.setUserControlling(true)
                lastUse = SystemClock.elapsedRealtime()
                if (touch != null) {
                    if (DisplayPool.selected.value === this@DisplayTask && frame > 0 && frame == canvas.snapshots.value.frameSequence &&
                        !context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) {
                        runCatching { touch(canvas) }.onFailure { message(R.string.pc_touch_again) }
                    }
                    else message(R.string.pc_touch_again)
                }
            }
        }
    }
    private fun resumeLocked() {
        invalidate()
        canvas.setUserControlling(false)
        if (manual && source == DisplaySource.LOCAL) main.controller.resume()
        manual = false
        lastUse = SystemClock.elapsedRealtime()
    }
    fun resume(display: Int) { commands.launch { lock.withLock { if (valid(display)) resumeLocked() } } }
    fun handoff(display: Int) { commands.launch {
        lock.withLock {
            if (!valid(display)) return@withLock
            val moved = try { main.tryAction { canvas.handoffToMainDisplay(context, root) } }
                finally { main.release() }
            if (moved == true) releaseLocked() else message(R.string.pc_move_failed)
        }
    } }
    fun release(display: Int) { commands.launch { lock.withLock { if (valid(display)) releaseLocked() } } }
    fun reap(now: Long, idle: Long) {
        if (!lock.tryLock()) return
        try { if (!manual && lastUse > 0 && now - lastUse >= idle) releaseLocked() } finally { lock.unlock() }
    }
    private fun releaseLocked() {
        needsLaunch = needsLaunch || background
        background = false
        resumeLocked()
        main.release()
        mainActive.value = false
        privateGui.release()
        canvas.release(context, root)
        leases.release(id)
        lastUse = 0
    }
    fun close() {
        closed = true
        commands.cancel()
        lock.withLock { releaseLocked(); privateGui.close(); watcher.cancel() }
    }
}
