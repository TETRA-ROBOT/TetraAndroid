package com.hyulimrobot.tetra.board

import com.hyulimrobot.tetra.board.ShuttlePlan.Hazard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuttlePlanTest {

    @Test
    fun parse_accepts_lab_defaults() {
        val c = ShuttlePlan.parse("1", "60", "0", 200)!!
        assertEquals(1000, c.distanceMm)
        assertEquals(60_000L, c.pauseMs)
        assertEquals(0, c.cycles)
        assertTrue(c.infinite)
        assertEquals(200, c.speedMmPerSec)
    }

    @Test
    fun parse_decimal_comma_and_blank_cycles() {
        val c = ShuttlePlan.parse(" 1,5 ", "0", "", 100)!!
        assertEquals(1500, c.distanceMm)
        assertEquals(0L, c.pauseMs)
        assertTrue(c.infinite)
    }

    @Test
    fun parse_rejects_out_of_range() {
        assertNull(ShuttlePlan.parse("0.01", "60", "0", 100))
        assertNull(ShuttlePlan.parse("21", "60", "0", 100))
        assertNull(ShuttlePlan.parse("abc", "60", "0", 100))
        assertNull(ShuttlePlan.parse("1", "-1", "0", 100))
        assertNull(ShuttlePlan.parse("1", "3601", "0", 100))
        assertNull(ShuttlePlan.parse("1", "1.5", "0", 100))
        assertNull(ShuttlePlan.parse("1", "60", "-2", 100))
        assertNull(ShuttlePlan.parse("NaN", "60", "0", 100))
        assertNull(ShuttlePlan.parse("1", "60", "0", 0))
    }

    @Test
    fun leg_timeout_is_twice_expected_plus_margin() {
        val c = ShuttlePlan.Config(1000, 100, 0, 0)
        assertEquals(10_000L * 2 + 10_000L, c.legTimeoutMs)
    }

    @Test
    fun travelled_is_straight_line() {
        assertEquals(500.0, ShuttlePlan.travelled(100, 200, 400, 600), 1e-9)
        assertEquals(1000.0, ShuttlePlan.travelled(0, 0, -1000, 0), 1e-9)
    }

    @Test
    fun command_speed_slows_near_target() {
        val c = ShuttlePlan.Config(1000, 300, 0, 0)
        assertEquals(300, ShuttlePlan.commandSpeed(c, 900.0))
        assertEquals(200, ShuttlePlan.commandSpeed(c, 100.0))
        assertEquals(ShuttlePlan.MIN_APPROACH_SPEED, ShuttlePlan.commandSpeed(c, 6.0))
        // 정한 속도가 최소보다 낮으면 정한 속도
        assertEquals(20, ShuttlePlan.commandSpeed(c.copy(speedMmPerSec = 20), 500.0))
    }

    @Test
    fun hazard_bits_follow_motion_guard() {
        assertEquals(Hazard.EMERGENCY, ShuttlePlan.hazard(0, 1, 1))
        assertEquals(Hazard.SERVO_SWITCH_OFF, ShuttlePlan.hazard(0x02, 0, 0))
        assertEquals(Hazard.FRONT_BUMPER, ShuttlePlan.hazard(0x01, 0, 1))
        assertNull(ShuttlePlan.hazard(0x01, 0, -1))
        assertEquals(Hazard.BACK_BUMPER, ShuttlePlan.hazard(0x08, 0, -1))
        assertNull(ShuttlePlan.hazard(0x08, 0, 1))
        // 쉬는 중에는 범퍼를 보지 않는다
        assertNull(ShuttlePlan.hazard(0x09, 0, 0))
        // 예전 M 보드(16 바이트 응답)는 범퍼·비상정지 값이 없다
        assertNull(ShuttlePlan.hazard(null, null, 1))
        assertNotNull(ShuttlePlan.hazard(null, 1, 0))
    }

    @Test
    fun elapsed_format() {
        assertEquals("00:00:00", ShuttlePlan.formatElapsed(999))
        assertEquals("01:02:03", ShuttlePlan.formatElapsed((3600 + 120 + 3) * 1000L))
        assertEquals("25:00:00", ShuttlePlan.formatElapsed(25 * 3600 * 1000L))
    }
}
