package com.hyulimrobot.tetra.link

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * 웹뷰가 접속하는 127.0.0.1 중계 서버. 받아들인 TCP 연결마다 [gate] 세션에 스트림 하나를 연다.
 * 바깥에서 로봇에 닿지 않게 127.0.0.1 에만 바인드한다. 포트가 늘 같아야 웹의 로그인 정보가 유지된다.
 */
class LocalRelay(private val ports: IntRange = 18080..18089) {
    /** 지금 연결을 넘길 세션. null 이면 (끊김·로봇 확인 중) 들어온 연결을 바로 끊는다 */
    @Volatile var gate: TunnelSession? = null

    private var server: ServerSocket? = null
    val port: Int get() = server?.localPort ?: 0

    /** @return 실제로 연 포트. 이미 열려 있으면 그 포트 */
    @Synchronized
    @Throws(IOException::class)
    fun start(): Int {
        server?.let { return it.localPort }
        var last: IOException? = null
        for (p in ports) {
            val s = ServerSocket()
            try {
                s.bind(InetSocketAddress(LOOPBACK, p), 64)
            } catch (e: IOException) {
                runCatching { s.close() }
                last = e
                continue
            }
            server = s
            thread(isDaemon = true, name = "relay-accept") { acceptLoop(s) }
            return s.localPort
        }
        throw last ?: IOException("no port")
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val socket = try {
                s.accept()
            } catch (_: IOException) {
                if (s.isClosed) return
                Thread.sleep(50)
                continue
            }
            val opened = runCatching {
                socket.tcpNoDelay = true
                gate?.open(SocketEndpoint(socket)) == true
            }.getOrDefault(false)
            if (!opened) SocketEndpoint.abort(socket)
        }
    }

    private companion object {
        val LOOPBACK: InetAddress = InetAddress.getByAddress("127.0.0.1", byteArrayOf(127, 0, 0, 1))
    }
}
