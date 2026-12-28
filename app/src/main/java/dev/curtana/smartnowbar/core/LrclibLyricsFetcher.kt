package dev.curtana.smartnowbar.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Fetches time-synced LRC lyrics from the open LRCLIB public API (https://lrclib.net/docs).
 * - Identifies the client with a descriptive User-Agent header per LRCLIB guidelines.
 * - Uses in-memory bounded caching (hits + misses) so playback never spams requests.
 * - Respects HTTP 429 Retry-After backoff and checks Content-Type before JSON parsing.
 */
object LrclibLyricsFetcher {
    private const val BASE_URL = "https://lrclib.net"
    private const val USER_AGENT = "SmartNowBar/4.2.0 (https://github.com/nvadarsh/SmartNowBar-Root)"
    private const val MAX_CACHE_ENTRIES = 40

    private val lrcLineRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?](.*)""")
    private val bracketNoiseRegex = Regex(
        """[\[(](?:official|lyric|lyrics|audio|video|4k|60\s*fps|hd|visualizer|mv|prod\.|feat\.|ft\.)[^\]\)]*[\])]""",
        RegexOption.IGNORE_CASE
    )
    private val trailingNoiseRegex = Regex(
        """\s*(?:\||~|\bft\.|\bfeat\.).*$""",
        RegexOption.IGNORE_CASE
    )
    private val artistSplitRegex = Regex(
        """[,&•/]|\b(?:feat\.?|ft\.?|x)\b""",
        RegexOption.IGNORE_CASE
    )
    private val multiSpaceRegex = Regex("""\s+""")

    private val cache = ConcurrentHashMap<String, CachedResult>()

    @Volatile
    private var rateLimitedUntilMs: Long = 0L

    private data class CachedResult(val bundle: SyncedLyricsBundle?)

    fun buildTrackKey(packageName: String, title: String, artist: String, durationMs: Long): String {
        val durSec = (durationMs / 1000L).coerceAtLeast(0L)
        return "${packageName.trim()}|${title.trim().lowercase()}|${artist.trim().lowercase()}|$durSec"
    }

    suspend fun fetchForTrack(
        trackKey: String,
        rawTitle: String,
        rawArtist: String,
        durationMs: Long
    ): SyncedLyricsBundle? = withContext(Dispatchers.IO) {
        if (rawTitle.isBlank()) return@withContext null

        cache[trackKey]?.let { return@withContext it.bundle }

        val now = System.currentTimeMillis()
        if (now < rateLimitedUntilMs) return@withContext null

        val durationSec = (durationMs / 1000L).toInt().coerceAtLeast(0)
        val cleanTitle = cleanTitleForSearch(rawTitle)
        val primaryArtist = primaryArtistForSearch(rawArtist)

        // 1. Exact /api/get lookup when artist is known
        var found: SyncedLyricsBundle? = null
        if (rawArtist.isNotBlank()) {
            val getUrl = buildString {
                append("$BASE_URL/api/get?track_name=").append(enc(cleanTitle))
                append("&artist_name=").append(enc(primaryArtist))
                if (durationSec > 0) append("&duration=").append(durationSec)
            }
            found = fetchJsonObject(getUrl)?.let { parseRecord(it, trackKey) }
        }

        // 2. Fallback /api/search with cleaned title + primary artist (helps YT Music edits)
        if (found == null || !found.isSynced) {
            val query = listOf(cleanTitle, primaryArtist).filter { it.isNotBlank() }.joinToString(" ")
            val searchUrl = "$BASE_URL/api/search?q=${enc(query)}"
            val candidate = fetchJsonArray(searchUrl)?.let { pickBestSearchMatch(it, trackKey, durationSec) }
            if (candidate != null && (candidate.isSynced || found == null)) {
                found = candidate
            }
        }

        // 3. Last-resort search using cleaned title alone (useful for multi-artist regional tracks)
        if (found == null && cleanTitle.length >= 3) {
            val titleOnlyUrl = "$BASE_URL/api/search?track_name=${enc(cleanTitle)}"
            found = fetchJsonArray(titleOnlyUrl)?.let { pickBestSearchMatch(it, trackKey, durationSec) }
        }

        if (cache.size >= MAX_CACHE_ENTRIES) {
            cache.clear()
        }
        cache[trackKey] = CachedResult(found)
        found
    }

    private fun cleanTitleForSearch(title: String): String {
        val stripped = title
            .replace(bracketNoiseRegex, " ")
            .replace(trailingNoiseRegex, "")
            .replace(multiSpaceRegex, " ")
            .trim()
        return stripped.ifBlank { title.trim() }
    }

    private fun primaryArtistForSearch(artist: String): String {
        if (artist.isBlank()) return ""
        return artist
            .split(artistSplitRegex)
            .firstOrNull()
            ?.trim()
            .orEmpty()
            .ifBlank { artist.trim() }
    }

    private fun pickBestSearchMatch(
        arr: JSONArray,
        trackKey: String,
        targetDurationSec: Int
    ): SyncedLyricsBundle? {
        var bestSynced: Pair<Int, SyncedLyricsBundle>? = null
        var bestPlain: SyncedLyricsBundle? = null

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val bundle = parseRecord(obj, trackKey) ?: continue
            val recDur = obj.optDouble("duration", -1.0).toInt()
            val diff = if (targetDurationSec > 0 && recDur > 0) abs(recDur - targetDurationSec) else 25

            if (bundle.isSynced) {
                if (bestSynced == null || diff < bestSynced.first) {
                    bestSynced = diff to bundle
                }
            } else if (bestPlain == null && diff <= 20) {
                bestPlain = bundle
            }
        }
        return bestSynced?.second ?: bestPlain
    }

    private fun parseRecord(obj: JSONObject, trackKey: String): SyncedLyricsBundle? {
        if (obj.optBoolean("instrumental", false)) return null
        val syncedRaw = obj.optString("syncedLyrics", "").takeIf { it.isNotBlank() && it != "null" }
        if (syncedRaw != null) {
            val parsed = parseLrcLines(syncedRaw)
            if (parsed.isNotEmpty()) {
                return SyncedLyricsBundle(
                    trackKey = trackKey,
                    lines = parsed,
                    isSynced = true,
                    source = "LRCLIB"
                )
            }
        }
        val plainRaw = obj.optString("plainLyrics", "").takeIf { it.isNotBlank() && it != "null" }
        if (plainRaw != null) {
            val firstLine = plainRaw.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }
            if (firstLine != null) {
                return SyncedLyricsBundle(
                    trackKey = trackKey,
                    lines = listOf(TimedLyricLine(0L, firstLine)),
                    isSynced = false,
                    source = "LRCLIB"
                )
            }
        }
        return null
    }

    private fun parseLrcLines(raw: String): List<TimedLyricLine> {
        val result = ArrayList<TimedLyricLine>()
        raw.lineSequence().forEach { line ->
            val m = lrcLineRegex.find(line) ?: return@forEach
            val min = m.groupValues[1].toLongOrNull() ?: return@forEach
            val sec = m.groupValues[2].toLongOrNull() ?: return@forEach
            val fracStr = m.groupValues[3]
            val fracMs = when (fracStr.length) {
                0 -> 0L
                1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                else -> fracStr.take(3).toLongOrNull() ?: 0L
            }
            val text = m.groupValues[4].trim()
            if (text.isNotEmpty()) {
                val timeMs = (min * 60_000L) + (sec * 1_000L) + fracMs
                result.add(TimedLyricLine(timeMs, text))
            }
        }
        return result.sortedBy { it.timeMs }
    }

    private fun fetchJsonObject(urlStr: String): JSONObject? {
        val body = httpGet(urlStr) ?: return null
        return runCatching { JSONObject(body) }.getOrNull()
    }

    private fun fetchJsonArray(urlStr: String): JSONArray? {
        val body = httpGet(urlStr) ?: return null
        return runCatching { JSONArray(body) }.getOrNull()
    }

    private fun httpGet(urlStr: String): String? {
        val conn = runCatching {
            URL(urlStr).openConnection() as HttpURLConnection
        }.getOrNull() ?: return null
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 5_000
            conn.readTimeout = 6_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")

            val code = conn.responseCode
            if (code == 429) {
                val retrySec = conn.getHeaderField("Retry-After")?.toLongOrNull() ?: 30L
                rateLimitedUntilMs = System.currentTimeMillis() + (retrySec.coerceIn(5L, 120L) * 1_000L)
                return null
            }
            if (code != 200) return null
            val contentType = conn.contentType.orEmpty()
            if (!contentType.contains("json", ignoreCase = true)) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
