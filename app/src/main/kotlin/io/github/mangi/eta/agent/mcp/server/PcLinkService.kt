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
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

internal object PcLink {
    const val ID = "eta-pc-link"
    const val PATH = "/v1/devices/ws"
    val state = MutableStateFlow(R.string.pc_off)
    val sessions = MutableStateFlow<List<PcSession>>(emptyList())
    val calls = MutableStateFlow<List<String>>(emptyList())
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
        val notification = Notification.Builder(this, PcLink.ID).setContentTitle(title)
            .setContentText(PcLink.prefs(this).getString("address", ""))
            .setSmallIcon(R.drawable.ic_notification).setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.pc_stop), stop).build()).build()
        try {
            startForeground(18793, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (_: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        PcLink.state.value = R.string.pc_connecting
        runner = scope.launch {
            try {
                val prefs = PcLink.prefs(applicationContext)
                val request = PcLink.request(prefs.getString("address", null).orEmpty(),
                    McpSecretStore(applicationContext).bearerToken(PcLink.ID).orEmpty())
                var backoff = 1L
                while (isActive) {
                    PcLink.state.value = R.string.pc_connecting
                    val status = serve(request, if (prefs.getBoolean("dual", false)) 2 else 1)
                    if (status == 401 || status == 403) {
                        PcLink.state.value = R.string.pc_rejected
                        break
                    }
                    if (status == 101) backoff = 1
                    PcLink.state.value = R.string.pc_retry
                    delay(backoff * 1000)
                    backoff = (backoff * 2).coerceAtMost(30L)
                }
            } catch (_: Exception) {
                if (isActive) PcLink.state.value = R.string.pc_invalid
            } finally { if (isActive) stopSelf() }
        }
        return START_NOT_STICKY
    }

    private suspend fun serve(request: Request, limit: Int): Int = coroutineScope {
        val messages = Channel<String>(64)
        var status = 0
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                status = 101
                if (scope.isActive) PcLink.state.value = R.string.pc_online
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (messages.trySend(text).isFailure) { messages.close(); webSocket.cancel() }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { messages.close() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                status = response?.code ?: status
                messages.close()
            }
        })
        val sessions = mutableMapOf<String, PcSession>()
        val jobs = mutableMapOf<String, Job>()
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
                if (text.isEmpty()) {
                    val now = SystemClock.elapsedRealtime()
                    sessions.toMap().forEach { (sid, session) ->
                        session.reap(now)
                        if (session.active.isEmpty() && now - session.lastUse > 900_000) drop(sid)
                    }
                    continue
                }
                val data = JSONObject(text)
                val sid = data.getString("session")
                val id = data.getString("id")
                when (data.getString("method")) {
                    "close" -> drop(sid)
                    "cancel" -> { jobs.remove(id)?.cancel(); drop(sid) }
                    "tools/list" -> jobs[id] = workers.launch {
                        reply(id, runCatching { pcList(applicationContext) }.getOrElse { pcError("CATALOG_FAILED") })
                    }
                    "tools/call" -> {
                        if (sid !in sessions && sessions.size >= 8) { reply(id, pcError("SESSION_BUSY")); continue }
                        val session = sessions.getOrPut(sid) {
                            PcSession(applicationContext, data.getString("client") + " · " + sid.take(6), limit)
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
                            val outcome = if (result.optBoolean("isError")) "ERR" else "OK"
                            PcLink.calls.update { old -> (listOf("${session.label} · ${name.take(64)} · $outcome · ${SystemClock.elapsedRealtime()-start} ms") + old).take(16) }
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
        if (PcLink.state.value !in setOf(R.string.pc_rejected, R.string.pc_invalid)) PcLink.state.value = R.string.pc_off
        super.onDestroy()
    }
}
