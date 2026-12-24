package com.hyulimrobot.tetra.link

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 지금 붙은 로봇이 누구인지. 주소가 모두 127.0.0.1 이라 로봇이 바뀐 것을 이것으로만 안다 */
data class RobotIdentity(
    val ips: Set<String> = emptySet(),
    val namespace: String = "",
    val model: String = "",
    val bluetoothAddress: String? = null,
) {
    /** 확실히 같은 로봇일 때만 true. 모르면 false (웹 화면을 처음부터 다시 연다) */
    fun isSameRobot(other: RobotIdentity): Boolean {
        if (bluetoothAddress != null && other.bluetoothAddress != null) return bluetoothAddress == other.bluetoothAddress
        return ips.isNotEmpty() && ips == other.ips && namespace == other.namespace && model == other.model
    }

    companion object {
        /** 로봇마다 같은 주소: 로봇 AP 기본 주소, 루프백, 도커 브리지, 링크 로컬 */
        private fun isSharedAddress(ip: String) =
            ip == "10.42.0.1" || ip == "localhost" || ip.startsWith("127.") || ip.startsWith("172.17.") || ip.startsWith("169.254.")

        /** GET /info 의 본문. 읽을 수 없으면 아무것도 모르는 로봇으로 본다 */
        fun parse(body: String): RobotIdentity = try {
            val json = JSONObject(body)
            val list = json.optJSONArray("robot_ips")
            RobotIdentity(
                ips = (0 until (list?.length() ?: 0)).map { list!!.optString(it).trim() }
                    .filter { it.isNotEmpty() && !isSharedAddress(it) }.toSet(),
                namespace = if (json.isNull("robot_namespace")) "" else json.optString("robot_namespace"),
                model = if (json.isNull("model")) "" else json.optString("model"),
            )
        } catch (_: Exception) {
            RobotIdentity()
        }
    }
}

/**
 * 중계 서버를 거치지 않고 세션에 바로 스트림을 열어 GET /info 를 읽는다.
 * 로봇을 확인할 때까지 중계 서버는 닫혀 있어, 앞 로봇의 화면이 새 로봇에 먼저 붙지 못한다.
 */
object InfoProbe {
    /** 막히므로 화면 스레드에서 부르지 않는다. @return 본문. 웹 관제가 HTTP 로 답하지 않으면 null */
    fun fetch(session: TunnelSession, timeoutMs: Long = 8_000): String? {
        val request = "GET /info HTTP/1.0\r\nHost: 127.0.0.1\r\nAccept: application/json\r\nConnection: close\r\n\r\n"
        val endpoint = ProbeEndpoint(request.toByteArray(Charsets.US_ASCII))
        if (!session.open(endpoint)) return null
        val response = endpoint.await(timeoutMs) ?: return null
        val text = String(response, Charsets.UTF_8)
        if (!text.startsWith("HTTP/")) return null
        return text.substringAfter("\r\n\r\n", "")
    }

    private class ProbeEndpoint(private val request: ByteArray) : Endpoint {
        private val done = CountDownLatch(1)
        private val received = ByteArrayOutputStream()
        @Volatile private var complete = false

        override val input = object : InputStream() {
            private var at = 0
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at < request.size) {
                    val n = minOf(len, request.size - at)
                    request.copyInto(b, off, at, at + n)
                    at += n
                    return n
                }
                // 답을 다 받을 때까지 FIN 을 보내지 않는다
                done.await()
                return -1
            }
        }

        override val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (received.size() + len > MAX_RESPONSE || done.count == 0L) throw IOException("probe ended")
                received.write(b, off, len)
            }
        }

        override fun shutdownOutput() {
            complete = true
            done.countDown()
        }

        override fun close() = done.countDown()

        override fun abort() = done.countDown()

        fun await(timeoutMs: Long): ByteArray? {
            val finished = done.await(timeoutMs, TimeUnit.MILLISECONDS)
            done.countDown()
            return if (finished && complete) received.toByteArray() else null
        }
    }

    private const val MAX_RESPONSE = 1_048_576
}
