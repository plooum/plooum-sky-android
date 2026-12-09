// Orbital elements (TLE) of the ISS and Tiangong from CelesTrak, kept in a local file. Adapted from
// backend/plooum/sky_orbits.py of the Plooum website: here the phone calls CelesTrak itself, at most every 12 hours
// after a success and every 2 hours after a failure (CelesTrak asks not to fetch the same data more than every 2 h).
// A satellite that fails to update keeps its previous elements.
package fr.plooum.sky.data

import fr.plooum.sky.astro.Satellite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.floor
import kotlin.math.roundToLong

/** The satellites followed: name shown and NORAD catalogue number. */
val FOLLOWED_SATELLITES = listOf("ISS" to 25544, "Tiangong" to 48274)

@Serializable
data class OrbitEntry(val name: String, val norad: Int, val tle1: String, val tle2: String, val epoch: String) {
    fun satellite(): Satellite? = try {
        Satellite(name, norad, tle1, tle2, Instant.parse(epoch))
    } catch (e: Exception) {
        null
    }
}

@Serializable
data class OrbitCache(
    val fetchedAt: String? = null,
    val satellites: List<OrbitEntry> = emptyList(),
    /** Last attempt (ms), successful or not. */
    val attemptedAt: Long = 0,
    val failed: Boolean = false,
)

/** The epoch of a TLE from its first line: 2-digit year and fractional day of the year (UTC). */
fun tleEpoch(line1: String): Instant {
    val yy = line1.substring(18, 20).trim().toInt()
    val day = line1.substring(20, 32).trim().toDouble()
    val year = if (yy < 57) 2000 + yy else 1900 + yy
    val whole = floor(day).toLong()
    val start = LocalDate.of(year, 1, 1).plusDays(whole - 1).atStartOfDay().toInstant(ZoneOffset.UTC)
    return start.plusMillis(((day - whole) * 86_400_000).roundToLong()).truncatedTo(ChronoUnit.SECONDS)
}

/** (line1, line2) of a three-line TLE; [IllegalArgumentException] when it is anything else. */
fun parseTle(text: String): Pair<String, String> {
    val lines = text.trim().lines().map { it.trimEnd() }.filter { it.isNotBlank() }
    require(lines.size == 3 && lines[1].startsWith("1 ") && lines[2].startsWith("2 ")) { "not a three-line TLE" }
    require(lines[1].length >= 63 && lines[2].length >= 63) { "TLE lines too short" }
    return lines[1] to lines[2]
}

class OrbitRepository(
    private val file: File,
    private val get: (String) -> String = { httpGet(it, accept = "text/plain") },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _cache = MutableStateFlow<OrbitCache?>(null)

    /** null until the file was read. */
    val cache: StateFlow<OrbitCache?> = _cache.asStateFlow()

    suspend fun load(): OrbitCache = mutex.withLock { loadLocked() }

    private suspend fun loadLocked(): OrbitCache {
        _cache.value?.let { return it }
        val c = withContext(Dispatchers.IO) {
            try {
                if (file.exists()) JSON.decodeFromString(OrbitCache.serializer(), file.readText()) else OrbitCache()
            } catch (e: Exception) {
                OrbitCache()
            }
        }
        _cache.value = c
        return c
    }

    fun due(c: OrbitCache, now: Long = clock()): Boolean {
        val fetched = c.fetchedAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
        return now - fetched >= MIN_INTERVAL_MS && now - c.attemptedAt >= RETRY_INTERVAL_MS
    }

    /** Fetches the elements unless it is too early. Returns true when new elements were stored. */
    suspend fun refresh(): Boolean = mutex.withLock {
        val old = loadLocked()
        val now = clock()
        if (!due(old, now)) return false
        val previous = old.satellites.associateBy { it.norad }
        var fetched = 0
        val list = withContext(Dispatchers.IO) {
            FOLLOWED_SATELLITES.mapNotNull { (name, norad) ->
                try {
                    val (l1, l2) = parseTle(get("$CELESTRAK?CATNR=$norad&FORMAT=TLE"))
                    fetched++
                    OrbitEntry(name, norad, l1, l2, tleEpoch(l1).toString())
                } catch (e: Exception) {
                    previous[norad]
                }
            }
        }
        val next = if (fetched > 0) {
            OrbitCache(Instant.ofEpochMilli(now).truncatedTo(ChronoUnit.SECONDS).toString(), list, now, false)
        } else {
            old.copy(attemptedAt = now, failed = true)
        }
        withContext(Dispatchers.IO) {
            try {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(JSON.encodeToString(OrbitCache.serializer(), next))
                tmp.renameTo(file)
            } catch (e: IOException) {
                // The cache stays in memory.
            }
        }
        _cache.value = next
        fetched > 0
    }

    companion object {
        const val CELESTRAK = "https://celestrak.org/NORAD/elements/gp.php"
        const val MIN_INTERVAL_MS = 12 * 3_600_000L
        const val RETRY_INTERVAL_MS = 2 * 3_600_000L
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
