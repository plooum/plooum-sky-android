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

    /** A recent last-known position, else a fresh one (15 s at most), rounded to 2 decimals. */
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
            val now = System.currentTimeMillis()
            providers.mapNotNull { lm.getLastKnownLocation(it) }
                .filter { now - it.time < MAX_AGE_MS }
                .maxByOrNull { it.time }
                ?.let { return found(it) }
            val provider = providers.firstOrNull { it != LocationManager.PASSIVE_PROVIDER } ?: return LocateResult.Unavailable
            val fresh = withTimeoutOrNull(TIMEOUT_MS) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    LocationManagerCompat.getCurrentLocation(lm, provider, signal, ContextCompat.getMainExecutor(context)) {
                        if (cont.isActive) cont.resume(it)
                    }
                }
            }
            return fresh?.let(::found) ?: LocateResult.NotFound
        } catch (e: SecurityException) {
            return LocateResult.Denied
        } catch (e: IllegalArgumentException) {
            return LocateResult.Unavailable
        }
    }

    private fun found(l: Location): LocateResult =
        Position.of(l.latitude, l.longitude)?.let { LocateResult.Found(it) } ?: LocateResult.NotFound
}
