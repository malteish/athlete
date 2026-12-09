package malteish.athlete.recording

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

sealed interface GpsEvent {
    class Fix(val location: Location) : GpsEvent
    data class ProviderEnabled(val enabled: Boolean) : GpsEvent
}

/**
 * Raw fixes straight from the satellite receiver through the platform [LocationManager] (spec 5.3): no Google
 * Play services, no network or fused positions in the track. One fix per second is requested, not guaranteed.
 */
@Singleton
class GpsLocationSource @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "gps") }

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isEnabled(): Boolean =
        manager != null && manager.isLocationEnabled && manager.isProviderEnabled(LocationManager.GPS_PROVIDER)

    /** Emits fixes and provider changes until cancelled. Callers must check [hasPermission] first. */
    @SuppressLint("MissingPermission") // checked by the caller and again here
    fun events(): Flow<GpsEvent> = callbackFlow {
        val lm = checkNotNull(manager) { "no location manager" }
        check(hasPermission()) { "location permission missing" }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(GpsEvent.Fix(location))
            }

            override fun onProviderEnabled(provider: String) {
                trySend(GpsEvent.ProviderEnabled(true))
            }

            override fun onProviderDisabled(provider: String) {
                trySend(GpsEvent.ProviderEnabled(false))
            }
        }
        val request = LocationRequest.Builder(1_000L)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .setMinUpdateDistanceMeters(0f)
            .build()
        trySend(GpsEvent.ProviderEnabled(isEnabled()))
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, request, executor, listener)
        awaitClose { lm.removeUpdates(listener) }
    }
}
