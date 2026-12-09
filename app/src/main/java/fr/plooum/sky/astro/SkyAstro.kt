// Sky computations: pure functions, no Android.
// Ported from the Plooum website, frontend/js/sky-astro.js (itself ported from HA-Plooum-Cards src/cards/sky),
// to the Kotlin port of astronomy-engine (MIT, Don Cross). The French texts are kept as in the original.
// astronomy-engine pitfalls (see the plooum-frontend skill of the website):
// - searchRelativeLongitude(body, 0, t) is an opposition;
// - searchSunLongitude / searchRelativeLongitude miss a longitude reached within hours of the search start:
//   start 30 days early and filter;
// - searchLunarEclipse is global: check the Moon's altitude at the peak.
package fr.plooum.sky.astro

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.EclipseKind
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.KM_PER_AU
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.Vector
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.geoVector
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.illumination
import io.github.cosinekitty.astronomy.moonPhase
import io.github.cosinekitty.astronomy.nextLocalSolarEclipse
import io.github.cosinekitty.astronomy.nextLunarEclipse
import io.github.cosinekitty.astronomy.nextMoonQuarter
import io.github.cosinekitty.astronomy.rotationEqjEqd
import io.github.cosinekitty.astronomy.searchAltitude
import io.github.cosinekitty.astronomy.searchLocalSolarEclipse
import io.github.cosinekitty.astronomy.searchLunarEclipse
import io.github.cosinekitty.astronomy.searchMoonQuarter
import io.github.cosinekitty.astronomy.searchRelativeLongitude
import io.github.cosinekitty.astronomy.searchRiseSet
import io.github.cosinekitty.astronomy.searchSunLongitude
import io.github.cosinekitty.astronomy.seasons
import io.github.cosinekitty.astronomy.siderealTime
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** An event stays listed (and reachable from the dome) this long after its date. */
const val EVENT_WINDOW_MIN = 360L
const val SUPERMOON_KM = 361500.0

/** The planets shown on the dome; `color` is ARGB. */
class Planet(val body: Body, val name: String, val color: Long)

val PLANETS = listOf(
    Planet(Body.Mercury, "Mercure", 0xFFBDBDBD),
    Planet(Body.Venus, "Vénus", 0xFFFFF3C4),
    Planet(Body.Mars, "Mars", 0xFFFF6A4D),
    Planet(Body.Jupiter, "Jupiter", 0xFFF2D9A8),
    Planet(Body.Saturn, "Saturne", 0xFFE8CF8A),
)

fun planetName(body: Body): String = PLANETS.find { it.body == body }?.name ?: body.name

/** French name of the Sun, the Moon or a planet. */
fun bodyName(body: Body): String = when (body) {
    Body.Sun -> "Soleil"
    Body.Moon -> "Lune"
    else -> planetName(body)
}

private const val RAD = PI / 180
private const val DEG = 180 / PI
private fun clamp(v: Double, lo: Double, hi: Double) = v.coerceIn(lo, hi)
private val DIRS = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")

/** Azimuth (degrees from the north towards the east) to one of 8 points. */
fun direction(az: Double): String = DIRS[(((az % 360) + 360) % 360 / 45).roundToInt() % 8]

/** Name of a lunar phase from its angle (0 new, 90 first quarter, 180 full, 270 last quarter). */
fun moonPhaseName(phase: Double): String {
    val names = arrayOf(
        "Nouvelle Lune", "Premier croissant", "Premier quartier", "Gibbeuse croissante", "Pleine Lune",
        "Gibbeuse décroissante", "Dernier quartier", "Dernier croissant",
    )
    return names[(((phase % 360) + 360) % 360 / 45).roundToInt() % 8]
}

fun Instant.toAstroTime(): Time = Time.fromMillisecondsSince1970(toEpochMilli())
fun Time.toInstant(): Instant = Instant.ofEpochMilli(toMillisecondsSince1970())

/** Altitude and azimuth in degrees, azimuth from the north towards the east. */
data class Horizontal(val alt: Double, val az: Double)

class BodyPosition(val body: Body, val name: String, val alt: Double, val az: Double)

class Constellations(
    /** Runs of points above the horizon. */
    val lines: List<List<Horizontal>>,
    val names: List<Pair<String, Horizontal>>,
)

class Sky(
    /** Latitude of the observer, in degrees. */
    val lat: Double,
    /** Local sidereal time in degrees. */
    val lst: Double,
    val sun: Horizontal,
    val moon: Horizontal,
    /** Moon phase angle in degrees (0 new, 180 full). */
    val moonPhase: Double,
    val planets: List<BodyPosition>,
    /** Same order as [SkyData.stars], below-horizon ones included. */
    val starAlt: DoubleArray,
    val starAz: DoubleArray,
    val constellations: Constellations?,
    /** Same order as [SkyData.deepSky], below-horizon ones included; null without the deep sky. */
    val deep: List<DeepPosition>?,
) {
    val sunAlt get() = sun.alt
}

/**
 * The sky above (lat, lon) in degrees at a date. With [withConstellations], [Sky.constellations] holds the lines
 * (runs of points above the horizon) and the name positions; with [withDeep], [Sky.deep] the deep-sky objects.
 */
fun skyAt(
    date: Instant,
    lat: Double,
    lon: Double,
    data: SkyData,
    withConstellations: Boolean = false,
    withDeep: Boolean = false,
): Sky {
    val time = date.toAstroTime()
    val observer = Observer(lat, lon, 0.0)
    val lst = (siderealTime(time) * 15 + lon) * RAD
    val sinLat = sin(lat * RAD)
    val cosLat = cos(lat * RAD)
    val eqjToDate = rotationEqjEqd(time)

    // Of-date equatorial coordinates (radians) to horizontal ones (degrees).
    fun horizontal(ra: Double, dec: Double): Horizontal {
        val ha = lst - ra
        val sinDec = sin(dec)
        val cosDec = cos(dec)
        val alt = asin(clamp(sinDec * sinLat + cosDec * cosLat * cos(ha), -1.0, 1.0)) * DEG
        val az = atan2(-sin(ha) * cosDec, sinDec * cosLat - cosDec * sinLat * cos(ha)) * DEG
        return Horizontal(alt, (az + 360) % 360)
    }

    // J2000 equatorial coordinates (degrees), precessed to the date.
    fun fromJ2000(raDeg: Double, decDeg: Double): Horizontal {
        val cd = cos(decDeg * RAD)
        val v = eqjToDate.rotate(Vector(cd * cos(raDeg * RAD), cd * sin(raDeg * RAD), sin(decDeg * RAD), time))
        return horizontal(atan2(v.y, v.x), asin(clamp(v.z, -1.0, 1.0)))
    }

    fun body(b: Body): Horizontal {
        val eq = equator(b, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        return horizontal(eq.ra * 15 * RAD, eq.dec * RAD)
    }

    val starAlt = DoubleArray(data.stars.size)
    val starAz = DoubleArray(data.stars.size)
    data.stars.forEachIndexed { i, s ->
        val p = fromJ2000(s.ra, s.dec)
        starAlt[i] = p.alt
        starAz[i] = p.az
    }

    var constellations: Constellations? = null
    if (withConstellations) {
        val lines = mutableListOf<List<Horizontal>>()
        for (poly in data.constellationLines) {
            var run = mutableListOf<Horizontal>()
            for (k in 0 until poly.size / 2) {
                val p = fromJ2000(poly[2 * k], poly[2 * k + 1])
                if (p.alt > 0) {
                    run.add(p)
                } else {
                    if (run.size > 1) lines.add(run)
                    run = mutableListOf()
                }
            }
            if (run.size > 1) lines.add(run)
        }
        constellations = Constellations(lines, data.constellationNames.map { it.name to fromJ2000(it.ra, it.dec) })
    }

    val deep = if (!withDeep) null else data.deepSky.map { o ->
        val p = fromJ2000(o.ra, o.dec)
        DeepPosition(
            obj = o,
            alt = p.alt,
            az = p.az,
            north = fromJ2000(o.ra, minOf(o.dec + 1, 89.99)),
            east = fromJ2000(o.ra + 1 / maxOf(cos(o.dec * RAD), 0.02), o.dec),
        )
    }

    return Sky(
        lat = lat,
        lst = ((lst * DEG) % 360 + 360) % 360,
        sun = body(Body.Sun),
        moon = body(Body.Moon),
        moonPhase = moonPhase(time),
        planets = PLANETS.map { p -> body(p.body).let { BodyPosition(p.body, p.name, it.alt, it.az) } },
        starAlt = starAlt,
        starAz = starAz,
        constellations = constellations,
        deep = deep,
    )
}

enum class EventType { SolarEclipse, LunarEclipse, FullMoon, Conjunction, Opposition, Equinox, Solstice, MeteorShower }

/** A sky event; [name] is the French text shown in the list. */
data class SkyEvent(
    val type: EventType,
    val name: String,
    val date: Instant,
    /** Meteor showers: illuminated part of the Moon at the peak, in percent. */
    val moonPercent: Int? = null,
    /** Meteor showers: ZHR at the peak. */
    val zhr: Int? = null,
    /** Partial solar eclipses: obscuration 0..1. */
    val obscuration: Double? = null,
    /** Conjunctions: separation in degrees. */
    val separation: Double? = null,
    val supermoon: Boolean = false,
)

private val KIND_FR = mapOf(
    EclipseKind.Partial to "partielle",
    EclipseKind.Annular to "annulaire",
    EclipseKind.Total to "totale",
    EclipseKind.Penumbral to "pénombrale",
)

/** The sky events visible from (lat, lon) between two dates, sorted by date. */
fun eventsBetween(start: Instant, end: Instant, lat: Double, lon: Double, data: SkyData): List<SkyEvent> {
    val observer = Observer(lat, lon, 0.0)
    val t0 = start.toAstroTime()
    val t1 = end.toAstroTime()
    val events = mutableListOf<SkyEvent>()
    fun inRange(t: Time) = t.ut >= t0.ut && t.ut <= t1.ut

    // Solar eclipses seen from the place, with the Sun up at the peak.
    var sol = searchLocalSolarEclipse(t0, observer)
    while (sol.peak.time.ut <= t1.ut) {
        if (sol.peak.altitude > 0 && inRange(sol.peak.time)) {
            val label = "Éclipse solaire ${KIND_FR[sol.kind]}"
            val name = if (sol.kind == EclipseKind.Partial) "$label (${(sol.obscuration * 100).roundToInt()} %)" else label
            events.add(SkyEvent(EventType.SolarEclipse, name, sol.peak.time.toInstant(), obscuration = sol.obscuration))
        }
        sol = nextLocalSolarEclipse(sol.peak.time, observer)
    }

    // Lunar eclipses (not the penumbral ones) with the Moon up at the peak.
    var lun = searchLunarEclipse(t0)
    while (lun.peak.ut <= t1.ut) {
        if (lun.kind != EclipseKind.Penumbral && inRange(lun.peak)) {
            val eq = equator(Body.Moon, lun.peak, observer, EquatorEpoch.OfDate, Aberration.Corrected)
            if (horizon(lun.peak, observer, eq.ra, eq.dec, Refraction.Normal).altitude > 0) {
                events.add(SkyEvent(EventType.LunarEclipse, "Éclipse lunaire ${KIND_FR[lun.kind]}", lun.peak.toInstant()))
            }
        }
        lun = nextLunarEclipse(lun.peak)
    }

    // Full Moons, flagged supermoon when the Moon is close enough.
    var q = searchMoonQuarter(t0)
    while (q.time.ut <= t1.ut) {
        if (q.quarter == 2 && inRange(q.time)) {
            val distance = geoVector(Body.Moon, q.time, Aberration.None).length() * KM_PER_AU
            val supermoon = distance < SUPERMOON_KM
            events.add(SkyEvent(EventType.FullMoon, if (supermoon) "Super lune" else "Pleine Lune", q.time.toInstant(), supermoon = supermoon))
        }
        q = nextMoonQuarter(q)
    }

    // Equinoxes and solstices, named by season of the observer's hemisphere (reversed in the south).
    val north = lat >= 0
    for (year in t0.toDateTime().year..t1.toDateTime().year) {
        val s = seasons(year)
        listOf(
            Triple(EventType.Equinox, s.marchEquinox, if (north) "Équinoxe de printemps" else "Équinoxe d'automne"),
            Triple(EventType.Solstice, s.juneSolstice, if (north) "Solstice d'été" else "Solstice d'hiver"),
            Triple(EventType.Equinox, s.septemberEquinox, if (north) "Équinoxe d'automne" else "Équinoxe de printemps"),
            Triple(EventType.Solstice, s.decemberSolstice, if (north) "Solstice d'hiver" else "Solstice d'été"),
        ).forEach { (type, t, name) -> if (inRange(t)) events.add(SkyEvent(type, name, t.toInstant())) }
    }

    // Meteor showers, at the peak of the table. The search starts 30 days early: it misses a longitude reached
    // within hours of its start.
    for (shower in data.meteorShowers) {
        var t = searchSunLongitude(shower.solarLongitude, t0.addDays(-30.0), 366.0)
        while (t != null && t.ut <= t1.ut) {
            if (inRange(t)) {
                val moon = (illumination(Body.Moon, t).phaseFraction * 100).roundToInt()
                events.add(SkyEvent(EventType.MeteorShower, shower.name, t.toInstant(), moonPercent = moon, zhr = shower.zhr))
            }
            t = searchSunLongitude(shower.solarLongitude, t.addDays(1.0), 366.0)
        }
    }

    // Oppositions of the outer planets (same heliocentric longitude as the Earth).
    for (body in listOf(Body.Mars, Body.Jupiter, Body.Saturn)) {
        var t = searchRelativeLongitude(body, 0.0, t0.addDays(-30.0))
        while (t.ut <= t1.ut) {
            if (inRange(t)) events.add(SkyEvent(EventType.Opposition, "Opposition de ${planetName(body)}", t.toInstant()))
            t = searchRelativeLongitude(body, 0.0, t.addDays(1.0))
        }
    }

    // Conjunctions of two planets: a daily sweep for a minimum of the angular separation, refined by the hour.
    val bodies = PLANETS.map { it.body }
    val days = ceil(t1.ut - t0.ut).toInt() + 2
    fun vec(b: Body, t: Time) = geoVector(b, t, Aberration.Corrected)
    val daily = bodies.map { b -> Array(days) { i -> vec(b, t0.addDays(i - 1.0)) } }
    for (a in bodies.indices) {
        for (b in a + 1 until bodies.size) {
            val sep = DoubleArray(days) { i -> daily[a][i].angleWith(daily[b][i]) }
            for (i in 1 until days - 1) {
                if (!(sep[i] < 6 && sep[i] < sep[i - 1] && sep[i] <= sep[i + 1])) continue
                var bestSep = Double.POSITIVE_INFINITY
                var bestT = t0
                val from = t0.addDays(i - 2.0)
                for (h in 0..48) {
                    val t = from.addDays(h / 24.0)
                    val s = vec(bodies[a], t).angleWith(vec(bodies[b], t))
                    if (s < bestSep) {
                        bestSep = s
                        bestT = t
                    }
                }
                val sunVec = vec(Body.Sun, bestT)
                val elongation = minOf(vec(bodies[a], bestT).angleWith(sunVec), vec(bodies[b], bestT).angleWith(sunVec))
                if (bestSep < 2 && elongation > 15 && inRange(bestT)) {
                    val sepText = String.format(Locale.FRENCH, "%.1f", bestSep)
                    events.add(
                        SkyEvent(
                            EventType.Conjunction,
                            "Conjonction ${planetName(bodies[a])}–${planetName(bodies[b])} ($sepText°)",
                            bestT.toInstant(),
                            separation = bestSep,
                        ),
                    )
                }
            }
        }
    }

    return events.sortedBy { it.date }
}

/** Altitude and azimuth (degrees, no refraction) of a body for an observer. */
private fun altAz(body: Body, time: Time, observer: Observer): Horizontal {
    val eq = equator(body, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
    val h = horizon(time, observer, eq.ra, eq.dec, Refraction.None)
    return Horizontal(h.altitude, h.azimuth)
}

private fun riseSet(body: Body, observer: Observer, dir: Direction, from: Time, days: Double): Instant? =
    searchRiseSet(body, observer, dir, from, days)?.toInstant()

class MoonTonight(
    val phase: Double,
    val phaseName: String,
    /** Illuminated part in percent. */
    val illumination: Int,
    val rise: Instant?,
    val set: Instant?,
    val upAtSunset: Boolean,
)

class PlanetTonight(
    val body: Body,
    val name: String,
    val from: Instant,
    val to: Instant,
    val bestDate: Instant,
    val bestAlt: Double,
    val bestAz: Double,
    val dir: String,
)

class Tonight(
    /** True when the Sun neither sets nor rises around that date. */
    val polar: Boolean,
    val sunset: Instant?,
    val sunrise: Instant?,
    /** Start and end of the dark night (Sun under -18°), null when it never gets that low. */
    val darkStart: Instant?,
    val darkEnd: Instant?,
    val moon: MoonTonight?,
    val planets: List<PlanetTonight>,
)

/**
 * The night that starts at the next sunset (or the one in progress): sunset, dark night (Sun under -18 degrees),
 * sunrise, Moon, and the planets visible during it (at least 10 degrees up while the Sun is under -6 degrees) with
 * their time range and direction at the best moment.
 */
fun tonight(date: Instant, lat: Double, lon: Double): Tonight {
    val observer = Observer(lat, lon, 0.0)
    val now = date.toAstroTime()
    val sunNow = altAz(Body.Sun, now, observer).alt
    val sunset: Time?
    val sunrise: Time?
    if (sunNow < -0.833) {      // night in progress: it began at the last sunset
        sunset = searchRiseSet(Body.Sun, observer, Direction.Set, now, -1.5)
        sunrise = searchRiseSet(Body.Sun, observer, Direction.Rise, now, 1.5)
    } else {
        sunset = searchRiseSet(Body.Sun, observer, Direction.Set, now, 2.0)
        sunrise = sunset?.let { searchRiseSet(Body.Sun, observer, Direction.Rise, it, 2.0) }
    }
    if (sunset == null || sunrise == null) return Tonight(true, null, null, null, null, null, emptyList())

    val darkStart = searchAltitude(Body.Sun, observer, Direction.Set, sunset, 1.0, -18.0)
    val darkEnd = darkStart?.let { searchAltitude(Body.Sun, observer, Direction.Rise, it, 1.5, -18.0) }

    val sunsetMs = sunset.toMillisecondsSince1970()
    val sunriseMs = sunrise.toMillisecondsSince1970()
    val mid = Time.fromMillisecondsSince1970((sunsetMs + sunriseMs) / 2)
    val phase = moonPhase(mid)
    fun inNight(d: Instant?) = d?.takeIf { it.toEpochMilli() in sunsetMs..sunriseMs }
    val moon = MoonTonight(
        phase = phase,
        phaseName = moonPhaseName(phase),
        illumination = (illumination(Body.Moon, mid).phaseFraction * 100).roundToInt(),
        rise = inNight(riseSet(Body.Moon, observer, Direction.Rise, sunset, 1.0)),
        set = inNight(riseSet(Body.Moon, observer, Direction.Set, sunset, 1.0)),
        upAtSunset = altAz(Body.Moon, sunset, observer).alt > 0,
    )

    // Every 10 minutes from sunset to sunrise.
    val step = 10 * 60_000L
    val samples = (sunsetMs..sunriseMs step step).map { ms ->
        val t = Time.fromMillisecondsSince1970(ms)
        t to (altAz(Body.Sun, t, observer).alt < -6)
    }
    val planets = mutableListOf<PlanetTonight>()
    for (p in PLANETS) {
        var first: Time? = null
        var last: Time? = null
        var best: Pair<Time, Horizontal>? = null
        for ((t, dark) in samples) {
            if (!dark) continue
            val h = altAz(p.body, t, observer)
            if (h.alt < 10) continue
            if (first == null) first = t
            last = t
            if (best == null || h.alt > best.second.alt) best = t to h
        }
        if (first != null && last != null && best != null && last.ut > first.ut) {
            planets.add(
                PlanetTonight(
                    p.body, p.name, first.toInstant(), last.toInstant(), best.first.toInstant(),
                    best.second.alt, best.second.az, direction(best.second.az),
                ),
            )
        }
    }
    planets.sortBy { it.from }

    return Tonight(
        polar = false,
        sunset = sunset.toInstant(),
        sunrise = sunrise.toInstant(),
        darkStart = darkStart?.toInstant(),
        darkEnd = darkEnd?.toInstant(),
        moon = moon,
        planets = planets,
    )
}

class BodyInfo(val alt: Double, val az: Double, val dir: String, val rise: Instant?, val set: Instant?)

/**
 * Altitude, direction (8 points), and rise / set of a body for the local calendar day of [date] in [zone]
 * (null when it does not rise or set that day).
 */
fun bodyInfo(body: Body, date: Instant, lat: Double, lon: Double, zone: ZoneId): BodyInfo {
    val observer = Observer(lat, lon, 0.0)
    val p = altAz(body, date.toAstroTime(), observer)
    val midnight = date.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toAstroTime()
    return BodyInfo(
        alt = p.alt,
        az = p.az,
        dir = direction(p.az),
        rise = riseSet(body, observer, Direction.Rise, midnight, 1.0),
        set = riseSet(body, observer, Direction.Set, midnight, 1.0),
    )
}

