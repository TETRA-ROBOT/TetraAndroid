package com.hyulimrobot.tetra.alert

import org.json.JSONArray
import org.json.JSONObject

/** 알림 무게. 휴대폰 알림 채널·최소 단계 거르기에 쓴다 */
enum class AlertSeverity { INFO, WARNING, CRITICAL }

/** 알림을 받을 서버 종류 */
enum class AlertServerKind {
    /** 멀티관제 TetraFleetManagement: 로그인 후 소켓 fleet:alert */
    FLEET,
    /** 싱글관제 (로봇 한 대의 웹): 소켓 robot:errors · robot:event (로그인 없이 받음) */
    SINGLE,
}

/** 휴대폰에 띄울 알림 하나 */
data class AppAlert(
    /** 같은 원인의 알림을 덮어쓰고, 원인이 풀리면 지우는 데 쓰는 키 (대상 안에서 고유) */
    val key: String,
    val severity: AlertSeverity,
    val title: String,
    val body: String,
    /** 누르면 웹뷰로 열 경로 (서버 주소 뒤에 붙인다) */
    val openPath: String,
)

/** 소켓 이벤트 하나를 해석한 결과 */
sealed interface AlertChange {
    data class Raised(val alert: AppAlert) : AlertChange
    data class Resolved(val key: String) : AlertChange
}

/**
 * 서버가 보내는 JSON → [AlertChange]. 안드로이드 화면과 무관해 단위 시험으로 확인한다.
 * 글은 각 웹의 문구를 그대로 옮겼다 (멀티관제 lib/alert-rules.ts ALERT_LABELS, 싱글관제 UI locales robotError).
 */
object AlertParser {

    // ---------- 멀티관제 ----------

    /**
     * 소켓 fleet:alert {action:'created'|'updated', alert:{...}}.
     * 시뮬레이션(가상 로봇) 알림은 무시한다 (멀티관제의 웹 푸시와 같게).
     */
    fun fleetSocketEvent(payload: JSONObject): AlertChange? {
        val alert = payload.optJSONObject("alert") ?: return null
        return when (payload.optString("action")) {
            "created" -> fleetAlert(alert)?.let { AlertChange.Raised(it) }
            "updated" -> {
                // 해제되었거나 사람이 확인한 알림은 휴대폰에서도 지운다
                val done = alert.optString("status") == "RESOLVED" || !alert.isNull("acknowledged_at")
                if (done && alert.has("id")) AlertChange.Resolved(fleetKey(alert)) else null
            }
            else -> null
        }
    }

    /** 알림 행 하나 (소켓 · GET /api/fleet/alerts 의 rows) */
    fun fleetAlert(alert: JSONObject): AppAlert? {
        if (!alert.has("id")) return null
        if (alert.optBoolean("is_simulation", false) || alert.optInt("is_simulation", 0) == 1) return null
        val severity = when (alert.optString("severity")) {
            "CRITICAL" -> AlertSeverity.CRITICAL
            "WARNING" -> AlertSeverity.WARNING
            else -> AlertSeverity.INFO
        }
        val type = alert.optString("type")
        val label = FLEET_LABELS[type] ?: type
        return AppAlert(
            key = fleetKey(alert),
            severity = severity,
            title = "[${severityWord(severity)}] $label",
            body = alert.optString("message").take(MAX_BODY),
            openPath = "/monitor/alerts",
        )
    }

    /** GET /api/fleet/alerts 응답 {rows:[...], count} */
    fun fleetAlertRows(response: JSONObject): List<JSONObject> {
        val rows = response.optJSONArray("rows") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
    }

    private fun fleetKey(alert: JSONObject) = "fleet:${alert.optLong("id")}"

    // ---------- 싱글관제 ----------

    /**
     * 소켓 robot:errors {errors:[...]} 는 지금 걸린 오류 전체를 바뀔 때와 5 초마다 보낸다.
     * 앞서 본 키와 비교해 새로 걸린 것과 풀린 것만 돌려준다.
     * @param known 앞서 본 오류 키 (이 함수가 고친다)
     */
    fun singleErrors(payload: JSONObject, known: MutableSet<String>, korean: Boolean): List<AlertChange> {
        val errors: JSONArray = payload.optJSONArray("errors") ?: return emptyList()
        val now = LinkedHashMap<String, JSONObject>()
        for (i in 0 until errors.length()) {
            val e = errors.optJSONObject(i) ?: continue
            val key = e.optString("key").ifEmpty { e.optString("code") }
            if (key.isNotEmpty()) now[key] = e
        }
        val changes = ArrayList<AlertChange>()
        for ((key, e) in now) {
            if (key !in known) changes += AlertChange.Raised(singleError(key, e, korean))
        }
        for (key in known.toList()) {
            if (key !in now) changes += AlertChange.Resolved("error:$key")
        }
        known.clear()
        known.addAll(now.keys)
        return changes
    }

    private fun singleError(key: String, e: JSONObject, korean: Boolean): AppAlert {
        val code = e.optString("code")
        val level = e.optString("level")
        val severity = if (level == "WARNING") AlertSeverity.WARNING else AlertSeverity.CRITICAL
        val params = e.optJSONObject("params")
        val template = if (korean) SINGLE_ERROR_KO[code] else null
        val title = template?.let { fill(it.first, params) } ?: e.optString("description").ifEmpty { code }
        val hint = template?.second ?: e.optString("hint")
        val levelWord = if (korean) SINGLE_LEVEL_KO[level] ?: level else level
        return AppAlert(
            key = "error:$key",
            severity = severity,
            title = "[$levelWord] $title",
            body = hint.take(MAX_BODY),
            openPath = "/",
        )
    }

    /**
     * 소켓 robot:event {type, level:'info'|'warning'|'error', message, data, at}. 지나가는 사건이라 풀림이 없다.
     * @param seq 같은 종류의 사건이 이어 와도 덮어쓰지 않게 붙이는 번호
     */
    fun singleEvent(payload: JSONObject, seq: Long, korean: Boolean): AlertChange? {
        val message = payload.optString("message")
        if (message.isEmpty()) return null
        val severity = when (payload.optString("level")) {
            "error" -> AlertSeverity.CRITICAL
            "warning" -> AlertSeverity.WARNING
            else -> AlertSeverity.INFO
        }
        val type = payload.optString("type").ifEmpty { "event" }
        return AlertChange.Raised(
            AppAlert(
                key = "event:$type:$seq",
                severity = severity,
                title = "[${severityWord(severity, korean)}] $type",
                body = message.take(MAX_BODY),
                openPath = "/",
            )
        )
    }

    /** "{battery}%" 같은 자리를 params 값으로 바꾼다. 없는 값은 그대로 둔다 */
    fun fill(template: String, params: JSONObject?): String =
        Regex("\\{(\\w+)}").replace(template) { m ->
            val name = m.groupValues[1]
            if (params != null && params.has(name)) params.opt(name).toString() else m.value
        }

    fun severityWord(severity: AlertSeverity, korean: Boolean = true) = when (severity) {
        AlertSeverity.CRITICAL -> if (korean) "긴급" else "Critical"
        AlertSeverity.WARNING -> if (korean) "주의" else "Warning"
        AlertSeverity.INFO -> if (korean) "정보" else "Info"
    }

    private const val MAX_BODY = 300

    private val FLEET_LABELS = mapOf(
        "EMG" to "비상정지 버튼",
        "BUMPER" to "범퍼 충돌",
        "LOW_BATTERY" to "배터리 부족",
        "COMM_LOST" to "통신 끊김",
        "MISSION_FAILED" to "미션 실패",
        "ESTOP_FAILED" to "비상정지 전달 실패",
        "NO_CHARGER" to "자동 충전 불가",
        "TRAFFIC_WAIT" to "교통 대기 지연",
        "TRAFFIC_DEADLOCK" to "교통 교착",
        "TRAFFIC_RESTRICTED" to "진입 금지 구역 경로",
        "SCHEDULE_FAILED" to "반복 예약 실패",
        "LOST_POSITION" to "위치 잃음",
        "ROBOT_SOFTWARE" to "로봇 프로그램 꺼짐",
        "WEBHOOK_FAILED" to "외부 연동 알리기 실패",
        "SITE_MAP_FAILED" to "사이트 도착 지도 바꾸기 실패",
        "ROBOT_LOGIN_FAILED" to "로봇 로그인 막힘",
        "BACKUP_FAILED" to "자동 백업 실패",
        "ROBOT_HARDWARE" to "로봇 장치 응답 없음",
        "PLC_UNREACHABLE" to "PLC 연결 안 됨",
        "FIRE_ALARM" to "화재 경보",
        "FIRE_ALARM_INPUT" to "화재 경보 신호 읽기 안 됨",
        "DISPATCH_STALLED" to "배정·충전 멈춤",
        "HIGH_TEMPERATURE" to "높은 온도 감지",
        "HANDOVER_TIMEOUT" to "물건을 받는 사람 없음",
        "LIFT_TROUBLE" to "엘리베이터 안에서 멈춤",
        "THEFT_SUSPECTED" to "도난 의심",
        "MISSION_LATE" to "미션 마감 늦음",
        "SMS_FAILED" to "받는 사람 문자 보내기 실패",
        "DELIVERY_RETURNED" to "배송 반품",
    )

    private val SINGLE_LEVEL_KO = mapOf("WARNING" to "주의", "URGENT" to "긴급", "CRITICAL" to "심각", "FATAL" to "치명")

    /** 코드 → (제목, 조치) */
    private val SINGLE_ERROR_KO = mapOf(
        "HARDWARE_DATA_STALE" to ("{source} 데이터가 들어오지 않습니다" to "장치의 케이블·전원을 확인하고 로봇 프로그램을 다시 시작하세요"),
        "LOCALIZATION_LOST" to ("로봇 위치를 잃었습니다 (신뢰도 {confidence}%)" to "지도에서 로봇 위치를 다시 잡아 주세요 (위치 추정)"),
        "EMERGENCY_STOP_HARDWARE" to ("비상정지 버튼이 눌려 있습니다" to "주변이 안전한지 확인한 뒤 비상정지 버튼을 풀어 주세요"),
        "EMERGENCY_STOP_WEB" to ("웹 비상정지가 걸려 있습니다" to "화면 위쪽 비상정지 버튼으로 해제하세요"),
        "BATTERY_LOW" to ("배터리가 부족합니다 ({battery}%)" to "로봇을 충전기로 보내 충전하세요"),
        "NAVIGATION_RETRYING" to ("주행에 실패해 다시 시도하고 있습니다 ({attempt}/{max})" to "경로를 막고 있는 장애물이나 사람이 없는지 확인하세요"),
        "NAVIGATION_FAILED" to ("주행에 실패해 멈췄습니다" to "경로를 비우거나 로봇 위치를 확인한 뒤 다시 이동시키세요"),
        "OBSTACLE_STOP" to ("장애물 때문에 멈춰 있습니다" to "장애물이 비켜나면 스스로 다시 출발합니다"),
        "ROS_DOMAIN_CONFLICT" to ("다른 PC 가 같은 ROS 도메인 {domain} 을 쓰고 있습니다 (PC {hosts}대, 노드: {nodes})" to "관리자 설정 → 와이파이의 ROS 도메인에서 로봇마다 다른 번호로 바꾸세요"),
    )
}
