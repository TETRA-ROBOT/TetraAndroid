package com.hyulimrobot.tetra.link

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 규격의 로봇 쪽. 시험이 프레임을 하나씩 보고 답한다. 줄은 루프백 소켓 한 쌍이다 */
class FakeRobot(usb: Boolean = false, private val autoPong: Boolean = true, timing: TunnelSession.Timing = TunnelSession.Timing()) {
    class Frame(val type: Int, val stream: Int, val payload: ByteArray)

    private val appSide: Socket
    private val robotSide: Socket
    val frames = LinkedBlockingQueue<Frame>()
    val transferSizes = CopyOnWriteArrayList<Int>()
    val padSeen = CopyOnWriteArrayList<Int>()
    @Volatile var pong = autoPong
    val states = LinkedBlockingQueue<TunnelSession.State>()
    val session: TunnelSession

    init {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
            appSide = Socket(ss.inetAddress, ss.localPort)
            robotSide = ss.accept()
        }
        appSide.tcpNoDelay = true
        robotSide.tcpNoDelay = true
        val base = if (usb) StreamTransport.usb(appSide.getInputStream(), appSide.getOutputStream()) { appSide.close() }
        else StreamTransport.bluetooth(appSide.getInputStream(), appSide.getOutputStream()) { appSide.close() }
        val recording = object : Transport by base {
            override fun write(buffer: ByteArray, length: Int) {
                transferSizes += length
                base.write(buffer, length)
            }
        }
        session = TunnelSession(recording, timing) { states.add(it.state) }
        thread(isDaemon = true) { readLoop() }
    }

    private fun readLoop() {
        val input = DataInputStream(robotSide.getInputStream())
        try {
            while (true) {
                val h = ByteArray(12)
                input.readFully(h)
                check(h[0] == 0x54.toByte() && h[1] == 0x55.toByte()) { "bad mark" }
                val body = ByteArray(TunnelProtocol.getInt(h, 8))
                input.readFully(body)
                val type = h[2].toInt()
                when (type) {
                    TunnelProtocol.PING -> if (pong) send(TunnelProtocol.PONG, 0, body)
                    TunnelProtocol.PAD -> padSeen += 1
                    else -> frames.add(Frame(type, TunnelProtocol.getInt(h, 4), body))
                }
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun raw(bytes: ByteArray) {
        robotSide.getOutputStream().write(bytes)
        robotSide.getOutputStream().flush()
    }

    fun send(type: Int, stream: Int = 0, payload: ByteArray = ByteArray(0)) = raw(TunnelProtocol.frame(type, stream, payload))

    fun next(timeoutMs: Long = 3_000): Frame = frames.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: throw AssertionError("no frame")

    fun next(type: Int): Frame = next().also { if (it.type != type) throw AssertionError("expected $type got ${it.type}") }

    fun awaitState(want: TunnelSession.State, timeoutMs: Long = 4_000) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (session.state != want) {
            if (System.nanoTime() > end) throw AssertionError("state ${session.state}, wanted $want")
            Thread.sleep(5)
        }
    }

    fun handshake() {
        session.start()
        val hello = next(TunnelProtocol.HELLO)
        send(TunnelProtocol.HELLO_ACK, 0, hello.payload)
        awaitState(TunnelSession.State.READY)
    }

    fun disconnect() = robotSide.close()
}

/** 스트림의 앱 쪽 소켓과 시험이 쥔 반대쪽 */
class SocketPair {
    val app: Socket
    val browser: Socket

    init {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
            browser = Socket(ss.inetAddress, ss.localPort)
            app = ss.accept()
        }
        browser.soTimeout = 3_000
    }
}
