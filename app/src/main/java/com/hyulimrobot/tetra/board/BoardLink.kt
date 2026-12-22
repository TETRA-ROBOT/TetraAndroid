package com.hyulimrobot.tetra.board

import android.hardware.usb.UsbDeviceConnection
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hyulimrobot.tetra.board.BoardProtocol.ReplyKind
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * USB 시리얼 변환기로 연결한 보드 하나와 주고받는다.
 * 보드는 묻고 답하는 방식이라 한 번에 한 명령만 보낸다 (tetra_serial 의 send_packet 처럼 보내기 전에 받은 것을 비운다).
 * 모든 함수는 화면 스레드가 아닌 곳에서 부른다.
 */
class BoardLink(
    private val port: UsbSerialPort,
    private val connection: UsbDeviceConnection,
) {
    /** 한 번 주고받은 결과 */
    data class Exchange(
        val sent: ByteArray,
        /** 받은 바이트 전체 (잡음·뒤에 온 틀 포함) */
        val received: ByteArray,
        val frame: BoardProtocol.Frame?,
        /** 같은 응답 뒤에 이어 온 틀 (전원보드 VR 의 옵션보드 판 등) */
        val extraFrames: List<BoardProtocol.Frame>,
        val elapsedMs: Long,
        val kind: ReplyKind,
    ) {
        val timedOut get() = kind != ReplyKind.NONE && kind != ReplyKind.RAW && frame == null
    }

    private val readBuf = ByteArray(READ_CHUNK)

    @Throws(IOException::class)
    fun open() {
        port.open(connection)
        port.setParameters(BoardProtocol.BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        // RS-232 변환기 일부는 DTR/RTS 가 있어야 송신기가 켜진다. 보드는 흐름 제어를 쓰지 않으므로 켜 두어도 무해하다
        runCatching { port.dtr = true }
        runCatching { port.rts = true }
    }

    fun close() {
        runCatching { port.close() }
    }

    @Synchronized
    @Throws(IOException::class)
    fun exchange(tx: ByteArray, kind: ReplyKind, timeoutMs: Int = BoardProtocol.DEFAULT_TIMEOUT_MS): Exchange {
        drain()
        val started = System.nanoTime()
        port.write(tx, WRITE_TIMEOUT_MS)
        if (kind == ReplyKind.NONE) return Exchange(tx, ByteArray(0), null, emptyList(), elapsed(started), kind)

        val acc = ByteArrayOutputStream()
        val deadline = started + timeoutMs * 1_000_000L
        var lastByteAt = System.nanoTime()
        var frame: BoardProtocol.Extracted? = null
        while (System.nanoTime() < deadline) {
            val n = port.read(readBuf, READ_POLL_MS)
            if (n > 0) {
                acc.write(readBuf, 0, n)
                lastByteAt = System.nanoTime()
                if (kind != ReplyKind.RAW) {
                    val bytes = acc.toByteArray()
                    frame = BoardProtocol.extract(bytes, bytes.size, kind)
                    if (frame != null) break
                }
            } else if (kind == ReplyKind.RAW && acc.size() > 0 && System.nanoTime() - lastByteAt > RAW_IDLE_MS * 1_000_000L) {
                break
            }
        }

        val extras = ArrayList<BoardProtocol.Frame>()
        if (frame != null) {
            // 뒤에 바로 이어 오는 바이트(VR 두 번째 틀, 늦게 온 잡음)를 잠깐 더 받아 둔다
            val tailUntil = System.nanoTime() + TAIL_MS * 1_000_000L
            while (System.nanoTime() < tailUntil) {
                val n = port.read(readBuf, READ_POLL_MS)
                if (n > 0) acc.write(readBuf, 0, n) else if (kind != ReplyKind.VERSION) break
            }
            val all = acc.toByteArray()
            var offset = frame.consumed
            while (offset < all.size) {
                val rest = all.copyOfRange(offset, all.size)
                val next = BoardProtocol.extract(rest, rest.size, kind) ?: break
                extras += next.frame
                offset += next.consumed
            }
        }
        return Exchange(tx, acc.toByteArray(), frame?.frame, extras, elapsed(started), kind)
    }

    /** 보내기 전에 남아 있던 바이트를 버린다 */
    private fun drain() {
        runCatching { port.purgeHwBuffers(false, true) }
        repeat(DRAIN_MAX_READS) {
            if (port.read(readBuf, DRAIN_POLL_MS) <= 0) return
        }
    }

    private fun elapsed(startedNanos: Long) = (System.nanoTime() - startedNanos) / 1_000_000L

    companion object {
        private const val READ_CHUNK = 4096
        private const val WRITE_TIMEOUT_MS = 500
        private const val READ_POLL_MS = 20
        private const val RAW_IDLE_MS = 30L
        private const val TAIL_MS = 80L
        private const val DRAIN_POLL_MS = 5
        private const val DRAIN_MAX_READS = 20
    }
}
