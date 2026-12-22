package com.hyulimrobot.tetra.alert

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 페이로드 모양은 멀티관제 services/alerts.ts · 싱글관제 error-registry.ts / robot-events.ts 가 보내는 그대로다 */
class AlertParserTest {

    private fun fleetAlert(id: Long, severity: String = "CRITICAL", status: String = "ACTIVE", ack: String? = null, sim: Any = false) =
        JSONObject()
            .put("id", id).put("type", "EMG").put("severity", severity).put("message", "TETRA-1 비상정지 버튼이 눌렸습니다")
            .put("status", status).put("acknowledged_at", ack ?: JSONObject.NULL).put("is_simulation", sim)

    @Test
    fun fleetCreatedBecomesNotification() {
        val change = AlertParser.fleetSocketEvent(JSONObject().put("action", "created").put("alert", fleetAlert(42)))
        val alert = (change as AlertChange.Raised).alert
        assertEquals("fleet:42", alert.key)
        assertEquals(AlertSeverity.CRITICAL, alert.severity)
        assertEquals("[긴급] 비상정지 버튼", alert.title)
        assertEquals("TETRA-1 비상정지 버튼이 눌렸습니다", alert.body)
        assertEquals("/monitor/alerts", alert.openPath)
    }

    @Test
    fun fleetSimulationAlertsAreIgnored() {
        assertNull(AlertParser.fleetSocketEvent(JSONObject().put("action", "created").put("alert", fleetAlert(1, sim = true))))
        assertNull(AlertParser.fleetSocketEvent(JSONObject().put("action", "created").put("alert", fleetAlert(1, sim = 1))))
    }

    @Test
    fun fleetResolvedOrAcknowledgedClearsNotification() {
        val resolved = AlertParser.fleetSocketEvent(JSONObject().put("action", "updated").put("alert", fleetAlert(7, status = "RESOLVED")))
        assertEquals(AlertChange.Resolved("fleet:7"), resolved)
        val acked = AlertParser.fleetSocketEvent(JSONObject().put("action", "updated").put("alert", fleetAlert(8, ack = "2026-12-22T01:00:00Z")))
        assertEquals(AlertChange.Resolved("fleet:8"), acked)
        assertNull(AlertParser.fleetSocketEvent(JSONObject().put("action", "updated").put("alert", fleetAlert(9))))
    }

    @Test
    fun fleetUnknownTypeFallsBackToCode() {
        val a = AlertParser.fleetAlert(fleetAlert(3).put("type", "NEW_TYPE").put("severity", "WARNING"))!!
        assertEquals("[주의] NEW_TYPE", a.title)
    }

    private fun singleErrors(vararg errors: JSONObject) =
        JSONObject().put("errors", org.json.JSONArray().apply { errors.forEach { put(it) } })

    private fun error(code: String, key: String, level: String, params: JSONObject = JSONObject()) =
        JSONObject().put("code", code).put("key", key).put("level", level).put("params", params)
            .put("since", "2026-12-22T00:00:00Z").put("description", "desc $code").put("hint", "hint $code")

    @Test
    fun singleErrorsNotifyOnlyNewAndClearResolved() {
        val known = HashSet<String>()
        val battery = error("BATTERY_LOW", "BATTERY_LOW", "WARNING", JSONObject().put("battery", 12))
        val estop = error("EMERGENCY_STOP_HARDWARE", "EMERGENCY_STOP_HARDWARE", "FATAL")

        val first = AlertParser.singleErrors(singleErrors(battery), known, korean = true)
        assertEquals(1, first.size)
        val a = (first[0] as AlertChange.Raised).alert
        assertEquals("[주의] 배터리가 부족합니다 (12%)", a.title)
        assertEquals("로봇을 충전기로 보내 충전하세요", a.body)
        assertEquals(AlertSeverity.WARNING, a.severity)

        // 5 초 주기로 같은 목록이 다시 와도 또 울리지 않는다
        assertTrue(AlertParser.singleErrors(singleErrors(battery), known, korean = true).isEmpty())

        val second = AlertParser.singleErrors(singleErrors(estop), known, korean = true)
        assertEquals(2, second.size)
        assertEquals(AlertSeverity.CRITICAL, (second[0] as AlertChange.Raised).alert.severity)
        assertEquals("[치명] 비상정지 버튼이 눌려 있습니다", (second[0] as AlertChange.Raised).alert.title)
        assertEquals(AlertChange.Resolved("error:BATTERY_LOW"), second[1])
    }

    @Test
    fun singleErrorsInEnglishUseServerDescription() {
        val changes = AlertParser.singleErrors(singleErrors(error("OBSTACLE_STOP", "OBSTACLE_STOP", "WARNING")), HashSet(), korean = false)
        val a = (changes[0] as AlertChange.Raised).alert
        assertEquals("[WARNING] desc OBSTACLE_STOP", a.title)
        assertEquals("hint OBSTACLE_STOP", a.body)
    }

    @Test
    fun singleEventLevels() {
        val e = AlertParser.singleEvent(JSONObject().put("type", "mission").put("level", "error").put("message", "미션 실패"), 1, korean = true)
        val a = (e as AlertChange.Raised).alert
        assertEquals(AlertSeverity.CRITICAL, a.severity)
        assertEquals("[긴급] mission", a.title)
        assertEquals("event:mission:1", a.key)
        assertNull(AlertParser.singleEvent(JSONObject().put("type", "x").put("level", "info"), 2, korean = true))
    }

    @Test
    fun fillKeepsUnknownPlaceholders() {
        assertEquals("a 1 {b}", AlertParser.fill("a {a} {b}", JSONObject().put("a", 1)))
    }

    @Test
    fun parsesSocketIoPackets() {
        assertEquals(SocketIoPacket.Open(5000, 3000), SocketIoPacket.parse("""0{"sid":"x","upgrades":[],"pingInterval":5000,"pingTimeout":3000,"maxPayload":1000000}"""))
        assertEquals(SocketIoPacket.Ping, SocketIoPacket.parse("2"))
        assertEquals(SocketIoPacket.Connected, SocketIoPacket.parse("""40{"sid":"abc"}"""))
        assertEquals(SocketIoPacket.ConnectError("UNAUTHORIZED"), SocketIoPacket.parse("""44{"message":"UNAUTHORIZED"}"""))
        assertEquals(SocketIoPacket.Disconnect, SocketIoPacket.parse("41"))
        val ev = SocketIoPacket.parse("""42["fleet:alert",{"action":"created","alert":{"id":1}}]""") as SocketIoPacket.Event
        assertEquals("fleet:alert", ev.name)
        assertEquals("created", (ev.data as JSONObject).optString("action"))
        // ack 번호가 붙은 이벤트
        assertEquals("robot:errors", (SocketIoPacket.parse("""4212["robot:errors",{"errors":[]}]""") as SocketIoPacket.Event).name)
        // 다른 이름공간은 버린다
        assertEquals(SocketIoPacket.Other, SocketIoPacket.parse("""42/admin,["x",{}]"""))
    }
}
