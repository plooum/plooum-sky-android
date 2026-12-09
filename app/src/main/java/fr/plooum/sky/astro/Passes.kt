// Passes of satellites (the ISS, Tiangong) over the observer, from their two-line elements. Ported from
// frontend/js/sky-passes.js of the Plooum website (propagation: Sgp4.kt; the Sun: Astronomy Engine).
// A pass is visible while the satellite is above the horizon, lit by the Sun (cylindrical shadow of the Earth) and the
// Sun is below -6° at the observer; only the visible part is kept, and only if it reaches 10°. Passes that reach 10°
// without being visible are kept too, whole, with why they cannot be seen: the Earth's shadow, or daylight.
package fr.plooum.sky.astro

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.RotationMatrix
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.geoVector
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.rotationEqjEqd
import java.time.Instant
import kotlin.math.sqrt

const val PASS_MAX_AGE_DAYS = 7      // older elements give no pass
const val PASS_MIN_PEAK = 10.0       // degrees
const val PASS_TWILIGHT = -6.0       // Sun altitude, degrees
private const val COARSE = 30_000L   // ms, scan step
private const val FINE = 5_000L      // ms, step inside a pass
private const val EARTH_KM = 6378.137
private const val DAY_MS = 86_400_000L

/** A satellite and its orbital elements; [epoch] is theirs. */
class Satellite(val name: String, val norad: Int, val tle1: String, val tle2: String, val epoch: Instant) {
    /** Null when the elements cannot be used (bad, or a deep-space orbit). */
    internal val orbit: Sgp4? by lazy {
        try {
            Sgp4(tle1, tle2)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Elements too old to predict anything useful. */
    fun isStale(now: Instant): Boolean = now.toEpochMilli() - epoch.toEpochMilli() > PASS_MAX_AGE_DAYS * DAY_MS
}

class PassPoint(val date: Instant, val alt: Double, val az: Double)

/** Why a satellite above the horizon cannot be seen. */
enum class Unseen { Shadow, Day }

/**
 * A pass: its [start], highest point and [end]. Visible ([why] null): the visible part of the pass; otherwise the
 * whole pass, from rise to set.
 */
class SatPass(val sat: Satellite, val start: PassPoint, val max: PassPoint, val end: PassPoint, val why: Unseen?) {
    val visible: Boolean get() = why == null
}

private class SatLook(val alt: Double, val az: Double, val pos: DoubleArray)

// Where the satellite is seen from the observer at ms (alt negative below the horizon), or null when SGP4 fails.
private fun look(sat: Satellite, ms: Long, lat: Double, lon: Double): SatLook? {
    val orbit = sat.orbit ?: return null
    val jd = julianDate(ms)
    val pos = orbit.positionAt(jd) ?: return null
    val h = lookAngles(pos, gstime(jd), lat, lon)
    return SatLook(h.alt, h.az, pos)
}

private fun point(sat: Satellite, ms: Long, lat: Double, lon: Double): PassPoint? =
    look(sat, ms, lat, lon)?.let { PassPoint(Instant.ofEpochMilli(ms), it.alt, it.az) }

/** Altitude and azimuth of the satellite at [date]. */
fun satPosition(sat: Satellite, date: Instant, lat: Double, lon: Double): Horizontal? =
    look(sat, date.toEpochMilli(), lat, lon)?.let { Horizontal(it.alt, it.az) }

private fun time(ms: Long): Time = Time.fromMillisecondsSince1970(ms)

private fun sunAltitude(time: Time, observer: Observer): Double {
    val eq = equator(Body.Sun, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
    return horizon(time, observer, eq.ra, eq.dec, Refraction.Normal).altitude
}

// Whether the satellite at ECI position pos is outside the Earth's cylindrical shadow. rot turns the J2000 Sun vector
// into the true equator of date, which is (nearly) the frame of the SGP4 output.
private fun lit(pos: DoubleArray, time: Time, rot: RotationMatrix): Boolean {
    val v = rot.rotate(geoVector(Body.Sun, time, Aberration.Corrected))
    val n = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
    val sx = v.x / n
    val sy = v.y / n
    val sz = v.z / n
    val along = pos[0] * sx + pos[1] * sy + pos[2] * sz
    if (along > 0) return true
    val dx = pos[0] - along * sx
    val dy = pos[1] - along * sy
    val dz = pos[2] - along * sz
    return sqrt(dx * dx + dy * dy + dz * dz) > EARTH_KM
}

/**
 * Whether the satellite at [date] can be seen with the naked eye, same rules as a pass: null when visible, why not
 * otherwise; also null below the horizon (see [satPosition]).
 */
fun satUnseen(sat: Satellite, date: Instant, lat: Double, lon: Double): Unseen? {
    val p = look(sat, date.toEpochMilli(), lat, lon) ?: return null
    if (p.alt <= 0) return null
    val t = time(date.toEpochMilli())
    if (sunAltitude(t, Observer(lat, lon, 0.0)) >= PASS_TWILIGHT) return Unseen.Day
    return if (lit(p.pos, t, rotationEqjEqd(t))) null else Unseen.Shadow
}

// test(lo) differs from test(hi): narrow it down to a second. Returns [last ms with the state of lo, first ms with
// the other state].
private inline fun bisect(lo0: Long, hi0: Long, test: (Long) -> Boolean): Pair<Long, Long> {
    var lo = lo0
    var hi = hi0
    val base = test(lo)
    while (hi - lo > 1000) {
        val mid = Math.floorDiv(lo + hi, 2L)
        if (test(mid) == base) lo = mid else hi = mid
    }
    return lo to hi
}

private class Peak(val ms: Long, val alt: Double)

// The passes of one satellite between ms from and to, visible or not.
private fun satPasses(sat: Satellite, from: Long, to: Long, lat: Double, lon: Double, observer: Observer, rot: RotationMatrix): List<SatPass> {
    val out = mutableListOf<SatPass>()
    fun up(ms: Long) = (look(sat, ms, lat, lon)?.alt ?: 0.0) > 0
    fun visible(ms: Long): Boolean {
        val p = look(sat, ms, lat, lon)
        if (p == null || p.alt <= 0) return false
        val t = time(ms)
        return sunAltitude(t, observer) < PASS_TWILIGHT && lit(p.pos, t, rot)
    }
    fun push(start: Long, peakMs: Long, end: Long, why: Unseen?) {
        val s = point(sat, start, lat, lon)
        val e = point(sat, end, lat, lon)
        val m = point(sat, peakMs, lat, lon)
        if (s != null && e != null && m != null) out.add(SatPass(sat, s, m, e, why))
    }
    // [a, b]: the satellite is above the horizon from a to b.
    fun closePass(a: Long, b: Long) {
        val times = mutableListOf<Long>()
        var t = a
        while (t < b) {
            times.add(t)
            t += FINE
        }
        times.add(b)
        // The Sun moves under 3° in a pass: well above -6°, the whole pass is in daylight (no costly visibility test).
        val daylight = sunAltitude(time((a + b) / 2), observer) > PASS_TWILIGHT + 4
        val flags = if (daylight) BooleanArray(times.size) else BooleanArray(times.size) { visible(times[it]) }
        fun highest(from: Int, to: Int, keep: (Int) -> Boolean): Peak? {
            var peak: Peak? = null
            for (i in from..to) {
                if (!keep(i)) continue
                val p = look(sat, times[i], lat, lon) ?: continue
                if (peak == null || p.alt > peak.alt) peak = Peak(times[i], p.alt)
            }
            return peak
        }
        val i0 = flags.indexOf(true)
        val i1 = flags.lastIndexOf(true)
        val best = if (i0 < 0) null else highest(i0, i1) { flags[it] }
        if (best != null && best.alt >= PASS_MIN_PEAK) {
            val start = if (i0 > 0) bisect(times[i0 - 1], times[i0], ::visible).second else times[i0]
            val end = if (i1 < times.size - 1) bisect(times[i1], times[i1 + 1], ::visible).first else times[i1]
            push(start, best.ms, end, null)
            return
        }
        // Not visible (daylight, the Earth's shadow, or lit only under 10°): kept whole if it reaches 10°.
        val peak = highest(0, times.size - 1) { true }
        if (peak == null || peak.alt < PASS_MIN_PEAK) return
        val day = daylight || sunAltitude(time(peak.ms), observer) >= PASS_TWILIGHT
        push(a, peak.ms, b, if (day) Unseen.Day else Unseen.Shadow)
    }
    var prev = up(from)
    var rise: Long? = if (prev) from else null
    var t = from + COARSE
    while (t <= to + COARSE) {
        val now = up(t)
        if (now && !prev) {
            rise = bisect(t - COARSE, t, ::up).second
        } else if (!now && prev && rise != null) {
            closePass(rise, bisect(t - COARSE, t, ::up).first)
            rise = null
        }
        prev = now
        t += COARSE
    }
    return out
}

/**
 * Passes of [sats] from [start] over [days] days, sorted by start. Passes already over at [start] are dropped;
 * satellites with stale elements have none.
 */
fun satPasses(sats: List<Satellite>, start: Instant, days: Int, lat: Double, lon: Double): List<SatPass> {
    val observer = Observer(lat, lon, 0.0)
    val s = start.toEpochMilli()
    val from = s - 10 * 60_000L          // catch a pass that is under way
    val to = s + days * DAY_MS
    val rot = rotationEqjEqd(time(s + days * DAY_MS / 2))
    return sats
        .filter { !it.isStale(start) }
        .flatMap { satPasses(it, from, to, lat, lon, observer, rot) }
        .filter { it.end.date >= start }
        .sortedBy { it.start.date }
}

/** The track of a pass, a point every [stepS] seconds from its start to its end. */
fun passTrack(pass: SatPass, lat: Double, lon: Double, stepS: Int = 10): List<PassPoint> {
    val out = mutableListOf<PassPoint>()
    val end = pass.end.date.toEpochMilli()
    var t = pass.start.date.toEpochMilli()
    while (t < end) {
        point(pass.sat, t, lat, lon)?.let(out::add)
        t += stepS * 1000L
    }
    out.add(pass.end)
    return out
}

/** A satellite as seen at a moment: where, and why it cannot be seen (null when it can, or below the horizon). */
class SatNow(val sat: Satellite, val alt: Double, val az: Double, val unseen: Unseen?)

/**
 * The satellites at a moment, and the track of the pass the moment falls in ([trackHidden] when that pass cannot be
 * seen): what the dome and the 360° view draw.
 */
class SatLayer(val sats: List<SatNow>, val track: List<PassPoint>?, val trackHidden: Boolean)

fun satLayer(
    sats: List<Satellite>,
    passes: List<SatPass>,
    at: Instant,
    lat: Double,
    lon: Double,
    track: (SatPass) -> List<PassPoint> = { passTrack(it, lat, lon) },
): SatLayer {
    val now = sats.mapNotNull { s ->
        satPosition(s, at, lat, lon)?.let { p -> SatNow(s, p.alt, p.az, if (p.alt > 0) satUnseen(s, at, lat, lon) else null) }
    }
    val pass = passes.find { it.start.date <= at && at <= it.end.date }
    return SatLayer(now, pass?.let(track), pass != null && !pass.visible)
}
