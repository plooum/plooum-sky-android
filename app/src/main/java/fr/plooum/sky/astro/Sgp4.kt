// SGP4 orbit propagation for near-earth satellites (period under 225 min: the ISS, Tiangong), from their two-line
// elements. Ported from satellite.js (https://github.com/shashwatak/satellite-js, MIT, (c) 2013 Shashwat Kandadai,
// UCSC), itself from the code of David Vallado (Hoots, Roehrich 1980; Vallado, Crawford, Hujsak, Kelso 2006), as the
// Plooum website uses it (frontend/vendor/satellite/satellite.js): twoline2satrec, sgp4init, initl and sgp4 in the
// "i" (improved) mode, without the deep-space part; gstime, eciToEcf and ecfToLookAngles.
package fr.plooum.sky.astro

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val TWO_PI = PI * 2
private const val DEG2RAD = PI / 180
private const val EARTH_RADIUS = 6378.135          // km (WGS-72)
private const val MU = 398600.8                    // km3 / s2
private val XKE = 60.0 / sqrt(EARTH_RADIUS * EARTH_RADIUS * EARTH_RADIUS / MU)
private const val J2 = 0.001082616
private const val J3 = -0.00000253881
private const val J4 = -0.00000165597
private const val J3OJ2 = J3 / J2
private const val X2O3 = 2.0 / 3.0
private const val XPDOTP = 1440.0 / (2.0 * PI)
private const val TEMP4 = 1.5e-12

/** Julian date of an instant (milliseconds since 1970). */
fun julianDate(ms: Long): Double = ms / 86_400_000.0 + 2440587.5

/** Greenwich mean sidereal time in radians for a Julian date (UT1). */
fun gstime(jd: Double): Double {
    val tut1 = (jd - 2451545.0) / 36525.0
    var temp = -6.2e-6 * tut1 * tut1 * tut1 + 0.093104 * tut1 * tut1 + (876600.0 * 3600 + 8640184.812866) * tut1 + 67310.54841
    temp = temp * DEG2RAD / 240.0 % TWO_PI
    if (temp < 0.0) temp += TWO_PI
    return temp
}

/** A satellite's orbit from its two-line elements; [IllegalArgumentException] for a bad or deep-space one. */
class Sgp4(line1: String, line2: String) {
    /** Julian date of the elements. */
    val jdEpoch: Double

    private val bstar: Double
    private val ecco: Double
    private val argpo: Double
    private val inclo: Double
    private val mo: Double
    private val no: Double
    private val nodeo: Double

    private var isimp = 0
    private var aycof = 0.0
    private var con41 = 0.0
    private var cc1 = 0.0
    private var cc4 = 0.0
    private var cc5 = 0.0
    private var d2 = 0.0
    private var d3 = 0.0
    private var d4 = 0.0
    private var delmo = 0.0
    private var eta = 0.0
    private var argpdot = 0.0
    private var omgcof = 0.0
    private var sinmao = 0.0
    private var t2cof = 0.0
    private var t3cof = 0.0
    private var t4cof = 0.0
    private var t5cof = 0.0
    private var x1mth2 = 0.0
    private var x7thm1 = 0.0
    private var mdot = 0.0
    private var nodedot = 0.0
    private var xlcof = 0.0
    private var xmcof = 0.0
    private var nodecf = 0.0

    init {
        require(line1.length >= 63 && line2.length >= 63 && line1.startsWith("1 ") && line2.startsWith("2 ")) { "Not a TLE" }
        try {
            val epochyr = line1.substring(18, 20).trim().toInt()
            val epochdays = line1.substring(20, 32).trim().toDouble()
            bstar = "${line1[53]}.${line1.substring(54, 59)}E${line1.substring(59, 61)}".replace(" ", "").let {
                if (it.startsWith(".")) "0$it" else it.replace("-.", "-0.").replace("+.", "0.")
            }.toDouble()
            inclo = line2.substring(8, 16).trim().toDouble() * DEG2RAD
            nodeo = line2.substring(17, 25).trim().toDouble() * DEG2RAD
            ecco = ("0." + line2.substring(26, 33).replace(' ', '0')).toDouble()
            argpo = line2.substring(34, 42).trim().toDouble() * DEG2RAD
            mo = line2.substring(43, 51).trim().toDouble() * DEG2RAD
            val noKozai = line2.substring(52, 63).trim().toDouble() / XPDOTP
            val year = if (epochyr < 57) epochyr + 2000 else epochyr + 1900
            // jday(year, 1, 1) + the day of the year (1 for January 1st at 0 h).
            val jan1 = 367.0 * year - floor(7 * year * 0.25) + floor(275 / 9.0) + 1 + 1721013.5
            jdEpoch = jan1 + epochdays - 1
            no = initialize(noKozai)
        } catch (e: NumberFormatException) {
            throw IllegalArgumentException("Bad TLE: ${e.message}")
        }
    }

    /** sgp4init and initl, near-earth only: the secular and drag coefficients. Returns the un-Kozai'd mean motion. */
    private fun initialize(noKozai: Double): Double {
        val ss = 78.0 / EARTH_RADIUS + 1.0
        val qzms2t = ((120.0 - 78.0) / EARTH_RADIUS).pow(4)

        // initl
        val eccsq = ecco * ecco
        val omeosq = 1.0 - eccsq
        val rteosq = sqrt(omeosq)
        val cosio = cos(inclo)
        val cosio2 = cosio * cosio
        val ak = (XKE / noKozai).pow(X2O3)
        val d1 = 0.75 * J2 * (3.0 * cosio2 - 1.0) / (rteosq * omeosq)
        var delPrime = d1 / (ak * ak)
        val adel = ak * (1.0 - delPrime * delPrime - delPrime * (1.0 / 3.0 + 134.0 * delPrime * delPrime / 81.0))
        delPrime = d1 / (adel * adel)
        val no = noKozai / (1.0 + delPrime)
        val ao = (XKE / no).pow(X2O3)
        val sinio = sin(inclo)
        val po = ao * omeosq
        val con42 = 1.0 - 5.0 * cosio2
        con41 = -con42 - cosio2 - cosio2
        val posq = po * po
        val rp = ao * (1.0 - ecco)

        require(2 * PI / no < 225.0) { "Deep-space orbit: not supported" }

        isimp = if (rp < 220.0 / EARTH_RADIUS + 1.0) 1 else 0
        var sfour = ss
        var qzms24 = qzms2t
        val perige = (rp - 1.0) * EARTH_RADIUS
        if (perige < 156.0) {
            sfour = perige - 78.0
            if (perige < 98.0) sfour = 20.0
            qzms24 = ((120.0 - sfour) / EARTH_RADIUS).pow(4)
            sfour = sfour / EARTH_RADIUS + 1.0
        }
        val pinvsq = 1.0 / posq
        val tsi = 1.0 / (ao - sfour)
        eta = ao * ecco * tsi
        val etasq = eta * eta
        val eeta = ecco * eta
        val psisq = abs(1.0 - etasq)
        val coef = qzms24 * tsi.pow(4.0)
        val coef1 = coef / psisq.pow(3.5)
        val cc2 = coef1 * no * (ao * (1.0 + 1.5 * etasq + eeta * (4.0 + etasq)) +
            0.375 * J2 * tsi / psisq * con41 * (8.0 + 3.0 * etasq * (8.0 + etasq)))
        cc1 = bstar * cc2
        val cc3 = if (ecco > 1.0e-4) -2.0 * coef * tsi * J3OJ2 * no * sinio / ecco else 0.0
        x1mth2 = 1.0 - cosio2
        cc4 = 2.0 * no * coef1 * ao * omeosq * (eta * (2.0 + 0.5 * etasq) + ecco * (0.5 + 2.0 * etasq) -
            J2 * tsi / (ao * psisq) * (-3.0 * con41 * (1.0 - 2.0 * eeta + etasq * (1.5 - 0.5 * eeta)) +
                0.75 * x1mth2 * (2.0 * etasq - eeta * (1.0 + etasq)) * cos(2.0 * argpo)))
        cc5 = 2.0 * coef1 * ao * omeosq * (1.0 + 2.75 * (etasq + eeta) + eeta * etasq)
        val cosio4 = cosio2 * cosio2
        val temp1 = 1.5 * J2 * pinvsq * no
        val temp2 = 0.5 * temp1 * J2 * pinvsq
        val temp3 = -0.46875 * J4 * pinvsq * pinvsq * no
        mdot = no + 0.5 * temp1 * rteosq * con41 + 0.0625 * temp2 * rteosq * (13.0 - 78.0 * cosio2 + 137.0 * cosio4)
        argpdot = -0.5 * temp1 * con42 + 0.0625 * temp2 * (7.0 - 114.0 * cosio2 + 395.0 * cosio4) +
            temp3 * (3.0 - 36.0 * cosio2 + 49.0 * cosio4)
        val xhdot1 = -temp1 * cosio
        nodedot = xhdot1 + (0.5 * temp2 * (4.0 - 19.0 * cosio2) + 2.0 * temp3 * (3.0 - 7.0 * cosio2)) * cosio
        omgcof = bstar * cc3 * cos(argpo)
        xmcof = if (ecco > 1.0e-4) -X2O3 * coef * bstar / eeta else 0.0
        nodecf = 3.5 * omeosq * xhdot1 * cc1
        t2cof = 1.5 * cc1
        xlcof = if (abs(cosio + 1.0) > 1.5e-12) {
            -0.25 * J3OJ2 * sinio * (3.0 + 5.0 * cosio) / (1.0 + cosio)
        } else {
            -0.25 * J3OJ2 * sinio * (3.0 + 5.0 * cosio) / TEMP4
        }
        aycof = -0.5 * J3OJ2 * sinio
        val delmotemp = 1.0 + eta * cos(mo)
        delmo = delmotemp * delmotemp * delmotemp
        sinmao = sin(mo)
        x7thm1 = 7.0 * cosio2 - 1.0
        if (isimp != 1) {
            val cc1sq = cc1 * cc1
            d2 = 4.0 * ao * tsi * cc1sq
            val temp = d2 * tsi * cc1 / 3.0
            d3 = (17.0 * ao + sfour) * temp
            d4 = 0.5 * temp * ao * tsi * (221.0 * ao + 31.0 * sfour) * cc1
            t3cof = d2 + 2.0 * cc1sq
            t4cof = 0.25 * (3.0 * d3 + cc1 * (12.0 * d2 + 10.0 * cc1sq))
            t5cof = 0.2 * (3.0 * d4 + 12.0 * cc1 * d3 + 6.0 * d2 * d2 + 15.0 * cc1sq * (2.0 * d2 + cc1sq))
        }
        return no
    }

    /** Position (km, TEME, nearly the true equator of date) at a Julian date, or null when the model fails. */
    fun positionAt(jd: Double): DoubleArray? = propagate((jd - jdEpoch) * 1440.0)

    /** sgp4: position (km) [tsince] minutes after the epoch, or null (decayed, eccentricity out of range...). */
    fun propagate(tsince: Double): DoubleArray? {
        val t = tsince
        val xmdf = mo + mdot * t
        val argpdf = argpo + argpdot * t
        val nodedf = nodeo + nodedot * t
        var argpm = argpdf
        var mm = xmdf
        val t2 = t * t
        var nodem = nodedf + nodecf * t2
        var tempa = 1.0 - cc1 * t
        var tempe = bstar * cc4 * t
        var templ = t2cof * t2
        if (isimp != 1) {
            val delomg = omgcof * t
            val delmtemp = 1.0 + eta * cos(xmdf)
            val delm = xmcof * (delmtemp * delmtemp * delmtemp - delmo)
            val temp = delomg + delm
            mm = xmdf + temp
            argpm = argpdf - temp
            val t3 = t2 * t
            val t4 = t3 * t
            tempa = tempa - d2 * t2 - d3 * t3 - d4 * t4
            tempe += bstar * cc5 * (sin(mm) - sinmao)
            templ = templ + t3cof * t3 + t4 * (t4cof + t * t5cof)
        }
        var nm = no
        var em = ecco
        val inclm = inclo
        if (nm <= 0.0) return null
        val am = (XKE / nm).pow(X2O3) * tempa * tempa
        nm = XKE / am.pow(1.5)
        em -= tempe
        if (em >= 1.0 || em < -0.001) return null
        if (em < 1.0e-6) em = 1.0e-6
        mm += no * templ
        var xlm = mm + argpm + nodem
        nodem %= TWO_PI
        argpm %= TWO_PI
        xlm %= TWO_PI
        mm = (xlm - argpm - nodem) % TWO_PI

        val sinip = sin(inclm)
        val cosip = cos(inclm)
        val ep = em
        val axnl = ep * cos(argpm)
        var temp = 1.0 / (am * (1.0 - ep * ep))
        val aynl = ep * sin(argpm) + temp * aycof
        val xl = mm + argpm + nodem + temp * xlcof * axnl

        // Kepler's equation.
        val u = (xl - nodem) % TWO_PI
        var eo1 = u
        var tem5 = 9999.9
        var ktr = 1
        var sineo1 = 0.0
        var coseo1 = 0.0
        while (abs(tem5) >= 1.0e-12 && ktr <= 10) {
            sineo1 = sin(eo1)
            coseo1 = cos(eo1)
            tem5 = 1.0 - coseo1 * axnl - sineo1 * aynl
            tem5 = (u - aynl * coseo1 + axnl * sineo1 - eo1) / tem5
            if (abs(tem5) >= 0.95) tem5 = if (tem5 > 0.0) 0.95 else -0.95
            eo1 += tem5
            ktr += 1
        }

        // Short-period periodics.
        val ecose = axnl * coseo1 + aynl * sineo1
        val esine = axnl * sineo1 - aynl * coseo1
        val el2 = axnl * axnl + aynl * aynl
        val pl = am * (1.0 - el2)
        if (pl < 0.0) return null
        val rl = am * (1.0 - ecose)
        val betal = sqrt(1.0 - el2)
        temp = esine / (1.0 + betal)
        val sinu = am / rl * (sineo1 - aynl - axnl * temp)
        val cosu = am / rl * (coseo1 - axnl + aynl * temp)
        var su = atan2(sinu, cosu)
        val sin2u = (cosu + cosu) * sinu
        val cos2u = 1.0 - 2.0 * sinu * sinu
        temp = 1.0 / pl
        val temp1 = 0.5 * J2 * temp
        val temp2 = temp1 * temp
        val mrt = rl * (1.0 - 1.5 * temp2 * betal * con41) + 0.5 * temp1 * x1mth2 * cos2u
        if (mrt < 1.0) return null          // decayed
        su -= 0.25 * temp2 * x7thm1 * sin2u
        val xnode = nodem + 1.5 * temp2 * cosip * sin2u
        val xinc = inclm + 1.5 * temp2 * cosip * sinip * cos2u

        val sinsu = sin(su)
        val cossu = cos(su)
        val snod = sin(xnode)
        val cnod = cos(xnode)
        val sini = sin(xinc)
        val cosi = cos(xinc)
        val xmx = -snod * cosi
        val xmy = cnod * cosi
        val ux = xmx * sinsu + cnod * cossu
        val uy = xmy * sinsu + snod * cossu
        val uz = sini * sinsu
        return doubleArrayOf(mrt * ux * EARTH_RADIUS, mrt * uy * EARTH_RADIUS, mrt * uz * EARTH_RADIUS)
    }
}

/**
 * Altitude and azimuth in degrees of an ECI position ([eci], km) seen from (lat, lon) in degrees at sea level, at
 * Greenwich sidereal time [gmst] (radians): eciToEcf, then ecfToLookAngles of satellite.js.
 */
fun lookAngles(eci: DoubleArray, gmst: Double, lat: Double, lon: Double): Horizontal {
    val x = eci[0] * cos(gmst) + eci[1] * sin(gmst)
    val y = eci[0] * -sin(gmst) + eci[1] * cos(gmst)
    val z = eci[2]
    // geodeticToEcf (WGS-84)
    val la = lat * DEG2RAD
    val lo = lon * DEG2RAD
    val a = 6378.137
    val b = 6356.7523142
    val f = (a - b) / a
    val e2 = 2 * f - f * f
    val normal = a / sqrt(1 - e2 * sin(la) * sin(la))
    val ox = normal * cos(la) * cos(lo)
    val oy = normal * cos(la) * sin(lo)
    val oz = normal * (1 - e2) * sin(la)
    val rx = x - ox
    val ry = y - oy
    val rz = z - oz
    val topS = sin(la) * cos(lo) * rx + sin(la) * sin(lo) * ry - cos(la) * rz
    val topE = -sin(lo) * rx + cos(lo) * ry
    val topZ = cos(la) * cos(lo) * rx + cos(la) * sin(lo) * ry + sin(la) * rz
    val range = sqrt(topS * topS + topE * topE + topZ * topZ)
    val el = asin(topZ / range)
    val az = atan2(-topE, topS) + PI
    return Horizontal(alt = el / DEG2RAD, az = (az / DEG2RAD % 360 + 360) % 360)
}
