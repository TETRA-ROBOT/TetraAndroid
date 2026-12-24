package com.hyulimrobot.tetra.link

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/** 바이트를 읽고 쓰는 줄 하나 (USB 액세서리 또는 블루투스). 나머지 코드는 둘을 구별하지 않는다 */
interface Transport {
    /** DATA 한 프레임의 본문 상한 */
    val maxData: Int
    /** 한 번의 [write] 에 담는 바이트 상한 (PAD 포함) */
    val maxTransfer: Int
    /** 전송 길이가 이 값의 배수면 PAD 를 붙인다. 0 이면 전송 경계가 없는 줄이다 */
    val padMultiple: Int

    /** @return 읽은 바이트 수. 끝났으면 음수 */
    @Throws(IOException::class)
    fun read(buffer: ByteArray): Int

    @Throws(IOException::class)
    fun write(buffer: ByteArray, length: Int)

    fun close()
}

class StreamTransport(
    private val input: InputStream,
    private val output: OutputStream,
    override val maxData: Int,
    override val maxTransfer: Int,
    override val padMultiple: Int,
    private val onClose: () -> Unit,
) : Transport {
    override fun read(buffer: ByteArray): Int = input.read(buffer)

    override fun write(buffer: ByteArray, length: Int) {
        output.write(buffer, 0, length)
        output.flush()
    }

    override fun close() {
        runCatching { onClose() }
        runCatching { input.close() }
        runCatching { output.close() }
    }

    companion object {
        fun usb(input: InputStream, output: OutputStream, onClose: () -> Unit) =
            StreamTransport(input, output, TunnelProtocol.MAX_PAYLOAD, 16_384, 512, onClose)

        /** 블루투스는 느리므로 한 번에 조금만 보낸다 (비상정지 요청이 앞선 DATA 를 오래 기다리지 않게) */
        fun bluetooth(input: InputStream, output: OutputStream, onClose: () -> Unit) =
            StreamTransport(input, output, 4_000, 4_096, 0, onClose)
    }
}

/** 스트림 하나의 앱 쪽 끝. 보통은 웹뷰가 연 TCP 소켓이다 */
interface Endpoint {
    val input: InputStream
    val output: OutputStream
    /** 상대가 더 보내지 않는다 (FIN) */
    fun shutdownOutput()
    fun close()
    /** 바로 끊는다 (RESET) */
    fun abort()
}

class SocketEndpoint(private val socket: Socket) : Endpoint {
    override val input: InputStream = socket.getInputStream()
    override val output: OutputStream = socket.getOutputStream()

    override fun shutdownOutput() = socket.shutdownOutput()

    override fun close() {
        runCatching { socket.close() }
    }

    override fun abort() {
        abort(socket)
    }

    companion object {
        /** 보내던 것을 버리고 RST 로 끊는다 */
        fun abort(socket: Socket) {
            runCatching { socket.setSoLinger(true, 0) }
            runCatching { socket.close() }
        }
    }
}
