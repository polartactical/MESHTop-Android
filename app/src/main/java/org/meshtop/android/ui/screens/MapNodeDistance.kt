package org.meshtop.android.ui.screens

import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val MEAN_EARTH_RADIUS_METERS = 6_371_008.8

/**
 * Approximate horizontal geographic separation along the shortest great-circle
 * arc. Coordinates alone cannot establish an unobstructed RF line of sight or
 * a packet path, and altitude is not available from the node records.
 *
 * The caller supplies the same verified current-radio position used by the
 * map's receiver marker; no phone GPS or cached receiver fallback is used.
 */
internal fun mapNodeDistanceMeters(receiver: RoutePoint?, latitude: Double, longitude: Double): Double? {
    if (receiver == null ||
        !validNodeCoordinate(receiver.latitude, receiver.longitude) ||
        !validNodeCoordinate(latitude, longitude)) return null

    val fromLat = Math.toRadians(receiver.latitude)
    val toLat = Math.toRadians(latitude)
    val deltaLat = toLat - fromLat
    // The periodic sine also handles crossing the antimeridian.
    val deltaLon = Math.toRadians(longitude - receiver.longitude)
    val sinHalfLat = sin(deltaLat / 2.0)
    val sinHalfLon = sin(deltaLon / 2.0)
    val a = (sinHalfLat * sinHalfLat +
        cos(fromLat) * cos(toLat) * sinHalfLon * sinHalfLon).coerceIn(0.0, 1.0)
    return 2.0 * MEAN_EARTH_RADIUS_METERS * atan2(sqrt(a), sqrt(1.0 - a))
}

internal fun formatMapNodeDistance(meters: Double, locale: Locale = Locale.getDefault()): String =
    if (meters < 1000.0) String.format(locale, "%.0f m", meters)
    else String.format(locale, "%.2f km", meters / 1000.0)
