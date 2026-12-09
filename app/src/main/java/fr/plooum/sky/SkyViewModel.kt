// State of the Ciel screen: settings, the time shown on the dome, tonight, the events and the launches.
// The page logic follows frontend/js/views/sky.js of the Plooum website.
package fr.plooum.sky

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.plooum.sky.astro.EVENT_WINDOW_MIN
import fr.plooum.sky.astro.MilkyWayMap
import fr.plooum.sky.astro.SkyData
import fr.plooum.sky.astro.SkyEvent
import fr.plooum.sky.astro.Tonight
import fr.plooum.sky.astro.bodyInfo
import fr.plooum.sky.astro.eventsBetween
import fr.plooum.sky.astro.tonight
import fr.plooum.sky.data.LaunchFilter
import fr.plooum.sky.data.Position
import fr.plooum.sky.data.Prefs
import fr.plooum.sky.data.Settings
import fr.plooum.sky.data.ShownPosition
import fr.plooum.sky.data.shownPosition
import fr.plooum.sky.launches.Launches
import fr.plooum.sky.location.LocateResult
import fr.plooum.sky.location.Locator
import io.github.cosinekitty.astronomy.Body
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

const val MAX_OFFSET_MIN = 720          // minutes around the reference time
const val EVENTS_PAGE = 15
const val HORIZON_DAYS = 400L

/** The events computed for a position, from 6 h before [computedAt]. */
private class EventsCache(val position: Position, val computedAt: Long, val events: List<SkyEvent>)

/**
 * What was tapped on the dome: a body (planet, Moon, Sun), with its rise and set for the local [day] shown (null until
 * computed), or a deep-sky object by its id (no rise nor set).
 */
data class Selection(
    val body: Body? = null,
    val deepId: String? = null,
    val day: String = "",
    val rise: Instant? = null,
    val set: Instant? = null,
)

enum class LocateState { Idle, Searching, Denied, NotFound, Unavailable }

class SkyViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    val zone: ZoneId get() = ZoneId.systemDefault()

    val settings: StateFlow<Settings?> = prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _skyData = MutableStateFlow<SkyData?>(null)
    val skyData: StateFlow<SkyData?> = _skyData.asStateFlow()

    private val _milkyWay = MutableStateFlow<MilkyWayMap?>(null)
    /** Null until read, or when the map cannot be read (the deep-sky objects show without it). */
    val milkyWay: StateFlow<MilkyWayMap?> = _milkyWay.asStateFlow()

    val launches = Launches.repository(app).cache

    /** The current time, updated each minute while the screen is visible (and each second near a launch). */
    private val _now = MutableStateFlow(System.currentTimeMillis())
    val now: StateFlow<Long> = _now.asStateFlow()

    // Dome time: reference (null = now) and offset in minutes.
    var ref by mutableStateOf<Long?>(null)
        private set
    var offset by mutableIntStateOf(0)
        private set
    var selection by mutableStateOf<Selection?>(null)
        private set
    var shownEvents by mutableIntStateOf(EVENTS_PAGE)
        private set
    /** Bumped when an event is chosen, so the screen scrolls back to the dome. */
    var domeRequests by mutableLongStateOf(0L)
        private set

    private val _tonight = MutableStateFlow<Tonight?>(null)
    val tonight: StateFlow<Tonight?> = _tonight.asStateFlow()

    private val _events = MutableStateFlow<List<SkyEvent>?>(null)
    val events: StateFlow<List<SkyEvent>?> = _events.asStateFlow()
    private var eventsCache: EventsCache? = null

    private val _locate = MutableStateFlow(LocateState.Idle)
    val locate: StateFlow<LocateState> = _locate.asStateFlow()

    /** The phone's position once found during this run; not kept between launches. */
    private val device = MutableStateFlow<Position?>(null)

    /** The position the sky is shown for (null until the settings are read). */
    val shown: StateFlow<ShownPosition?> = combine(settings, device) { s, d ->
        s?.let { shownPosition(it.source, d, it.chosen) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The phone's position is asked once per launch, not again when the screen is recreated. */
    var launchLocateDone = false

    init {
        viewModelScope.launch {
            _skyData.value = withContext(Dispatchers.IO) {
                SkyData.parse(app.assets.open(SkyData.ASSET).bufferedReader().use { it.readText() })
            }
        }
        viewModelScope.launch { _milkyWay.value = withContext(Dispatchers.IO) { readMilkyWay(app) } }
        viewModelScope.launch { Launches.repository(app).load() }
        // Tonight and the events follow the position and the minute.
        viewModelScope.launch {
            val position = shown.map { it?.position }.distinctUntilChanged()
            val minute = _now.map { it / 60_000 }.distinctUntilChanged()
            combine(position, minute) { p, _ -> p }.collect { p -> recompute(p) }
        }
    }

    private suspend fun recompute(p: Position?) {
        if (p == null) {
            _tonight.value = null
            _events.value = null
            eventsCache = null
            return
        }
        val now = System.currentTimeMillis()
        _tonight.value = withContext(Dispatchers.Default) { tonight(Instant.ofEpochMilli(now), p.latitude, p.longitude) }
        // Events are computed from 6 h back and again once that start is 12 h old: an event stays 6 h after its date.
        val cached = eventsCache
        if (cached == null || cached.position != p || now - cached.computedAt > 12 * 3_600_000L) {
            if (cached?.position != p) _events.value = null
            val start = Instant.ofEpochMilli(now - EVENT_WINDOW_MIN * 60_000)
            val end = Instant.ofEpochMilli(now + HORIZON_DAYS * 86_400_000)
            val data = _skyData.value ?: withContext(Dispatchers.IO) {
                SkyData.parse(getApplication<Application>().assets.open(SkyData.ASSET).bufferedReader().use { it.readText() })
            }
            val list = withContext(Dispatchers.Default) { eventsBetween(start, end, p.latitude, p.longitude, data) }
            eventsCache = EventsCache(p, now, list)
        }
        val limit = now - EVENT_WINDOW_MIN * 60_000
        _events.value = eventsCache!!.events.filter { it.date.toEpochMilli() >= limit }
    }

    fun tick() {
        _now.value = System.currentTimeMillis()
        refreshSelection()
    }

    /** The instant shown on the dome. */
    fun shownAt(nowMs: Long = _now.value): Long = (ref ?: nowMs) + offset * 60_000L

    fun moveTime(minutes: Int) {
        offset = minutes.coerceIn(-MAX_OFFSET_MIN, MAX_OFFSET_MIN)
        refreshSelection()
    }

    fun backToNow() {
        ref = null
        offset = 0
        selection = null
        tick()
    }

    /** Moves the dome to an event (the reference time becomes its date). */
    fun showEvent(e: SkyEvent) {
        ref = e.date.toEpochMilli()
        offset = 0
        selection = null
        domeRequests++
    }

    fun moreEvents() {
        shownEvents += EVENTS_PAGE
    }

    fun select(body: Body?) {
        selection = body?.let { Selection(body = it) }
        refreshSelection()
    }

    fun selectDeep(id: String) {
        selection = Selection(deepId = id)
    }

    /** Rise and set of the selected body for the local day shown, recomputed when that day changes. */
    private fun refreshSelection() {
        val s = selection ?: return
        val body = s.body ?: return
        val p = shown.value?.position ?: return
        val at = Instant.ofEpochMilli(shownAt())
        val day = at.atZone(zone).toLocalDate().toString()
        if (s.day == day) return
        val info = bodyInfo(body, at, p.latitude, p.longitude, zone)
        selection = Selection(body = body, day = day, rise = info.rise, set = info.set)
    }

    fun setConstellations(on: Boolean) = viewModelScope.launch { prefs.setConstellations(on) }

    fun setDeepSky(on: Boolean) = viewModelScope.launch {
        if (!on && selection?.deepId != null) selection = null
        prefs.setDeepSky(on)
    }

    fun setLaunchFilter(f: LaunchFilter) = viewModelScope.launch { prefs.setLaunchFilter(f) }

    private fun positionChanged() {
        selection = null
        shownEvents = EVENTS_PAGE
    }

    /** Keeps the position chosen on the map and shows the sky from there. */
    fun choosePosition(p: Position) = viewModelScope.launch {
        positionChanged()
        _locate.value = LocateState.Idle
        prefs.choose(p)
    }

    /** Selects the phone's position, before asking for it (the chosen one is shown until it is found). */
    fun useDevice() = viewModelScope.launch {
        positionChanged()
        prefs.useDevice()
    }

    /** Asks the phone for its position (the permission was granted). */
    fun locate() = viewModelScope.launch {
        _locate.value = LocateState.Searching
        _locate.value = when (val r = Locator.locate(getApplication())) {
            is LocateResult.Found -> {
                if (r.position != device.value) positionChanged()
                device.value = r.position
                LocateState.Idle
            }
            LocateResult.Denied -> LocateState.Denied
            LocateResult.NotFound -> LocateState.NotFound
            LocateResult.Unavailable -> LocateState.Unavailable
        }
    }

    fun locationDenied() {
        _locate.value = LocateState.Denied
    }

    /** Asks WorkManager for a launch refresh when the data is due. */
    fun refreshLaunchesIfDue() = viewModelScope.launch { Launches.refreshSoon(getApplication()) }
}

/** The Milky Way map of the assets (gray levels from the red channel), or null when it cannot be read. */
private fun readMilkyWay(app: Application): MilkyWayMap? = try {
    val bitmap = app.assets.open(MILKY_WAY_ASSET).use(BitmapFactory::decodeStream)
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    MilkyWayMap(bitmap.width, bitmap.height, ByteArray(pixels.size) { (pixels[it] shr 16).toByte() })
} catch (e: Exception) {
    null
}

private const val MILKY_WAY_ASSET = "sky/milkyway.png"
