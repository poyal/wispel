package app.wispel.phone

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun stamp(ms: Long) = if (ms > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
    .format(Date(ms)) else "대기 중"

private fun checkError(e: Exception) = when ((e as? NetworkError)?.status) {
    404, 405 -> "서버를 1.1.0 이상으로 업데이트해 주세요."
    503 -> "서버에 받을 기기가 등록되어 있는지 확인해 주세요."
    401 -> "기기 등록을 확인해 주세요."
    else -> "서버에 연결할 수 없습니다. 연결을 확인해 주세요."
}

@Composable
internal fun DeliveryCheckScreen(relay: Relay, revision: Int) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var rows by remember(relay.id) { mutableStateOf(emptyList<JSONObject>()) }
    var selected by rememberSaveable(relay.id) { mutableStateOf("") }
    var serverVersion by remember { mutableStateOf("확인 중") }
    var error by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val receiver = relay.role == "receive"
    var notifications by remember { mutableStateOf(false) }
    var batteryExempt by remember { mutableStateOf(false) }
    LaunchedEffect(relay.id, refresh, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                notifications = ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
                batteryExempt = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
                try {
                    val data = withContext(Dispatchers.IO) { JSONObject(relay.api("/v1/checks")) }
                    val events = data.getJSONArray("events")
                    rows = withContext(Dispatchers.IO) {
                        val sealed = SealedDelivery(relay)
                        (0 until events.length()).map { sealed.check(events.getJSONObject(it)) }
                    }
                    serverVersion = data.getString("serverVersion")
                    error = ""
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = checkError(e) }
                delay(3000)
            }
        }
    }
    Text(if (receiver) "이 폰에서 시작하면 서버를 거쳐 이 폰으로 시험 알림이 돌아옵니다. 보내기 기기에서 시작한 시험도 여기서 확인할 수 있습니다."
        else "서버를 거쳐 등록된 받는 폰으로 시험 알림을 보냅니다.")
    Button({
        busy = true
        scope.launch {
            try {
                val start = System.currentTimeMillis()
                val result = withContext(Dispatchers.IO) {
                    val n=SealedDelivery(relay).event(java.util.UUID.randomUUID().toString(),start,"kakao","probe")
                    relay.api("/v2/events","POST",n)
                    n
                }
                selected = result.getString("eventId"); actionError = ""; refresh++
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { actionError = checkError(e) }
            finally { busy = false }
        }
    }, enabled = !busy) { Text("시험 알림 보내고 점검") }
    if (error.isNotEmpty()) Text(error)
    if (actionError.isNotEmpty()) Text(actionError)
    val row = if (selected.isEmpty()) rows.firstOrNull() else rows.find { it.optString("eventId") == selected }
    val summary = buildList {
        add("위스펠 " + BuildConfig.VERSION_NAME + " · 서버 " + serverVersion)
        if (receiver) {
            add("직접 수신 · " + relay.prefs.getString("state", "수신 중지"))
            add("마지막 연결 · " + stamp(relay.prefs.getLong("lastConnected", 0)))
            add("알림 권한 · " + if (notifications) "허용" else "꺼짐")
            add("배터리 최적화 · " + if (batteryExempt) "제외됨" else "적용 중")
        }
        if (row != null) {
            add((if (row.optString("route") == "probe") "시험 요청" else "보낸 폰에서 발생") + " · " + stamp(row.optLong("occurredAt")))
            add("서버 접수 · " + stamp(row.optLong("created")))
            add("받는 폰 처리 확인 · " + stamp(row.optLong("ackAt")))
            val outcome = row.optString("outcome")
            val stage = when {
                outcome in outcomes -> outcomes.getValue(outcome)
                row.optLong("ackAt") > 0 -> "표시 결과 미확인"
                row.optString("status") == "expired" -> "전달 기한 만료"
                row.optString("status") == "cancelled" -> "기기 연결 해제로 취소됨"
                else -> "결과 대기 중"
            }
            add("알림 표시 · $stage")
        }
    }
    summary.forEach { Text(it) }
    if (row == null) Text(if (selected.isEmpty()) "최근 전달 기록이 없습니다." else "선택한 기록이 최근 20건에 없습니다.")
    TextButton({
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("위스펠 전달 점검", summary.joinToString("\n")))
    }) { Text("진단 기록 복사") }
    if (receiver) {
        TextButton({ ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)) }) { Text("알림 설정 열기") }
        TextButton({ ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) { Text("배터리 설정 열기") }
    }
    if (rows.isNotEmpty()) {
        Text("최근 전달 20건", style = MaterialTheme.typography.titleMedium)
        rows.forEach { item ->
            val label = if (item.optString("route") == "probe") "시험 알림" else Rules.labels[item.optString("kind")].orEmpty()
            TextButton({ selected = item.getString("eventId") }) { Text(label + " · " + stamp(item.optLong("created"))) }
        }
    }
}
