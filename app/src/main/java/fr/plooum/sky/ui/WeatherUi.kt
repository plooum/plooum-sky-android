// Observing weather in "Ce soir": the cloud cover of each hour from sunset to sunrise as a band, the hours under it,
// the verdict and the credit; and the pictogram put before passes and events. From nightHtml and iconHtml of
// frontend/js/sky-weather.js of the Plooum website.
package fr.plooum.sky.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import fr.plooum.sky.R
import fr.plooum.sky.data.SkyClass
import fr.plooum.sky.data.Verdict
import fr.plooum.sky.data.WeatherHour
import fr.plooum.sky.data.nearestHour
import fr.plooum.sky.data.nightBand
import fr.plooum.sky.data.skyClassAt
import fr.plooum.sky.data.verdict
import fr.plooum.sky.ui.theme.InfoBlue
import fr.plooum.sky.ui.theme.Muted
import fr.plooum.sky.ui.theme.Ok
import fr.plooum.sky.ui.theme.Warn
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

private val BandColor = mapOf(SkyClass.Clear to Color(0xFF2E9D6B), SkyClass.Hazy to Color(0xFFD4A017), SkyClass.Cloudy to Color(0xFF7D8794))
private val VerdictColor = mapOf(SkyClass.Clear to Ok, SkyClass.Hazy to Warn, SkyClass.Cloudy to Muted)
private val IconColor = mapOf(SkyClass.Clear to Warn, SkyClass.Hazy to InfoBlue, SkyClass.Cloudy to Muted)

fun weatherIcon(c: SkyClass) = when (c) {
    SkyClass.Clear -> "☀"
    SkyClass.Hazy -> "⛅"
    SkyClass.Cloudy -> "☁"
}

fun weatherLabel(c: SkyClass) = when (c) {
    SkyClass.Clear -> R.string.weather_clear
    SkyClass.Hazy -> R.string.weather_hazy
    SkyClass.Cloudy -> R.string.weather_cloudy
}

fun iconColor(c: SkyClass): Color = IconColor.getValue(c)

/** "☀ " in the colour of the sky expected at [date], before the text of a pass or an event; empty outside the forecast. */
fun weatherPrefix(hours: List<WeatherHour>?, date: Instant): AnnotatedString = buildAnnotatedString {
    val c = skyClassAt(hours, date) ?: return@buildAnnotatedString
    withStyle(SpanStyle(color = iconColor(c))) { append(weatherIcon(c)) }
    append(" ")
}

/** The verdict's sentence: "Ciel dégagé de 22 h à 3 h". */
@Composable
fun verdictText(v: Verdict, zone: ZoneId): String {
    fun h(i: Instant?) = nearestHour(i!!, zone)
    return when (v.kind) {
        Verdict.Kind.AllClear -> stringResource(R.string.weather_all_clear)
        Verdict.Kind.Clear -> stringResource(R.string.weather_clear_from, h(v.from), h(v.to))
        Verdict.Kind.AllCloudy -> stringResource(R.string.weather_all_cloudy)
        Verdict.Kind.AllHazy -> stringResource(R.string.weather_all_hazy)
        Verdict.Kind.Breaks -> stringResource(R.string.weather_breaks, h(v.from), h(v.to))
    }
}

/** The band, the hours, the verdict and the credit; nothing without forecast hours over the night. */
@Composable
fun NightWeather(hours: List<WeatherHour>?, sunset: Instant?, sunrise: Instant?, zone: ZoneId) {
    val segments = nightBand(hours, sunset, sunrise)
    val v = verdict(segments) ?: return
    val start = segments.first().from.toEpochMilli()
    val total = segments.last().to.toEpochMilli() - start
    val description = stringResource(R.string.weather_band)
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .semantics { contentDescription = description },
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            for (s in segments) {
                val minutes = max(1, ((s.to.toEpochMilli() - s.from.toEpochMilli()) / 60_000.0).roundToInt())
                Box(Modifier.weight(minutes.toFloat()).fillMaxHeight().background(BandColor.getValue(s.cls)))
            }
        }
        // Hour marks, at most about 6, not too near the ends.
        val first = ZonedDateTime.ofInstant(Instant.ofEpochMilli(start), zone).truncatedTo(ChronoUnit.HOURS)
        val step = max(1, ceil(total / 3_600_000.0 / 6).toInt())
        val marks = buildList {
            var t = first.plusHours(1)
            while (t.toInstant().toEpochMilli() < start + total) {
                val left = (t.toInstant().toEpochMilli() - start).toFloat() / total
                if (left >= 0.06f && left <= 0.94f && Math.floorMod(t.hour - first.hour, 24) % step == 0) add(left to t.hour)
                t = t.plusHours(1)
            }
        }
        Layout(
            content = {
                for ((_, hour) in marks) {
                    Text(stringResource(R.string.weather_hour, hour), color = Muted, style = MaterialTheme.typography.labelSmall)
                }
            },
            modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
        ) { measurables, constraints ->
            val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0)) }
            val height = placeables.maxOfOrNull { it.height } ?: 0
            layout(constraints.maxWidth, height) {
                placeables.forEachIndexed { k, p ->
                    val x = (marks[k].first * constraints.maxWidth - p.width / 2f).roundToInt()
                    p.place(x.coerceIn(0, constraints.maxWidth - p.width), 0)
                }
            }
        }
        Text(
            "${weatherIcon(v.tone)} ${verdictText(v, zone)}",
            color = VerdictColor.getValue(v.tone),
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 2.dp),
        )
        Note(stringResource(R.string.weather_credit))
    }
}
