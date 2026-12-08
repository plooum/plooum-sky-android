// User settings kept on the phone (DataStore): the website kept them in localStorage
// (plooum-sky-constellations, plooum-sky-launch-filter, plooum-sky-position).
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

        /** Reads a coordinate typed by the user ("48,85" or "48.85"). */
        fun parse(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()
    }
}

enum class LaunchFilter { All, Europe }

data class Settings(
    val position: Position?,
    val constellations: Boolean,
    val launchFilter: LaunchFilter,
)

class Prefs(private val context: Context) {
    private object Keys {
        val LAT = doublePreferencesKey("latitude")
        val LON = doublePreferencesKey("longitude")
        val CONSTELLATIONS = booleanPreferencesKey("constellations")
        val FILTER = stringPreferencesKey("launch_filter")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        val lat = p[Keys.LAT]
        val lon = p[Keys.LON]
        Settings(
            position = if (lat != null && lon != null) Position.of(lat, lon) else null,
            constellations = p[Keys.CONSTELLATIONS] ?: true,
            launchFilter = if (p[Keys.FILTER] == "europe") LaunchFilter.Europe else LaunchFilter.All,
        )
    }

    suspend fun setPosition(pos: Position?) {
        context.dataStore.edit {
            if (pos == null) {
                it.remove(Keys.LAT)
                it.remove(Keys.LON)
            } else {
                it[Keys.LAT] = pos.latitude
                it[Keys.LON] = pos.longitude
            }
        }
    }

    suspend fun setConstellations(on: Boolean) {
        context.dataStore.edit { it[Keys.CONSTELLATIONS] = on }
    }

    suspend fun setLaunchFilter(filter: LaunchFilter) {
        context.dataStore.edit { it[Keys.FILTER] = if (filter == LaunchFilter.Europe) "europe" else "all" }
    }
}
