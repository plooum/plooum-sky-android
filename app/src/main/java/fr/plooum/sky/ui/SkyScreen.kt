// The Ciel screen: one scrolling column on phones (dome, Ce soir, events, launches), like the website's page on a
// small screen (frontend/js/views/sky.js). Without a position, only the launches are shown.
package fr.plooum.sky.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
    val now by vm.now.collectAsStateWithLifecycle()
    val tonight by vm.tonight.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    val launches by vm.launches.collectAsStateWithLifecycle()
    val locate by vm.locate.collectAsStateWithLifecycle()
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
    val askLocation: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            vm.locate()
        } else {
            permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    var editing by rememberSaveable { mutableStateOf(false) }

    val s = settings ?: return     // DataStore not read yet: a blank frame
    val position = s.position

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "header") {
                Header(position, locate, askLocation, onEdit = { editing = true })
            }
            if (position == null) {
                item(key = "unset") {
                    Section(stringResource(R.string.title_sky)) {
                        Note(stringResource(R.string.position_unset))
                        Note(stringResource(R.string.position_note))
                    }
                }
            } else {
                item(key = "dome") {
                    val d = data
                    if (d != null) {
                        val shown = vm.shownAt(now)
                        val sky = remember(shown, position, s.constellations, d) {
                            skyAt(Instant.ofEpochMilli(shown), position.latitude, position.longitude, d, s.constellations)
                        }
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Dome(
                                sky = sky,
                                data = d,
                                constellations = s.constellations,
                                offset = vm.offset,
                                selection = vm.selection,
                                zone = zone,
                                onOffset = vm::moveTime,
                                onSelect = vm::select,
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
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = s.constellations, onCheckedChange = { vm.setConstellations(it) })
                                    Text(stringResource(R.string.dome_constellations), color = TextMain)
                                }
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
                item(key = "tonight") { TonightPanel(tonight, zone) }
                item(key = "events-title") {
                    Section(stringResource(R.string.events_title)) {
                        val list = events
                        when {
                            list == null -> Note(stringResource(R.string.computing))
                            list.isEmpty() -> Note(stringResource(R.string.events_none))
                            else -> {
                                val nowI = Instant.ofEpochMilli(now)
                                list.take(vm.shownEvents).forEach { e -> EventRow(e, nowI, zone) { vm.showEvent(e) } }
                                if (list.size > vm.shownEvents) {
                                    TextButton(onClick = vm::moreEvents) { Text(stringResource(R.string.events_more)) }
                                }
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

    if (editing) {
        PositionDialog(position, onDismiss = { editing = false }) {
            vm.setPosition(it)
            editing = false
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(position: Position?, locate: LocateState, askLocation: () -> Unit, onEdit: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(stringResource(R.string.title_sky), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = TextMain)
            if (position != null) {
                Text(
                    positionText(position.latitude, position.longitude),
                    color = Muted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 10.dp, bottom = 4.dp),
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            OutlinedButton(onClick = askLocation, enabled = locate != LocateState.Searching) {
                Text(stringResource(R.string.position_use_mine))
            }
            OutlinedButton(onClick = onEdit) { Text(stringResource(R.string.position_edit)) }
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

@Composable
private fun TimeInfo(shown: Long, nowMs: Long, zone: java.time.ZoneId) {
    // nowMs is the screen clock the dome is drawn from (ticked each minute), not the wall clock: compared
    // with the wall clock, "now" on the dome would read as "-0 h 01" for the second half of each minute.
    val diff = ((shown - nowMs) / 60_000.0).roundToLong()
    val shownI = Instant.ofEpochMilli(shown)
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.padding(top = 10.dp),
    ) {
        Text(hhmm(shownI, zone), fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
        if (kotlin.math.abs(diff) >= 1) Text(offsetText(diff), color = Accent, modifier = Modifier.padding(bottom = 3.dp))
        if (!sameDay(shownI, Instant.ofEpochMilli(nowMs), zone)) {
            Text(dayLabel(shownI, zone), color = Muted, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

@Composable
private fun PositionDialog(current: Position?, onDismiss: () -> Unit, onSave: (Position) -> Unit) {
    fun fmt(v: Double?) = v?.toString()?.replace('.', ',') ?: ""
    var lat by rememberSaveable { mutableStateOf(fmt(current?.latitude)) }
    var lon by rememberSaveable { mutableStateOf(fmt(current?.longitude)) }
    val parsed = Position.parse(lat)?.let { a -> Position.parse(lon)?.let { b -> Position.of(a, b) } }
    val showError = lat.isNotBlank() && lon.isNotBlank() && parsed == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.position_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.position_hint), color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = lat,
                    onValueChange = { lat = it },
                    label = { Text(stringResource(R.string.position_latitude)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    value = lon,
                    onValueChange = { lon = it },
                    label = { Text(stringResource(R.string.position_longitude)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    isError = showError,
                    supportingText = if (showError) ({ Text(stringResource(R.string.position_invalid)) }) else null,
                )
                Spacer(Modifier.height(2.dp))
                Text(stringResource(R.string.position_note), color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { parsed?.let(onSave) }, enabled = parsed != null) { Text(stringResource(R.string.position_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.position_cancel)) } },
    )
}
