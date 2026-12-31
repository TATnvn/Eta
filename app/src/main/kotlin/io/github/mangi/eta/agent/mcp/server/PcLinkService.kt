package io.github.mangi.eta.agent.mcp.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.SystemClock
import io.github.mangi.eta.R
import io.github.mangi.eta.data.repository.McpSecretStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.*
import io.github.mangi.eta.ui.MainActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

internal data class PcCall(val sid: String, val label: String, val tool: String, val at: Long, val ms: Long, val error: String?)
internal data class PcPair(val url: String, val token: String)
internal object PcLink {
    // Staged only in-process. A failed handshake never changes the last working pair.
    val retry = Channel<Unit>(Channel.CONFLATED)
    val candidate = java.util.concurrent.atomic.AtomicReference<PcPair?>()
    val target = MutableStateFlow("")
    fun normalize(input: String): String {
        val host = input.trim().removePrefix("wss://").trimEnd('/')
        require(host.isNotEmpty() && !host.contains("://"))
        return "wss://" + host + if ('/' in host) "" else PATH
    }
    fun running(state: Int) = state in setOf(R.string.pc_connecting, R.string.pc_online, R.string.pc_retry)
    fun save(context: Context, pair: PcPair) {
        val prefs = prefs(context)
        val old = prefs.getString("slot", ID) ?: ID
        val slot = if (old == ID) "$ID-2" else ID
        val store = McpSecretStore(context)
        store.setBearerToken(slot, pair.token)
        check(prefs.edit().putString("slot", slot).putString("address", pair.url).commit())
        store.clearBearerToken(old)
    }
    fun forget(context: Context) {
        candidate.set(null)
        prefs(context).edit().remove("slot").remove("address").apply()
        val store = McpSecretStore(context)
        store.clearBearerToken(ID)
        store.clearBearerToken("$ID-2")
        calls.value = emptyList()
        state.value = R.string.pc_off
    }
    const val ID = "eta-pc-link"
    const val PATH = "/v1/devices/ws"
    val state = MutableStateFlow(R.string.pc_off)
    val sessions = MutableStateFlow<List<PcSession>>(emptyList())
    @OptIn(ExperimentalCoroutinesApi::class)
    val activity = sessions.flatMapLatest { list ->
        if (list.isEmpty()) flowOf(0) else combine(list.map { it.busy }) { flags -> flags.count { it } }
    }.distinctUntilChanged()
    val calls = MutableStateFlow<List<PcCall>>(emptyList())
    fun prefs(context: Context) = context.getSharedPreferences(ID, Context.MODE_PRIVATE)
    fun request(address: String, key: String): Request {
        require(address.startsWith("wss://") && key.matches(Regex("[A-Za-z0-9_-]{32,128}")))
        val req = Request.Builder().url(address).header("Authorization", "Bearer $key").build()
        require(req.url.encodedPath == PATH && req.url.username.isEmpty() && req.url.password.isEmpty() &&
            req.url.query == null && req.url.fragment == null)
        return req
    }
}

/** Each socket owns its workers. Queued actions are never carried to a replacement connection. */
internal class PcLinkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private var runner: Job? = null
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "disconnect") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (runner != null) return START_NOT_STICKY
        val title = getString(R.string.pc_title)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(PcLink.ID, title, NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, PcLinkService::class.java).setAction("disconnect"),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 18793, Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_PC_LINK).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        fun notification(state: Int, count: Int) = Notification.Builder(this, PcLink.ID).setContentTitle(title)
            .setContentIntent(open).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentText(getString(state) + if (count > 0) " · " + getString(R.string.pc_count, count) else "")
            .setSmallIcon(R.drawable.ic_notification).setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.pc_stop), stop).build()).build()
        try {
            startForeground(18793, notification(R.string.pc_connecting, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (_: RuntimeException) {
            PcLink.candidate.set(null)
            PcLink.state.value = R.string.pc_invalid
            stopSelf()
            return START_NOT_STICKY
        }
        PcLink.state.value = R.string.pc_connecting
        scope.launch {
            combine(PcLink.state, PcLink.activity) { state, count -> state to count }.collect { (state, count) ->
                runCatching { getSystemService(NotificationManager::class.java).notify(18793, notification(state, count)) }
            }
        }
        val pair = PcLink.candidate.getAndSet(null)
        runner = scope.launch {
            try {
                val prefs = PcLink.prefs(applicationContext)
                val url = pair?.url ?: prefs.getString("address", null).orEmpty()
                val request = PcLink.request(url, pair?.token ?: McpSecretStore(applicationContext)
                    .bearerToken(prefs.getString("slot", PcLink.ID) ?: PcLink.ID).orEmpty())
                PcLink.target.value = url
                var pending = pair
                var backoff = 1L
                while (isActive) {
                    PcLink.state.value = R.string.pc_connecting
                    val status = serve(request) {
                        pending?.let { PcLink.save(applicationContext, it) }
                        pending = null
                    }
                    ensureActive()
                    if (status == -1 || status == 409 || status == 404) {
                        PcLink.state.value = when (status) {
                            -1 -> R.string.pc_tls
                            409 -> R.string.pc_busy
                            else -> R.string.pc_invalid
                        }
                        break
                    }
                    if (status == 401 || status == 403) {
                        PcLink.state.value = R.string.pc_rejected
                        break
                    }
                    if (status == 101) backoff = 1
                    PcLink.state.value = R.string.pc_retry
                    withTimeoutOrNull(backoff * 1000) { PcLink.retry.receive() }
                    backoff = (backoff * 2).coerceAtMost(30L)
                }
            } catch (_: Exception) {
                if (isActive) PcLink.state.value = R.string.pc_invalid
            } finally { if (isActive) stopSelf() }
        }
        return START_NOT_STICKY
    }

    private suspend fun serve(request: Request, authenticated: () -> Unit): Int = coroutineScope {
        val messages = Channel<String>(64)
        var status = 0
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                status = 101
                messages.trySend("@open")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (messages.trySend(text).isFailure) { messages.close(); webSocket.cancel() }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { messages.close() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                status = if (t is javax.net.ssl.SSLException) -1 else response?.code ?: status
                messages.close()
            }
        })
        val sessions = mutableMapOf<String, PcSession>()
        val jobs = mutableMapOf<String, Job>()
        val ended = mutableSetOf<String>()
        fun end(sid: String) {
            if (!ended.add(sid)) return
            sessions[sid]?.cancel()
            if (!socket.send(JSONObject().put("method", "session/end").put("session", sid).toString())) messages.close()
        }
        val workers = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
        fun drop(sid: String) {
            val session = sessions.remove(sid) ?: return
            PcLink.sessions.update { it - session }
            session.cancel()
            CoroutineScope(Dispatchers.IO).launch { runCatching { session.close() } }
        }
        fun reply(id: String, result: JSONObject) {
            val text = JSONObject().put("id", id).put("result", result).toString()
            if (!socket.send(text)) { messages.close(); socket.cancel() }
        }
        val timer = launch { while (isActive) { delay(5000); messages.trySend("") } }
        try {
            for (text in messages) {
                ensureActive()
                if (messages.isClosedForSend) break
                jobs.values.removeAll { it.isCompleted }
                if (text == "@open") {
                    authenticated()
                    PcLink.state.value = R.string.pc_online
                    continue
                }
                if (text.startsWith("@end:")) {
                    val sid = text.removePrefix("@end:")
                    end(sid)
                    drop(sid)
                    continue
                }
                if (text.isEmpty()) {
                    val now = SystemClock.elapsedRealtime()
                    sessions.toMap().forEach { (sid, session) ->
                        session.reap(now)
                        if (session.active.value.isEmpty() && session.task.value?.manual != true && now - session.lastUse > 900_000) { end(sid); drop(sid) }
                    }
                    continue
                }
                val data = JSONObject(text)
                val sid = data.getString("session")
                val id = data.getString("id")
                when (data.getString("method")) {
                    "close" -> { ended.remove(sid); drop(sid) }
                    "cancel" -> { jobs.remove(id)?.cancel(); end(sid); drop(sid) }
                    "tools/list" -> jobs[id] = workers.launch {
                        reply(id, runCatching { pcList(applicationContext) }.getOrElse { pcError("CATALOG_FAILED") })
                    }
                    "tools/call" -> {
                        if (sid in ended) { reply(id, pcError("SESSION_CLOSED")); continue }
                        if (sid !in sessions && sessions.size >= 8) { reply(id, pcError("SESSION_BUSY")); continue }
                        val session = sessions.getOrPut(sid) {
                            val clientName = data.getString("client")
                            val label = generateSequence(1) { it + 1 }.map { if (it == 1) clientName else "$clientName · $it" }
                                .first { candidate -> sessions.values.none { it.label == candidate } }
                            PcSession(applicationContext, sid, label) { workers.launch { messages.send("@end:$sid") } }
                                .also { entry -> PcLink.sessions.update { it + entry } }
                        }
                        val params = data.getJSONObject("params")
                        val name = params.getString("name")
                        jobs[id] = workers.launch {
                            val start = SystemClock.elapsedRealtime()
                            val result = runCatching { runInterruptible {
                                session.execute(name, params.optJSONObject("arguments") ?: JSONObject())
                            } }.getOrElse { pcError("EXECUTION_FAILED") }
                            ensureActive()
                            val raw = result.optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty()
                            val code = runCatching { JSONObject(raw).optString("code") }.getOrNull() ?: raw
                            val error = if (result.optBoolean("isError") || code in setOf("DISPLAY_BUSY", "APP_BUSY", "DISPLAY_UNAVAILABLE", "USER_CONTROLLING", "NODE_BUSY"))
                                code.takeIf { it.matches(Regex("[A-Z_]{2,48}")) } ?: "ERROR" else null
                            val call = PcCall(sid, session.label, name.take(64), System.currentTimeMillis(), SystemClock.elapsedRealtime()-start, error)
                            PcLink.calls.update { old -> (listOf(call) + old).take(64) }
                            reply(id, result)
                        }
                    }
                }
            }
        } catch (_: CancellationException) { ensureActive() }
        finally {
            timer.cancel()
            socket.cancel()
            workers.cancel()
            sessions.keys.toList().forEach { drop(it) }
        }
        status
    }

    override fun onDestroy() {
        scope.cancel()
        client.dispatcher.cancelAll()
        if (PcLink.running(PcLink.state.value)) PcLink.state.value = R.string.pc_off
        super.onDestroy()
    }
}
