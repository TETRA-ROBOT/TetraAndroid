package com.hyulimrobot.tetra

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 웹 관제를 거치지 않고 로봇의 ROSBridge(WebSocket)에 직접 연결해 속도 명령(Twist)을 발행한다.
 * 웹 관제 서버가 죽어도 rosbridge_websocket 노드만 살아 있으면 조작할 수 있게 하기 위한 비상용 경로.
 */
class RosBridgeClient(
    private val ip: String,
    private val port: Int,
    private val topic: String,
    private val listener: Listener
) {
    enum class State { CONNECTING, CONNECTED, DISCONNECTED }

    fun interface Listener {
        fun onStateChanged(state: State, message: String?)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .pingInterval(2, TimeUnit.SECONDS) // 끊김을 빨리 감지
        .build()

    private var webSocket: WebSocket? = null
    private var closedByUser = false

    @Volatile
    var state: State = State.DISCONNECTED
        private set

    private val reconnectRunnable = Runnable { connect() }

    fun connect() {
        mainHandler.removeCallbacks(reconnectRunnable)
        closedByUser = false
        webSocket?.cancel()
        updateState(State.CONNECTING, null)

        val request = Request.Builder().url("ws://$ip:$port").build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(
                    JSONObject()
                        .put("op", "advertise")
                        .put("topic", topic)
                        .put("type", TWIST_TYPE)
                        .toString()
                )
                updateState(State.CONNECTED, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handleDisconnect(webSocket, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                LogUtil.e("rosbridge failure: ${t.localizedMessage}")
                handleDisconnect(webSocket, t.localizedMessage)
            }
        })
    }

    /** linearX[m/s], angularZ[rad/s] 를 발행. 연결 전이면 무시하고 false 반환 */
    fun publishVelocity(linearX: Double, angularZ: Double): Boolean {
        val ws = webSocket ?: return false
        if (state != State.CONNECTED) return false
        val msg = JSONObject()
            .put("linear", vector3(linearX, 0.0, 0.0))
            .put("angular", vector3(0.0, 0.0, angularZ))
        return ws.send(
            JSONObject()
                .put("op", "publish")
                .put("topic", topic)
                .put("msg", msg)
                .toString()
        )
    }

    /** 0 속도를 여러 번 보내 확실히 정지시킴 */
    fun stop() {
        repeat(STOP_REPEAT) { publishVelocity(0.0, 0.0) }
    }

    /** 정지 명령을 보낸 뒤 연결 종료. 재연결하지 않음 */
    fun close() {
        closedByUser = true
        mainHandler.removeCallbacks(reconnectRunnable)
        webSocket?.let { ws ->
            if (state == State.CONNECTED) {
                stop()
                ws.send(JSONObject().put("op", "unadvertise").put("topic", topic).toString())
            }
            ws.close(1000, "closed")
        }
        webSocket = null
        updateState(State.DISCONNECTED, null)
    }

    private fun handleDisconnect(ws: WebSocket, message: String?) {
        if (ws !== webSocket) return // 이전 소켓의 콜백은 무시
        updateState(State.DISCONNECTED, message)
        if (!closedByUser) {
            mainHandler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
        }
    }

    private fun updateState(newState: State, message: String?) {
        state = newState
        mainHandler.post { listener.onStateChanged(newState, message) }
    }

    private fun vector3(x: Double, y: Double, z: Double) =
        JSONObject().put("x", x).put("y", y).put("z", z)

    companion object {
        const val DEFAULT_PORT = 9090
        const val DEFAULT_TOPIC = "/cmd_vel"
        private const val TWIST_TYPE = "geometry_msgs/msg/Twist"
        private const val RECONNECT_DELAY_MS = 2000L
        private const val STOP_REPEAT = 3
    }
}
