// Aurora alerts: the planetary Kp index forecast of NOAA SWPC, kept in a local file, and the alert derived from it for
// the latitude shown. Adapted from backend/plooum/sky_aurora.py of the Plooum website; here the phone calls NOAA itself
// while the app is open, at most every 3 hours (the forecast changes every 3 hours), 30 minutes after a failure. A
// failed fetch keeps the previous forecast.
package fr.plooum.sky.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.roundToLong

private const val HOUR_MS = 3_600_000L
private const val HORIZON_MS = 24 * HOUR_MS
private const val BLOCK_MS = 3 * HOUR_MS        // each Kp value holds for the 3 hours that start at its time
private const val HIGH_LATITUDE = 55.0          // |latitude| from which Kp 5 is enough
private const val THRESHOLD_LOW = 7.0
private const val THRESHOLD_HIGH = 5.0

/** A Kp value for the 3 hours starting at [time]; [observed] is false for the predicted and estimated ones. */
@Serializable
data class KpRecord(val time: Long, val kp: Double, val observed: Boolean)

/** The highest predicted Kp of the next 24 hours and the start of its 3-hour block. */
data class AuroraAlert(val kp: Double, val time: Instant)

fun kpThreshold(lat: Double) = if (abs(lat) >= HIGH_LATITUDE) THRESHOLD_HIGH else THRESHOLD_LOW

/**
 * The highest **predicted** Kp of the next 24 hours if it reaches the threshold of the latitude (7 below 55 degrees,
 * 5 above), else null. The block holding [now] counts; observed values do not.
 */
fun auroraAlert(kps: List<KpRecord>, now: Instant, lat: Double): AuroraAlert? {
    val t = now.toEpochMilli()
    var best: KpRecord? = null
    for (r in kps) {
        if (r.observed || r.time + BLOCK_MS <= t || r.time > t + HORIZON_MS) continue
        if (best == null || r.kp > best.kp) best = r
    }
    if (best == null || best.kp < kpThreshold(lat)) return null
    return AuroraAlert(best.kp, Instant.ofEpochMilli(best.time))
}

/** "7,3": one decimal, without a trailing ",0". */
fun kpText(kp: Double): String {
    val tenths = (kp * 10).roundToLong()
    return if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10},${abs(tenths % 10)}"
}

/** The local hour of the middle of the alert's 3-hour block: "vers 23 h" for a block starting at 21:00 UTC in Paris. */
fun auroraHour(a: AuroraAlert, zone: ZoneId): Int = a.time.plusSeconds(90 * 60L).atZone(zone).hour

// The records of the answer, whichever of the two shapes NOAA serves: a list of objects, or a list of lists whose
// first one is the header (["time_tag", "kp", "observed", ...]).
private fun rows(raw: JsonElement?): List<Map<String, JsonElement>> {
    if (raw !is JsonArray || raw.isEmpty()) return emptyList()
    val header = raw[0]
    if (header is JsonArray) {
        val keys = header.map { (it as? JsonPrimitive)?.content ?: "" }
        return raw.drop(1).filterIsInstance<JsonArray>().map { row -> keys.zip(row).toMap() }
    }
    return raw.filterIsInstance<JsonObject>()
}

private fun parseTime(s: String): Long? {
    val iso = s.trim().replace(' ', 'T')
    return try {
        OffsetDateTime.parse(iso).toInstant().toEpochMilli()
    } catch (e: Exception) {
        try {
            LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }
}

/** The Kp values of a NOAA answer, sorted by time; a record without a valid time or Kp is dropped. */
fun normalizeKp(text: String): List<KpRecord> {
    val raw = try {
        Json.parseToJsonElement(text)
    } catch (e: Exception) {
        return emptyList()
    }
    val out = ArrayList<KpRecord>()
    for (row in rows(raw)) {
        val stamp = (row["time_tag"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: continue
        val time = parseTime(stamp) ?: continue
        val kp = (row["kp"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toDoubleOrNull() ?: continue
        if (kp.isNaN()) continue
        val observed = (row["observed"] as? JsonPrimitive)?.content?.lowercase() == "observed"
        out += KpRecord(time, kp, observed)
    }
    return out.sortedBy { it.time }
}

@Serializable
data class KpCache(
    val fetchedAt: Long = 0,
    val kps: List<KpRecord> = emptyList(),
    /** Last attempt (ms), successful or not. */
    val attemptedAt: Long = 0,
)

class KpRepository(
    private val file: File,
    private val get: (String) -> String = { httpGet(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _cache = MutableStateFlow<KpCache?>(null)

    /** null until the file was read. */
    val cache: StateFlow<KpCache?> = _cache.asStateFlow()

    suspend fun load(): KpCache = mutex.withLock { loadLocked() }

    private suspend fun loadLocked(): KpCache {
        _cache.value?.let { return it }
        val c = withContext(Dispatchers.IO) {
            try {
                if (file.exists()) JSON.decodeFromString(KpCache.serializer(), file.readText()) else KpCache()
            } catch (e: Exception) {
                KpCache()
            }
        }
        _cache.value = c
        return c
    }

    fun due(c: KpCache, now: Long = clock()) = now - c.fetchedAt >= MIN_INTERVAL_MS && now - c.attemptedAt >= RETRY_INTERVAL_MS

    /** Fetches the forecast unless it is too early. Returns true when a new forecast was stored. */
    suspend fun refresh(): Boolean = mutex.withLock {
        val old = loadLocked()
        val now = clock()
        if (!due(old, now)) return false
        val kps = withContext(Dispatchers.IO) {
            try {
                normalizeKp(get(NOAA_KP))
            } catch (e: IOException) {
                emptyList()
            }
        }
        val next = if (kps.isNotEmpty()) KpCache(now, kps, now) else old.copy(attemptedAt = now)
        withContext(Dispatchers.IO) {
            try {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(JSON.encodeToString(KpCache.serializer(), next))
                tmp.renameTo(file)
            } catch (e: IOException) {
                // The cache stays in memory.
            }
        }
        _cache.value = next
        kps.isNotEmpty()
    }

    companion object {
        const val NOAA_KP = "https://services.swpc.noaa.gov/products/noaa-planetary-k-index-forecast.json"
        const val MIN_INTERVAL_MS = 3 * HOUR_MS
        const val RETRY_INTERVAL_MS = 30 * 60_000L
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
