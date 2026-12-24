package com.hyulimrobot.tetra.link

/**
 * 로봇과 주고받는 프레임 규격 (판 1). USB·블루투스가 같다. 정수는 모두 빅 엔디언.
 * 머리 12 바이트: "TU" · 종류(1) · 0 · 스트림 번호(4) · 본문 길이(4)
 */
object TunnelProtocol {
    const val VERSION = 1
    const val HEADER_SIZE = 12
    const val MAX_PAYLOAD = 16_000
    const val INITIAL_WINDOW = 262_144
    const val MAX_STREAMS = 128
    const val SESSION_SIZE = 8

    const val HELLO = 1
    const val HELLO_ACK = 2
    const val OPEN = 3
    const val DATA = 4
    const val WINDOW = 5
    const val FIN = 6
    const val RESET = 7
    const val PING = 8
    const val PONG = 9
    const val PAD = 10
    const val BYE = 11

    const val MARK_0: Byte = 0x54
    const val MARK_1: Byte = 0x55
    val MAGIC: ByteArray = "TETRAUSB".toByteArray(Charsets.US_ASCII)
    /** HELLO·HELLO_ACK 본문: 표식(8) + 판(1) + 세션(8) */
    const val HELLO_PAYLOAD_SIZE = 17

    fun frame(type: Int, stream: Int = 0, payload: ByteArray = EMPTY): ByteArray {
        require(payload.size <= MAX_PAYLOAD) { "payload ${payload.size}" }
        val out = ByteArray(HEADER_SIZE + payload.size)
        out[0] = MARK_0
        out[1] = MARK_1
        out[2] = type.toByte()
        putInt(out, 4, stream)
        putInt(out, 8, payload.size)
        payload.copyInto(out, HEADER_SIZE)
        return out
    }

    fun helloPayload(session: ByteArray, version: Int = VERSION): ByteArray {
        require(session.size == SESSION_SIZE)
        return MAGIC + byteArrayOf(version.toByte()) + session
    }

    fun intPayload(value: Int): ByteArray = ByteArray(4).also { putInt(it, 0, value) }

    /** 종류마다 정해진 본문 길이와 맞는지. 맞지 않으면 프레임 경계를 잃은 것이다 */
    fun isValidLength(type: Int, length: Int): Boolean = when (type) {
        HELLO, HELLO_ACK -> length == HELLO_PAYLOAD_SIZE
        DATA -> length in 1..MAX_PAYLOAD
        WINDOW -> length == 4
        PING, PONG -> length == 8
        OPEN, FIN, RESET, PAD, BYE -> length == 0
        else -> false
    }

    fun putInt(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }

    fun getInt(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xff) shl 24) or ((b[at + 1].toInt() and 0xff) shl 16) or
            ((b[at + 2].toInt() and 0xff) shl 8) or (b[at + 3].toInt() and 0xff)

    fun putLong(b: ByteArray, at: Int, v: Long) {
        putInt(b, at, (v ushr 32).toInt())
        putInt(b, at + 4, v.toInt())
    }

    fun getLong(b: ByteArray, at: Int): Long =
        (getInt(b, at).toLong() shl 32) or (getInt(b, at + 4).toLong() and 0xffffffffL)

    val EMPTY = ByteArray(0)
}
