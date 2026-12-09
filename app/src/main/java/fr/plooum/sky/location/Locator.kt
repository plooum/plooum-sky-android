// One coarse position from the phone, without Google Play services (LocationManager only).
// Needs ACCESS_COARSE_LOCATION; the caller asks for it.
package fr.plooum.sky.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import fr.plooum.sky.data.Position
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

sealed interface LocateResult {
    data class Found(val position: Position) : LocateResult
    data object NotFound : LocateResult
    data object Unavailable : LocateResult
    data object Denied : LocateResult
}

object Locator {
    private const val TIMEOUT_MS = 15_000L
    private const val MAX_AGE_MS = 10 * 60_000L
    /** For the sky, a position of the day will do (rounded to 1 km anyway) when no fresh one comes. */
    private const val FALLBACK_AGE_MS = 24 * 3_600_000L

    /**
     * A last-known position of the last 10 min, else a fresh one from the first provider to answer (15 s at most),
     * else a last-known one of the last 24 h; rounded to 2 decimals.
     */
    @SuppressLint("MissingPermission")
    suspend fun locate(context: Context): LocateResult {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return LocateResult.Unavailable
        if (!LocationManagerCompat.isLocationEnabled(lm)) return LocateResult.Unavailable
        try {
            val providers = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                    add(LocationManager.FUSED_PROVIDER)
                }
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
                if (lm.allProviders.contains(LocationManager.PASSIVE_PROVIDER)) add(LocationManager.PASSIVE_PROVIDER)
            }
            fun lastKnown(maxAge: Long): Location? {
                val now = System.currentTimeMillis()
                return providers.mapNotNull { lm.getLastKnownLocation(it) }.filter { now - it.time < maxAge }.maxByOrNull { it.time }
            }
            lastKnown(MAX_AGE_MS)?.let { return found(it) }
            val active = providers.filter { it != LocationManager.PASSIVE_PROVIDER }
            if (active.isEmpty()) return LocateResult.Unavailable
            val fresh = withTimeoutOrNull(TIMEOUT_MS) { firstFix(context, lm, active) }
            return (fresh ?: lastKnown(FALLBACK_AGE_MS))?.let(::found) ?: LocateResult.NotFound
        } catch (e: SecurityException) {
            return LocateResult.Denied
        } catch (e: IllegalArgumentException) {
            return LocateResult.Unavailable
        }
    }

    /** Asks every provider at once; the first location wins (a provider that answers null is waited past). */
    @SuppressLint("MissingPermission")
    private suspend fun firstFix(context: Context, lm: LocationManager, providers: List<String>): Location? =
        suspendCancellableCoroutine { cont ->
            val signals = providers.map { CancellationSignal() }
            var pending = providers.size
            cont.invokeOnCancellation { signals.forEach(CancellationSignal::cancel) }
            providers.forEachIndexed { i, provider ->
                LocationManagerCompat.getCurrentLocation(lm, provider, signals[i], ContextCompat.getMainExecutor(context)) { l ->
                    // Callbacks run on the main thread, one at a time.
                    pending--
                    if (!cont.isActive) return@getCurrentLocation
                    if (l != null) {
                        signals.forEach(CancellationSignal::cancel)
                        cont.resume(l)
                    } else if (pending == 0) {
                        cont.resume(null)
                    }
                }
            }
        }

    private fun found(l: Location): LocateResult =
        Position.of(l.latitude, l.longitude)?.let { LocateResult.Found(it) } ?: LocateResult.NotFound
}
