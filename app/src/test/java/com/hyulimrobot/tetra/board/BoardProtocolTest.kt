package com.hyulimrobot.tetra.board

import com.hyulimrobot.tetra.board.BoardProtocol.ReplyKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 응답 바이트는 tetra_integration 의 tools/board_sim/fake_*_board.py 가 만드는 모양을 그대로 따랐다 */
class BoardProtocolTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun hex(s: String) = BoardProtocol.parseInput(s, hex = true)!!

    /** 시뮬레이터의 _send: STX + body + ETX + lrc(body + ETX) */
    private fun asciiReply(body: ByteArray): ByteArray {
        val f = ByteArray(body.size + 3)
        f[0] = 0x02
        body.copyInto(f, 1)
        f[body.size + 1] = 0x03
        f[body.size + 2] = BoardProtocol.lrc(f, 1, body.size + 2).toByte()
        return f
    }

    private fun lengthReply(words: IntArray): ByteArray {
        val data = ByteArray(words.size * 2)
        words.forEachIndexed { i, w -> data[i * 2] = (w shr 8).toByte(); data[i * 2 + 1] = w.toByte() }
        val f = ByteArray(data.size + 5)
        f[0] = 0x02
        f[1] = (data.size shr 8).toByte()
        f[2] = data.size.toByte()
        data.copyInto(f, 3)
        f[data.size + 3] = 0x03
        f[data.size + 4] = BoardProtocol.lrc(data, 0, data.size).toByte()
        return f
    }

    private fun extract(buf: ByteArray, kind: ReplyKind) = BoardProtocol.extract(buf, buf.size, kind)

    @Test
    fun framesKnownCommands() {
        assertArrayEquals(hex("02 56 52 03 07"), BoardProtocol.frame("VR"))
        assertArrayEquals(hex("02 50 51 03 02"), BoardProtocol.frame("PQ"))
        assertArrayEquals(hex("02 41 41 03 03"), BoardProtocol.frame("AA"))
        assertArrayEquals(hex("02 41 43 31 03 30"), BoardProtocol.frame("AC1"))
    }

    @Test
    fun velocityCommandIsSignMagnitudeBigEndian() {
        val f = BoardProtocol.velocityCommand(300, -300)
        assertEquals(9, f.size)
        assertArrayEquals(bytes(0x02, 'B'.code, 'V'.code, 0x01, 0x2C, 0x81, 0x2C, 0x03), f.copyOfRange(0, 8))
        assertEquals(BoardProtocol.lrc(f, 1, 8), f[8].toInt() and 0xFF)
        // 크기는 0x7FFF 에서 자른다
        val big = BoardProtocol.velocityCommand(100000, 0)
        assertEquals(0x7F, big[3].toInt() and 0xFF)
        assertEquals(0xFF, big[4].toInt() and 0xFF)
    }

    @Test
    fun ackAndFailFrames() {
        val ack = extract(hex("02 30 03 33"), ReplyKind.ASCII)!!
        assertTrue(ack.frame.isOk)
        assertEquals(4, ack.consumed)
        val fail = extract(hex("02 32 03 31"), ReplyKind.VELOCITY)!!
        assertFalse(fail.frame.isOk)
        assertEquals(BoardProtocol.FLAG_FAIL, fail.frame.flag)
    }

    @Test
    fun skipsNoiseAndWaitsForCompleteFrame() {
        val reply = asciiReply("0".toByteArray() + "50".toByteArray())
        val noisy = "AAAA".toByteArray() + reply
        val got = extract(noisy, ReplyKind.ASCII)!!
        assertArrayEquals(reply, got.frame.bytes)
        assertEquals("50", String(got.frame.data))
        assertNull(extract(noisy.copyOf(noisy.size - 1), ReplyKind.ASCII))
    }

    @Test
    fun asciiFrameToleratesEtxInsideData() {
        // AA 응답은 바이트 값(오류 0x00, 범퍼, emg)이 그대로 들어간다. 0x03 이 내용에 있어도 LRC 로 끝을 찾는다
        val body = bytes(0x30, '0'.code, '0'.code, '0'.code, '0'.code, 0x00, 0x03, 0x01)
        val reply = asciiReply(body)
        val got = extract(reply, ReplyKind.ASCII)!!
        assertEquals(reply.size, got.consumed)
        val alarm = BoardDecoder.alarm(got.frame)!!
        assertEquals('0', alarm.leftError)
        assertEquals(0x03, alarm.bumper)
        assertTrue(alarm.emg)
        assertEquals("앞 범퍼, 서보 스위치 꺼짐", BoardDecoder.bumperText(alarm.bumper))
    }

    @Test
    fun decodesVelocityReply20() {
        // FLAG, X=-1234 mm, Y=5678 mm, θ=900, 좌 -250, 우 250, bumper 0, emg 1
        val body = bytes(
            0x30,
            0x80, 0x00, 0x04, 0xD2,
            0x00, 0x00, 0x16, 0x2E,
            0x03, 0x84,
            0x80, 0xFA, 0x00, 0xFA,
            0x00, 0x01,
        )
        val got = extract(asciiReply(body), ReplyKind.VELOCITY)!!
        assertEquals(20, got.consumed)
        val v = BoardDecoder.velocity(got.frame)
        assertTrue(v.ok)
        assertEquals(-1234L, v.xMm)
        assertEquals(5678L, v.yMm)
        assertEquals(900, v.thetaDeci)
        assertEquals(-250, v.leftMmPerSec)
        assertEquals(250, v.rightMmPerSec)
        assertEquals(1, v.emg)
    }

    @Test
    fun decodesLegacyVelocityReply16() {
        val body = bytes(0x30, 0, 0, 0, 10, 0, 0, 0, 20, 0x0E, 0x10, 0, 0)
        val got = extract(asciiReply(body), ReplyKind.VELOCITY)!!
        assertEquals(16, got.consumed)
        val v = BoardDecoder.velocity(got.frame)
        assertEquals(10L, v.xMm)
        assertEquals(3600, v.thetaDeci)
        assertNull(v.leftMmPerSec)
    }

    @Test
    fun decodesOdometryAc1() {
        val body = byteArrayOf(0x30) + "%10d%10d%10d".format(1500, -20, 1800).toByteArray()
        val got = extract(asciiReply(body), ReplyKind.ASCII)!!
        assertEquals(listOf(1500L, -20L, 1800L), BoardDecoder.tenDigitFields(got.frame))
    }

    @Test
    fun decodesPowerStatusPq() {
        val reply = lengthReply(intArrayOf(85, 252, 15, 1, 0b101, 0b10, 400, 500, 500, 120))
        val got = extract(reply, ReplyKind.LENGTH)!!
        assertEquals(reply.size, got.consumed)
        val s = BoardDecoder.powerStatus(got.frame)!!
        assertEquals(85, s.batteryPercent)
        assertEquals(25.2, s.voltage, 1e-9)
        assertEquals(1.5, s.current, 1e-9)
        assertEquals(1, s.dockingStatus)
        assertEquals(0b101, s.inputs)
        assertArrayEquals(intArrayOf(120, 400, 500, 500), s.sonarMm)
    }

    @Test
    fun lengthFrameRejectsBadLrc() {
        val reply = lengthReply(intArrayOf(1, 2))
        reply[reply.size - 1] = (reply[reply.size - 1].toInt() xor 0xFF).toByte()
        assertNull(extract(reply, ReplyKind.LENGTH))
    }

    @Test
    fun decodesVersion() {
        val got = extract(asciiReply("12605130".toByteArray()), ReplyKind.VERSION)!!
        val v = BoardDecoder.version(got.frame)!!
        assertTrue(v.isDriveBoard)
        assertEquals("2026-05-13", v.date)
        val power = BoardDecoder.version(extract(asciiReply("42609190".toByteArray()), ReplyKind.VERSION)!!.frame)!!
        assertFalse(power.isDriveBoard)
    }

    @Test
    fun replyKindsFollowDrivers() {
        assertEquals(ReplyKind.VELOCITY, BoardProtocol.replyKindOf(BoardProtocol.Board.DRIVE, "BV"))
        assertEquals(ReplyKind.ASCII, BoardProtocol.replyKindOf(BoardProtocol.Board.DRIVE, "AC1"))
        assertEquals(ReplyKind.LENGTH, BoardProtocol.replyKindOf(BoardProtocol.Board.POWER, "PQ"))
        assertEquals(ReplyKind.ASCII, BoardProtocol.replyKindOf(BoardProtocol.Board.POWER, "PC1"))
        assertEquals(ReplyKind.VERSION, BoardProtocol.replyKindOf(BoardProtocol.Board.POWER, "VR"))
    }

    @Test
    fun parsesUserInput() {
        assertArrayEquals(BoardProtocol.frame("BE100;-100"), BoardProtocol.parseInput("BE100;-100", hex = false))
        assertArrayEquals(BoardProtocol.frame(bytes('P'.code, 'O'.code, 0x31)), BoardProtocol.parseInput("PO\\x31", hex = false))
        assertArrayEquals(bytes(0x02, 0x56, 0x52, 0x03, 0x07), BoardProtocol.parseInput("0x02,56 52:03-07", hex = true))
        assertNull(BoardProtocol.parseInput("0x2", hex = true))
        assertNull(BoardProtocol.parseInput("PO\\x3", hex = false))
        assertNull(BoardProtocol.parseInput("PO\\x-1", hex = false))
        assertNull(BoardProtocol.parseInput("", hex = false))
        assertNotNull(BoardProtocol.parseInput("VR", hex = false))
    }
}
