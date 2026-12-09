// User settings kept on the phone (DataStore): the website kept them in localStorage
// (plooum-sky-constellations, plooum-sky-deep, plooum-sky-hidden-passes, plooum-sky-day-passes,
// plooum-sky-launch-filter, plooum-sky-position). The phone's own position is not kept:
// it is asked again at each launch.
package fr.plooum.sky.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.math.roundToLong

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "sky")

/** A position in decimal degrees, north and east positive, rounded to 2 decimals (about 1 km). */
data class Position(val latitude: Double, val longitude: Double) {
    companion object {
        fun round(v: Double) = (v * 100).roundToLong() / 100.0 + 0.0   // + 0.0 turns -0.0 into 0.0

        /** A valid rounded position, or null. */
        fun of(latitude: Double, longitude: Double): Position? =
            if (latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                Position(round(latitude), round(longitude))
            } else {
                null
            }

        /** The sky shown when no other position is known. */
        val PARIS = Position(48.85, 2.35)
    }
}

/** Where the sky is seen from: the phone's position, or the one chosen on the map. */
enum class PositionSource { Device, Chosen }

/** What the shown position is: the phone's, the one chosen on the map, or Paris by default. */
enum class PositionKind { Device, Chosen, Default }

data class ShownPosition(val position: Position, val kind: PositionKind)

/**
 * The position the sky is shown for. With the phone's position selected: the phone's once found, else the position
 * chosen on the map, else Paris. With the chosen position selected: that one, else Paris.
 */
fun shownPosition(source: PositionSource, device: Position?, chosen: Position?): ShownPosition = when {
    source == PositionSource.Device && device != null -> ShownPosition(device, PositionKind.Device)
    chosen != null -> ShownPosition(chosen, PositionKind.Chosen)
    else -> ShownPosition(Position.PARIS, PositionKind.Default)
}

enum class LaunchFilter { All, Europe }

data class Settings(
    /** The position chosen on the map, kept until another one is chosen. */
    val chosen: Position?,
    /** Selected by "Utiliser ma position" (the default) or by choosing on the map. */
    val source: PositionSource,
    val constellations: Boolean,
    /** The Milky Way and the deep-sky objects on the dome. */
    val deepSky: Boolean,
    /** Passes in the Earth's shadow, and in daylight, listed too (they cannot be seen). */
    val shadowPasses: Boolean,
    val dayPasses: Boolean,
    val launchFilter: LaunchFilter,
)

class Prefs(private val context: Context) {
    private object Keys {
        val LAT = doublePreferencesKey("latitude")
        val LON = doublePreferencesKey("longitude")
        val SOURCE = stringPreferencesKey("position_source")
        val CONSTELLATIONS = booleanPreferencesKey("constellations")
        val DEEP_SKY = booleanPreferencesKey("deep_sky")
        val SHADOW_PASSES = booleanPreferencesKey("shadow_passes")
        val DAY_PASSES = booleanPreferencesKey("day_passes")
        val FILTER = stringPreferencesKey("launch_filter")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        val lat = p[Keys.LAT]
        val lon = p[Keys.LON]
        Settings(
            chosen = if (lat != null && lon != null) Position.of(lat, lon) else null,
            source = if (p[Keys.SOURCE] == "chosen") PositionSource.Chosen else PositionSource.Device,
            constellations = p[Keys.CONSTELLATIONS] ?: true,
            deepSky = p[Keys.DEEP_SKY] ?: true,
            shadowPasses = p[Keys.SHADOW_PASSES] ?: false,
            dayPasses = p[Keys.DAY_PASSES] ?: false,
            launchFilter = if (p[Keys.FILTER] == "europe") LaunchFilter.Europe else LaunchFilter.All,
        )
    }

    /** Keeps the position chosen on the map and selects it. */
    suspend fun choose(pos: Position) {
        context.dataStore.edit {
            it[Keys.LAT] = pos.latitude
            it[Keys.LON] = pos.longitude
            it[Keys.SOURCE] = "chosen"
        }
    }

    /** Selects the phone's position; the chosen one is kept for when the phone's cannot be found. */
    suspend fun useDevice() {
        context.dataStore.edit { it[Keys.SOURCE] = "device" }
    }

    suspend fun setConstellations(on: Boolean) {
        context.dataStore.edit { it[Keys.CONSTELLATIONS] = on }
    }

    suspend fun setDeepSky(on: Boolean) {
        context.dataStore.edit { it[Keys.DEEP_SKY] = on }
    }

    suspend fun setShadowPasses(on: Boolean) {
        context.dataStore.edit { it[Keys.SHADOW_PASSES] = on }
    }

    suspend fun setDayPasses(on: Boolean) {
        context.dataStore.edit { it[Keys.DAY_PASSES] = on }
    }

    suspend fun setLaunchFilter(filter: LaunchFilter) {
        context.dataStore.edit { it[Keys.FILTER] = if (filter == LaunchFilter.Europe) "europe" else "all" }
    }
}
