package ai.arena.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists the session between launches:
 *  - the last URL that was open (so the app re-opens where the user left off)
 *  - the scroll position for each visited URL, including nested scroll containers
 *
 * Cookies and web storage are handled by the WebView itself (see MainActivity),
 * this class only deals with the "last position" part.
 *
 * All calls happen on the main thread; writes are debounced so continuous scrolling
 * never turns into continuous disk I/O.
 */
class SessionStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    private var positionsCache: JSONObject? = null
    private var writeScheduled = false

    private val flushRunnable = Runnable {
        writeScheduled = false
        persistPositions()
    }

    fun lastUrl(): String? = prefs.getString(KEY_LAST_URL, null)

    fun saveLastUrl(url: String) {
        if (!url.startsWith("http")) return
        if (prefs.getString(KEY_LAST_URL, null) == url) return
        prefs.edit().putString(KEY_LAST_URL, url).apply()
    }

    fun scrollFor(url: String): JSONObject? {
        if (url.isEmpty()) return null
        return positions().optJSONObject(trimHash(url))
    }

    fun saveScroll(url: String, y: Float, x: Float, scrollers: JSONArray?) {
        if (url.isEmpty()) return
        val key = trimHash(url)
        val positions = positions()

        val scrollerCount = scrollers?.length() ?: 0
        if (y < MIN_MEANINGFUL_SCROLL && scrollerCount == 0) {
            if (positions.has(key)) {
                positions.remove(key)
                scheduleWrite()
            }
            return
        }

        val previous = positions.optJSONObject(key)
        if (previous != null &&
            previous.optDouble("y", -1.0) == y.toDouble() &&
            previous.optDouble("x", -1.0) == x.toDouble() &&
            previous.optJSONArray("s")?.toString() == scrollers?.toString()
        ) {
            return
        }

        positions.put(key, JSONObject().apply {
            put("t", System.currentTimeMillis())
            put("y", y.toDouble())
            put("x", x.toDouble())
            put("s", scrollers ?: JSONArray())
        })
        scheduleWrite()
    }

    fun clearPosition(url: String) {
        val positions = positions()
        if (positions.remove(trimHash(url)) != null) scheduleWrite()
    }

    /** Writes everything that is still pending. Called when the app leaves the foreground. */
    fun flush() {
        main.removeCallbacks(flushRunnable)
        writeScheduled = false
        persistPositions()
    }

    private fun positions(): JSONObject {
        positionsCache?.let { return it }
        val raw = prefs.getString(KEY_POSITIONS, null)
        val parsed = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        positionsCache = parsed
        return parsed
    }

    private fun scheduleWrite() {
        if (writeScheduled) return
        writeScheduled = true
        main.postDelayed(flushRunnable, WRITE_DELAY_MS)
    }

    private fun persistPositions() {
        val positions = positionsCache ?: return
        prune(positions)
        prefs.edit().putString(KEY_POSITIONS, positions.toString()).apply()
    }

    /** Keeps the store small: only the [MAX_ENTRIES] most recent URLs survive. */
    private fun prune(positions: JSONObject) {
        val keys = positions.keys().asSequence().toList()
        if (keys.size <= MAX_ENTRIES) return

        val byAge = keys
            .map { key -> key to positions.optJSONObject(key)?.optLong("t", 0L).orZero() }
            .sortedBy { it.second }

        val drop = byAge.size - KEEP_ENTRIES
        for (i in 0 until drop) {
            positions.remove(byAge[i].first)
        }
    }

    private fun Long?.orZero(): Long = this ?: 0L

    private fun trimHash(url: String): String = url.substringBefore('#')

    private companion object {
        const val PREFS = "arena.session"
        const val KEY_LAST_URL = "last_url"
        const val KEY_POSITIONS = "positions.v1"
        const val MIN_MEANINGFUL_SCROLL = 8f
        const val MAX_ENTRIES = 150
        const val KEEP_ENTRIES = 100
        const val WRITE_DELAY_MS = 1200L
    }
}