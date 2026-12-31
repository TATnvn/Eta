package io.github.mangi.eta.ui.screens.mcp

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.mcp.server.PcLink
import io.github.mangi.eta.agent.mcp.server.PcLinkService
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.mangi.eta.agent.mcp.server.*
import io.github.mangi.eta.agent.overlay.toolDisplayName
import io.github.mangi.eta.agent.overlay.ui.*
import io.github.mangi.eta.agent.virtualdisplay.*
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.*
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.screens.scheduled.ScheduledTaskUiFormatting
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference

private enum class Panel { PAIR, DETAILS, SESSION, HISTORY }

@Composable
internal fun RemoteMcpScreen(onPush: (AppRoute) -> Unit, onPop: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val view = LocalView.current
    DisposableEffect(view) {
        view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        McpHostTouchGuard.screens++
        onDispose {
            if (--McpHostTouchGuard.screens == 0) view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_AUTO)
        }
    }
    val prefs = remember { PcLink.prefs(context) }
    val state by PcLink.state.collectAsStateWithLifecycle()
    val target by PcLink.target.collectAsStateWithLifecycle()
    val running = PcLink.running(state)
    val saved = prefs.getString("address", null).orEmpty()
    val url = if (running) target.ifEmpty { saved } else saved
    val host = runCatching { java.net.URI(url).authority }.getOrNull().orEmpty()
    val intent = Intent(context, PcLinkService::class.java)
    var panel by remember { mutableStateOf<Panel?>(null) }
    var selected by remember { mutableStateOf<PcSession?>(null) }
    var address by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<PcPair?>(null) }
    var forget by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(false) }
    var showPreviews by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(false) }
    val sessions by PcLink.sessions.collectAsStateWithLifecycle()
    val calls by PcLink.calls.collectAsStateWithLifecycle()
    val screens by DisplayPool.tasks.collectAsStateWithLifecycle()
    val capacity by DisplayPool.limit.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        DisplayPool.capacity(context)
        enabled = Prefs.isEnabled(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED)
        showPreviews = !context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        onPauseOrDispose { showPreviews = false }
    }
    val active by remember(sessions) {
        if (sessions.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList<PcSession>())
        else kotlinx.coroutines.flow.combine(sessions.map { it.busy }) { flags -> sessions.filterIndexed { i, _ -> flags[i] } }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    fun pair() { address = saved; token = ""; panel = Panel.PAIR }
    fun close() { token = ""; panel = null; selected = null }
    fun invalid() = android.widget.Toast.makeText(context, R.string.pc_invalid, android.widget.Toast.LENGTH_LONG).show()
    fun start(pair: PcPair? = null) {
        PcLink.candidate.set(pair)
        try { context.startForegroundService(intent); close() }
        catch (_: RuntimeException) { PcLink.candidate.set(null); invalid() }
    }
    val inset = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
    ScaffoldPage(title = stringResource(R.string.pc_title), onBack = onPop, overlay = {
        val backdrop = currentGlassOverlayBackdrop()
        val current = panel
        GlassBottomSheet(show = current != null, backdrop = backdrop,
            progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
            title = stringResource(when (current) {
                Panel.SESSION -> R.string.pc_detail
                Panel.HISTORY -> R.string.pc_history
                Panel.DETAILS -> R.string.pc_detail
                else -> R.string.pc_setup
            }), insideMargin = DpSize(0.dp, 0.dp), onDismissRequest = { close() }) { padding ->
            Column(Modifier.fillMaxWidth().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                when (current) {
                    Panel.PAIR -> {
                        SmallTitle(stringResource(R.string.pc_address))
                        PcField("host:port", address, false) { address = it.trim() }
                        SmallTitle(stringResource(R.string.pc_key))
                        PcField(stringResource(R.string.pc_key), token, true) { token = it.trim() }
                        BasicComponent(title = stringResource(R.string.pc_start), onClick = {
                            runCatching {
                                val next = PcPair(PcLink.normalize(address), token)
                                PcLink.request(next.url, token)
                                confirm = next
                            }.onFailure { invalid() }
                        })
                    }
                    Panel.DETAILS -> {
                        BasicComponent(title = stringResource(state), summary = url)
                        if (!running) BasicComponent(title = stringResource(R.string.pc_update), onClick = { pair() })
                        if (saved.isNotEmpty()) BasicComponent(title = stringResource(R.string.pc_forget), onClick = { forget = true })
                    }
                    Panel.SESSION -> selected?.let { session ->
                        val tool by session.active.collectAsStateWithLifecycle()
                        val age by produceState(0L, session, tool) {
                            while (tool.isNotBlank()) {
                                value = (android.os.SystemClock.elapsedRealtime() - session.started).coerceAtLeast(0L)
                                kotlinx.coroutines.delay(1000)
                            }
                        }
                        BasicComponent(title = session.label, summary = session.sid + if (tool.isBlank()) "" else
                            "\n" + toolDisplayName(tool) + " · ${age / 1000} s")
                        if (session in sessions) {
                            val task by session.task.collectAsStateWithLifecycle()
                            task?.let { t ->
                                val snapshot by t.canvas.snapshots.collectAsStateWithLifecycle()
                                if (snapshot.active && showPreviews) {
                                    val id = snapshot.displayId
                                    key(t, id) {
                                        DisposableEffect(t, id) {
                                            t.canvas.setStageExpanded(true)
                                            onDispose { t.canvas.setStageExpanded(false) }
                                        }
                                        VirtualDisplayStageSection(snapshot, MiuixTheme.colorScheme.primary, snapshot.userControlling,
                                            { t.take(id) }, { t.resume(id) }, { t.handoff(id) },
                                            { frame, x, y, long -> t.take(id, frame) { it.dispatchUserTapOnCanvas(x,y,long) } },
                                            { frame, x,y,u,v,ms -> t.take(id, frame) { it.dispatchUserSwipeOnCanvas(x,y,u,v,ms) } }, external = true)
                                    }
                                    BasicComponent(title = stringResource(R.string.pc_release), onClick = { t.release(id) })
                                }
                            }
                            BasicComponent(title = stringResource(R.string.pc_end), onClick = { session.end(); close() })
                        }
                        SmallTitle(stringResource(R.string.pc_history))
                        History(calls.filter { it.sid == session.sid })
                    }
                    Panel.HISTORY -> History(calls)
                    null -> Unit
                }
            }
        }
        val pending = confirm
        GlassDialog(show = pending != null || forget, backdrop = backdrop,
            title = stringResource(if (forget) R.string.pc_forget else R.string.pc_setup),
            summary = if (forget) stringResource(R.string.pc_forget_hint) else stringResource(R.string.pc_warning,
                pending?.let { PcLink.request(it.url, it.token).url.authorityText() }.orEmpty()),
            onDismissRequest = { forget = false; confirm = null }) {
            DialogActions(confirmText = stringResource(if (forget) R.string.pc_forget else R.string.pc_start),
                onCancel = { forget = false; confirm = null }, onConfirm = {
                    if (forget) {
                        context.stopService(intent)
                        PcLink.forget(context)
                        forget = false
                        close()
                    } else if (pending != null) { confirm = null; start(pending) }
                })
        }
    }) {
        item {
            Card(modifier = inset) {
                if (saved.isEmpty() && !running) {
                    BasicComponent(title = stringResource(R.string.pc_setup), summary = stringResource(state), onClick = { pair() })
                } else {
                    SwitchPreference(title = stringResource(R.string.pc_connect), summary = stringResource(state), checked = running,
                        onCheckedChange = { if (it) start() else context.stopService(intent) })
                    ArrowPreference(title = host.ifBlank { stringResource(R.string.pc_detail) }, onClick = { panel = Panel.DETAILS })
                    if (!running && state != R.string.pc_off) BasicComponent(title = stringResource(R.string.pc_update), onClick = { pair() })
                    if (state == R.string.pc_retry) BasicComponent(title = stringResource(R.string.pc_retry_now), onClick = { PcLink.retry.trySend(Unit) })
                }
            }
        }
        if (state == R.string.pc_online) {
            item {
                SmallTitle(stringResource(R.string.pc_active))
                Card(modifier = inset) {
                    if (active.isEmpty()) ListEmptyState(title = stringResource(R.string.pc_waiting))
                    active.forEach { session -> key(session) {
                        SessionRow(session, showPreviews) { selected = session; panel = Panel.SESSION }
                    } }
                    val idle = sessions - active.toSet()
                    if (idle.isNotEmpty()) {
                        BasicComponent(title = stringResource(R.string.pc_recent) + " · ${idle.size}", onClick = { recent = !recent })
                        if (recent) idle.forEach { session -> key(session) {
                            SessionRow(session, showPreviews) { selected = session; panel = Panel.SESSION }
                        } }
                    }
                }
            }
        }
        item {
            SmallTitle(stringResource(R.string.ui_set_up_7debf9))
            Card(modifier = inset) {
                ArrowPreference(title = stringResource(R.string.pc_detail), onClick = { panel = Panel.DETAILS })
                ArrowPreference(title = stringResource(R.string.settings_virtual_display_title),
                    summary = if (enabled) stringResource(R.string.pc_usage, screens.size, capacity) else stringResource(R.string.pc_enable),
                    onClick = { onPush(AppRoute.Settings) })
                ArrowPreference(title = stringResource(R.string.pc_permissions), summary = stringResource(R.string.pc_inherit), onClick = { onPush(AppRoute.Tools) })
                ArrowPreference(title = stringResource(R.string.pc_history), onClick = { panel = Panel.HISTORY })
            }
        }
    }
}

private fun okhttp3.HttpUrl.authorityText() = toString().removePrefix("https://").substringBefore('/')

@Composable
private fun SessionRow(session: PcSession, showPreviews: Boolean, details: () -> Unit) {
    val task by session.task.collectAsStateWithLifecycle()
    val tool by session.active.collectAsStateWithLifecycle()
    val current = task
    val snap = current?.canvas?.snapshots?.collectAsStateWithLifecycle()?.value
    val main = current?.mainActive?.collectAsStateWithLifecycle()?.value == true
    val title = snap?.appName?.takeIf { snap.active && it.isNotBlank() } ?: if (tool.isNotEmpty()) toolDisplayName(tool) else session.label
    val status = when {
        main -> stringResource(R.string.pc_physical)
        snap?.userControlling == true -> stringResource(R.string.pc_manual)
        snap?.active == true -> stringResource(R.string.pc_auto)
        tool.isNotBlank() -> stringResource(R.string.pc_active)
        else -> ""
    }
    BasicComponent(title = title, summary = listOf(session.label.takeUnless { it == title }, status).filterNotNull().joinToString(" · "),
        startAction = {
            if (showPreviews && snap?.active == true) {
                VirtualDisplayMicroLens(snap, MiuixTheme.colorScheme.primary, Modifier.size(42.dp))
            }
        },
        onClick = {
            if (current != null && snap?.active == true) {
                DisplayPool.select(current, open = DisplayPool.visible.value)
                if (!DisplayPool.visible.value) details()
            } else details()
        })
}

@Composable
private fun History(calls: List<PcCall>) {
    val now = System.currentTimeMillis()
    val visible = calls.filter { now - it.at < MCP_CALLS_WINDOW_MS }
    if (visible.isEmpty()) ListEmptyState(title = stringResource(R.string.mcp_host_calls_empty))
    visible.forEach { call ->
        val result = when (call.error) {
            null -> stringResource(R.string.mcp_host_call_ok)
            "DISPLAY_BUSY" -> stringResource(R.string.pc_full)
            "DISPLAY_UNAVAILABLE" -> stringResource(R.string.pc_unavailable)
            "APP_BUSY" -> stringResource(R.string.pc_conflict)
            "USER_CONTROLLING" -> stringResource(R.string.pc_manual)
            "NODE_BUSY" -> stringResource(R.string.pc_nodes)
            else -> call.error
        }
        BasicComponent(title = toolDisplayName(call.tool), summary = stringResource(R.string.mcp_host_call_summary,
            ScheduledTaskUiFormatting.formatTimestamp(call.at, now), call.label, result, call.ms))
    }
}

@Composable
private fun PcField(hint: String, value: String, secret: Boolean, update: (String) -> Unit) {
    val colors = MiuixTheme.colorScheme
    HorizontalDivider()
    BasicTextField(value, update, singleLine = true,
        textStyle = androidx.compose.ui.text.TextStyle(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().padding(16.dp), decorationBox = { field ->
            Box { if (value.isEmpty()) Text(hint, color = colors.onSurface.copy(alpha = 0.6f)); field() }
        })
}
