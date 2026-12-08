// Launch texts and sorting of the "Lancements" section, ported from frontend/js/sky-launches.js of the Plooum website.
// Pure functions: the time zone and the current time are parameters.
package fr.plooum.sky.launches

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

const val LIST_LENGTH = 10
const val STALE_MS = 3 * 3_600_000L
private const val DAY_MS = 86_400_000L

// Launch sites in French Guiana, or operators based in Europe, count as "Europe".
private val EUROPE_PADS = listOf("guiana", "guyane", "kourou")
private val EUROPE_PROVIDERS = setOf(
    "Arianespace", "European Space Agency", "Avio", "Isar Aerospace", "Rocket Factory Augsburg", "PLD Space",
    "Orbex", "Skyrora",
)

enum class Tone { Ok, Warn, Info, Bad }

private val STATUS = mapOf(
    "go" to ("Confirmé" to Tone.Ok), "tbc" to ("À confirmer" to Tone.Warn), "tbd" to ("Date à préciser" to Tone.Warn),
    "hold" to ("Suspendu" to Tone.Warn), "in_flight" to ("En vol" to Tone.Info), "success" to ("Réussi" to Tone.Ok),
    "failure" to ("Échec" to Tone.Bad), "partial_failure" to ("Échec partiel" to Tone.Bad),
)
private val PENDING = setOf("go", "tbc", "tbd", "hold", "in_flight")
private val DONE = setOf("success", "failure", "partial_failure")
private val EXACT = setOf("second", "minute")
val COUNTDOWN_PRECISIONS = setOf("second", "minute", "hour")

fun statusLabel(status: String): Pair<String, Tone> = STATUS[status] ?: (status to Tone.Warn)

private val FR = Locale.FRENCH
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", FR)
private val HHMM = DateTimeFormatter.ofPattern("HH:mm", FR)
private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMM", FR)
private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMMM yyyy", FR)
private val DD_MM = DateTimeFormatter.ofPattern("dd/MM", FR)

fun parseInstant(iso: String?): Instant? = try {
    iso?.let(Instant::parse)
} catch (e: Exception) {
    null
}

val Launch.instant: Instant? get() = parseInstant(net)
val Launch.title: String get() = mission.name ?: name ?: "?"
val Launch.vehicle: String get() = listOfNotNull(rocket, provider).joinToString(" · ")
val Launch.place: String get() = listOfNotNull(pad, location).joinToString(", ")

/** The date of a launch, as precise as the source is, in [zone]. */
fun launchDate(l: Launch, zone: ZoneId): String {
    val d = l.instant?.atZone(zone) ?: return "Date inconnue"
    return when (l.netPrecision) {
        in EXACT -> "${DAY.format(d)}, ${HHMM.format(d)}"
        "hour" -> "${DAY.format(d)}, vers ${d.hour} h"
        "morning", "afternoon", "day" -> "${DAY.format(d)} (heure à préciser)"
        "week" -> "semaine du ${DAY_MONTH.format(d)}"
        "month" -> "${MONTH_YEAR.format(d).replaceFirstChar { it.uppercase() }} (date à préciser)"
        else -> "${d.year} (date à préciser)"
    }
}

/** "dans 2 j 4 h", "dans 3 h 12 min", "T-00:42:17" in the last hour; "" when the date is too vague. */
fun countdown(l: Launch, nowMs: Long): String {
    if (l.netPrecision !in COUNTDOWN_PRECISIONS) return ""
    val ms = (l.instant ?: return "").toEpochMilli() - nowMs
    if (ms <= 0) return if (ms > -3_600_000) "Décollage imminent" else ""
    if (ms < 3_600_000) {
        val s = ms / 1000
        return "T-%02d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
    }
    val days = ms / DAY_MS
    val hours = (ms / 3_600_000) % 24
    val min = (ms / 60_000) % 60
    if (days > 0) return "dans $days j" + if (hours > 0) " $hours h" else ""
    return "dans $hours h" + if (min > 0) " $min min" else ""
}

/** "à l'instant", "il y a 12 min", "il y a 3 h". */
fun ago(l: Launch, nowMs: Long): String {
    val t = l.instant ?: return ""
    val min = (nowMs - t.toEpochMilli()) / 60_000
    return when {
        min < 1 -> "à l'instant"
        min < 60 -> "il y a $min min"
        else -> "il y a ${min / 60} h"
    }
}

fun isEurope(l: Launch): Boolean {
    val place = "${l.location ?: ""} ${l.pad ?: ""}".lowercase()
    return EUROPE_PADS.any { place.contains(it) } || l.provider in EUROPE_PROVIDERS
}

class SortedLaunches(val upcoming: List<Launch>, val recent: List<Launch>)

/** Upcoming (by date) and last 24 hours (newest first), merged by id. */
fun sortLaunches(cache: LaunchCache, nowMs: Long): SortedLaunches {
    val byId = LinkedHashMap<String, Launch>()
    for (l in cache.upcoming + cache.recent) {
        val id = l.id ?: continue
        if (id !in byId) byId[id] = l
    }
    val all = byId.values.filter { it.instant != null }
    fun time(l: Launch) = l.instant!!.toEpochMilli()
    val upcoming = all.filter { it.status in PENDING || time(it) > nowMs }.sortedBy(::time)
    val upIds = upcoming.map { it.id }.toSet()
    val recent = all.filter { it.id !in upIds && it.status in DONE && time(it) >= nowMs - DAY_MS }
        .sortedByDescending(::time)
    return SortedLaunches(upcoming, recent)
}

/** "mises à jour à 14:05" or, after 3 hours, "06/11, 14:05" with [stale] = true. */
class Freshness(val text: String, val stale: Boolean)

fun freshness(fetchedAt: String?, nowMs: Long, zone: ZoneId): Freshness? {
    val d = parseInstant(fetchedAt) ?: return null
    val z = d.atZone(zone)
    return if (nowMs - d.toEpochMilli() > STALE_MS) Freshness("${DD_MM.format(z)}, ${HHMM.format(z)}", true)
    else Freshness(HHMM.format(z), false)
}
