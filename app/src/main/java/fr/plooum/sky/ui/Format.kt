// French date and time texts of the Ciel page, ported from frontend/js/views/sky.js of the Plooum website.
package fr.plooum.sky.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private val FR = Locale.FRENCH
private val HHMM = DateTimeFormatter.ofPattern("HH:mm", FR)
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", FR)
private val EVENT = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", FR)

/** "21:05", or "—" without a date. */
fun hhmm(d: Instant?, zone: ZoneId): String = d?.let { HHMM.format(it.atZone(zone)) } ?: "—"

/** "mar. 8 déc." */
fun dayLabel(d: Instant, zone: ZoneId): String = DAY.format(d.atZone(zone))

/** "mar. 8 déc., 21:05" */
fun eventDate(d: Instant, zone: ZoneId): String = EVENT.format(d.atZone(zone))

fun sameDay(a: Instant, b: Instant, zone: ZoneId) = a.atZone(zone).toLocalDate() == b.atZone(zone).toLocalDate()

/** "dans 3 jours", "dans 5 h", "dans 40 min", "il y a 2 h" from a difference in milliseconds. */
fun relativeTime(diffMs: Long): String {
    val min = (abs(diffMs) / 60_000.0).roundToLong()
    val text = when {
        min < 60 -> "$min min"
        min < 48 * 60 -> "${(min / 60.0).roundToLong()} h"
        else -> "${(min / 1440.0).roundToLong()} jours"
    }
    return if (diffMs >= 0) "dans $text" else "il y a $text"
}

/** "+2 h 15", "-0 h 40", "+3 j 4 h 05" from a number of minutes. */
fun offsetText(min: Long): String {
    val a = abs(min)
    val sign = if (min < 0) "-" else "+"
    if (a >= 1440) return "$sign${a / 1440} j ${(a % 1440) / 60} h ${"%02d".format(a % 60)}"
    return "$sign${a / 60} h ${"%02d".format(a % 60)}"
}

/** "48,85° N, 2,35° E" */
fun positionText(lat: Double, lon: Double): String {
    fun f(v: Double) = String.format(FR, "%.2f", abs(v))
    return "${f(lat)}° ${if (lat >= 0) "N" else "S"}, ${f(lon)}° ${if (lon >= 0) "E" else "O"}"
}
