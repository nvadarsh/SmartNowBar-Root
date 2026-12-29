package dev.curtana.smartnowbar.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

object LrclibFetcher {
    data class TimedLine(val timeMs: Long, val text: String)

    private val cache = ConcurrentHashMap<String, List<TimedLine>>()
    private val failedKeys = ConcurrentHashMap.newKeySet<String>()
    private val lrcLineRegex = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?](.*)""")

    fun trackKey(title: String, artist: String): String =
        "${title.trim().lowercase()}|${artist.trim().lowercase()}"

    fun lineForPosition(title: String, artist: String, positionMs: Long): String? {
        val key = trackKey(title, artist)
        val lines = cache[key] ?: return null
        if (lines.isEmpty()) return null
        var best: String? = null
        for (item in lines) {
            if (item.timeMs <= positionMs + 250L) {
                best = item.text
            } else {
                break
            }
        }
        return best ?: lines.firstOrNull()?.text
    }

    suspend fun ensureLoaded(title: String, artist: String, durationMs: Long): Boolean {
        if (title.isBlank()) return false
        val key = trackKey(title, artist)
        if (cache.containsKey(key)) return true
        if (key in failedKeys) return false

        return withContext(Dispatchers.IO) {
            val loaded = fetchDirect(title, artist, durationMs)
                ?: fetchSearch(title, artist)
            if (loaded != null && loaded.isNotEmpty()) {
                cache[key] = loaded
                true
            } else {
                failedKeys.add(key)
                false
            }
        }
    }

    fun isCurrentlyCached(title: String, artist: String): Boolean =
        cache.containsKey(trackKey(title, artist))

    private fun fetchDirect(title: String, artist: String, durationMs: Long): List<TimedLine>? {
        return runCatching {
            val t = URLEncoder.encode(title.trim(), "UTF-8")
            val a = URLEncoder.encode(artist.trim(), "UTF-8")
            val durPart = if (durationMs > 5_000L) "&duration=${durationMs / 1000L}" else ""
            val url = URL("https://lrclib.net/api/get?track_name=$t&artist_name=$a$durPart")
            val body = httpGet(url) ?: return null
            parseBestLyrics(JSONObject(body))
        }.getOrNull()
    }

    private fun fetchSearch(title: String, artist: String): List<TimedLine>? {
        return runCatching {
            val q = URLEncoder.encode("${title.trim()} ${artist.trim()}".trim(), "UTF-8")
            val url = URL("https://lrclib.net/api/search?q=$q")
            val body = httpGet(url) ?: return null
            val arr = JSONArray(body)
            for (i in 0 until minOf(arr.length(), 4)) {
                val parsed = parseBestLyrics(arr.getJSONObject(i))
                if (!parsed.isNullOrEmpty()) return parsed
            }
            null
        }.getOrNull()
    }

    private fun parseBestLyrics(obj: JSONObject): List<TimedLine>? {
        val synced = obj.optString("syncedLyrics", "").trim()
        if (synced.isNotEmpty()) {
            val parsed = parseLrc(synced)
            if (parsed.isNotEmpty()) return parsed
        }
        val plain = obj.optString("plainLyrics", "").trim()
        if (plain.isNotEmpty()) {
            val first = plain.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(12)
                .mapIndexed { idx, s -> TimedLine(idx * 4_500L, s) }
                .toList()
            if (first.isNotEmpty()) return first
        }
        return null
    }

    private fun parseLrc(raw: String): List<TimedLine> {
        val out = ArrayList<TimedLine>()
        raw.lineSequence().forEach { line ->
            val m = lrcLineRegex.find(line) ?: return@forEach
            val min = m.groupValues[1].toLongOrNull() ?: 0L
            val sec = m.groupValues[2].toLongOrNull() ?: 0L
            val fracStr = m.groupValues[3]
            val fracMs = when (fracStr.length) {
                0 -> 0L
                1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                else -> (fracStr.take(3).toLongOrNull() ?: 0L)
            }
            val text = m.groupValues[4].trim()
            if (text.isNotEmpty()) {
                out.add(TimedLine((min * 60L + sec) * 1000L + fracMs, text))
            }
        }
        out.sortBy { it.timeMs }
        return out
    }

    private fun httpGet(url: URL): String? {
        val conn = (url.openConnection() as? HttpURLConnection) ?: return null
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 4_000
            conn.readTimeout = 4_000
            conn.setRequestProperty("User-Agent", "SmartNowBar-Curtana/4.3")
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } finally {
            conn.disconnect()
        }
    }
}
