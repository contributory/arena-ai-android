package ai.arena.app

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Host side of the small message protocol spoken by [InjectedScripts.DOCUMENT_START]. */
interface BridgeHost {
    fun currentPageUrl(): String?
    fun onBridgeUrl(url: String)
    fun onBridgeScroll(url: String, y: Float, x: Float, scrollers: JSONArray)
    fun onBridgeTheme(scheme: String, background: String, themeColor: String)
    fun onBridgeReload()
}

class Bridge(private val host: BridgeHost) {

    fun handle(raw: String, origin: Uri?) {
        if (raw.isEmpty() || raw.length > MAX_MESSAGE_CHARS) return

        // Never trust a message just because it was delivered: only pages served
        // from arena.ai (and its subdomains) may drive the host side.
        val source = origin ?: host.currentPageUrl()?.let { Uri.parse(it) }
        if (!isSiteUrl(source)) return

        val message = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (message.optInt("v", 0) != VERSION) return

        when (message.optString("type")) {
            "scroll" -> {
                val url = sanitizeUrl(message.optString("url")) ?: host.currentPageUrl() ?: return
                val y = message.optDouble("y", 0.0).toFloat().coerceIn(0f, MAX_SCROLL)
                val x = message.optDouble("x", 0.0).toFloat().coerceIn(0f, MAX_SCROLL)
                host.onBridgeScroll(url, y, x, sanitizeScrollers(message.optJSONArray("scrollers")))
            }

            "url" -> sanitizeUrl(message.optString("url"))?.let(host::onBridgeUrl)

            "theme" -> host.onBridgeTheme(
                message.optString("scheme"),
                message.optString("bg"),
                message.optString("themeColor")
            )

            "reload" -> host.onBridgeReload()
        }
    }

    private fun sanitizeScrollers(source: JSONArray?): JSONArray {
        val result = JSONArray()
        if (source == null) return result

        val count = minOf(source.length(), MAX_SCROLLERS)
        for (i in 0 until count) {
            val item = source.optJSONObject(i) ?: continue
            val selector = item.optString("sel").take(MAX_SELECTOR_CHARS)
            val top = item.optDouble("top", 0.0).toFloat().coerceIn(0f, MAX_SCROLL)
            val ratio = item.optDouble("ratio", 0.0).toFloat().coerceIn(0f, 1f)
            if (top <= 0f && ratio <= 0f) continue
            result.put(JSONObject().apply {
                put("sel", selector)
                put("top", top.toDouble())
                put("ratio", ratio.toDouble())
            })
        }
        return result
    }

    private fun sanitizeUrl(value: String): String? {
        if (value.isEmpty()) return null
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return null
        return if (isSiteUrl(uri)) uri.toString() else null
    }

    private companion object {
        const val VERSION = 1
        const val MAX_MESSAGE_CHARS = 64 * 1024
        const val MAX_SCROLLERS = 3
        const val MAX_SELECTOR_CHARS = 512
        const val MAX_SCROLL = 10_000_000f

        fun isSiteUrl(uri: Uri?): Boolean {
            if (uri == null) return false
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return false
            val host = uri.host?.lowercase() ?: return false
            return host == "arena.ai" || host.endsWith(".arena.ai")
        }
    }
}