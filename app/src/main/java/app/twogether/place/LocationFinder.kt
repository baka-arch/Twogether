package app.twogether.place

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** A message meant for the user, e.g. "Location is switched off". */
class LocationException(message: String) : Exception(message)

/**
 * Asks the phone where it is, ONCE, using Android's own location service.
 * Only ever called when you tap "Share"; nothing runs in the background.
 */
object LocationFinder {
    private const val GIVE_UP_AFTER_MS = 20_000L

    /** Good enough to stop waiting for something better. */
    private const val GOOD_ACCURACY_METERS = 50f

    /** Precise or approximate: whichever you allowed. */
    fun hasPermission(context: Context) =
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Asks every location source that's switched on, and returns the first good
     * answer, or the best one after 20 seconds (indoors, GPS may never answer).
     */
    @SuppressLint("MissingPermission") // checked in the first line
    suspend fun current(context: Context): Location {
        if (!hasPermission(context)) throw LocationException("Twogether isn't allowed to see this phone's location.")
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!LocationManagerCompat.isLocationEnabled(manager)) {
            throw LocationException("Location is switched off on this phone. Turn it on and try again.")
        }

        val precise = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val sources = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (precise) add(LocationManager.GPS_PROVIDER) // refuses approximate-only apps
        }.filter { it in manager.allProviders && manager.isProviderEnabled(it) }

        val answers = Channel<Location?>(Channel.UNLIMITED)
        val cancel = CancellationSignal()
        var best: Location? = null
        try {
            sources.forEach { source ->
                LocationManagerCompat.getCurrentLocation(
                    manager, source, cancel, ContextCompat.getMainExecutor(context),
                ) { answers.trySend(it) }
            }
            withTimeoutOrNull(GIVE_UP_AFTER_MS) {
                repeat(sources.size) {
                    val answer = answers.receive() ?: return@repeat
                    if (best.let { it == null || answer.accuracy < it.accuracy }) best = answer
                    if (answer.accuracy <= GOOD_ACCURACY_METERS) return@withTimeoutOrNull
                }
            }
        } finally {
            cancel.cancel()
        }
        return best ?: throw LocationException("Couldn't find this phone. Try again near a window or outside.")
    }
}
