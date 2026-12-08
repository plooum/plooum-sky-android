// The "Lancements" section: next launch in a big card, the ten after it, the last 24 hours.
// Ported from frontend/js/sky-launches.js of the Plooum website.
package fr.plooum.sky.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import fr.plooum.sky.R
import fr.plooum.sky.data.LaunchFilter
import fr.plooum.sky.launches.COUNTDOWN_PRECISIONS
import fr.plooum.sky.launches.LIST_LENGTH
import fr.plooum.sky.launches.Launch
import fr.plooum.sky.launches.LaunchCache
import fr.plooum.sky.launches.Tone
import fr.plooum.sky.launches.ago
import fr.plooum.sky.launches.countdown
import fr.plooum.sky.launches.freshness
import fr.plooum.sky.launches.instant
import fr.plooum.sky.launches.isEurope
import fr.plooum.sky.launches.launchDate
import fr.plooum.sky.launches.place
import fr.plooum.sky.launches.sortLaunches
import fr.plooum.sky.launches.statusLabel
import fr.plooum.sky.launches.title
import fr.plooum.sky.launches.vehicle
import fr.plooum.sky.ui.theme.Accent
import fr.plooum.sky.ui.theme.Bad
import fr.plooum.sky.ui.theme.InfoBlue
import fr.plooum.sky.ui.theme.Muted
import fr.plooum.sky.ui.theme.Ok
import fr.plooum.sky.ui.theme.PanelHigh
import fr.plooum.sky.ui.theme.TextMain
import fr.plooum.sky.ui.theme.Warn
import kotlinx.coroutines.delay
import java.time.ZoneId

@Composable
fun LaunchesSection(cache: LaunchCache?, filter: LaunchFilter, now: Long, zone: ZoneId, onFilter: (LaunchFilter) -> Unit) {
    Section(stringResource(R.string.launches_title)) {
        when {
            cache == null -> Note(stringResource(R.string.launches_loading))
            cache.fetchedAt == null ->
                Note(stringResource(if (cache.failed) R.string.launches_unavailable else R.string.launches_loading))
            else -> LaunchesBody(cache, filter, now, zone, onFilter)
        }
    }
}

@Composable
private fun LaunchesBody(cache: LaunchCache, filter: LaunchFilter, now: Long, zone: ZoneId, onFilter: (LaunchFilter) -> Unit) {
    val sorted = remember(cache, now / 60_000) { sortLaunches(cache, now) }
    val keep = { l: Launch -> filter != LaunchFilter.Europe || isEurope(l) }
    val up = sorted.upcoming.filter(keep)
    val recent = sorted.recent.filter(keep)
    val next = up.firstOrNull()

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((f, label) in listOf(LaunchFilter.All to R.string.launches_all, LaunchFilter.Europe to R.string.launches_europe)) {
            FilterChip(
                selected = filter == f,
                onClick = { onFilter(f) },
                label = { Text(stringResource(label)) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = PanelHigh, selectedLabelColor = Accent),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    if (next != null) {
        NextLaunch(next, now, zone)
        if (up.size > 1) {
            Spacer(Modifier.height(8.dp))
            up.drop(1).take(LIST_LENGTH).forEachIndexed { i, l ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                LaunchRow(l, launchDate(l, zone))
            }
        }
    } else {
        Note(stringResource(if (filter == LaunchFilter.Europe) R.string.launches_none_europe else R.string.launches_none))
    }
    if (recent.isNotEmpty()) {
        Text(
            stringResource(R.string.launches_recent),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = TextMain,
            modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
        )
        recent.forEachIndexed { i, l ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            LaunchRow(l, ago(l, now))
        }
    }
    freshness(cache.fetchedAt, now, zone)?.let { f ->
        Text(
            if (f.stale) stringResource(R.string.launches_stale, f.text) else stringResource(R.string.launches_fresh, f.text),
            color = if (f.stale) Warn else Muted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun StatusPill(status: String) {
    val (label, tone) = statusLabel(status)
    val color = when (tone) {
        Tone.Ok -> Ok
        Tone.Warn -> Warn
        Tone.Info -> InfoBlue
        Tone.Bad -> Bad
    }
    Text(
        label,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

@Composable
private fun NextLaunch(l: Launch, now: Long, zone: ZoneId) {
    // The seconds are only counted in the last hour, while the screen is visible.
    var secNow by remember { mutableLongStateOf(now) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val nearMs = l.instant?.toEpochMilli()?.minus(now)
    val live = l.netPrecision in COUNTDOWN_PRECISIONS && nearMs != null && nearMs < 3_600_000 && nearMs > -3_600_000
    LaunchedEffect(l.id, live) {
        secNow = System.currentTimeMillis()
        if (!live) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                secNow = System.currentTimeMillis()
                delay(1000 - secNow % 1000)
            }
        }
    }
    val cd = countdown(l, if (live) maxOf(secNow, now) else now)
    val uri = LocalUriHandler.current

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelHigh),
    ) {
        if (l.image != null) {
            AsyncImage(
                model = l.image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(180.dp),
            )
        }
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    l.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = TextMain,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                StatusPill(l.status)
            }
            if (l.vehicle.isNotEmpty()) Text(l.vehicle, color = TextMain, style = MaterialTheme.typography.bodyMedium)
            if (l.place.isNotEmpty()) Text(l.place, color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(
                Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(launchDate(l, zone), color = TextMain, style = MaterialTheme.typography.bodyMedium)
                if (cd.isNotEmpty()) {
                    Text(cd, color = Accent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                }
            }
            if (l.webcast != null || l.url != null) {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    l.webcast?.let { w -> OutlinedButton(onClick = { runCatching { uri.openUri(w) } }) { Text(stringResource(R.string.launches_watch)) } }
                    l.url?.let { u -> OutlinedButton(onClick = { runCatching { uri.openUri(u) } }) { Text(stringResource(R.string.launches_details)) } }
                }
            }
            l.mission.description?.let {
                Text(it, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun LaunchRow(l: Launch, whenText: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.width(96.dp)) {
            Text(whenText, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.weight(1f)) {
            Text(l.title, color = TextMain, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (l.vehicle.isNotEmpty()) Text(l.vehicle, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        StatusPill(l.status)
    }
}
