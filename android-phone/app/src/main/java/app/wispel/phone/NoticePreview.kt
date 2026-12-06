package app.wispel.phone

import org.json.JSONObject

internal class NoticePreview(heading: CharSequence?, text: CharSequence?) {
    val title = compact(heading, 40)
    val body = compact(text, 150)

    fun addTo(data: JSONObject) {
        // Reserve room for the message even when the sender uses a long display name.
        fit(data, "previewTitle", title, 350)
        fit(data, "previewBody", body, 512)
    }

    private fun fit(data: JSONObject, key: String, value: String, bytes: Int) {
        var end = value.length
        while (end > 0) {
            data.put(key, if (end == value.length) value else value.substring(0, end) + "…")
            if (data.toString().toByteArray(Charsets.UTF_8).size <= bytes) return
            end = value.offsetByCodePoints(end, -1)
        }
        data.remove(key)
    }

    private fun compact(raw: CharSequence?, limit: Int): String {
        val value = raw?.toString().orEmpty().trim().replace(Regex("\\s+"), " ")
        if (value.codePointCount(0, value.length) <= limit) return value
        return value.substring(0, value.offsetByCodePoints(0, limit - 1)) + "…"
    }
}
