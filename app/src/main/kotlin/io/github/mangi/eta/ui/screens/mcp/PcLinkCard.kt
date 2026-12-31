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
import io.github.mangi.eta.data.repository.McpSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun PcLinkCard() {
    val context = LocalContext.current.applicationContext
    val prefs = remember { PcLink.prefs(context) }
    val scope = rememberCoroutineScope()
    val state by PcLink.state.collectAsStateWithLifecycle()
    val sessions by PcLink.sessions.collectAsStateWithLifecycle()
    val calls by PcLink.calls.collectAsStateWithLifecycle()
    var address by remember { mutableStateOf(prefs.getString("address", null).orEmpty()) }
    var token by remember { mutableStateOf("") }
    var dual by remember { mutableStateOf(prefs.getBoolean("dual", false)) }
    var busy by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val running = state == R.string.pc_online || state == R.string.pc_connecting || state == R.string.pc_retry
    val intent = Intent(context, PcLinkService::class.java)
    SmallTitle(stringResource(R.string.pc_title))
    Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        BasicComponent(title = stringResource(state), summary = stringResource(R.string.pc_warning),
            onClick = { expanded = !expanded })
        if (running) {
            BasicComponent(title = address, summary = stringResource(R.string.pc_stop),
                onClick = { context.stopService(intent) })
            sessions.forEach { session ->
                key(session) {
                    val preview by session.canvas.snapshots.collectAsStateWithLifecycle()
                    BasicComponent(title = session.label, summary = "#${preview.displayId} ${preview.appName} ${session.active}")
                    preview.frame?.let { Image(it, session.label, Modifier.fillMaxWidth().height(210.dp)) }
                }
            }
        } else if (expanded || state != R.string.pc_off) {
            PcField("wss://host:port${PcLink.PATH}", address, false) { address = it.trim() }
            PcField(stringResource(R.string.pc_key), token, true) { token = it.trim() }
            SwitchPreference(title = stringResource(R.string.pc_dual), checked = dual, onCheckedChange = { dual = it })
            BasicComponent(title = stringResource(R.string.pc_start), onClick = {
                if (!busy) scope.launch {
                    busy = true
                    val url = address
                    val input = token
                    val two = dual
                    try {
                        withContext(Dispatchers.IO) {
                            val store = McpSecretStore(context)
                            val secret = input.ifBlank {
                                require(prefs.getString("address", null) == url)
                                store.bearerToken(PcLink.ID).orEmpty()
                            }
                            PcLink.request(url, secret)
                            if (input.isNotBlank()) {
                                check(prefs.edit().remove("address").commit())
                                store.setBearerToken(PcLink.ID, secret)
                            }
                            check(prefs.edit().putString("address", url).putBoolean("dual", two).commit())
                        }
                        token = ""
                        context.startForegroundService(intent)
                    } catch (_: Exception) { PcLink.state.value = R.string.pc_invalid }
                    finally { busy = false }
                }
            })
            BasicComponent(title = stringResource(R.string.pc_forget), onClick = {
                if (!busy) {
                    prefs.edit().clear().apply()
                    McpSecretStore(context).clearBearerToken(PcLink.ID)
                    token = ""
                    address = ""
                    dual = false
                    PcLink.state.value = R.string.pc_off
                    PcLink.calls.value = emptyList()
                }
            })
        } else BasicComponent(title = stringResource(R.string.pc_setup), onClick = { expanded = true })
        if (calls.isNotEmpty() && (running || expanded)) {
            HorizontalDivider()
            BasicComponent(title = stringResource(R.string.pc_history), summary = calls.take(5).joinToString("\n"))
        }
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
