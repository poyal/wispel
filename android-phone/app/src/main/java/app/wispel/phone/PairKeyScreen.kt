package app.wispel.phone

import android.app.Activity
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
internal fun PairKeyScreen(relay: Relay, peers: List<Pair<String, String>>) {
    val keys = remember(relay) { SealedDelivery(relay) }
    var code by remember(relay.id) { mutableStateOf("") }
    var status by remember(relay.id) { mutableStateOf("") }
    val scan =
        rememberLauncherForActivityResult(ScanContract()) { result ->
            result.contents?.let {
                status =
                    runCatching {
                            keys.acceptCode(it)
                            "암호화 연결 완료"
                        }
                        .getOrElse { "이 폰과 연결할 받는 기기의 QR을 확인해 주세요." }
            }
        }
    Text("기기 간 암호화", style = MaterialTheme.typography.titleMedium)
    if (relay.role == "receive") {
        Text("보내는 폰으로 해당 기기의 암호화 QR을 직접 스캔하세요.")
        peers
            .filter { it.first != relay.id }
            .forEach { (id, name) ->
                TextButton({ code = keys.codeFor(id) }) { Text("$name · 암호화 QR 표시") }
            }
    } else {
        Text(if (relay.prefs.contains("e2e.target")) "암호화 연결됨" else "받는 폰의 기기 설정에서 암호화 QR을 열어 주세요.")
        TextButton({
            scan.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setBarcodeImageEnabled(false)
                    .setBeepEnabled(false)
                    .setPrompt("받는 폰의 암호화 QR")
            )
        }) {
            Text("암호화 QR 스캔")
        }
    }
    if (status.isNotEmpty()) Text(status)
    if (code.isNotEmpty()) {
        val window = (LocalContext.current as Activity).window
        DisposableEffect(window) {
            val wasSecure = window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { if (!wasSecure) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
        val bitmap =
            remember(code) {
                val m = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 640, 640)
                val pixels =
                    IntArray(m.width * m.height) { i ->
                        if (m[i % m.width, i / m.width]) android.graphics.Color.BLACK
                        else android.graphics.Color.WHITE
                    }
                Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888)
                    .asImageBitmap()
            }
        AlertDialog(
            onDismissRequest = { code = "" },
            title = { Text("두 폰에서만 공유하는 키") },
            text = { Image(bitmap, "암호화 연결 QR", Modifier.size(240.dp)) },
            confirmButton = { TextButton({ code = "" }) { Text("닫기") } },
            properties =
                androidx.compose.ui.window.DialogProperties(
                    securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn
                ),
        )
    }
}
