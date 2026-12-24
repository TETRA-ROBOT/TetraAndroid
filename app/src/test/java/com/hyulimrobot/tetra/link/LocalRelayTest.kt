package com.hyulimrobot.tetra.link

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class LocalRelayTest {
    private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")
    private val busy = ServerSocket(0, 1, loopback)
    private val relay = LocalRelay(busy.localPort..(busy.localPort + 9))
    private val robot = FakeRobot()

    @After
    fun tearDown() {
        relay.stop()
        busy.close()
        robot.session.close()
    }

    /** 요청을 받으면 정해 둔 답을 보내고 FIN 하는 로봇 웹 */
    private fun serve(response: String?) = thread(isDaemon = true) {
        while (true) {
            val f = runCatching { robot.next(timeoutMs = 10_000L) }.getOrNull() ?: return@thread
            if (f.type == TunnelProtocol.OPEN && response == null) robot.send(TunnelProtocol.RESET, f.stream)
            if (f.type == TunnelProtocol.DATA && response != null) {
                robot.send(TunnelProtocol.DATA, f.stream, response.toByteArray())
                robot.send(TunnelProtocol.FIN, f.stream)
            }
        }
    }

    @Test
    fun `쓰이는 포트를 건너뛰고 127_0_0_1 에서 로봇으로 잇는다`() {
        val port = relay.start()
        assertTrue(port > busy.localPort)
        assertEquals(port, relay.start())
        robot.handshake()
        serve("HTTP/1.1 200 OK\r\n\r\nhello")

        // 로봇을 확인하기 전에는 들어온 연결을 끊는다
        val refused = Socket(loopback, port)
        refused.soTimeout = 3_000
        assertTrue(try { refused.getInputStream().read() < 0 } catch (_: IOException) { true })

        relay.gate = robot.session
        Socket(loopback, port).use {
            it.soTimeout = 3_000
            it.getOutputStream().write("GET / HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n".toByteArray())
            assertTrue(String(it.getInputStream().readAllBytes()).endsWith("hello"))
        }
    }

    @Test
    fun `info 를 읽어 로봇을 알아본다`() {
        robot.handshake()
        serve("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\"robot_ips\":[\"192.168.0.7\"],\"model\":\"M\"}")
        val body = InfoProbe.fetch(robot.session)!!
        assertEquals(setOf("192.168.0.7"), RobotIdentity.parse(body).ips)
    }

    @Test
    fun `웹 관제가 꺼져 있으면 info 는 null`() {
        robot.handshake()
        serve(null)
        assertNull(InfoProbe.fetch(robot.session))
    }

    @Test
    fun `확실할 때만 같은 로봇으로 본다`() {
        fun id(ips: String, model: String = "M") =
            RobotIdentity.parse("""{"robot_ips":[$ips],"robot_namespace":"","model":"$model"}""")
        assertTrue(id("\"192.168.0.7\",\"10.42.0.1\"").isSameRobot(id("\"192.168.0.7\"")))
        assertFalse(id("\"192.168.0.7\"").isSameRobot(id("\"192.168.0.8\"")))
        assertFalse(id("\"192.168.0.7\"").isSameRobot(id("\"192.168.0.7\"", model = "S")))
        // 로봇 AP 주소는 로봇마다 같다
        assertFalse(id("\"10.42.0.1\"").isSameRobot(id("\"10.42.0.1\"")))
        assertFalse(RobotIdentity.parse("<html>").isSameRobot(RobotIdentity.parse("<html>")))
        val a = id("\"192.168.0.7\"").copy(bluetoothAddress = "A")
        assertFalse(a.isSameRobot(a.copy(bluetoothAddress = "B")))
        assertTrue(a.isSameRobot(id("\"192.168.0.7\"")))
    }
}
