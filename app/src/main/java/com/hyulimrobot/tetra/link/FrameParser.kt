package com.hyulimrobot.tetra.link

import com.hyulimrobot.tetra.link.TunnelProtocol.HEADER_SIZE
import com.hyulimrobot.tetra.link.TunnelProtocol.HELLO_PAYLOAD_SIZE

/**
 * 받은 바이트를 프레임으로 나눈다. 읽은 양이 프레임 경계와 맞지 않아도 된다. 스레드 안전하지 않다 (부르는 쪽이 잠근다).
 * [expectHello] 뒤에는 그 세션이 든 HELLO_ACK 가 나올 때까지 받은 바이트를 모두 버린다.
 */
class FrameParser(private val sink: Sink) {
    interface Sink {
        fun onHelloAck(version: Int)
        fun onFrame(type: Int, stream: Int, payload: ByteArray)
    }

    private val header = ByteArray(HEADER_SIZE)
    private var headerFill = 0
    private var payload: ByteArray? = null
    private var payloadFill = 0

    /** 기다리는 HELLO_ACK 전체. 판 번호 자리([VERSION_AT])는 비교하지 않는다. null 이면 프레임을 읽는 중 */
    private var expected: ByteArray? = null
    private val window = ByteArray(ACK_SIZE)
    private var windowFill = 0

    fun expectHello(session: ByteArray) {
        expected = TunnelProtocol.frame(TunnelProtocol.HELLO_ACK, 0, TunnelProtocol.helloPayload(session))
        windowFill = 0
        headerFill = 0
        payload = null
    }

    /** @return 머리가 틀려 경계를 잃었으면 false. 그 뒤 바이트는 버리므로 [expectHello] 로 다시 맞춘다 */
    fun feed(data: ByteArray, length: Int = data.size): Boolean {
        var i = 0
        while (i < length) {
            if (expected != null) {
                if (pushSync(data[i++])) {
                    expected = null
                    sink.onHelloAck(window[VERSION_AT].toInt() and 0xff)
                }
                continue
            }
            val body = payload
            if (body == null) {
                val n = minOf(HEADER_SIZE - headerFill, length - i)
                data.copyInto(header, headerFill, i, i + n)
                headerFill += n
                i += n
                if (headerFill < HEADER_SIZE) break
                val size = TunnelProtocol.getInt(header, 8)
                if (header[0] != TunnelProtocol.MARK_0 || header[1] != TunnelProtocol.MARK_1 ||
                    !TunnelProtocol.isValidLength(header[2].toInt(), size)
                ) {
                    headerFill = 0
                    return false
                }
                if (size == 0) emit(TunnelProtocol.EMPTY) else {
                    payload = ByteArray(size)
                    payloadFill = 0
                }
            } else {
                val n = minOf(body.size - payloadFill, length - i)
                data.copyInto(body, payloadFill, i, i + n)
                payloadFill += n
                i += n
                if (payloadFill == body.size) emit(body)
            }
        }
        return true
    }

    private fun emit(body: ByteArray) {
        payload = null
        headerFill = 0
        sink.onFrame(header[2].toInt(), TunnelProtocol.getInt(header, 4), body)
    }

    /** 마지막 29 바이트를 밀어 가며 기다리는 HELLO_ACK 와 견준다 */
    private fun pushSync(b: Byte): Boolean {
        if (windowFill == ACK_SIZE) {
            window.copyInto(window, 0, 1, ACK_SIZE)
            window[ACK_SIZE - 1] = b
        } else {
            window[windowFill++] = b
        }
        val want = expected ?: return false
        if (windowFill < ACK_SIZE) return false
        return window.indices.all { it == VERSION_AT || window[it] == want[it] }
    }

    private companion object {
        const val ACK_SIZE = HEADER_SIZE + HELLO_PAYLOAD_SIZE
        const val VERSION_AT = HEADER_SIZE + 8
    }
}
