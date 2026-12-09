// The "Passages" section of the Ciel screen: one row per visible pass of the ISS and Tiangong in the next 7 days,
// tonight's highlighted; with the boxes, the passes in the Earth's shadow and in daylight too, dimmed and saying why
// they cannot be seen. Ported from passesHtml of frontend/js/views/sky.js of the Plooum website.
package fr.plooum.sky.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.plooum.sky.PassStatus
import fr.plooum.sky.PassesState
import fr.plooum.sky.R
import fr.plooum.sky.data.WeatherHour
import fr.plooum.sky.astro.SatPass
import fr.plooum.sky.astro.Tonight
import fr.plooum.sky.astro.Unseen
import fr.plooum.sky.astro.direction
import fr.plooum.sky.ui.theme.Accent
import fr.plooum.sky.ui.theme.Muted
import fr.plooum.sky.ui.theme.TextMain
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/** Whether the pass starts during the night that [t] bounds (sunset to sunrise). */
fun isTonight(t: Tonight?, p: SatPass): Boolean {
    val from = t?.sunset ?: return false
    val to = t.sunrise ?: return false
    return p.start.date >= from && p.start.date <= to
}

/** The visible passes that start tonight. */
fun tonightPasses(state: PassesState, t: Tonight?): List<SatPass> =
    if (state.status != PassStatus.Ready) emptyList() else state.passes.filter { it.visible && isTonight(t, it) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PassesSection(
    state: PassesState,
    shadow: Boolean,
    day: Boolean,
    tonight: Tonight?,
    now: Long,
    zone: ZoneId,
    onShadow: (Boolean) -> Unit,
    onDay: (Boolean) -> Unit,
    weather: List<WeatherHour>?,
    onPass: (SatPass) -> Unit,
) {
    Section(stringResource(R.string.passes_title)) {
        FlowRow(verticalArrangement = Arrangement.Center) {
            CheckRow(stringResource(R.string.passes_shadow), shadow, onShadow)
            CheckRow(stringResource(R.string.passes_day), day, onDay)
        }
        when (state.status) {
            PassStatus.Computing -> Note(stringResource(R.string.computing))
            PassStatus.Unavailable -> Note(stringResource(R.string.passes_unavailable))
            PassStatus.NoData -> Note(stringResource(R.string.passes_no_data))
            PassStatus.Stale -> Note(stringResource(R.string.passes_stale))
            PassStatus.Ready -> {
                val shown = state.passes.filter { p ->
                    p.visible || (if (p.why == Unseen.Day) day else shadow)
                }
                if (shown.isEmpty()) {
                    Note(stringResource(R.string.passes_none))
                } else {
                    val nowI = Instant.ofEpochMilli(now)
                    for (p in shown) PassRow(p, isTonight(tonight, p), nowI, zone, weather) { onPass(p) }
                }
            }
        }
    }
}

@Composable
private fun PassRow(p: SatPass, tonight: Boolean, now: Instant, zone: ZoneId, weather: List<WeatherHour>?, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .alpha(if (p.visible) 1f else 0.6f)
            .padding(vertical = 9.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("🛰️", fontSize = 22.sp)
        Column(Modifier.weight(1f)) {
            Text(
                "${p.sat.name} · ${dayLabel(p.start.date, zone)} ${hhmm(p.start.date, zone)} → ${hhmm(p.end.date, zone)}",
                color = TextMain,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyLarge,
            )
            val parts = buildList {
                // Before sunrise the Sun can already be above -6°: "tonight" would contradict "in daylight".
                if (tonight && p.why != Unseen.Day) add(stringResource(R.string.pass_tonight))
                p.why?.let { add(stringResource(unseenText(it))) }
                add("max ${p.max.alt.roundToInt()}° ${direction(p.max.az)}")
                add(stringResource(R.string.pass_route, direction(p.start.az), direction(p.end.az)))
                add(relativeTime(p.start.date.toEpochMilli() - now.toEpochMilli()))
            }
            Text(
                (if (p.visible) weatherPrefix(weather, p.start.date) else AnnotatedString("")) + AnnotatedString(parts.joinToString(" · ")),
                color = if (tonight && p.visible) Accent else Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
