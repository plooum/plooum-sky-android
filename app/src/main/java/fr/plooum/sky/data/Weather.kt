// Observing weather: the cloud cover of the next 3 days from Open-Meteo, for the position shown, kept in a local file.
// Adapted from backend/plooum/sky_weather.py (fetch, normalisation) and frontend/js/sky-weather.js (classes, night
// band, verdict) of the Plooum website. Here the phone calls Open-Meteo itself while the app is open: at most once an
// hour, again at once when the position changes, 15 minutes after a failure. A failed fetch keeps the previous hours
// (for the same position).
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

private const val HOUR_MS = 3_600_000L
private const val CLEAR_BELOW = 25          // % of cloud cover
private const val CLOUDY_ABOVE = 60
private const val MIN_CLEAR_RUN_MS = 2 * HOUR_MS   // shortest clear stretch worth announcing

/** One forecast hour (valid for the hour starting at [time], UTC): cloud cover in percent, total and by layer. */
@Serializable
data class WeatherHour(val time: Long, val total: Int, val low: Int, val mid: Int, val high: Int)

enum class SkyClass { Clear, Hazy, Cloudy }

/** The class of a cloud cover in percent. */
fun classify(total: Int) = when {
    total < CLEAR_BELOW -> SkyClass.Clear
    total > CLOUDY_ABOVE -> SkyClass.Cloudy
    else -> SkyClass.Hazy
}

private fun slotAt(hours: List<WeatherHour>, ms: Long): WeatherHour? {
    val start = Math.floorDiv(ms, HOUR_MS) * HOUR_MS
    return hours.find { it.time == start }
}

/** The class of the sky at [date], or null outside the forecast. */
fun skyClassAt(hours: List<WeatherHour>?, date: Instant): SkyClass? =
    hours?.let { slotAt(it, date.toEpochMilli()) }?.let { classify(it.total) }

/** An hour of the night band, clipped to sunset and sunrise. */
data class NightSegment(val from: Instant, val to: Instant, val total: Int, val cls: SkyClass)

/** Hourly segments from sunset to sunrise; hours without data are left out. Empty when the Sun never sets or rises. */
fun nightBand(hours: List<WeatherHour>?, sunset: Instant?, sunrise: Instant?): List<NightSegment> {
    if (hours.isNullOrEmpty() || sunset == null || sunrise == null || sunrise <= sunset) return emptyList()
    val set = sunset.toEpochMilli()
    val rise = sunrise.toEpochMilli()
    val out = ArrayList<NightSegment>()
    var t = Math.floorDiv(set, HOUR_MS) * HOUR_MS
    while (t < rise) {
        slotAt(hours, t)?.let { slot ->
            out += NightSegment(
                Instant.ofEpochMilli(max(t, set)), Instant.ofEpochMilli(min(t + HOUR_MS, rise)), slot.total, classify(slot.total),
            )
        }
        t += HOUR_MS
    }
    return out
}

/** What the night will be like; [from] and [to] bound the stretch named, for [Kind.Clear] and [Kind.Breaks]. */
data class Verdict(val kind: Kind, val from: Instant? = null, val to: Instant? = null) {
    enum class Kind { AllClear, Clear, AllCloudy, AllHazy, Breaks }

    /** The colour and pictogram of the verdict. */
    val tone: SkyClass get() = when (kind) {
        Kind.AllClear, Kind.Clear -> SkyClass.Clear
        Kind.AllCloudy -> SkyClass.Cloudy
        Kind.AllHazy, Kind.Breaks -> SkyClass.Hazy
    }
}

private class Run(val from: Instant, var to: Instant) {
    val length get() = to.toEpochMilli() - from.toEpochMilli()
}

// Runs of consecutive segments (touching ends) that satisfy [ok], the longest first (the first of equal ones).
private fun runs(segments: List<NightSegment>, ok: (NightSegment) -> Boolean): List<Run> {
    val out = ArrayList<Run>()
    var cur: Run? = null
    for (s in segments) {
        if (!ok(s)) {
            cur = null
            continue
        }
        val c = cur
        if (c != null && c.to == s.from) c.to = s.to else Run(s.from, s.to).also { cur = it; out += it }
    }
    return out.sortedByDescending { it.length }
}

/** The verdict over the night; null without data. */
fun verdict(segments: List<NightSegment>): Verdict? {
    if (segments.isEmpty()) return null
    val nightFrom = segments.first().from
    val nightTo = segments.last().to
    if (segments.all { it.cls == SkyClass.Clear }) return Verdict(Verdict.Kind.AllClear)
    val clear = runs(segments) { it.cls == SkyClass.Clear }.firstOrNull()
    if (clear != null && clear.length >= MIN_CLEAR_RUN_MS) return Verdict(Verdict.Kind.Clear, clear.from, clear.to)
    if (segments.all { it.cls == SkyClass.Cloudy }) return Verdict(Verdict.Kind.AllCloudy)
    val open = runs(segments) { it.cls != SkyClass.Cloudy }.firstOrNull()
    // A sliver is not a break in the clouds.
    if (open == null || open.length < HOUR_MS) return Verdict(Verdict.Kind.AllCloudy)
    return if (open.from == nightFrom && open.to == nightTo) Verdict(Verdict.Kind.AllHazy) else Verdict(Verdict.Kind.Breaks, open.from, open.to)
}

/** The local hour nearest to [date]: 22 for 21:40. */
fun nearestHour(date: Instant, zone: ZoneId): Int {
    val t = ZonedDateTime.ofInstant(date, zone)
    return (if (t.minute >= 30) t.hour + 1 else t.hour) % 24
}

private val FIELDS = listOf("cloud_cover", "cloud_cover_low", "cloud_cover_mid", "cloud_cover_high")

private fun percent(v: Any?): Int? {
    val p = v as? JsonPrimitive ?: return null
    if (p.isString || p.booleanOrNull != null) return null
    val d = p.doubleOrNull ?: return null
    if (d.isNaN()) return null
    return round(d).toInt().coerceIn(0, 100)   // half to even, as Python's round()
}

private fun parseStamp(s: String): Long? = try {
    if (s.endsWith("Z") || s.contains('+') || s.lastIndexOf('-') > 9) OffsetDateTime.parse(s).toInstant().toEpochMilli()
    else LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli()
} catch (e: Exception) {
    null
}

/** The hours of an Open-Meteo answer: an hour missing a value is dropped; columns are cut to the shortest. */
fun normalizeWeather(text: String): List<WeatherHour> {
    val raw = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: return emptyList()
    val hourly = raw["hourly"] as? JsonObject ?: return emptyList()
    val time = hourly["time"] as? JsonArray ?: return emptyList()
    val columns = FIELDS.map { hourly[it] as? JsonArray ?: return emptyList() }
    val n = (columns + listOf(time)).minOf { it.size }
    val out = ArrayList<WeatherHour>()
    for (i in 0 until n) {
        val stamp = (time[i] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
        val values = columns.map { percent(it[i]) }
        if (values.any { it == null }) continue
        val ms = parseStamp(stamp) ?: continue
        out += WeatherHour(ms, values[0]!!, values[1]!!, values[2]!!, values[3]!!)
    }
    return out
}

@Serializable
data class WeatherCache(
    val latitude: Double? = null,
    val longitude: Double? = null,
    val fetchedAt: Long = 0,
    val hours: List<WeatherHour> = emptyList(),
    /** Last attempt (ms) and the position it was for. */
    val attemptedAt: Long = 0,
    val attemptedFor: String? = null,
) {
    fun isFor(p: Position) = latitude == p.latitude && longitude == p.longitude

    /** The hours for [p], empty when the cache is for another place. */
    fun hoursFor(p: Position): List<WeatherHour> = if (isFor(p)) hours else emptyList()
}

private fun Position.key() = "$latitude,$longitude"

class WeatherRepository(
    private val file: File,
    private val get: (String) -> String = { httpGet(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _cache = MutableStateFlow<WeatherCache?>(null)

    /** null until the file was read. */
    val cache: StateFlow<WeatherCache?> = _cache.asStateFlow()

    suspend fun load(): WeatherCache = mutex.withLock { loadLocked() }

    private suspend fun loadLocked(): WeatherCache {
        _cache.value?.let { return it }
        val c = withContext(Dispatchers.IO) {
            try {
                if (file.exists()) JSON.decodeFromString(WeatherCache.serializer(), file.readText()) else WeatherCache()
            } catch (e: Exception) {
                WeatherCache()
            }
        }
        _cache.value = c
        return c
    }

    fun due(c: WeatherCache, p: Position, now: Long = clock()): Boolean {
        val retried = c.attemptedFor == p.key() && now - c.attemptedAt < RETRY_INTERVAL_MS
        return !retried && (!c.isFor(p) || now - c.fetchedAt >= MIN_INTERVAL_MS)
    }

    /** Fetches the forecast for [p] unless it is too early. Returns true when new hours were stored. */
    suspend fun refresh(p: Position): Boolean = mutex.withLock {
        val old = loadLocked()
        val now = clock()
        if (!due(old, p, now)) return false
        val url = "$OPEN_METEO?latitude=${p.latitude}&longitude=${p.longitude}&hourly=${FIELDS.joinToString(",")}" +
            "&forecast_days=3&timezone=UTC"
        val hours = withContext(Dispatchers.IO) {
            try {
                normalizeWeather(get(url))
            } catch (e: IOException) {
                emptyList()
            }
        }
        val next = if (hours.isNotEmpty()) {
            WeatherCache(p.latitude, p.longitude, now, hours, now, p.key())
        } else {
            old.copy(attemptedAt = now, attemptedFor = p.key())
        }
        withContext(Dispatchers.IO) {
            try {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(JSON.encodeToString(WeatherCache.serializer(), next))
                tmp.renameTo(file)
            } catch (e: IOException) {
                // The cache stays in memory.
            }
        }
        _cache.value = next
        hours.isNotEmpty()
    }

    companion object {
        const val OPEN_METEO = "https://api.open-meteo.com/v1/forecast"
        const val MIN_INTERVAL_MS = HOUR_MS
        const val RETRY_INTERVAL_MS = 15 * 60_000L
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
