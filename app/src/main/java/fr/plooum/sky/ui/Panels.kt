// The "Ce soir" panel and the "Prochains événements" list, ported from tonightHtml and eventsHtml of
// frontend/js/views/sky.js (Plooum website).
package fr.plooum.sky.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.plooum.sky.R
import fr.plooum.sky.data.AuroraAlert
import fr.plooum.sky.data.WeatherHour
import fr.plooum.sky.data.auroraHour
import fr.plooum.sky.data.kpText
import fr.plooum.sky.astro.EventType
import fr.plooum.sky.astro.SatPass
import fr.plooum.sky.astro.SkyEvent
import fr.plooum.sky.astro.direction
import fr.plooum.sky.astro.Tonight
import fr.plooum.sky.ui.theme.Accent
import fr.plooum.sky.ui.theme.AccentSoft
import fr.plooum.sky.ui.theme.Muted
import fr.plooum.sky.ui.theme.TextMain
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/** A card of the page, with its title. */
@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = TextMain)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = modifier.padding(vertical = 4.dp))
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            color = TextMain,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.4f, fill = false),
        )
    }
}

/**
 * A visible planet: its window on the first line, where and when it stands highest on the second. On one
 * line the text wrapped anywhere on a phone, often leaving the time alone on its own line.
 */
@Composable
private fun PlanetRow(name: String, window: String, best: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Text(name, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(window, color = TextMain, style = MaterialTheme.typography.bodyMedium)
            Text(best, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SubTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = TextMain,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
    )
}

/** The highlighted aurora line: the Kp of the alert and the middle of its 3-hour block. */
@Composable
private fun AuroraLine(a: AuroraAlert, zone: ZoneId) {
    Text(
        "🌌 " + stringResource(R.string.aurora_alert, kpText(a.kp), auroraHour(a, zone)),
        color = Accent,
        fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .padding(top = 4.dp, bottom = 8.dp)
            .fillMaxWidth()
            .background(AccentSoft, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

@Composable
fun TonightPanel(t: Tonight?, passes: List<SatPass>, weather: List<WeatherHour>?, aurora: AuroraAlert?, zone: ZoneId) {
    Section(stringResource(R.string.tonight_title)) {
        when {
            t == null -> Note(stringResource(R.string.computing))
            t.polar -> Note(stringResource(R.string.tonight_no_dark_night))
            else -> {
                aurora?.let { AuroraLine(it, zone) }
                InfoRow(stringResource(R.string.tonight_sunset), hhmm(t.sunset, zone))
                if (t.darkStart != null && t.darkEnd != null) {
                    InfoRow(stringResource(R.string.tonight_dark_night), "${hhmm(t.darkStart, zone)} – ${hhmm(t.darkEnd, zone)}")
                } else {
                    Note(stringResource(R.string.tonight_no_dark_night))
                }
                InfoRow(stringResource(R.string.tonight_sunrise), hhmm(t.sunrise, zone))
                NightWeather(weather, t.sunset, t.sunrise, zone)
                t.moon?.let { m ->
                    SubTitle(stringResource(R.string.tonight_moon))
                    InfoRow(m.phaseName, stringResource(R.string.tonight_moon_lit, m.illumination))
                    val times = when {
                        m.rise == null && m.set == null ->
                            stringResource(if (m.upAtSunset) R.string.tonight_moon_all_night else R.string.tonight_moon_absent)
                        else -> stringResource(R.string.bubble_rise_set, hhmm(m.rise, zone), hhmm(m.set, zone))
                    }
                    Note(times)
                }
                SubTitle(stringResource(R.string.tonight_planets))
                if (t.planets.isEmpty()) {
                    Note(stringResource(R.string.tonight_no_planet))
                } else {
                    for (p in t.planets) {
                        PlanetRow(
                            p.name,
                            "${hhmm(p.from, zone)} – ${hhmm(p.to, zone)}",
                            "${p.dir}, ${p.bestAlt.roundToInt()}° vers ${hhmm(p.bestDate, zone)}",
                        )
                    }
                }
                if (passes.isNotEmpty()) {
                    SubTitle(stringResource(R.string.tonight_passes))
                    for (p in passes) {
                        PlanetRow(
                            p.sat.name,
                            "${hhmm(p.start.date, zone)} → ${hhmm(p.end.date, zone)}",
                            "max ${p.max.alt.roundToInt()}° ${direction(p.max.az)}",
                        )
                    }
                }
            }
        }
    }
}

private fun icon(type: EventType) = when (type) {
    EventType.SolarEclipse -> "☀️"
    EventType.LunarEclipse -> "🌘"
    EventType.FullMoon -> "🌕"
    EventType.Conjunction -> "✨"
    EventType.Opposition -> "🪐"
    EventType.Equinox, EventType.Solstice -> "🌍"
    EventType.MeteorShower -> "☄️"
}

@Composable
fun EventRow(e: SkyEvent, now: Instant, zone: ZoneId, weather: List<WeatherHour>?, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(icon(e.type), fontSize = 22.sp)
        Column(Modifier.weight(1f)) {
            Text(e.name, color = TextMain, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge)
            val extra = if (e.type == EventType.MeteorShower && e.moonPercent != null) " · Lune ${e.moonPercent} %" else ""
            Text(
                weatherPrefix(weather, e.date) +
                    AnnotatedString("${eventDate(e.date, zone)} · ${relativeTime(e.date.toEpochMilli() - now.toEpochMilli())}$extra"),
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
