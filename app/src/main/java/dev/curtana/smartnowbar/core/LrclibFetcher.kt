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

    private const val RETRY_NOT_FOUND_MS = 120_000L
    private const val RETRY_TRANSIENT_MS = 20_000L

    private val cache = ConcurrentHashMap<String, List<TimedLine>>()
    private val retryAfterMs = ConcurrentHashMap<String, Long>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val lrcLineRegex = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?](.*)""")
    private val suffixNoiseRegex = Regex("""\s*(?:\([^)]*\)|\[[^]]*])|\s*[|\u2022\u2014].*$""")
    private val primaryArtistSplitRegex = Regex("""\s*(?:,|&|\bfeat\.?\b|\bft\.?\b|\bx\b)\s*""", RegexOption.IGNORE_CASE)

    fun trackKey(title: String, artist: String): String =
        "${title.trim().lowercase()}|${artist.trim().lowercase()}"

    fun isCurrentlyCached(title: String, artist: String): Boolean =
        cache.containsKey(trackKey(title, artist))

    fun shouldAttemptFetch(title: String, artist: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (title.isBlank()) return false
        val key = trackKey(title, artist)
        if (cache.containsKey(key) || key in inFlightKeys) return false
        val nextTry = retryAfterMs[key] ?: 0L
        return nowMs >= nextTry
    }

    fun lineForPosition(title: String, artist: String, positionMs: Long): String? =
        linesForPosition(title, artist, positionMs)?.first

    /**
     * Returns (currentLine, nextLine) for the active playback position.
     */
    fun linesForPosition(title: String, artist: String, positionMs: Long): Pair<String, String?>? {
        val key = trackKey(title, artist)
        val lines = cache[key] ?: return null
        if (lines.isEmpty()) return null

        var idx = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= positionMs + 300L) {
                idx = i
            } else {
                break
            }
        }
        val activeIdx = if (idx >= 0) idx else 0
        val current = lines[activeIdx].text
        val next = lines.getOrNull(activeIdx + 1)?.text?.takeIf { it.isNotBlank() && it != current }
        return current to next
    }

    suspend fun ensureLoaded(title: String, artist: String, durationMs: Long): Boolean {
        if (title.isBlank()) return false
        val key = trackKey(title, artist)
        if (cache.containsKey(key)) return true
        if (!inFlightKeys.add(key)) return false

        return try {
            withContext(Dispatchers.IO) {
                val cleanTitle = cleanQueryTitle(title)
                val primaryArtist = artist.split(primaryArtistSplitRegex).firstOrNull()?.trim().orEmpty()

                var hadTransientError = false
                val attempts = LinkedHashSet<Pair<String, String>>().apply {
                    add(title.trim() to artist.trim())
                    if (cleanTitle.isNotBlank()) add(cleanTitle to artist.trim())
                    if (cleanTitle.isNotBlank() && primaryArtist.isNotBlank()) add(cleanTitle to primaryArtist)
                    if (cleanTitle.isNotBlank()) add(cleanTitle to "")
                }

                var loaded: List<TimedLine>? = null
                for ((t, a) in attempts) {
                    val direct = fetchDirect(t, a, durationMs)
                    if (direct.networkError) hadTransientError = true
                    if (!direct.lines.isNullOrEmpty()) {
                        loaded = direct.lines
                        break
                    }
                    val search = fetchSearch(t, a)
                    if (search.networkError) hadTransientError = true
                    if (!search.lines.isNullOrEmpty()) {
                        loaded = search.lines
                        break
                    }
                }

                if (!loaded.isNullOrEmpty()) {
                    cache[key] = loaded
                    retryAfterMs.remove(key)
                    true
                } else {
                    val delayMs = if (hadTransientError) RETRY_TRANSIENT_MS else RETRY_NOT_FOUND_MS
                    retryAfterMs[key] = System.currentTimeMillis() + delayMs
                    false
                }
            }
        } finally {
            inFlightKeys.remove(key)
        }
    }

    private fun cleanQueryTitle(raw: String): String {
        val stripped = raw.replace(suffixNoiseRegex, " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return stripped.ifBlank { raw.trim() }
    }

    private data class FetchResult(val lines: List<TimedLine>?, val networkError: Boolean)

    private fun fetchDirect(title: String, artist: String, durationMs: Long): FetchResult {
        if (title.isBlank() || artist.isBlank()) return FetchResult(null, false)
        return runCatching {
            val t = URLEncoder.encode(title.trim(), "UTF-8")
            val a = URLEncoder.encode(artist.trim(), "UTF-8")
            val durPart = if (durationMs > 5_000L) "&duration=${durationMs / 1000L}" else ""
            val url = URL("https://lrclib.net/api/get?track_name=$t&artist_name=$a$durPart")
            val resp = httpGet(url)
            if (resp.body == null) return@runCatching FetchResult(null, resp.transientError)
            FetchResult(parseBestLyrics(JSONObject(resp.body)), false)
        }.getOrElse { FetchResult(null, true) }
    }

    private fun fetchSearch(title: String, artist: String): FetchResult {
        if (title.isBlank()) return FetchResult(null, false)
        return runCatching {
            val q = URLEncoder.encode("${title.trim()} ${artist.trim()}".trim(), "UTF-8")
            val url = URL("https://lrclib.net/api/search?q=$q")
            val resp = httpGet(url)
            if (resp.body == null) return@runCatching FetchResult(null, resp.transientError)
            val arr = JSONArray(resp.body)
            for (i in 0 until minOf(arr.length(), 5)) {
                val parsed = parseBestLyrics(arr.getJSONObject(i))
                if (!parsed.isNullOrEmpty()) return@runCatching FetchResult(parsed, false)
            }
            FetchResult(null, false)
        }.getOrElse { FetchResult(null, true) }
    }

    private fun parseBestLyrics(obj: JSONObject): List<TimedLine>? {
        val synced = obj.optString("syncedLyrics", "").trim()
        if (synced.isNotEmpty() && synced != "null") {
            val parsed = parseLrc(synced)
            if (parsed.isNotEmpty()) return parsed
        }
        val plain = obj.optString("plainLyrics", "").trim()
        if (plain.isNotEmpty() && plain != "null") {
            val lines = plain.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(30)
                .mapIndexed { idx, s -> TimedLine(idx * 4_500L, s) }
                .toList()
            if (lines.isNotEmpty()) return lines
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

    private data class HttpResp(val body: String?, val transientError: Boolean)

    private fun httpGet(url: URL): HttpResp {
        val conn = (url.openConnection() as? HttpURLConnection) ?: return HttpResp(null, true)
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            conn.setRequestProperty("User-Agent", "SmartNowBar-Curtana/4.4")
            val code = conn.responseCode
            when {
                code in 200..299 -> HttpResp(conn.inputStream.bufferedReader().use { it.readText() }, false)
                code == 404 -> HttpResp(null, false)
                else -> HttpResp(null, true)
            }
        } catch (_: Throwable) {
            HttpResp(null, true)
        } finally {
            conn.disconnect()
        }
    }
}
