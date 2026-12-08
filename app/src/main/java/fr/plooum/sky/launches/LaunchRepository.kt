// Fetches the launches from Launch Library 2 and keeps them in a local file. Adapted from fetch_launches and the
// sky_cache of the Plooum website's backend (backend/plooum/sky.py): here the phone calls LL2 itself.
// LL2 allows 15 requests per hour without a key; one refresh makes 2, and refresh() never runs more than once an
// hour after a success, nor more than once every 10 minutes after a failure (at most 12 requests per hour).
package fr.plooum.sky.launches

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.temporal.ChronoUnit

class LaunchRepository(
    private val file: File,
    private val get: (String) -> String = ::httpGet,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _cache = MutableStateFlow<LaunchCache?>(null)

    /** null until the file was read; then the cache (empty lists and null fetchedAt before the first success). */
    val cache: StateFlow<LaunchCache?> = _cache.asStateFlow()

    /** Reads the file once. */
    suspend fun load(): LaunchCache = mutex.withLock { loadLocked() }

    private suspend fun loadLocked(): LaunchCache {
        _cache.value?.let { return it }
        val c = withContext(Dispatchers.IO) {
            try {
                if (file.exists()) JSON.decodeFromString(LaunchCache.serializer(), file.readText()) else LaunchCache()
            } catch (e: Exception) {
                LaunchCache()
            }
        }
        _cache.value = c
        return c
    }

    /** Whether a refresh would fetch now. */
    fun due(c: LaunchCache, now: Long = clock()): Boolean {
        val fetched = parseInstant(c.fetchedAt)?.toEpochMilli() ?: 0L
        return now - fetched >= MIN_INTERVAL_MS && now - c.attemptedAt >= RETRY_INTERVAL_MS
    }

    /**
     * Fetches the next launches and those of the last 24 h, unless it is too early (see the file header).
     * A failure keeps the previous launches. Returns true when new data was stored.
     */
    suspend fun refresh(): Boolean = mutex.withLock {
        val old = loadLocked()
        val now = clock()
        if (!due(old, now)) return false
        val fresh = withContext(Dispatchers.IO) {
            try {
                val since = Instant.ofEpochMilli(now).minus(24, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)
                val upcoming = normalizeResults(Json.parseToJsonElement(get("$LL2/upcoming/?limit=$UPCOMING_LIMIT&mode=normal")))
                val recent = normalizeResults(
                    Json.parseToJsonElement(get("$LL2/previous/?limit=$RECENT_LIMIT&mode=normal&net__gte=$since")),
                )
                LaunchCache(Instant.ofEpochMilli(now).truncatedTo(ChronoUnit.SECONDS).toString(), upcoming, recent, now, false)
            } catch (e: Exception) {
                null
            }
        }
        val next = fresh ?: old.copy(attemptedAt = now, failed = true)
        withContext(Dispatchers.IO) {
            try {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(JSON.encodeToString(LaunchCache.serializer(), next))
                tmp.renameTo(file)
            } catch (e: IOException) {
                // The cache stays in memory.
            }
        }
        _cache.value = next
        fresh != null
    }

    companion object {
        const val LL2 = "https://ll.thespacedevs.com/2.3.0/launches"
        const val UPCOMING_LIMIT = 20
        const val RECENT_LIMIT = 10
        const val MIN_INTERVAL_MS = 3_600_000L - 5 * 60_000L   // hourly, with some slack for WorkManager
        const val RETRY_INTERVAL_MS = 10 * 60_000L
        private const val TIMEOUT_MS = 20_000
        private const val MAX_RESPONSE = 2 * 1024 * 1024
        private const val USER_AGENT = "PlooumSky/1.0 (Android; +https://github.com/plooum/plooum-sky-android)"
        private val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }

        /** GET with a 20 s timeout and a 2 MB limit; throws on an HTTP error (429 included). */
        fun httpGet(url: String): String {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "application/json")
                val code = conn.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                conn.inputStream.use { input ->
                    val bytes = input.readNBytesCompat(MAX_RESPONSE + 1)
                    if (bytes.size > MAX_RESPONSE) throw IOException("response too large")
                    return String(bytes, Charsets.UTF_8)
                }
            } finally {
                conn.disconnect()
            }
        }

        private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (out.size() < limit) {
                val n = read(buf, 0, minOf(buf.size, limit - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
