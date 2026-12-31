package com.example.callmirror

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Pure-JVM Haversine distance and Geofence enter/exit transition helper. */
object GeofenceHelper {

    private const val EARTH_RADIUS_METERS = 6_371_000.0

    enum class Transition { NONE, ENTER, EXIT }

    data class GeofenceConfig(
        val enabled: Boolean = false,
        val centerLat: Double = 0.0,
        val centerLon: Double = 0.0,
        val radiusMeters: Double = 250.0
    )

    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2).pow(2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return EARTH_RADIUS_METERS * c
    }

    fun isInside(lat: Double, lon: Double, config: GeofenceConfig): Boolean {
        if (!config.enabled || config.radiusMeters <= 0.0) return false
        return distanceMeters(lat, lon, config.centerLat, config.centerLon) <= config.radiusMeters
    }

    fun detectTransition(
        wasInside: Boolean?,
        lat: Double,
        lon: Double,
        config: GeofenceConfig
    ): Pair<Boolean, Transition> {
        if (!config.enabled || config.radiusMeters <= 0.0) return false to Transition.NONE
        val nowInside = isInside(lat, lon, config)
        val transition = when {
            wasInside == null -> Transition.NONE
            !wasInside && nowInside -> Transition.ENTER
            wasInside && !nowInside -> Transition.EXIT
            else -> Transition.NONE
        }
        return nowInside to transition
    }
}
