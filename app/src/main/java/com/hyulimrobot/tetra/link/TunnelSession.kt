package com.hyulimrobot.tetra.link

import com.hyulimrobot.tetra.link.TunnelProtocol.HEADER_SIZE
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * 줄 하나([Transport]) 위에서 로봇과 맞추고(HELLO) 스트림 여러 개를 나른다. 안드로이드 API 를 쓰지 않는다.
 *
 * 스레드: 줄 읽기·줄 쓰기·시계가 하나씩, 스트림마다 소켓 읽기·쓰기가 하나씩.
 * 줄을 읽는 스레드는 소켓을 기다리지 않는다 (느린 영상 하나가 비상정지 요청과 WINDOW 까지 막지 않게).
 * 닫을 때 어떤 스레드도 기다리지 않는다 (막힌 read 가 close 로 깨어나지 않는 기기가 있다).
 */
class TunnelSession(
    private val transport: Transport,
    private val timing: Timing = Timing(),
    /** 상태가 바뀔 때마다 불린다 (아무 스레드). 값은 [state] 로 다시 읽는다 */
    private val onChanged: (TunnelSession) -> Unit,
) {
    enum class State {
        /** HELLO 를 보내고 답을 기다린다 */
        SYNCING,
        READY,
        /** PONG 이 끊겼다. 스트림은 모두 닫혔고 새로 열 수 없다 */
        STALLED,
        /** 로봇의 판 번호가 다르다 */
        VERSION_MISMATCH,
        CLOSED,
    }

    data class Timing(
        val helloRetryMs: Long = 1_000,
        val pingMs: Long = 2_000,
        /** 끊긴 것을 3 초 안에 화면에 알려야 하므로 마지막 PONG 부터 센다 (시계 간격만큼 여유를 둔다) */
        val stallMs: Long = 2_800,
        val silenceMs: Long = 10_000,
        val tickMs: Long = 100,
        val byeFlushMs: Long = 300,
    )

    @Volatile var state: State = State.SYNCING
        private set
    @Volatile var remoteVersion: Int = -1
        private set

    private val lock = ReentrantLock()
    private val hasOutput = lock.newCondition()

    // 아래는 모두 lock 안에서만 만진다
    private val parser = FrameParser(object : FrameParser.Sink {
        override fun onHelloAck(version: Int) = handleHelloAck(version)
        override fun onFrame(type: Int, stream: Int, payload: ByteArray) = handleFrame(type, stream, payload)
    })
    /** 먼저 나가는 프레임 (HELLO·OPEN·WINDOW·PING·RESET·BYE) */
    private val control = ArrayDeque<ByteArray>()
    /** 보낼 DATA·FIN 이 있는 스트림. 앞에서 꺼내고 뒤에 넣어 돌아가며 보낸다 */
    private val ring = ArrayDeque<Stream>()
    private val streams = HashMap<Int, Stream>()
    private var nextStreamId = 1
    private var helloAt = 0L
    private var lastPingAt = 0L
    private var lastPongAt = 0L
    private var lastReceivedAt = 0L
    private var byeAt = 0L
    private var byeTaken = false
    private val random = SecureRandom()
    /** 잠금을 푼 뒤 끊을 소켓 */
    private val toAbort = ArrayList<Endpoint>()

    val openStreams: Int get() = lock.withLock { streams.size }

    fun start() {
        locked { beginHello() }
        daemon("tunnel-read") { readLoop() }
        daemon("tunnel-write") { writeLoop() }
        daemon("tunnel-tick") { tickLoop() }
    }

    /** @return 스트림을 열 수 없으면 false (이때 [endpoint] 는 그대로 둔다) */
    fun open(endpoint: Endpoint): Boolean {
        val stream = lock.withLock {
            if (state != State.READY || byeAt != 0L || streams.size >= TunnelProtocol.MAX_STREAMS) return false
            Stream(nextStreamId++, endpoint).also {
                streams[it.id] = it
                sendControl(TunnelProtocol.frame(TunnelProtocol.OPEN, it.id))
            }
        }
        daemon("tunnel-in-${stream.id}") { stream.socketReadLoop() }
        daemon("tunnel-out-${stream.id}") { stream.socketWriteLoop() }
        return true
    }

    /** 앱이 끝낸다: 열린 소켓을 닫고 BYE 를 보낸 뒤 줄을 닫는다 */
    fun shutdown() = locked {
        if (state == State.CLOSED || byeAt != 0L) return@locked
        dropStreams()
        control.clear()
        byeAt = now()
        sendControl(TunnelProtocol.frame(TunnelProtocol.BYE))
    }

    /** 바로 닫는다 */
    fun close() = locked { closeLocked() }

    // ---------- 줄 ----------

    private fun readLoop() {
        // USB 액세서리는 버퍼가 전송보다 작으면 나머지가 버려진다
        val buffer = ByteArray(READ_BUFFER)
        try {
            while (state != State.CLOSED) {
                val n = transport.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                locked {
                    if (state == State.CLOSED) return@locked
                    lastReceivedAt = now()
                    if (!parser.feed(buffer, n)) beginHello()
                }
            }
        } catch (_: IOException) {
        }
        close()
    }

    private fun writeLoop() {
        val buffer = ByteArray(transport.maxTransfer)
        try {
            while (true) {
                val n = lock.withLock {
                    while (state != State.CLOSED && control.isEmpty() && ring.isEmpty()) hasOutput.await()
                    if (state == State.CLOSED) return
                    fillTransfer(buffer)
                }
                if (n > 0) transport.write(buffer, n)
                if (lock.withLock { byeTaken }) break
            }
        } catch (_: IOException) {
        }
        close()
    }

    /** 제어 프레임을 먼저, 그다음 스트림을 돌아가며 한 프레임씩 담는다 */
    private fun fillTransfer(buffer: ByteArray): Int {
        val limit = if (transport.padMultiple > 0) buffer.size - HEADER_SIZE else buffer.size
        var n = 0
        while (control.isNotEmpty() && n + control.first().size <= limit) {
            val f = control.removeFirst()
            f.copyInto(buffer, n)
            n += f.size
            if (f[2].toInt() == TunnelProtocol.BYE) byeTaken = true
        }
        while (control.isEmpty() && ring.isNotEmpty()) {
            val s = ring.first()
            val data = s.pending
            val f = when {
                data != null -> TunnelProtocol.frame(TunnelProtocol.DATA, s.id, data)
                else -> TunnelProtocol.frame(TunnelProtocol.FIN, s.id)
            }
            if (n + f.size > limit) break
            f.copyInto(buffer, n)
            n += f.size
            ring.removeFirst()
            if (data != null) {
                s.pending = null
                s.canSend.signalAll()
                if (s.finQueued) ring.addLast(s)
            } else {
                s.finSent = true
                finishIfDone(s)
            }
        }
        if (transport.padMultiple > 0 && n > 0 && n % transport.padMultiple == 0) {
            PAD_FRAME.copyInto(buffer, n)
            n += PAD_FRAME.size
        }
        return n
    }

    private fun tickLoop() {
        while (state != State.CLOSED) {
            Thread.sleep(timing.tickMs)
            locked { tick() }
        }
    }

    private fun tick() {
        val now = now()
        if (state == State.CLOSED) return
        if (byeAt != 0L) {
            if (now - byeAt >= timing.byeFlushMs) closeLocked()
            return
        }
        when (state) {
            State.SYNCING -> if (now - helloAt >= timing.helloRetryMs) beginHello()
            State.READY, State.STALLED -> {
                if (now - lastReceivedAt >= timing.silenceMs) {
                    beginHello()
                    return
                }
                if (now - lastPingAt >= timing.pingMs) sendPing(now)
                if (state == State.READY && now - lastPongAt >= timing.stallMs) {
                    // 끊긴 동안 누른 조작이 나중에 나가지 않게 소켓과 보내기 큐를 모두 버린다
                    resetStreams()
                    setState(State.STALLED)
                }
            }
            else -> Unit
        }
    }

    private fun beginHello() {
        if (state == State.CLOSED || byeAt != 0L) return
        dropStreams()
        control.clear()
        nextStreamId = 1
        val session = ByteArray(TunnelProtocol.SESSION_SIZE).also { random.nextBytes(it) }
        parser.expectHello(session)
        helloAt = now()
        setState(State.SYNCING)
        sendControl(TunnelProtocol.frame(TunnelProtocol.HELLO, 0, TunnelProtocol.helloPayload(session)))
    }

    private fun handleHelloAck(version: Int) {
        if (byeAt != 0L) return
        remoteVersion = version
        if (version != TunnelProtocol.VERSION) {
            setState(State.VERSION_MISMATCH)
            return
        }
        val now = now()
        lastPongAt = now
        sendPing(now)
        setState(State.READY)
    }

    private fun sendPing(now: Long) {
        lastPingAt = now
        // 줄이 막혀 나가지 못한 PING 이 쌓이지 않게 하나만 둔다
        control.removeAll { it[2].toInt() == TunnelProtocol.PING }
        val body = ByteArray(8).also { TunnelProtocol.putLong(it, 0, now) }
        sendControl(TunnelProtocol.frame(TunnelProtocol.PING, 0, body))
    }

    private fun handleFrame(type: Int, id: Int, payload: ByteArray) {
        if (state != State.READY && state != State.STALLED) return
        when (type) {
            TunnelProtocol.PONG -> {
                val now = now()
                // 오래 밀렸다가 온 PONG 으로는 살아 있다고 보지 않는다
                if (now - TunnelProtocol.getLong(payload, 0) !in 0 until timing.stallMs) return
                lastPongAt = now
                if (state == State.STALLED) setState(State.READY)
            }
            TunnelProtocol.DATA -> streams[id]?.let { s ->
                if (s.remoteFin) return
                s.receiveWindow -= payload.size
                if (s.receiveWindow < 0) return reset(s)
                s.inbound.addLast(payload)
                s.hasInbound.signalAll()
            }
            TunnelProtocol.WINDOW -> streams[id]?.let { s ->
                s.sendWindow += TunnelProtocol.getInt(payload, 0).toLong() and 0xffffffffL
                s.canSend.signalAll()
            }
            TunnelProtocol.FIN -> streams[id]?.let { s ->
                s.remoteFin = true
                s.hasInbound.signalAll()
            }
            TunnelProtocol.RESET -> streams[id]?.let { drop(it) }
            // PAD, 늦게 온 HELLO_ACK, 앱만 보내는 종류는 버린다
        }
    }

    // ---------- 스트림 ----------

    private inner class Stream(val id: Int, val endpoint: Endpoint) {
        val canSend = lock.newCondition()
        val hasInbound = lock.newCondition()
        var sendWindow = TunnelProtocol.INITIAL_WINDOW.toLong()
        var receiveWindow = TunnelProtocol.INITIAL_WINDOW.toLong()
        /** 아직 줄에 쓰지 않은 DATA 하나. 다 나가야 소켓을 더 읽는다 */
        var pending: ByteArray? = null
        var finQueued = false
        var finSent = false
        val inbound = ArrayDeque<ByteArray>()
        var remoteFin = false
        var inboundDone = false
        var closed = false

        /** 소켓 → 로봇 */
        fun socketReadLoop() {
            val buffer = ByteArray(transport.maxData)
            try {
                while (true) {
                    val allowed = lock.withLock {
                        while (!closed && (pending != null || sendWindow <= 0)) canSend.await()
                        if (closed) return
                        minOf(sendWindow, buffer.size.toLong()).toInt()
                    }
                    val n = endpoint.input.read(buffer, 0, allowed)
                    val done = lock.withLock {
                        if (closed) return
                        if (n < 0) finQueued = true else {
                            sendWindow -= n
                            pending = buffer.copyOf(n)
                        }
                        ring.addLast(this)
                        hasOutput.signalAll()
                        n < 0
                    }
                    if (done) return
                }
            } catch (_: IOException) {
                locked { if (!closed) reset(this) }
            }
        }

        /** 로봇 → 소켓 */
        fun socketWriteLoop() {
            var consumed = 0
            try {
                while (true) {
                    val chunk = lock.withLock {
                        while (!closed && inbound.isEmpty() && !remoteFin) hasInbound.await()
                        if (closed) return
                        inbound.removeFirstOrNull()
                    }
                    if (chunk == null) {
                        endpoint.shutdownOutput()
                        locked {
                            inboundDone = true
                            finishIfDone(this)
                        }
                        return
                    }
                    endpoint.output.write(chunk)
                    consumed += chunk.size
                    if (consumed >= WINDOW_UPDATE) lock.withLock {
                        if (closed) return
                        receiveWindow += consumed
                        sendControl(TunnelProtocol.frame(TunnelProtocol.WINDOW, id, TunnelProtocol.intPayload(consumed)))
                        consumed = 0
                    }
                }
            } catch (_: IOException) {
                locked { if (!closed) reset(this) }
            }
        }
    }

    private fun finishIfDone(s: Stream) {
        if (!s.closed && s.finSent && s.inboundDone) {
            forget(s)
            s.endpoint.close()
        }
    }

    private fun reset(s: Stream) {
        sendControl(TunnelProtocol.frame(TunnelProtocol.RESET, s.id))
        drop(s)
    }

    private fun drop(s: Stream) {
        forget(s)
        toAbort += s.endpoint
    }

    private fun forget(s: Stream) {
        s.closed = true
        s.pending = null
        s.inbound.clear()
        streams.remove(s.id)
        ring.removeAll { it === s }
        s.canSend.signalAll()
        s.hasInbound.signalAll()
    }

    private fun dropStreams() = streams.values.toList().forEach { drop(it) }

    private fun resetStreams() = streams.values.toList().forEach { reset(it) }

    // ---------- 공통 ----------

    private fun sendControl(frame: ByteArray) {
        control.addLast(frame)
        hasOutput.signalAll()
    }

    private fun closeLocked() {
        if (state == State.CLOSED) return
        dropStreams()
        control.clear()
        setState(State.CLOSED)
        hasOutput.signalAll()
        daemon("tunnel-close") { transport.close() }
    }

    private var changed = false

    private fun setState(next: State) {
        if (state == next) return
        state = next
        changed = true
    }

    /** 잠그고 [block] 을 돌린 뒤, 잠금을 풀고 소켓 끊기와 상태 알림을 한다 */
    private fun locked(block: () -> Unit) {
        val aborts: List<Endpoint>
        val notify: Boolean
        lock.withLock {
            block()
            aborts = toAbort.toList()
            toAbort.clear()
            notify = changed
            changed = false
        }
        aborts.forEach { it.abort() }
        if (notify) onChanged(this)
    }

    private fun now() = System.nanoTime() / 1_000_000L

    private fun daemon(name: String, block: () -> Unit) = thread(isDaemon = true, name = name) { block() }

    companion object {
        const val READ_BUFFER = 16_384
        private const val WINDOW_UPDATE = 65_536
        private val PAD_FRAME = TunnelProtocol.frame(TunnelProtocol.PAD)
    }
}
