package com.hyulimrobot.tetra.board

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 왕복 반복 시험 (시험소용): 전진 거리 → 쉬기 → 같은 거리 후진 → 쉬기 를 정한 횟수(0 = 무한)만큼 되풀이한다.
 * 거리는 구동보드 BV 응답의 오도메트리(X·Y mm)로 잰다. 안드로이드와 무관한 계산만 모아 단위 시험으로 확인한다.
 */
object ShuttlePlan {
    data class Config(
        val distanceMm: Int,
        val speedMmPerSec: Int,
        val pauseMs: Long,
        /** 0 = 무한 */
        val cycles: Int,
    ) {
        val infinite get() = cycles == 0

        /** 한 구간이 이보다 오래 걸리면 바퀴가 막혔거나 오도메트리가 오지 않는 것으로 보고 멈춘다 */
        val legTimeoutMs: Long
            get() = distanceMm * 1000L / speedMmPerSec * 2 + LEG_TIMEOUT_MARGIN_MS
    }

    const val MIN_DISTANCE_MM = 50
    const val MAX_DISTANCE_MM = 20_000
    const val MAX_PAUSE_SEC = 3600
    const val MAX_CYCLES = 1_000_000

    /** 도착으로 보는 남은 거리 */
    const val ARRIVE_TOLERANCE_MM = 5.0
    /** 끝에 다가가면 남은 거리 × 이 값(1/s)으로 줄여 넘어가지 않게 한다 */
    const val APPROACH_GAIN = 2.0
    const val MIN_APPROACH_SPEED = 30
    private const val LEG_TIMEOUT_MARGIN_MS = 10_000L

    /**
     * 화면 입력 → 설정. 범위를 벗어나거나 숫자가 아니면 null.
     * @param distanceM 미터 ("1", "1.5")
     * @param pauseSec 초 (정수)
     * @param cycles 반복 횟수, 0 또는 빈칸 = 무한
     */
    fun parse(distanceM: String, pauseSec: String, cycles: String, speedMmPerSec: Int): Config? {
        val meters = distanceM.trim().replace(',', '.').toDoubleOrNull() ?: return null
        if (!meters.isFinite()) return null
        val mm = (meters * 1000).roundToInt()
        if (mm !in MIN_DISTANCE_MM..MAX_DISTANCE_MM) return null
        val pause = pauseSec.trim().toIntOrNull() ?: return null
        if (pause !in 0..MAX_PAUSE_SEC) return null
        val count = cycles.trim().ifEmpty { "0" }.toIntOrNull() ?: return null
        if (count !in 0..MAX_CYCLES) return null
        if (speedMmPerSec <= 0) return null
        return Config(mm, speedMmPerSec, pause * 1000L, count)
    }

    /** 구간 시작점에서 지금까지 간 직선 거리 (mm) */
    fun travelled(startX: Long, startY: Long, x: Long, y: Long): Double =
        hypot((x - startX).toDouble(), (y - startY).toDouble())

    /** 남은 거리에 맞춘 바퀴 속도 (부호 없음). 멀면 정한 속도, 가까우면 줄인다 */
    fun commandSpeed(config: Config, remainingMm: Double): Int {
        val approach = (remainingMm * APPROACH_GAIN).roundToInt()
        return min(config.speedMmPerSec, max(MIN_APPROACH_SPEED, approach))
    }

    enum class Hazard { EMERGENCY, SERVO_SWITCH_OFF, FRONT_BUMPER, BACK_BUMPER }

    /**
     * BV 응답의 범퍼·비상정지 바이트로 멈출 까닭을 찾는다 (tetra_wheel_driver 의 motion_guard 와 같은 비트).
     * @param direction 1 전진, -1 후진, 0 쉬는 중 (쉬는 중에는 범퍼를 보지 않는다)
     */
    fun hazard(bumper: Int?, emg: Int?, direction: Int): Hazard? {
        if (emg != null && emg != 0) return Hazard.EMERGENCY
        if (bumper == null) return null
        if (bumper and SERVO_SWITCH_OFF_MASK != 0) return Hazard.SERVO_SWITCH_OFF
        if (direction > 0 && bumper and FRONT_BUMPER_MASK != 0) return Hazard.FRONT_BUMPER
        if (direction < 0 && bumper and BACK_BUMPER_MASK != 0) return Hazard.BACK_BUMPER
        return null
    }

    private const val FRONT_BUMPER_MASK = 0x01
    private const val SERVO_SWITCH_OFF_MASK = 0x02
    private const val BACK_BUMPER_MASK = 0x08

    /** 경과 시간 "HH:MM:SS" (24시간을 넘어도 시간을 그대로 센다) */
    fun formatElapsed(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    }
}
