package net.enet.probe

import android.os.Build
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * Connects to the server's `/probe` WebSocket endpoint, performs `Hello`, then
 * runs every incoming `Check` through the Go core and reports `CheckResult`.
 * Reconnects forever with a capped linear backoff until [stop] is called.
 */
class ProbeClient(
    private val cfg: ProbeConfig,
    private val events: Events,
) {

    interface Events {
        fun onConnecting()
        fun onConnected()
        fun onDisconnected(reason: String)
        fun onFatal(message: String)
        fun onCheckFinished(done: Long, failed: Long)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val checks = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(cfg.jobs.coerceIn(1, 256)),
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val http = OkHttpClient.Builder()
        .connectTimeout(cfg.timeoutSecs.toLong(), TimeUnit.SECONDS)
        .writeTimeout(cfg.timeoutSecs.toLong(), TimeUnit.SECONDS)
        // Checks can legitimately take longer than the dial timeout.
        .readTimeout(0, TimeUnit.MILLISECONDS)
        // Keepalive pings are sent by the server; OkHttp answers them with pong.
        .retryOnConnectionFailure(true)
        .dns(IpFamilyDns(cfg.ipMode))
        .build()

    private val done = AtomicLong()
    private val failed = AtomicLong()

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var stopped = false

    @Volatile
    private var attempts = 0

    fun start() {
        stopped = false
        if (cfg.ipMode != IpMode.AUTO) {
            ProbeStore.log("IP-режим: только ${cfg.ipMode.label}")
        }
        scope.launch { connectLoop() }
    }

    fun stop() {
        stopped = true
        socket?.close(1000, "stopped")
        socket = null
        scope.cancel()
        checks.cancel()
    }

    private suspend fun connectLoop() {
        while (currentCoroutineContext().isActive && !stopped) {
            events.onConnecting()
            val closed = CompletableDeferred<String?>()

            val request = Request.Builder()
                .url(cfg.endpoint + "/probe")
                .apply {
                    if (cfg.token.isNotBlank()) {
                        header("Authorization", "Bearer ${cfg.token}")
                    }
                }
                .build()

            val ws = try {
                http.newWebSocket(request, listener(closed))
            } catch (t: Throwable) {
                events.onFatal("bad endpoint ${cfg.endpoint}: ${t.message}")
                return
            }
            socket = ws

            val reason = closed.await()
            socket = null
            if (stopped) break

            attempts++
            val waitMs = minOf(attempts * 2_000L, 30_000L)
            events.onDisconnected(reason?.takeIf { it.isNotBlank() } ?: "connection closed")
            ProbeStore.log("reconnect in ${waitMs / 1000}s")
            delay(waitMs)
        }
    }

    private fun listener(closed: CompletableDeferred<String?>) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (stopped) {
                webSocket.close(1000, "stopped")
                return
            }
            attempts = 0
            done.set(0)
            failed.set(0)
            socket = webSocket
            events.onConnected()
            ProbeStore.log("connected to ${cfg.endpoint}")
            events.onCheckFinished(0, 0)

            val arch = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
            webSocket.send(Wire.hello(BuildConfig.VERSION_NAME, "android", arch).toByteString())
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val check = try {
                Wire.decodeCheck(bytes.toByteArray())
            } catch (t: Throwable) {
                ProbeStore.log("bad envelope: ${t.message}")
                null
            }
            if (check != null) run(check)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            ProbeStore.log("ignoring text frame (${text.length} chars)")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            closed.complete(reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            closed.complete(t.message)
        }
    }

    private fun run(check: Wire.Check) {
        if (stopped) return
        checks.launch {
            var durationMs = 0L
            var error = ""
            try {
                durationMs = GoCheck.run(check.target)
            } catch (t: Throwable) {
                error = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            }

            val total = done.incrementAndGet()
            if (error.isNotEmpty()) failed.incrementAndGet()
            events.onCheckFinished(total, failed.get())

            val sent = socket?.send(Wire.result(check.id, durationMs, error).toByteString())
            if (sent == false) ProbeStore.log("result for ${check.id} dropped: socket closed")
        }
    }
}
