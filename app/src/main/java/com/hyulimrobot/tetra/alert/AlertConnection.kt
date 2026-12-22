package com.hyulimrobot.tetra.alert

import com.hyulimrobot.tetra.LogUtil
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 서버 하나의 알림 소켓. 끊기면 점점 늦춰 가며 다시 붙는다.
 * - 멀티관제: 로그인(POST /api/auth/login) → 토큰으로 소켓 → fleet:alert. 다시 붙을 때 놓친 활성 알림을 REST 로 받아 띄운다
 * - 싱글관제: 로그인 없이 소켓 → robot:errors(새로 걸린 오류) · robot:event
 * 상태는 모두 이 객체의 한 스레드(executor)에서만 바꾼다.
 */
class AlertConnection(
    val target: AlertTarget,
    private val settings: AlertSettings,
    private val http: OkHttpClient,
    private val notifier: AlertNotifier,
    private val korean: Boolean,
    private val onStatusChanged: () -> Unit,
) {
    enum class Status { CONNECTING, CONNECTED, DISCONNECTED, AUTH_FAILED }

    @Volatile var status: Status = Status.CONNECTING
        private set
    @Volatile var lastError: String? = null
        private set

    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var socket: SocketIoClient? = null
    private var token: String? = null
    private var retry: ScheduledFuture<*>? = null
    private var backoffMs = MIN_BACKOFF_MS
    @Volatile private var stopped = false

    private val knownErrors = HashSet<String>()
    private var eventSeq = 0L

    fun start() = post { open() }

    fun stop() {
        stopped = true
        executor.execute {
            retry?.cancel(false)
            socket?.close()
            socket = null
        }
        executor.shutdown()
    }

    /** 네트워크가 돌아왔을 때 기다리지 않고 바로 다시 붙는다 */
    fun reconnectNow() = post {
        if (status == Status.DISCONNECTED) {
            retry?.cancel(false)
            backoffMs = MIN_BACKOFF_MS
            open()
        }
    }

    private fun post(block: () -> Unit) {
        if (stopped) return
        runCatching { executor.execute { if (!stopped) block() } }
    }

    private fun open() {
        socket?.close()
        socket = null
        setStatus(Status.CONNECTING, null)

        var auth: JSONObject? = null
        if (target.kind == AlertServerKind.FLEET) {
            val t = token ?: when (val r = login()) {
                is LoginResult.Ok -> r.token.also { token = it }
                is LoginResult.Rejected -> {
                    // 비밀번호가 틀리면 계속 시도하지 않는다 (서버의 로그인 실패 잠금에 걸리지 않게)
                    setStatus(Status.AUTH_FAILED, r.message)
                    return
                }
                is LoginResult.Failed -> {
                    setStatus(Status.DISCONNECTED, r.message)
                    scheduleRetry()
                    return
                }
            }
            auth = JSONObject().put("token", t)
        }

        // 앞서 닫은 소켓의 늦은 콜백이 새 소켓의 상태를 바꾸지 않게, 지금 소켓일 때만 처리한다
        lateinit var client: SocketIoClient
        client = SocketIoClient(target.address, auth, http, object : SocketIoClient.Listener {
            override fun onConnected() = post {
                if (socket !== client) return@post
                backoffMs = MIN_BACKOFF_MS
                setStatus(Status.CONNECTED, null)
                if (target.kind == AlertServerKind.FLEET) catchUpFleet()
            }

            override fun onConnectError(message: String) = post {
                if (socket !== client) return@post
                LogUtil.e("alert socket ${target.address} connect error: $message")
                when (message) {
                    // 토큰이 끝났거나 취소됨 → 다음에 다시 로그인
                    "UNAUTHORIZED" -> token = null
                    "PASSWORD_CHANGE_REQUIRED" -> {
                        token = null
                        setStatus(Status.AUTH_FAILED, message)
                    }
                }
                lastError = message
            }

            override fun onEvent(name: String, data: Any?) = post { if (socket === client) handleEvent(name, data) }

            override fun onClosed(reason: String) = post {
                if (socket !== client) return@post
                socket = null
                if (status == Status.AUTH_FAILED) return@post
                setStatus(Status.DISCONNECTED, lastError ?: reason)
                lastError = null
                scheduleRetry()
            }
        })
        socket = client
        client.connect()
    }

    private fun scheduleRetry() {
        if (stopped) return
        retry?.cancel(false)
        retry = executor.schedule({ if (!stopped) open() }, backoffMs, TimeUnit.MILLISECONDS)
        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
    }

    private fun setStatus(s: Status, error: String?) {
        status = s
        lastError = error
        onStatusChanged()
    }

    // ---------- 이벤트 ----------

    private fun handleEvent(name: String, data: Any?) {
        val obj = data as? JSONObject ?: return
        val changes: List<AlertChange> = when {
            target.kind == AlertServerKind.FLEET && name == "fleet:alert" -> {
                obj.optJSONObject("alert")?.optLong("id")?.let { rememberFleetId(it) }
                listOfNotNull(AlertParser.fleetSocketEvent(obj))
            }
            target.kind == AlertServerKind.SINGLE && name == "robot:errors" -> AlertParser.singleErrors(obj, knownErrors, korean)
            target.kind == AlertServerKind.SINGLE && name == "robot:event" -> listOfNotNull(AlertParser.singleEvent(obj, ++eventSeq, korean))
            else -> emptyList()
        }
        changes.forEach(::apply)
    }

    private fun apply(change: AlertChange) {
        when (change) {
            is AlertChange.Raised -> if (change.alert.severity >= settings.minSeverity) notifier.post(target, change.alert)
            is AlertChange.Resolved -> notifier.cancel(target, change.key)
        }
    }

    private fun rememberFleetId(id: Long) {
        if (id > settings.lastFleetAlertId(target.id)) settings.setLastFleetAlertId(target.id, id)
    }

    /** 끊긴 동안 생긴 활성·미확인 알림을 띄운다. 처음 붙을 때는 번호만 기억한다 (지난 알림이 한꺼번에 울리지 않게) */
    private fun catchUpFleet() {
        val t = token ?: return
        val request = Request.Builder()
            .url(target.address.trimEnd('/') + "/api/fleet/alerts?status=ACTIVE&unacknowledged=1&limit=50")
            .header("Authorization", "Bearer $t")
            .build()
        val rows = try {
            http.newCall(request).execute().use { res ->
                if (!res.isSuccessful) return
                AlertParser.fleetAlertRows(JSONObject(res.body.string()))
            }
        } catch (e: Exception) {
            LogUtil.e("alert catch-up failed: ${e.localizedMessage}")
            return
        }
        val lastSeen = settings.lastFleetAlertId(target.id)
        val maxId = rows.maxOfOrNull { it.optLong("id") } ?: return
        if (lastSeen >= 0) {
            rows.filter { it.optLong("id") > lastSeen }
                .sortedBy { it.optLong("id") }
                .mapNotNull(AlertParser::fleetAlert)
                .forEach { apply(AlertChange.Raised(it)) }
        }
        rememberFleetId(maxId)
    }

    // ---------- 로그인 ----------

    private sealed interface LoginResult {
        data class Ok(val token: String) : LoginResult
        /** 아이디·비밀번호가 틀림 등 다시 해도 안 되는 실패 */
        data class Rejected(val message: String) : LoginResult
        /** 네트워크 등 잠시 뒤 다시 해 볼 실패 */
        data class Failed(val message: String) : LoginResult
    }

    private fun login(): LoginResult {
        val password = SecretBox.decrypt(target.encryptedPassword)
            ?: return LoginResult.Rejected("PASSWORD_UNREADABLE")
        val body = JSONObject().put("username", target.username).put("password", password).toString()
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(target.address.trimEnd('/') + "/api/auth/login").post(body).build()
        return try {
            http.newCall(request).execute().use { res ->
                val text = res.body.string()
                when {
                    res.isSuccessful -> {
                        val t = runCatching { JSONObject(text).optString("token") }.getOrNull()
                        if (t.isNullOrEmpty()) LoginResult.Failed("no token") else LoginResult.Ok(t)
                    }
                    res.code == 401 || res.code == 403 || res.code == 423 ->
                        LoginResult.Rejected(runCatching { JSONObject(text).optString("message") }.getOrNull()?.ifEmpty { null } ?: "HTTP ${res.code}")
                    else -> LoginResult.Failed("HTTP ${res.code}")
                }
            }
        } catch (e: IOException) {
            LoginResult.Failed(e.localizedMessage ?: e.javaClass.simpleName)
        }
    }

    companion object {
        private const val MIN_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 60_000L
    }
}
