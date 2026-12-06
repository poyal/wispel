package app.wispel.phone

import android.app.TimePickerDialog
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun QuietSettings(p: SharedPreferences, peers: List<Pair<String, String>>, revision: Int) {
    val ctx = LocalContext.current
    val enabled = p.getBoolean("quiet.enabled", false)
    Toggle("조용한 시간 사용", enabled) { p.edit().putBoolean("quiet.enabled", it).apply() }
    if (!enabled) return
    Text("선택한 요일의 현지 시간에 알림을 숨깁니다. 기록 보관을 켜 두면 최근 알림에서 확인할 수 있습니다.")
    val days = p.getStringSet("quiet.days", allWeek).orEmpty()
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        listOf("월","화","수","목","금","토","일").forEachIndexed { ix, label ->
            val day = (ix+1).toString()
            val selected = day in days
            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                .toggleable(selected, role = Role.Checkbox) { on ->
                    p.edit().putStringSet("quiet.days", if (on) days+day else days-day).apply()
                }, contentAlignment = Alignment.Center) { Text(label) }
        }
    }
    if (days.isEmpty()) Text("적용할 요일을 선택하세요.")
    val start = p.getInt("quiet.start", 1320)
    val end = p.getInt("quiet.end", 420)
    Toggle("하루 종일", start == end) {
        p.edit().putInt("quiet.end", if (it) start else (start + 9 * 60) % 1440).apply()
    }
    if (start != end) {
        listOf(Triple("시작", "quiet.start", start), Triple("종료", "quiet.end", end)).forEach { (label, key, time) ->
            OutlinedButton({
                TimePickerDialog(ctx, { _, hour, min -> p.edit().putInt(key, hour*60+min).apply() },
                    time/60, time%60, true).show()
            }) { Text("%s %02d:%02d".format(label, time/60, time%60)) }
        }
        if (end < start) Text("선택한 요일에 시작해 다음 날 종료합니다.")
    }
    Text("모든 기기에 적용할 예외", style = MaterialTheme.typography.titleMedium)
    Rules.labels.forEach { (kind, label) -> prefToggle(p, "quiet.except.$kind", "$label 예외") }
    peers.forEach { (id, name) ->
        Text(name, style = MaterialTheme.typography.titleMedium)
        prefToggle(p, "quiet.apply.$id", "이 기기에 조용한 시간 적용", true)
        if (p.getBoolean("quiet.apply.$id", true)) {
            var expanded by remember(id) { mutableStateOf(false) }
            TextButton({ expanded = !expanded }) { Text("$name 예외 선택") }
            if (expanded) Rules.labels.forEach { (kind, label) ->
                prefToggle(p, "quiet.except.$id.$kind", "$name · $label 예외")
            }
        }
    }
}

@Composable
private fun prefToggle(p: SharedPreferences, key: String, label: String, default: Boolean = false) {
    // Read in the parent composition as preferences are external to Compose.
    var value by remember(p, key) { mutableStateOf(p.getBoolean(key, default)) }
    Toggle(label, value) { value = it; p.edit().putBoolean(key, it).apply() }
}

@Composable
internal fun RouteSettings(p: SharedPreferences, peers: List<Pair<String, String>>, revision: Int) {
    Text("같은 기기에서 같은 종류를 두 경로로 보내면 한 경로를 선택할 수 있습니다. 선택은 다음 수신부터 적용됩니다.")
    if (peers.isEmpty()) Text("등록된 보내기 기기가 없습니다.")
    peers.forEach { (id, name) ->
        Text(name, style = MaterialTheme.typography.titleMedium)
        var selected by remember(id) { mutableStateOf("sms") }
        var menu by remember { mutableStateOf(false) }
        Box {
            OutlinedButton({ menu = true }) { Text(Rules.labels.getValue(selected) + " 경로 선택") }
            DropdownMenu(menu, { menu = false }) {
                Rules.labels.forEach { (kind, label) -> DropdownMenuItem({ Text(label) },
                    { selected = kind; menu = false }) }
            }
        }
        val conflicts = Rules.labels.filterKeys { p.getStringSet("seenRoute.$id.$it", emptySet()).orEmpty().size > 1 }
        conflicts.forEach { (kind, label) ->
            TextButton({ selected = kind }) { Text("$label · 두 경로 감지") }
        }
        val seen = p.getStringSet("seenRoute.$id.$selected", emptySet()).orEmpty()
        Text("수신한 경로 · " + seen.mapNotNull { routeLabels[it] }.sorted().joinToString(", ").ifEmpty { "아직 없음" })
        val key = "route.$id.$selected"
        val choice = p.getString(key, "")
        listOf("" to "모든 경로 받기", "automation" to "자동화만 받기", "mirror" to "앱 알림 전달만 받기").forEach { (value, label) ->
            FilterChip(choice == value, { p.edit().putString(key, value).apply() }, { Text(label) })
        }
    }
}
