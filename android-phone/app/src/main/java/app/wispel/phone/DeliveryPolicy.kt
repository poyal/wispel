package app.wispel.phone

import android.content.SharedPreferences
import java.time.ZonedDateTime

data class QuietWindow(val days: Set<Int>, val start: Int, val end: Int) {
    fun contains(time: ZonedDateTime): Boolean {
        val minute = time.hour * 60 + time.minute
        val today = time.dayOfWeek.value
        if (start == end) return today in days
        if (start < end) return today in days && minute in start until end
        return (today in days && minute >= start) ||
            (time.minusDays(1).dayOfWeek.value in days && minute < end)
    }
}

internal val allWeek = (1..7).map { it.toString() }.toSet()
internal val routeLabels = mapOf("automation" to "자동화", "mirror" to "앱 알림 전달")
internal val outcomes = mapOf(
    "posted" to "시스템 알림 게시됨", "quiet" to "조용한 시간",
    "pause" to "잠시 쉬기", "permission" to "앱 알림 권한 꺼짐", "channel" to "알림 채널 꺼짐",
    "kind" to "종류별 수신 꺼짐", "source" to "기기별 수신 꺼짐", "expired" to "유효 시간 지남",
    "route" to "선택하지 않은 전달 경로", "unknown" to "표시 결과 미확인",
)

internal fun SharedPreferences.deliveryOutcome(source: String, kind: String, route: String,
    occurred: Long, time: ZonedDateTime, permission: Boolean, channel: Boolean): String {
    val now = time.toInstant().toEpochMilli()
    val choice = getString("route.$source.$kind", null)
    if (route in routeLabels && choice in routeLabels && route != choice) return "route"
    if (!Rules.valid(occurred, now)) return "expired"
    if (!getBoolean("allow.$kind", true)) return "kind"
    if (!getBoolean("allow.$source.$kind", true)) return "source"
    if (getLong("pause", 0) > now) return "pause"
    if (getBoolean("quiet.enabled", false) && getBoolean("quiet.apply.$source", true) &&
        !getBoolean("quiet.except.$kind", false) && !getBoolean("quiet.except.$source.$kind", false)) {
        val days = getStringSet("quiet.days", allWeek).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()
        if (QuietWindow(days, getInt("quiet.start", 1320), getInt("quiet.end", 420)).contains(time))
            return "quiet"
    }
    if (!permission) return "permission"
    if (!channel) return "channel"
    return "posted"
}
