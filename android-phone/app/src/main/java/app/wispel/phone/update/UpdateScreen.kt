package app.wispel.phone.update

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import app.wispel.phone.BuildConfig
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*

internal object PhoneUpdates {
    private var instance: UpdateController? = null

    @Synchronized
    fun get(context: Context): UpdateController {
        val app = context.applicationContext
        return instance ?: UpdateController(
            BuildConfig.VERSION_NAME, GitHubUpdates(), AndroidUpdatePersistence(app),
            AndroidUpdateDownloads(app), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        ).also { instance = it }
    }
}

@Composable
internal fun UpdateScreen(updates: UpdateController) {
    val context = LocalContext.current
    val state by updates.state.collectAsState()
    val scope = rememberCoroutineScope()
    var installing by rememberSaveable { mutableStateOf<Long?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val granted = context.packageManager.canRequestPackageInstalls()
        updates.installationMessage(installing, if (granted) "설치 버튼을 다시 눌러 주세요." else "이 출처의 앱 설치가 허용되지 않았습니다.")
    }
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        updates.installationMessage(installing, "설치가 완료되지 않았다면 다시 시도할 수 있습니다.")
    }
    LaunchedEffect(updates) {
        while (isActive) {
            val transfer = updates.state.value.transfer
            if (transfer == TransferStatus.DOWNLOADING || transfer == TransferStatus.VERIFYING) {
                updates.refreshDownload()
            }
            delay(700)
        }
    }
    Text("현재 버전 ${updates.installedVersion}")
    val release = state.release
    if (release != null) Text("최신 확인 버전 ${release.version}")
    Text(state.message)
    if (state.checkedAt > 0) Text("마지막 확인 ${DateFormat.getDateTimeInstance().format(Date(state.checkedAt))}")
    OutlinedButton(updates::checkNow, enabled = state.check != CheckStatus.CHECKING) { Text("업데이트 확인") }
    if (release != null && compareVersions(release.version, updates.installedVersion) > 0) {
        val transfer = if (state.transferRelease == release) state.transfer else TransferStatus.NONE
        when (transfer) {
            TransferStatus.DOWNLOADING -> {
                LinearProgressIndicator(progress = { (state.downloaded.toFloat() / state.total.coerceAtLeast(1)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text("${state.downloaded / 1024} / ${state.total / 1024} KB")
                TextButton(updates::cancelDownload) { Text("다운로드 취소") }
            }
            TransferStatus.VERIFYING -> Text("설치 파일 확인 중")
            TransferStatus.READY -> Button({
                scope.launch {
                    val copy = updates.installationCopy() ?: return@launch
                    if (!updates.isInstallationCurrent(copy)) return@launch
                    installing = copy.download.id
                    try {
                        if (context.packageManager.canRequestPackageInstalls())
                            installer.launch(systemInstallerIntent(context, copy.uri.toUri()))
                        else permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
                    } catch (_: android.content.ActivityNotFoundException) {
                        updates.installationMessage(installing, "시스템 설치 화면을 열 수 없습니다.")
                    } catch (_: SecurityException) {
                        updates.installationMessage(installing, "기기의 설치 허용 설정을 확인해 주세요.")
                    }
                }
            }) { Text("${release.version} 업데이트 설치") }
            else -> Button(updates::download) { Text("${release.version} APK 다운로드") }
        }
        if (state.transferMessage.isNotEmpty()) Text(state.transferMessage)
    }
    TextButton({ openExternal(context, release?.pageUrl ?: RELEASES_URL) }) { Text("버전별 변경 내역") }
}
