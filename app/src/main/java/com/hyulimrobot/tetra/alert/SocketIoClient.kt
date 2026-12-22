package com.hyulimrobot.tetra.alert

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 두 관제 서버(socket.io 4)의 이벤트만 받는 작은 Socket.IO 클라이언트.
 * Engine.IO 4 의 웹소켓 전송만 쓰고, 기본 이름공간(/) 에 붙는다. 받기 전용이라 ack·바이너리는 다루지 않는다.
 * (socket.io-client-java 는 OkHttp 3 기반이라 앱의 OkHttp 5 와 함께 쓰기 어렵다)
 */
class SocketIoClient(
    /** http(s)://host:port (뒤에 /socket.io/ 를 붙인다) */
    private val baseUrl: String,
    /** CONNECT 때 보낼 handshake.auth (예: {token}) */
    private val auth: JSONObject?,
    private val httpClient: OkHttpClient,
    private val listener: Listener,
) {
    interface Listener {
        fun onConnected()
        /** 서버가 연결을 거절함 (인증 실패 등). 이 뒤에 onClosed 가 온다 */
        fun onConnectError(message: String)
        fun onEvent(name: String, data: Any?)
        /** 끊김. 다시 붙는 것은 부른 쪽이 정한다 */
        fun onClosed(reason: String)
    }

    private var webSocket: WebSocket? = null
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private var pingDeadline: ScheduledFuture<*>? = null
    private var pingIntervalMs = 25_000L
    private var pingTimeoutMs = 20_000L
    @Volatile private var closed = false

    fun connect() {
        val url = baseUrl.trimEnd('/').replaceFirst(Regex("^http"), "ws") + "/socket.io/?EIO=4&transport=websocket"
        val request = Request.Builder().url(url).build()
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                handle(webSocket, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish("closed $code $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                finish(t.localizedMessage ?: t.javaClass.simpleName)
            }
        })
    }

    fun close() {
        webSocket?.close(1000, "bye")
        finish("closed by app")
    }

    private fun handle(ws: WebSocket, text: String) {
        when (val p = SocketIoPacket.parse(text)) {
            is SocketIoPacket.Open -> {
                pingIntervalMs = p.pingIntervalMs
                pingTimeoutMs = p.pingTimeoutMs
                armWatchdog()
                ws.send("40" + (auth?.toString() ?: ""))
            }
            SocketIoPacket.Ping -> {
                armWatchdog()
                ws.send("3")
            }
            SocketIoPacket.Connected -> listener.onConnected()
            is SocketIoPacket.ConnectError -> {
                listener.onConnectError(p.message)
                ws.close(1000, null)
                finish("connect error ${p.message}")
            }
            is SocketIoPacket.Event -> listener.onEvent(p.name, p.data)
            SocketIoPacket.Disconnect, SocketIoPacket.Close -> {
                ws.close(1000, null)
                finish("server disconnect")
            }
            SocketIoPacket.Other -> Unit
        }
    }

    /** 서버 핑이 제때 오지 않으면 끊긴 것으로 본다 (와이파이가 조용히 끊긴 경우) */
    private fun armWatchdog() {
        pingDeadline?.cancel(false)
        if (closed) return
        pingDeadline = watchdog.schedule({
            webSocket?.cancel()
            finish("ping timeout")
        }, pingIntervalMs + pingTimeoutMs, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun finish(reason: String) {
        if (closed) return
        closed = true
        pingDeadline?.cancel(false)
        watchdog.shutdownNow()
        listener.onClosed(reason)
    }
}

/** Engine.IO 4 / Socket.IO 5 문자 패킷 */
sealed interface SocketIoPacket {
    data class Open(val pingIntervalMs: Long, val pingTimeoutMs: Long) : SocketIoPacket
    data object Ping : SocketIoPacket
    data object Close : SocketIoPacket
    data object Connected : SocketIoPacket
    data class ConnectError(val message: String) : SocketIoPacket
    data class Event(val name: String, val data: Any?) : SocketIoPacket
    data object Disconnect : SocketIoPacket
    data object Other : SocketIoPacket

    companion object {
        fun parse(text: String): SocketIoPacket {
            if (text.isEmpty()) return Other
            return when (text[0]) {
                '0' -> {
                    val o = runCatching { JSONObject(text.substring(1)) }.getOrNull()
                    Open(o?.optLong("pingInterval", 25_000L) ?: 25_000L, o?.optLong("pingTimeout", 20_000L) ?: 20_000L)
                }
                '1' -> Close
                '2' -> Ping
                '4' -> parseSocketIo(text.substring(1))
                else -> Other
            }
        }

        private fun parseSocketIo(body: String): SocketIoPacket {
            if (body.isEmpty()) return Other
            var rest = body.substring(1)
            // 기본 이름공간이 아니면 "/ns," 가 붙는다. 기본 이름공간만 쓰므로 그 밖은 버린다
            if (rest.startsWith("/")) {
                val comma = rest.indexOf(',')
                val ns = if (comma < 0) rest else rest.substring(0, comma)
                if (ns != "/") return Other
                rest = if (comma < 0) "" else rest.substring(comma + 1)
            }
            return when (body[0]) {
                '0' -> Connected
                '1' -> Disconnect
                '4' -> {
                    val msg = runCatching { JSONObject(rest).optString("message") }.getOrNull()
                    ConnectError(msg?.ifEmpty { null } ?: rest.ifEmpty { "connect_error" })
                }
                '2' -> {
                    val start = rest.indexOf('[')
                    if (start < 0) return Other
                    val arr = runCatching { JSONArray(rest.substring(start)) }.getOrNull() ?: return Other
                    val name = arr.optString(0)
                    if (name.isEmpty()) Other else Event(name, if (arr.length() > 1) arr.opt(1) else null)
                }
                else -> Other
            }
        }
    }
}
