// The deep sky: galaxies, clusters and nebulae of d3-celestial (deepSky of assets/sky/sky-data.json) and the Milky
// Way map (assets/sky/milkyway.png). Ported from frontend/js/sky-deep.js and skyAt of frontend/js/sky-astro.js of the
// Plooum website.
package fr.plooum.sky.astro

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

enum class DeepKind(val label: String, val red: Int, val green: Int, val blue: Int) {
    Galaxy("Galaxie", 255, 214, 196),
    Globular("Amas globulaire", 255, 236, 170),
    Open("Amas d'étoiles", 255, 236, 170),
    Nebula("Nébuleuse", 150, 232, 214);

    companion object {
        fun of(id: String) = when (id) {
            "galaxy" -> Galaxy
            "globular" -> Globular
            "open" -> Open
            "nebula" -> Nebula
            else -> throw IllegalArgumentException("Unknown deep-sky kind $id")
        }
    }
}

/**
 * A deep-sky object: J2000 equatorial coordinates in degrees, magnitude, major and minor size in arcminutes, position
 * angle of the major axis in degrees (0 when unknown); [name] is French, or "" when it has none.
 */
class DeepSkyObject(
    val id: String,
    val name: String,
    val kind: DeepKind,
    val ra: Double,
    val dec: Double,
    val mag: Double,
    val major: Double,
    val minor: Double,
    val pa: Double,
) {
    /** "Galaxie d'Andromède (M31)", or "Amas globulaire M3" without a name. */
    val title: String get() = if (name.isNotEmpty()) "$name ($id)" else "${kind.label} $id"
}

/**
 * Where a deep-sky object stands, with the points 1 degree towards the celestial north and east of it: projected,
 * they orient its ellipse (position angle) and give its scale.
 */
class DeepPosition(val obj: DeepSkyObject, val alt: Double, val az: Double, val north: Horizontal, val east: Horizontal)

/** Whether the deep sky shows at all: it fades in during the nautical twilight. [dark] is 0 by day, 1 at night. */
fun deepVisibility(dark: Double): Double = ((dark - 0.3) / 0.5).coerceIn(0.0, 1.0)

/** Colour of the Milky Way's glow, and its opacity at the brightest level in full night. */
const val MILKY_WAY_RGB = 0xCDDAFF
const val MILKY_WAY_ALPHA = 0.42

/**
 * The Milky Way map: [w] x [h] gray levels, equirectangular (RA 0 on the left, increasing to the right, north up),
 * 0 for none to 255 inside all 5 contours.
 */
class MilkyWayMap(val w: Int, val h: Int, val gray: ByteArray) {
    init {
        require(gray.size == w * h) { "Milky Way map: ${gray.size} levels for $w x $h" }
    }

    private fun level(x: Int, y: Int) = gray[y * w + x].toInt() and 0xFF

    /** Brightness (0..1) at J2000 equatorial coordinates in degrees, bilinear: the map is half a degree. */
    fun at(raDeg: Double, decDeg: Double): Double {
        val ppd = w / 360.0
        val fx = raDeg * ppd - 0.5
        val fy = (90 - decDeg) * ppd - 0.5
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt().coerceIn(0, h - 1)
        val y1 = minOf(y0 + 1, h - 1)
        val tx = fx - x0
        val ty = (fy - y0).coerceIn(0.0, 1.0)
        val xa = Math.floorMod(x0, w)
        val xb = (xa + 1) % w
        val top = level(xa, y0) * (1 - tx) + level(xb, y0) * tx
        val bottom = level(xa, y1) * (1 - tx) + level(xb, y1) * tx
        return (top * (1 - ty) + bottom * ty) / 255
    }

    /**
     * Brightness towards a horizontal unit vector (x east, y north, z up) for an observer at latitude [lat] and local
     * sidereal time [lst] (degrees). Precession is ignored: well under a pixel of the map.
     */
    fun towards(x: Double, y: Double, z: Double, lat: Double, lst: Double): Double = sampler(lat, lst).at(x, y, z)

    /** [towards] for many directions from the same place and time. */
    fun sampler(lat: Double, lst: Double): Sampler = Sampler(this, sin(lat * RAD), cos(lat * RAD), lst)

    class Sampler internal constructor(private val map: MilkyWayMap, private val sl: Double, private val cl: Double, private val lst: Double) {
        fun at(x: Double, y: Double, z: Double): Double {
            val dec = asin((z * sl + y * cl).coerceIn(-1.0, 1.0)) * DEG
            val ha = atan2(-x, cl * z - sl * y) * DEG
            return map.at(((lst - ha) % 360 + 360) % 360, dec)
        }
    }
}

private const val RAD = PI / 180
private const val DEG = 180 / PI
