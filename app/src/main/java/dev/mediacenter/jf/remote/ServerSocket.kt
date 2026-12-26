package dev.mediacenter.jf.remote

import dev.mediacenter.jf.AppLog
import dev.mediacenter.jf.data.Tls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * The line a Jellyfin server uses to reach this TV: commands from other apps ("play this there")
 * and watching together. It's kept alive as the server asks, and opened again if it drops.
 * Everything here and in the callbacks runs on [scope]'s (the main) thread.
 */
class ServerSocket(
    private val url: String,
    private val authorization: String,
    private val scope: CoroutineScope,
    private val onOpen: () -> Unit,
    private val onMessage: (type: String, data: JsonElement?) -> Unit,
) {
    private var socket: WebSocket? = null
    private var keepAlive: Job? = null
    private var retry: Job? = null
    private var failures = 0
    private var closed = false

    fun open() {
        if (closed) return
        val request = Request.Builder().url(url).header("Authorization", authorization).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = main(webSocket) {
                failures = 0
                AppLog.i("Remote", "Connected to the server's socket")
                this@ServerSocket.onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                main(webSocket) { receive(message) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = main(webSocket) { again("closed ($code)") }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                main(webSocket) { again(response?.let { "HTTP ${it.code}" } ?: "${t.message}") }
        })
    }

    private fun main(from: WebSocket, block: () -> Unit) {
        scope.launch { if (!closed && socket === from) block() }
    }

    private fun receive(message: JsonObject) {
        val type = message["MessageType"]?.jsonPrimitive?.content ?: return
        val data = message["Data"]
        if (type == "ForceKeepAlive") {
            // The server drops the line if it hears nothing for this many seconds.
            val seconds = runCatching { data?.jsonPrimitive?.intOrNull }.getOrNull() ?: 60
            keepAlive?.cancel()
            keepAlive = scope.launch {
                while (isActive) {
                    socket?.send("""{"MessageType":"KeepAlive"}""")
                    delay((seconds * 500L).coerceAtLeast(5_000))
                }
            }
        } else if (type != "KeepAlive") {
            // A command that turns out not to make sense mustn't take the app down with it.
            runCatching { onMessage(type, data) }.onFailure { AppLog.w("Remote", "Couldn't act on $type: ${it.message}") }
        }
    }

    private fun again(why: String) {
        keepAlive?.cancel()
        // Quickly at first (a hiccup), then up to every two minutes (the server's off).
        val wait = (2_000L shl failures.coerceAtMost(6)).coerceAtMost(120_000)
        if (failures == 0) AppLog.i("Remote", "Socket lost: $why")
        failures++
        retry?.cancel()
        retry = scope.launch { delay(wait); open() }
    }

    fun close() {
        closed = true
        keepAlive?.cancel()
        retry?.cancel()
        socket?.close(1000, null)
        socket = null
    }

    private companion object {
        val client by lazy {
            OkHttpClient.Builder().also(Tls::apply).connectTimeout(8, TimeUnit.SECONDS).pingInterval(30, TimeUnit.SECONDS).build()
        }
    }
}
