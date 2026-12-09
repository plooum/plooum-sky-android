// Geometry of the 360° view: where the observer looks (camera axes from a direction or from the phone's orientation)
// and the stereographic projection around that direction (circles stay circles, so the Moon and the constellations
// keep their shape even at a wide angle). Ported from frontend/js/sky-immersive.js of the Plooum website.
package fr.plooum.sky.ui

import androidx.compose.ui.geometry.Offset
import fr.plooum.sky.astro.Horizontal
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

const val FOV_MIN = 30.0
const val FOV_MAX = 150.0
const val FOV_START = 100.0     // degrees across the larger side of the screen
private const val BEHIND = -0.2 // points further behind than this (cosine of the angle to the view) are not drawn
private const val RAD = PI / 180
private const val DEG = 180 / PI

/** A vector of the horizontal frame: x east, y north, z up. */
data class V3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = V3(x * k, y * k, z * k)
    infix fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun unit(): V3 {
        val l = sqrt(this dot this)
        return if (l == 0.0) this else this * (1 / l)
    }
}

/** Unit vector towards an altitude and azimuth, in degrees. */
fun vec(alt: Double, az: Double): V3 {
    val ca = cos(alt * RAD)
    return V3(ca * sin(az * RAD), ca * cos(az * RAD), sin(alt * RAD))
}

/** Altitude and azimuth of a direction. */
fun aim(f: V3): Horizontal =
    Horizontal(alt = asin(f.z.coerceIn(-1.0, 1.0)) * DEG, az = (atan2(f.x, f.y) * DEG + 360) % 360)

/** Camera axes: right and up on the screen, forward the direction looked at. */
class Basis(val r: V3, val u: V3, val f: V3)

/** Looking towards an azimuth ([yaw]) and an altitude ([pitch]), in degrees, the horizon level. */
fun lookBasis(yaw: Double, pitch: Double): Basis {
    val cy = cos(yaw * RAD)
    val sy = sin(yaw * RAD)
    val cp = cos(pitch * RAD)
    val sp = sin(pitch * RAD)
    return Basis(r = V3(cy, -sy, 0.0), u = V3(-sy * sp, -cy * sp, cp), f = V3(sy * cp, cy * cp, sp))
}

/**
 * Camera axes from the phone's rotation matrix ([SensorManager.getRotationMatrixFromVector], 3 x 3 row-major: device
 * axes to east-north-up): the camera looks out of the back of the phone, the screen's right and up follow its
 * rotation ([screenAngle], 0, 90, 180 or 270 degrees counterclockwise). [declination] (degrees, east positive) turns
 * the magnetic north of the sensor into the true north.
 */
fun sensorBasis(m: FloatArray, screenAngle: Int, declination: Double = 0.0): Basis {
    val cd = cos(declination * RAD)
    val sd = sin(declination * RAD)
    fun column(k: Int): V3 {
        val x = m[k].toDouble()
        val y = m[3 + k].toDouble()
        return V3(x * cd + y * sd, -x * sd + y * cd, m[6 + k].toDouble())
    }
    val x = column(0)
    val y = column(1)
    val z = column(2)
    val ct = cos(screenAngle * RAD)
    val st = sin(screenAngle * RAD)
    return Basis(r = x * ct - y * st, u = x * st + y * ct, f = z * -1.0)
}

/** Low-pass towards [raw] (1 = raw), the frame kept orthonormal: the sensors shake. */
fun smooth(prev: Basis, raw: Basis, k: Double): Basis {
    val f = (prev.f + (raw.f - prev.f) * k).unit()
    val u0 = (prev.u + (raw.u - prev.u) * k).unit()
    val r = (f cross u0).unit()
    return Basis(r = r, u = r cross f, f = f)
}

/** Stereographic projection around the direction looked at, [fov] degrees across the larger side of a w x h screen. */
class Projector(val basis: Basis, fov: Double, val width: Float, val height: Float) {
    /** Pixels for a unit of the projection plane. */
    val scale = max(width, height) / 2 / (2 * tan(fov / 4 * RAD))
    private val cx = width / 2.0
    private val cy = height / 2.0

    /** Screen position of a direction, null when it is behind the observer. */
    fun project(p: V3): Offset? {
        val dz = p dot basis.f
        if (dz < BEHIND) return null
        val k = 2 / (1 + dz) * scale
        return Offset((cx + (p dot basis.r) * k).toFloat(), (cy - (p dot basis.u) * k).toFloat())
    }

    fun at(alt: Double, az: Double): Offset? = project(vec(alt, az))

    /** Direction seen at a screen position (the inverse projection). */
    fun direction(x: Double, y: Double): V3 {
        val px = (x - cx) / scale
        val py = (cy - y) / scale
        val rho2 = px * px + py * py
        val dz = (4 - rho2) / (4 + rho2)
        val m = (1 + dz) / 2
        return basis.r * (px * m) + basis.u * (py * m) + basis.f * dz
    }

    /** Whether a point is on the screen, give or take [margin] pixels. */
    fun onScreen(p: Offset?, margin: Float = 40f) =
        p != null && p.x > -margin && p.x < width + margin && p.y > -margin && p.y < height + margin
}
