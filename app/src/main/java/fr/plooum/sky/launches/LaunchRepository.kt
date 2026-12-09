// Fetches the launches from Launch Library 2 and keeps them in a local file. Adapted from fetch_launches and the
// sky_cache of the Plooum website's backend (backend/plooum/sky.py): here the phone calls LL2 itself.
// LL2 allows 15 requests per hour without a key; one refresh makes 2, and refresh() never runs more than once an
// hour after a success, nor more than once every 10 minutes after a failure (at most 12 requests per hour).
package fr.plooum.sky.launches

import fr.plooum.sky.data.httpGet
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
import java.time.Instant
import java.time.temporal.ChronoUnit

class LaunchRepository(
    private val file: File,
    private val get: (String) -> String = { httpGet(it) },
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
        private val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }
    }
}
