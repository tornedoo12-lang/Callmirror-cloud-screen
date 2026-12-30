package com.example.callmirror

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager

/**
 * Lightweight on-demand GPS location helper using standard Android LocationManager
 * (no Google Play Services dependency).
 */
object LocationHelper {

    fun isValidCoordinate(lat: Double, lon: Double): Boolean =
        lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    fun formatGeoUri(lat: Double, lon: Double): String =
        "geo:%.6f,%.6f?q=%.6f,%.6f(CallMirror)".format(java.util.Locale.US, lat, lon, lat, lon)

    @SuppressLint("MissingPermission")
    fun getLastBestLocation(context: Context): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best
    }
}
