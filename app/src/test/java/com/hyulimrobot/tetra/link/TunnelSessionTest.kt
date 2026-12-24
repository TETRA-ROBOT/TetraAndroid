package com.hyulimrobot.tetra.link

import com.hyulimrobot.tetra.link.TunnelSession.State
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class TunnelSessionTest {
    private val robots = ArrayList<FakeRobot>()
    /** 놓아 두면 GC 가 소켓을 닫아 FIN 이 나간다 */
    private val pairs = ArrayList<SocketPair>()

    private fun robot(usb: Boolean = false, pong: Boolean = true, timing: TunnelSession.Timing = TunnelSession.Timing()) =
        FakeRobot(usb, pong, timing).also { robots += it }

    @After
    fun tearDown() = robots.forEach { it.session.close() }

    private fun FakeRobot.openStream(): Pair<SocketPair, Int> {
        val pair = SocketPair().also { pairs += it }
        assertTrue("state=${session.state} streams=${session.openStreams} seen=$states", session.open(SocketEndpoint(pair.app)))
        return pair to next(TunnelProtocol.OPEN).stream
    }

    private fun assertCut(pair: SocketPair) {
        val ended = try { pair.browser.getInputStream().read() < 0 } catch (_: IOException) { true }
        assertTrue(ended)
    }

    @Test
    fun `답이 없으면 1 초마다 새 세션으로 HELLO 를 다시 보낸다`() {
        val r = robot(timing = TunnelSession.Timing(helloRetryMs = 150, tickMs = 10))
        r.session.start()
        val first = r.next(TunnelProtocol.HELLO).payload
        val second = r.next(TunnelProtocol.HELLO).payload
        assertFalse(first.contentEquals(second))
        r.send(TunnelProtocol.HELLO_ACK, 0, first)
        Thread.sleep(50)
        assertEquals(State.SYNCING, r.session.state)
        assertFalse(r.session.open(SocketEndpoint(SocketPair().app)))
    }

    @Test
    fun `판 번호가 다르면 스트림을 열지 않는다`() {
        val r = robot()
        r.session.start()
        val hello = r.next(TunnelProtocol.HELLO).payload
        r.send(TunnelProtocol.HELLO_ACK, 0, hello.copyOf().also { it[8] = 2 })
        r.awaitState(State.VERSION_MISMATCH)
        assertEquals(2, r.session.remoteVersion)
        assertFalse(r.session.open(SocketEndpoint(SocketPair().app)))
    }

    @Test
    fun `바이트를 양쪽으로 옮기고 FIN 은 DATA 뒤에 나간다`() {
        val r = robot(usb = true)
        r.handshake()
        val (pair, id) = r.openStream()
        assertEquals(1, id)
        val body = ByteArray(50_000) { (it * 7).toByte() }
        pair.browser.getOutputStream().write(body)
        pair.browser.shutdownOutput()
        var received = ByteArray(0)
        while (true) {
            val f = r.next()
            if (f.type == TunnelProtocol.FIN) break
            assertEquals(TunnelProtocol.DATA, f.type)
            assertTrue(f.payload.size <= 16_000)
            received += f.payload
        }
        assertArrayEquals(body, received)

        // 반쪽 닫기: 앱이 FIN 을 보낸 뒤에도 로봇의 답은 계속 온다
        val reply = ByteArray(16_000) { it.toByte() }
        r.send(TunnelProtocol.DATA, id, reply)
        assertArrayEquals(reply, pair.browser.getInputStream().readNBytes(16_000))
        assertEquals(1, r.session.openStreams)
        r.send(TunnelProtocol.FIN, id)
        assertEquals(-1, pair.browser.getInputStream().read())
        waitUntil { r.session.openStreams == 0 }
    }

    @Test
    fun `로봇이 먼저 FIN 을 보내면 소켓 출력만 닫는다`() {
        val r = robot()
        r.handshake()
        val (pair, id) = r.openStream()
        r.send(TunnelProtocol.FIN, id)
        assertEquals(-1, pair.browser.getInputStream().read())
        pair.browser.getOutputStream().write("still".toByteArray())
        assertEquals("still", String(r.next(TunnelProtocol.DATA).payload))
        pair.browser.shutdownOutput()
        r.next(TunnelProtocol.FIN)
        waitUntil { r.session.openStreams == 0 }
    }

    @Test
    fun `창이 0 이면 멈추고 WINDOW 를 받으면 이어 보낸다`() {
        val r = robot()
        r.handshake()
        val (pair, id) = r.openStream()
        val total = 300_000
        Thread { runCatching { pair.browser.getOutputStream().write(ByteArray(total)) } }.apply { isDaemon = true }.start()
        var n = 0
        while (n < TunnelProtocol.INITIAL_WINDOW) {
            val f = r.next(TunnelProtocol.DATA)
            assertTrue(f.payload.size <= 4_000)
            n += f.payload.size
        }
        assertEquals(TunnelProtocol.INITIAL_WINDOW, n)
        assertNull(r.frames.poll(300, TimeUnit.MILLISECONDS))
        r.send(TunnelProtocol.WINDOW, id, TunnelProtocol.intPayload(1_000))
        assertEquals(1_000, r.next(TunnelProtocol.DATA).payload.size)
        assertNull(r.frames.poll(200, TimeUnit.MILLISECONDS))
        r.send(TunnelProtocol.WINDOW, id, TunnelProtocol.intPayload(100_000))
        while (n < total - 1_000) n += r.next(TunnelProtocol.DATA).payload.size
        assertEquals(total - 1_000, n)
    }

    @Test
    fun `소켓에 쓴 만큼 WINDOW 로 돌려준다`() {
        val r = robot()
        r.handshake()
        val (pair, id) = r.openStream()
        repeat(10) { r.send(TunnelProtocol.DATA, id, ByteArray(16_000)) }
        assertEquals(160_000, pair.browser.getInputStream().readNBytes(160_000).size)
        val granted = List(2) { TunnelProtocol.getInt(r.next(TunnelProtocol.WINDOW).payload, 0) }.sum()
        assertTrue("$granted", granted in 131_072..160_000)
    }

    @Test
    fun `창을 넘겨 보내면 RESET 한다`() {
        val r = robot()
        r.handshake()
        val (_, id) = r.openStream()
        // 소켓을 읽지 않는 채로 창보다 훨씬 많이 보낸다 (소켓 버퍼로 빠지는 만큼은 WINDOW 로 돌아온다)
        Thread { runCatching { repeat(2_000) { r.send(TunnelProtocol.DATA, id, ByteArray(16_000)) } } }.apply { isDaemon = true }.start()
        while (r.next().type != TunnelProtocol.RESET) Unit
        waitUntil { r.session.openStreams == 0 }
    }

    @Test
    fun `한 스트림이 막혀도 다른 스트림이 흐른다`() {
        val r = robot()
        r.handshake()
        val (_, slow) = r.openStream()
        val (fast, fastId) = r.openStream()
        // slow 의 브라우저는 읽지 않는다: 창만큼 보내 소켓과 큐를 채운다
        repeat(16) { r.send(TunnelProtocol.DATA, slow, ByteArray(16_000)) }
        r.send(TunnelProtocol.DATA, fastId, "stop".toByteArray())
        assertEquals("stop", String(fast.browser.getInputStream().readNBytes(4)))
        fast.browser.getOutputStream().write("ok".toByteArray())
        while (true) {
            val f = r.next()
            if (f.type == TunnelProtocol.WINDOW) continue
            assertEquals(fastId, f.stream)
            assertEquals("ok", String(f.payload))
            break
        }
    }

    @Test
    fun `큰 올리기 중에도 다른 스트림이 돌아가며 나간다`() {
        val r = robot()
        r.handshake()
        val (big, bigId) = r.openStream()
        Thread { runCatching { big.browser.getOutputStream().write(ByteArray(250_000)) } }.apply { isDaemon = true }.start()
        r.next(TunnelProtocol.DATA)
        val (small, smallId) = r.let {
            val p = SocketPair()
            assertTrue(it.session.open(SocketEndpoint(p.app)))
            var f = it.next()
            while (f.type != TunnelProtocol.OPEN) f = it.next()
            p to f.stream
        }
        small.browser.getOutputStream().write("e-stop".toByteArray())
        var f = r.next()
        while (f.stream == bigId) f = r.next()
        assertEquals(smallId, f.stream)
        assertEquals("e-stop", String(f.payload))
    }

    @Test
    fun `USB 전송 길이가 512 의 배수면 PAD 를 붙이고 16384 를 넘지 않는다`() {
        val r = robot(usb = true)
        r.handshake()
        val (pair, _) = r.openStream()
        waitUntil { r.transferSizes.isNotEmpty() }
        pair.browser.getOutputStream().write(ByteArray(500))
        assertEquals(500, r.next(TunnelProtocol.DATA).payload.size)
        waitUntil { r.padSeen.size == 1 }
        assertTrue(524 in r.transferSizes)
        pair.browser.getOutputStream().write(ByteArray(200_000))
        var n = 0
        while (n < 200_000) n += r.next(TunnelProtocol.DATA).payload.size
        r.transferSizes.forEach {
            assertTrue(it <= 16_384)
            assertNotEquals(0, it % 512)
        }
    }

    @Test
    fun `RESET 을 받으면 소켓을 끊고 소켓 오류는 RESET 으로 알린다`() {
        val r = robot()
        r.handshake()
        val (a, idA) = r.openStream()
        r.send(TunnelProtocol.RESET, idA)
        assertCut(a)
        val (b, idB) = r.openStream()
        assertEquals(2, idB)
        SocketEndpoint.abort(b.browser)
        assertEquals(idB, r.next(TunnelProtocol.RESET).stream)
        // 방금 닫힌 스트림의 늦은 프레임은 버린다
        r.send(TunnelProtocol.DATA, idB, ByteArray(10))
        r.send(TunnelProtocol.WINDOW, idB, TunnelProtocol.intPayload(10))
        val (c, idC) = r.openStream()
        r.send(TunnelProtocol.DATA, idC, "x".toByteArray())
        assertEquals('x'.code, c.browser.getInputStream().read())
    }

    @Test
    fun `동시에 128 개까지만 연다`() {
        val r = robot()
        r.handshake()
        repeat(128) { r.openStream() }
        assertFalse(r.session.open(SocketEndpoint(SocketPair().app)))
    }

    @Test
    fun `PONG 이 없으면 3 초 안에 끊김을 알리고 소켓을 모두 닫는다`() {
        val r = robot()
        r.handshake()
        val (pair, id) = r.openStream()
        Thread.sleep(100)
        r.pong = false
        val cutAt = System.nanoTime()
        r.awaitState(State.STALLED)
        val tookMs = (System.nanoTime() - cutAt) / 1_000_000
        assertTrue("$tookMs", tookMs < 3_000)
        assertCut(pair)
        assertEquals(id, r.next(TunnelProtocol.RESET).stream)
        assertFalse(r.session.open(SocketEndpoint(SocketPair().app)))
        r.pong = true
        r.awaitState(State.READY)
        assertEquals(id + 1, r.openStream().second)
    }

    @Test
    fun `오래 아무것도 못 받으면 HELLO 부터 다시 한다`() {
        val r = robot(timing = TunnelSession.Timing(pingMs = 50, stallMs = 150, silenceMs = 400, tickMs = 10))
        r.handshake()
        r.pong = false
        r.next(TunnelProtocol.HELLO)
        assertEquals(State.SYNCING, r.session.state)
    }

    @Test
    fun `머리가 틀리면 스트림을 닫고 다시 맞춘 뒤 1 번부터 연다`() {
        val r = robot()
        r.handshake()
        val (pair, _) = r.openStream()
        r.raw(ByteArray(12) { 0x11 })
        assertCut(pair)
        val hello = r.next(TunnelProtocol.HELLO)
        // 다시 맞추기 전까지 온 조각은 버린다
        r.raw(ByteArray(37) { 0x54 })
        r.send(TunnelProtocol.HELLO_ACK, 0, hello.payload)
        r.awaitState(State.READY)
        assertEquals(1, r.openStream().second)
    }

    @Test
    fun `줄이 끊기면 소켓을 닫고 끝난다`() {
        val r = robot()
        r.handshake()
        val (pair, _) = r.openStream()
        r.disconnect()
        r.awaitState(State.CLOSED)
        assertCut(pair)
    }

    @Test
    fun `끝낼 때 BYE 를 보낸다`() {
        val r = robot()
        r.handshake()
        r.session.shutdown()
        r.next(TunnelProtocol.BYE)
        r.awaitState(State.CLOSED)
    }

    @Test
    fun `막힌 read 가 깨어나지 않아도 닫기는 바로 끝난다`() {
        val stuck = object : Transport {
            override val maxData = 4_000
            override val maxTransfer = 4_096
            override val padMultiple = 0
            override fun read(buffer: ByteArray): Int { Thread.sleep(60_000); return -1 }
            override fun write(buffer: ByteArray, length: Int) = Thread.sleep(60_000)
            override fun close() = Thread.sleep(60_000)
        }
        val s = TunnelSession(stuck) {}
        s.start()
        val at = System.nanoTime()
        s.close()
        assertEquals(State.CLOSED, s.state)
        assertTrue((System.nanoTime() - at) / 1_000_000 < 1_000)
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + 3_000_000_000
        while (!condition()) {
            if (System.nanoTime() > end) throw AssertionError("timeout")
            Thread.sleep(5)
        }
    }
}
