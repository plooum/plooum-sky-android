// The Ciel screen: one scrolling column on phones (dome, Ce soir, events, launches), like the website's page on a
// small screen (frontend/js/views/sky.js). The sky is shown for the phone's position, the one chosen on the world map,
// or Paris by default.
package fr.plooum.sky.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import fr.plooum.sky.LocateState
import fr.plooum.sky.R
import fr.plooum.sky.SkyViewModel
import fr.plooum.sky.astro.skyAt
import fr.plooum.sky.data.Position
import fr.plooum.sky.data.PositionKind
import fr.plooum.sky.data.PositionSource
import fr.plooum.sky.data.ShownPosition
import fr.plooum.sky.ui.theme.Accent
import fr.plooum.sky.ui.theme.Muted
import fr.plooum.sky.ui.theme.TextMain
import kotlinx.coroutines.delay
import java.time.Instant
import kotlin.math.roundToLong

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkyScreen(vm: SkyViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val data by vm.skyData.collectAsStateWithLifecycle()
    val milkyWay by vm.milkyWay.collectAsStateWithLifecycle()
    val passes by vm.passes.collectAsStateWithLifecycle()
    val weather by vm.weather.collectAsStateWithLifecycle()
    val aurora by vm.aurora.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val tonight by vm.tonight.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    val launches by vm.launches.collectAsStateWithLifecycle()
    val locate by vm.locate.collectAsStateWithLifecycle()
    val shownPosition by vm.shown.collectAsStateWithLifecycle()
    val zone = vm.zone
    val listState = rememberLazyListState()

    // Redrawn each minute while visible; a stale launch cache asks for a refresh when the screen comes back.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.refreshLaunchesIfDue()
            while (true) {
                vm.tick()
                delay(60_000 - System.currentTimeMillis() % 60_000)
            }
        }
    }
    // Choosing an event brings the dome back into view.
    LaunchedEffect(vm.domeRequests) {
        if (vm.domeRequests > 0) listState.animateScrollToItem(1)
    }

    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.locate() else vm.locationDenied()
    }
    val locateDevice: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            vm.locate()
        } else {
            permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    val useDevice: () -> Unit = {
        vm.useDevice()
        locateDevice()
    }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var immersive by rememberSaveable { mutableStateOf(false) }

    // At launch, with the phone's position selected, it is asked for (Paris or the chosen position show meanwhile).
    val source = settings?.source
    LaunchedEffect(source != null) {
        if (source != null && !vm.launchLocateDone) {
            vm.launchLocateDone = true
            if (source == PositionSource.Device) locateDevice()
        }
    }

    val s = settings ?: return     // DataStore not read yet: a blank frame
    val here = shownPosition ?: return
    val position = here.position
    // The sky shown, on the dome and in the 360° view.
    val d = data
    val shown = vm.shownAt(now)
    val sky = if (d == null) null else remember(shown, position, s.constellations, s.deepSky, d) {
        skyAt(Instant.ofEpochMilli(shown), position.latitude, position.longitude, d, s.constellations, s.deepSky)
    }
    val sats = remember(shown, position, passes) { vm.satLayerAt(shown, position) }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "header") {
                Header(here, s.source, locate, useDevice, onChoose = { choosing = true })
            }
            item(key = "dome") {
                if (d != null && sky != null) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Dome(
                            sky = sky,
                            data = d,
                            constellations = s.constellations,
                            milkyWay = milkyWay,
                            sats = sats,
                            offset = vm.offset,
                            selection = vm.selection,
                            zone = zone,
                            onOffset = vm::moveTime,
                            onSelect = { hit ->
                                val deep = hit?.deep
                                val sat = hit?.sat
                                when {
                                    deep != null -> vm.selectDeep(deep.obj.id)
                                    sat != null -> vm.selectSatellite(sat.sat.norad)
                                    else -> vm.select(hit?.body)
                                }
                            },
                            onDoubleTap = vm::backToNow,
                        )
                        TimeInfo(shown, now, zone)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedButton(onClick = vm::backToNow, modifier = Modifier.align(Alignment.CenterVertically)) {
                                Text(stringResource(R.string.dome_now))
                            }
                            OutlinedButton(onClick = { immersive = true }, modifier = Modifier.align(Alignment.CenterVertically)) {
                                Text(stringResource(R.string.dome_360))
                            }
                            CheckRow(stringResource(R.string.dome_constellations), s.constellations) { vm.setConstellations(it) }
                            CheckRow(stringResource(R.string.dome_deep_sky), s.deepSky) { vm.setDeepSky(it) }
                        }
                        Text(
                            stringResource(R.string.dome_hint),
                            color = Muted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            item(key = "tonight") { TonightPanel(tonight, tonightPasses(passes, tonight), weather, aurora, zone) }
            item(key = "passes") {
                PassesSection(
                    state = passes,
                    shadow = s.shadowPasses,
                    day = s.dayPasses,
                    tonight = tonight,
                    now = now,
                    zone = zone,
                    onShadow = { vm.setShadowPasses(it) },
                    onDay = { vm.setDayPasses(it) },
                    weather = weather,
                    onPass = vm::showPass,
                )
            }
            item(key = "events-title") {
                Section(stringResource(R.string.events_title)) {
                    val list = events
                    when {
                        list == null -> Note(stringResource(R.string.computing))
                        list.isEmpty() -> Note(stringResource(R.string.events_none))
                        else -> {
                            val nowI = Instant.ofEpochMilli(now)
                            list.take(vm.shownEvents).forEach { e -> EventRow(e, nowI, zone, weather) { vm.showEvent(e) } }
                            if (list.size > vm.shownEvents) {
                                TextButton(onClick = vm::moreEvents) { Text(stringResource(R.string.events_more)) }
                            }
                        }
                    }
                }
            }
            item(key = "launches") {
                LaunchesSection(launches, s.launchFilter, now, zone) { vm.setLaunchFilter(it) }
            }
            item(key = "about") {
                Text(
                    stringResource(R.string.about_licenses),
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
            }
        }
    }

    if (immersive && d != null && sky != null) {
        SkyView360(
            sky = sky,
            lon = position.longitude,
            data = d,
            milkyWay = milkyWay,
            sats = sats,
            constellations = s.constellations,
            shown = shown,
            now = now,
            zone = zone,
            offset = vm.offset,
            onOffset = vm::moveTime,
            onNow = vm::backToNow,
            onClose = { immersive = false },
        )
    }

    if (choosing) {
        MapPicker(start = s.chosen ?: position, onDismiss = { choosing = false }) {
            vm.choosePosition(it)
            choosing = false
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(here: ShownPosition, source: PositionSource, locate: LocateState, useDevice: () -> Unit, onChoose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text(stringResource(R.string.title_sky), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = TextMain)
        val label = when (here.kind) {
            PositionKind.Device -> R.string.position_device
            PositionKind.Chosen -> R.string.position_chosen
            PositionKind.Default -> R.string.position_default
        }
        Text(
            "${stringResource(label)} · ${positionText(here.position.latitude, here.position.longitude)}",
            color = Muted,
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            SourceButton(source == PositionSource.Device, useDevice, enabled = locate != LocateState.Searching) {
                Text(stringResource(R.string.position_use_mine))
            }
            SourceButton(source == PositionSource.Chosen, onChoose) { Text(stringResource(R.string.position_choose)) }
        }
        val message = when (locate) {
            LocateState.Idle -> null
            LocateState.Searching -> R.string.position_searching
            LocateState.Denied -> R.string.position_denied
            LocateState.NotFound -> R.string.position_not_found
            LocateState.Unavailable -> R.string.position_unavailable
        }
        message?.let { Note(stringResource(it)) }
    }
}

/** The selected source of the position is a filled button, the other an outlined one. */
@Composable
private fun SourceButton(selected: Boolean, onClick: () -> Unit, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    if (selected) {
        FilledTonalButton(onClick = onClick, enabled = enabled, content = content)
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, content = content)
    }
}

/** A check box with its label, the whole row toggling it. */
@Composable
internal fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange).padding(end = 8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(12.dp))
        Text(label, color = TextMain)
    }
}

@Composable
internal fun TimeInfo(shown: Long, nowMs: Long, zone: java.time.ZoneId, modifier: Modifier = Modifier.padding(top = 10.dp)) {
    // nowMs is the screen clock the dome is drawn from (ticked each minute), not the wall clock: compared
    // with the wall clock, "now" on the dome would read as "-0 h 01" for the second half of each minute.
    val diff = ((shown - nowMs) / 60_000.0).roundToLong()
    val shownI = Instant.ofEpochMilli(shown)
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = modifier,
    ) {
        Text(hhmm(shownI, zone), fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
        if (kotlin.math.abs(diff) >= 1) Text(offsetText(diff), color = Accent, modifier = Modifier.padding(bottom = 3.dp))
        if (!sameDay(shownI, Instant.ofEpochMilli(nowMs), zone)) {
            Text(dayLabel(shownI, zone), color = Muted, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

private val PositionSaver = listSaver<Position, Double>(
    save = { listOf(it.latitude, it.longitude) },
    restore = { Position(it[0], it[1]) },
)

/** Full screen over the page: the world map, the pin starting on [start]; saving keeps the pin's position. */
@Composable
private fun MapPicker(start: Position, onDismiss: () -> Unit, onSave: (Position) -> Unit) {
    val context = LocalContext.current
    val data by produceState<WorldMapData?>(null) { value = WorldMapData.load(context) }
    var pick by rememberSaveable(stateSaver = PositionSaver) { mutableStateOf(start) }
    // Drawn over the screen in the same window rather than in a Dialog: a dialog window started below the status bar
    // but kept the screen's height, which put the buttons under the navigation bar.
    BackHandler(onBack = onDismiss)
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
            Text(
                stringResource(R.string.map_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = TextMain,
            )
            Note(stringResource(R.string.map_hint))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(12.dp)),
            ) {
                val d = data
                if (d == null) {
                    Note(stringResource(R.string.computing))
                } else {
                    WorldMap(d, start, pick, onPick = { pick = it }, modifier = Modifier.fillMaxSize())
                }
            }
            Text(
                positionText(pick.latitude, pick.longitude),
                color = TextMain,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyLarge,
            )
            Note(stringResource(R.string.position_note))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.position_cancel)) }
                Button(onClick = { onSave(pick) }) { Text(stringResource(R.string.position_save)) }
            }
        }
    }
}
