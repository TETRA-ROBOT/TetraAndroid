package com.hyulimrobot.tetra.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameParserTest {
    private class Got(val type: Int, val stream: Int, val payload: ByteArray)

    private val acks = ArrayList<Int>()
    private val got = ArrayList<Got>()
    private val parser = FrameParser(object : FrameParser.Sink {
        override fun onHelloAck(version: Int) { acks += version }
        override fun onFrame(type: Int, stream: Int, payload: ByteArray) { got += Got(type, stream, payload) }
    })
    private val session = ByteArray(8) { (it + 1).toByte() }

    private fun ack(s: ByteArray = session, version: Int = 1) =
        TunnelProtocol.frame(TunnelProtocol.HELLO_ACK, 0, TunnelProtocol.helloPayload(s, version))

    @Test
    fun `머리는 규격의 바이트 배치와 같다`() {
        assertArrayEquals(
            byteArrayOf(0x54, 0x55, 5, 0, 0, 0, 1, 2, 0, 0, 0, 4, 0, 1, 0, 0),
            TunnelProtocol.frame(TunnelProtocol.WINDOW, 258, TunnelProtocol.intPayload(65_536)),
        )
        assertEquals("TETRAUSB", String(TunnelProtocol.helloPayload(session), 0, 8))
        assertEquals(17, TunnelProtocol.helloPayload(session).size)
    }

    @Test
    fun `한 바이트씩 들어와도 읽는다`() {
        parser.expectHello(session)
        val bytes = ack() + TunnelProtocol.frame(TunnelProtocol.DATA, 7, "hello".toByteArray()) +
            TunnelProtocol.frame(TunnelProtocol.FIN, 7)
        for (b in bytes) assertTrue(parser.feed(byteArrayOf(b)))
        assertEquals(listOf(1), acks)
        assertEquals(listOf(TunnelProtocol.DATA, TunnelProtocol.FIN), got.map { it.type })
        assertEquals("hello", String(got[0].payload))
        assertEquals(7, got[0].stream)
    }

    @Test
    fun `HELLO_ACK 앞의 쓰레기와 지난 실행의 조각을 버린다`() {
        parser.expectHello(session)
        val stale = TunnelProtocol.frame(TunnelProtocol.DATA, 3, ByteArray(100) { 0x54 }).copyOfRange(40, 112)
        // 표식의 일부가 바로 앞에 붙어 있어도 놓치지 않는다
        assertTrue(parser.feed(stale + byteArrayOf(0x54, 0x55, 0x02, 0x54) + ack() + TunnelProtocol.frame(TunnelProtocol.PAD)))
        assertEquals(listOf(1), acks)
        assertEquals(listOf(TunnelProtocol.PAD), got.map { it.type })
    }

    @Test
    fun `다른 세션의 HELLO_ACK 는 무시한다`() {
        parser.expectHello(session)
        assertTrue(parser.feed(ack(ByteArray(8) { 9 })))
        assertTrue(acks.isEmpty())
        assertTrue(parser.feed(ack(version = 2)))
        assertEquals(listOf(2), acks)
    }

    @Test
    fun `16000 바이트 DATA 를 나누어 받아도 그대로다`() {
        val body = ByteArray(16_000) { (it * 31).toByte() }
        val bytes = TunnelProtocol.frame(TunnelProtocol.DATA, 1, body)
        assertTrue(parser.feed(bytes.copyOfRange(0, 9_000)))
        assertTrue(parser.feed(bytes.copyOfRange(9_000, bytes.size)))
        assertArrayEquals(body, got.single().payload)
    }

    @Test
    fun `표식 종류 길이가 틀리면 경계를 잃은 것이다`() {
        val good = TunnelProtocol.frame(TunnelProtocol.DATA, 1, ByteArray(4))
        assertFalse(parser.feed(good.copyOf().also { it[0] = 0 }))
        assertFalse(parser.feed(good.copyOf().also { it[2] = 12 }))
        assertFalse(parser.feed(good.copyOf().also { TunnelProtocol.putInt(it, 8, 16_001) }))
        assertFalse(parser.feed(good.copyOf().also { TunnelProtocol.putInt(it, 8, -1) }))
        assertTrue(got.isEmpty())
        // 다시 맞추면 이어서 읽는다
        parser.expectHello(session)
        assertTrue(parser.feed(good + ack() + good))
        assertEquals(1, got.size)
    }
}
