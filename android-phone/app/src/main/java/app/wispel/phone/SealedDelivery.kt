package app.wispel.phone

import android.util.Base64
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

private fun base64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

private fun bytes(base64: String) = Base64.decode(base64, Base64.NO_WRAP)

private fun validId(id: String) =
    runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

private fun pairSlot(source: String, target: String) = "e2e.$source.$target"

internal class SealedDelivery(private val relay: Relay) {
    private val pin
        get() = relay.prefs.getString("pin", null) ?: error("서버 등록이 필요합니다.")

    private fun key(source: String, target: String): ByteArray {
        require(validId(source) && validId(target))
        val wrapped =
            relay.prefs.getString(pairSlot(source, target), null)
                ?: error("두 폰의 기기 설정에서 암호화 QR을 연결해 주세요.")
        return bytes(relay.unwrap(wrapped))
    }

    fun codeFor(source: String): String =
        synchronized(SealedDelivery::class.java) {
            require(relay.role == "receive" && validId(source) && validId(relay.id))
            val slot = pairSlot(source, relay.id)
            if (!relay.prefs.contains(slot)) {
                val secret = ByteArray(32).also(SecureRandom()::nextBytes)
                check(relay.prefs.edit().putString(slot, relay.wrap(base64(secret))).commit())
            }
            listOf("WISPEL2", pin, source, relay.id, base64(key(source, relay.id)))
                .joinToString("|")
        }

    fun acceptCode(code: String) {
        val parts = code.split('|')
        require(
            relay.role == "send" &&
                parts.size == 5 &&
                parts[0] == "WISPEL2" &&
                parts[1] == pin &&
                parts[2] == relay.id &&
                validId(parts[3]) &&
                bytes(parts[4]).size == 32
        ) {
            "이 폰의 받기 기기에서 표시한 암호화 QR을 스캔해 주세요."
        }
        val old = relay.prefs.getString(pairSlot(relay.id, parts[3]), null)
        require(old == null || relay.unwrap(old) == parts[4]) {
            "이미 확인한 기기의 키와 다릅니다. 기기를 다시 등록해 주세요."
        }
        check(
            relay.prefs
                .edit()
                .putString(pairSlot(relay.id, parts[3]), relay.wrap(parts[4]))
                .putString("e2e.target", parts[3])
                .commit()
        )
    }

    private fun cipher(n: JSONObject, purpose: String, mode: Int, iv: ByteArray): Cipher {
        val s = n.getString("sourceId")
        val t = n.getString("target")
        val e = n.getString("eventId")
        require(validId(e) && (relay.id == s || relay.id == t))
        val aad =
            listOf("WISPEL2", purpose, pin, s, t, e, n.getLong("occurredAt").toString())
                .joinToString("|")
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key(s, t), "AES"), GCMParameterSpec(128, iv))
            updateAAD(aad.toByteArray(Charsets.UTF_8))
        }
    }

    private fun seal(n: JSONObject, purpose: String, data: JSONObject): String {
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val plain = data.toString().toByteArray(Charsets.UTF_8)
        require(plain.size <= 512)
        val padded = ByteArray(512) { 32 }
        plain.copyInto(padded)
        return base64(iv + cipher(n, purpose, Cipher.ENCRYPT_MODE, iv).doFinal(padded))
    }

    private fun open(n: JSONObject, purpose: String, field: String): JSONObject {
        val box = bytes(n.getString(field))
        require(box.size == 540)
        return JSONObject(
            String(
                cipher(n, purpose, Cipher.DECRYPT_MODE, box.copyOfRange(0, 12))
                    .doFinal(box, 12, box.size - 12),
                Charsets.UTF_8,
            )
        )
    }

    fun event(id: String, at: Long, kind: String, route: String, preview: NoticePreview? = null): JSONObject {
        val target =
            if (relay.role == "receive" && route == "probe") {
                codeFor(relay.id)
                relay.id
            } else relay.prefs.getString("e2e.target", null) ?: error("받는 폰의 암호화 QR을 먼저 스캔해 주세요.")
        val n =
            json("sourceId" to relay.id, "target" to target, "eventId" to id, "occurredAt" to at)
        n.put(
            "box",
            seal(
                n,
                "event",
                json(
                    "kind" to kind,
                    "route" to route,
                    "sourceName" to relay.prefs.getString("name", "위스펠").orEmpty(),
                ).also { preview?.addTo(it) },
            ),
        )
        return n
    }

    fun read(n: JSONObject): JSONObject {
        val data = open(n, "event", "box")
        require(
            data.getString("kind") in Rules.labels &&
                data.getString("route") in setOf("probe", "mirror", "automation")
        )
        return JSONObject(n.toString()).apply {
            for (field in listOf("kind", "route", "sourceName")) put(field, data.getString(field))
            for (field in listOf("previewTitle", "previewBody")) put(field, data.optString(field, ""))
        }
    }

    fun receipt(n: JSONObject, outcome: String) = seal(n, "receipt", json("outcome" to outcome))

    fun check(n: JSONObject): JSONObject {
        if (n.isNull("box")) return n.apply { remove("outcome") }
        return runCatching {
                val decoded = read(n)
                decoded.remove("outcome")
                if (!n.isNull("receipt"))
                    decoded.put("outcome", open(n, "receipt", "receipt").getString("outcome"))
                decoded
            }
            .getOrElse {
                n.apply {
                    remove("outcome")
                    put("kind", "")
                    put("route", "")
                }
            }
    }
}
