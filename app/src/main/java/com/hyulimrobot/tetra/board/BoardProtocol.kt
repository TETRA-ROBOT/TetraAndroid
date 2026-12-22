package com.hyulimrobot.tetra.board

/**
 * TETRA 구동보드·전원보드 RS-232 프로토콜 (tetra_integration ros/src/tetra_driver 의 tetra_serial 과 같은 규칙).
 *
 * 보내는 틀: STX + 명령(ASCII 두 글자 + 인자) + ETX + LRC, LRC 는 STX 다음부터 ETX 까지의 XOR.
 * 받는 틀은 명령마다 다르다 ([ReplyKind]). 안드로이드와 무관한 순수 코드라 단위 시험으로 확인한다.
 */
object BoardProtocol {
    const val STX: Int = 0x02
    const val ETX: Int = 0x03

    const val FLAG_OK: Int = 0x30
    const val FLAG_ERROR: Int = 0x31
    const val FLAG_FAIL: Int = 0x32
    const val FLAG_NO: Int = 0x33
    const val FLAG_END: Int = 0x34
    const val FLAG_PASS: Int = 0x35
    const val FLAG_COMPLETE: Int = 0x36

    /** 회로 설정: 115200 8N1, 흐름 제어 없음 (rs232.c) */
    const val BAUD_RATE = 115200

    /** 한 응답 틀을 기다리는 시간 (FRAME_DEADLINE_MS) */
    const val DEFAULT_TIMEOUT_MS = 300

    enum class Board { DRIVE, POWER }

    /** 응답 모양 */
    enum class ReplyKind {
        /** STX FLAG data ETX LRC (LRC = XOR[1..ETX]) */
        ASCII,
        /** 구동 BV: 20 바이트 (예전 M 보드 16 바이트, 실패면 02 32 03 31) */
        VELOCITY,
        /** STX LEN_hi LEN_lo data×LEN ETX LRC (LRC = data 만의 XOR) */
        LENGTH,
        /** VR: STX 숫자 8개 ETX LRC (FLAG 없음) */
        VERSION,
        /** 틀 없이 받은 그대로 (조용해질 때까지) */
        RAW,
        /** 응답을 기다리지 않음 */
        NONE,
    }

    fun lrc(bytes: ByteArray, from: Int, toExclusive: Int): Int {
        var x = 0
        for (i in from until toExclusive) x = x xor (bytes[i].toInt() and 0xFF)
        return x
    }

    /** payload 를 STX..ETX LRC 틀에 담는다 */
    fun frame(payload: ByteArray): ByteArray {
        val out = ByteArray(payload.size + 3)
        out[0] = STX.toByte()
        payload.copyInto(out, 1)
        out[payload.size + 1] = ETX.toByte()
        out[payload.size + 2] = lrc(out, 1, payload.size + 2).toByte()
        return out
    }

    fun frame(ascii: String): ByteArray = frame(ascii.toByteArray(Charsets.US_ASCII))

    /** 구동 BV: 좌우 바퀴 속도 mm/s. 16비트 부호-크기 빅엔디안 (bit15 = 부호) */
    fun velocityCommand(leftMmPerSec: Int, rightMmPerSec: Int): ByteArray {
        val payload = ByteArray(6)
        payload[0] = 'B'.code.toByte()
        payload[1] = 'V'.code.toByte()
        signMagnitude16(leftMmPerSec).copyInto(payload, 2)
        signMagnitude16(rightMmPerSec).copyInto(payload, 4)
        return frame(payload)
    }

    private fun signMagnitude16(value: Int): ByteArray {
        val mag = minOf(if (value < 0) -value else value, 0x7FFF)
        val sign = if (value < 0) 0x80 else 0x00
        return byteArrayOf((sign or ((mag shr 8) and 0x7F)).toByte(), (mag and 0xFF).toByte())
    }

    /** 명령 글자로 응답 모양을 정한다 (구동·전원 드라이버의 읽기 함수와 같게) */
    fun replyKindOf(board: Board, command: String): ReplyKind {
        val code = command.take(2)
        if (code == "VR") return ReplyKind.VERSION
        return when (board) {
            Board.DRIVE -> if (code == "BV") ReplyKind.VELOCITY else ReplyKind.ASCII
            Board.POWER -> if (code in POWER_LENGTH_COMMANDS) ReplyKind.LENGTH else ReplyKind.ASCII
        }
    }

    private val POWER_LENGTH_COMMANDS = setOf("PQ", "PV", "PN", "PI", "PD", "PA", "PR", "CR", "CD", "CL", "IV", "IC")

    /** 받은 바이트에서 찾은 응답 한 틀 */
    data class Frame(val bytes: ByteArray, val kind: ReplyKind) {
        /** ASCII·VELOCITY 틀의 FLAG (그 밖은 -1) */
        val flag: Int
            get() = if ((kind == ReplyKind.ASCII || kind == ReplyKind.VELOCITY) && bytes.size >= 2) bytes[1].toInt() and 0xFF else -1

        val isOk: Boolean
            get() = when (kind) {
                ReplyKind.ASCII, ReplyKind.VELOCITY -> flag == FLAG_OK
                else -> true
            }

        /** STX·FLAG·ETX·LRC 를 뺀 내용 (LENGTH 는 길이 두 바이트도 뺀다) */
        val data: ByteArray
            get() = when (kind) {
                ReplyKind.ASCII, ReplyKind.VELOCITY -> bytes.copyOfRange(2, bytes.size - 2)
                ReplyKind.LENGTH -> bytes.copyOfRange(3, bytes.size - 2)
                ReplyKind.VERSION -> bytes.copyOfRange(1, bytes.size - 2)
                else -> bytes
            }

        override fun equals(other: Any?) = other is Frame && kind == other.kind && bytes.contentEquals(other.bytes)
        override fun hashCode() = bytes.contentHashCode() * 31 + kind.hashCode()
    }

    /** [extract] 결과. 틀이 다 오지 않았으면 null 을 돌려주고 더 기다린다 */
    data class Extracted(val frame: Frame, val consumed: Int)

    /**
     * buf[0 until length] 에서 kind 모양의 첫 틀을 찾는다. STX 앞의 잡음은 건너뛴다.
     * ASCII·VERSION 은 "다음 바이트가 LRC 와 맞는 ETX" 를 끝으로 본다 (내용에 0x03 이 있어도 틀리지 않게).
     */
    fun extract(buf: ByteArray, length: Int, kind: ReplyKind): Extracted? {
        var start = 0
        while (start < length) {
            if ((buf[start].toInt() and 0xFF) == STX) {
                val end = frameEnd(buf, start, length, kind)
                if (end > 0) {
                    return Extracted(Frame(buf.copyOfRange(start, end), kind), end)
                }
            }
            start++
        }
        return null
    }

    /** start 의 STX 로 시작하는 틀의 끝(exclusive). 아직 덜 왔거나 틀이 아니면 -1 */
    private fun frameEnd(buf: ByteArray, start: Int, length: Int, kind: ReplyKind): Int {
        return when (kind) {
            ReplyKind.ASCII, ReplyKind.VERSION -> {
                var i = start + 1
                while (i + 1 < length) {
                    if ((buf[i].toInt() and 0xFF) == ETX && (buf[i + 1].toInt() and 0xFF) == lrc(buf, start + 1, i + 1)) {
                        return i + 2
                    }
                    i++
                }
                -1
            }
            ReplyKind.VELOCITY -> {
                // 실패(4), 예전 M 보드(16), 지금 보드(20) 순으로 맞춰 본다
                for (size in VELOCITY_SIZES) {
                    val end = start + size
                    if (end > length) continue
                    val flag = buf[start + 1].toInt() and 0xFF
                    if ((flag == FLAG_OK || flag == FLAG_FAIL) &&
                        (buf[end - 2].toInt() and 0xFF) == ETX &&
                        (buf[end - 1].toInt() and 0xFF) == lrc(buf, start + 1, end - 1)
                    ) return end
                }
                -1
            }
            ReplyKind.LENGTH -> {
                if (start + 3 > length) return -1
                val n = ((buf[start + 1].toInt() and 0xFF) shl 8) or (buf[start + 2].toInt() and 0xFF)
                val end = start + n + 5
                if (end > length) return -1
                if ((buf[end - 2].toInt() and 0xFF) != ETX) return -1
                if ((buf[end - 1].toInt() and 0xFF) != lrc(buf, start + 3, start + 3 + n)) return -1
                end
            }
            ReplyKind.RAW, ReplyKind.NONE -> -1
        }
    }

    private val VELOCITY_SIZES = intArrayOf(4, 16, 20)

    fun flagName(flag: Int): String = when (flag) {
        FLAG_OK -> "OK"
        FLAG_ERROR -> "ERROR"
        FLAG_FAIL -> "FAIL"
        FLAG_NO -> "NO"
        FLAG_END -> "END"
        FLAG_PASS -> "PASS"
        FLAG_COMPLETE -> "COMPLETE"
        else -> "0x%02X".format(flag)
    }

    fun toHex(bytes: ByteArray, length: Int = bytes.size): String =
        (0 until length).joinToString(" ") { "%02X".format(bytes[it].toInt() and 0xFF) }

    fun toPrintable(bytes: ByteArray, length: Int = bytes.size): String =
        (0 until length).joinToString("") {
            val c = bytes[it].toInt() and 0xFF
            if (c in 0x20..0x7E) c.toChar().toString() else "."
        }

    /**
     * 사람이 넣은 명령 → 보낼 바이트.
     * - hex: "02 56 52 03 07" 처럼 그대로 (틀을 씌우지 않음)
     * - 글자: "VR", "BE100;100" 처럼 넣으면 STX..ETX LRC 틀을 씌운다. \xHH 로 바이트를 넣을 수 있다
     * @return 바이트, 해석할 수 없으면 null
     */
    fun parseInput(input: String, hex: Boolean): ByteArray? {
        if (hex) {
            val digits = input.replace(Regex("0[xX]"), "").replace(Regex("[\\s,:;-]"), "")
            if (digits.isEmpty() || digits.length % 2 != 0 || !digits.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
            return ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
        val out = ArrayList<Byte>()
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '\\' && i + 1 < input.length && (input[i + 1] == 'x' || input[i + 1] == 'X')) {
                if (i + 4 > input.length) return null
                val h = input.substring(i + 2, i + 4)
                if (!h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
                val v = h.toInt(16)
                out.add(v.toByte())
                i += 4
                continue
            }
            if (c.code !in 0x20..0x7E) return null
            out.add(c.code.toByte())
            i++
        }
        if (out.isEmpty()) return null
        return frame(out.toByteArray())
    }
}

/** 응답 틀을 읽기 쉬운 값으로 (tetra_wheel_driver / tetra_power_driver 의 해석과 같게) */
object BoardDecoder {

    // ---------- 구동보드 ----------

    data class VelocityReply(
        val ok: Boolean,
        val xMm: Long?,
        val yMm: Long?,
        /** 0.1° 단위 (0..3599) */
        val thetaDeci: Int?,
        val leftMmPerSec: Int?,
        val rightMmPerSec: Int?,
        val bumper: Int?,
        val emg: Int?,
    )

    fun velocity(frame: BoardProtocol.Frame): VelocityReply {
        val b = frame.bytes
        val ok = frame.flag == BoardProtocol.FLAG_OK
        if (b.size < 16) return VelocityReply(ok, null, null, null, null, null, null, null)
        val x = signMagnitude32(b, 2)
        val y = signMagnitude32(b, 6)
        val theta = u16(b, 10)
        if (b.size < 20) return VelocityReply(ok, x, y, theta, null, null, null, null)
        return VelocityReply(
            ok, x, y, theta,
            signMagnitude16(b, 12), signMagnitude16(b, 14),
            b[16].toInt() and 0xFF, b[17].toInt() and 0xFF,
        )
    }

    data class AlarmReply(
        /** '0' 정상, '1' 비상정지 ... (ASCII 글자) */
        val leftError: Char,
        val rightError: Char,
        /** 0x01 앞 범퍼, 0x02 뒤 서보 스위치 꺼짐, 0x08 뒤 범퍼 */
        val bumper: Int,
        val emg: Boolean,
    )

    /** 구동 AA (STX FLAG '0' L '0' R bumperHi bumperLo emg ETX LRC) */
    fun alarm(frame: BoardProtocol.Frame): AlarmReply? {
        val b = frame.bytes
        if (b.size < 11) return null
        val bumper = (b[7].toInt() and 0x0F) + ((b[6].toInt() and 0x0F) shl 4)
        return AlarmReply(
            leftError = (b[3].toInt() and 0xFF).toChar(),
            rightError = (b[5].toInt() and 0xFF).toChar(),
            bumper = bumper,
            emg = (b[8].toInt() and 0x01) != 0,
        )
    }

    /** AC0·AC1: "%10d%10d%10d" (AC1 = x mm, y mm, θ 0.1°. AC0 = 왼쪽·오른쪽 엔코더) */
    fun tenDigitFields(frame: BoardProtocol.Frame): List<Long>? {
        val text = String(frame.data, Charsets.US_ASCII)
        if (text.length < 20) return null
        return text.chunked(10).mapNotNull { it.trim().toLongOrNull() }.takeIf { it.isNotEmpty() }
    }

    fun motorErrorText(code: Char): String = when (code) {
        '0' -> "정상"
        '1' -> "비상정지"
        '2' -> "홀 센서"
        '3' -> "엔코더"
        '4' -> "과전압"
        '5' -> "저전압"
        '6' -> "과부하"
        '7' -> "과속"
        '8' -> "추종 오차"
        else -> "알 수 없음(0x%02X)".format(code.code)
    }

    fun bumperText(bumper: Int): String {
        val parts = ArrayList<String>()
        if (bumper and 0x01 != 0) parts += "앞 범퍼"
        if (bumper and 0x08 != 0) parts += "뒤 범퍼"
        if (bumper and 0x02 != 0) parts += "서보 스위치 꺼짐"
        return if (parts.isEmpty()) "없음" else parts.joinToString(", ")
    }

    // ---------- 전원보드 ----------

    /** LENGTH 틀의 16비트 빅엔디안 단어들 (부호 없음) */
    fun words(frame: BoardProtocol.Frame): IntArray {
        val d = frame.data
        return IntArray(d.size / 2) { ((d[it * 2].toInt() and 0xFF) shl 8) or (d[it * 2 + 1].toInt() and 0xFF) }
    }

    data class PowerStatus(
        val batteryPercent: Int,
        val voltage: Double,
        val current: Double,
        /** 충전 단자 접촉 상태 (/docking_status) */
        val dockingStatus: Int,
        val inputs: Int,
        val outputs: Int,
        /** 초음파 [0]=DL [1]=RL [2]=RR [3]=DR, mm (500 = 감지 없음). PV 에는 없다 */
        val sonarMm: IntArray?,
    )

    /** PQ (단어 10개) · PV (단어 6개) */
    fun powerStatus(frame: BoardProtocol.Frame): PowerStatus? {
        val w = words(frame)
        if (w.size < 6) return null
        val sonar = if (w.size >= 10) intArrayOf(w[9], w[6], w[7], w[8]) else null
        return PowerStatus(w[0], w[1] / 10.0, w[2] / 10.0, w[3], w[4], w[5], sonar)
    }

    /** VR: 보드 종류 · 날짜 · 판 ("12605130" → 구동보드 26-05-13 v0) */
    data class Version(val raw: String, val boardType: Char, val date: String, val revision: String) {
        val isDriveBoard get() = boardType == '1'
    }

    fun version(frame: BoardProtocol.Frame): Version? {
        val text = String(frame.data, Charsets.US_ASCII)
        if (text.length < 8 || !text.all { it.isDigit() }) return null
        return Version(text, text[0], "20${text.substring(1, 3)}-${text.substring(3, 5)}-${text.substring(5, 7)}", text.substring(7))
    }

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    private fun signMagnitude16(b: ByteArray, i: Int): Int {
        val mag = ((b[i].toInt() and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF)
        return if ((b[i].toInt() and 0x80) != 0) -mag else mag
    }

    private fun signMagnitude32(b: ByteArray, i: Int): Long {
        val mag = ((b[i].toLong() and 0x7F) shl 24) or ((b[i + 1].toLong() and 0xFF) shl 16) or
            ((b[i + 2].toLong() and 0xFF) shl 8) or (b[i + 3].toLong() and 0xFF)
        return if ((b[i].toInt() and 0x80) != 0) -mag else mag
    }
}
