package org.meshtop.android.ui.screens

/** Android's JSON writer rejects NaN and infinities. Missing readings stay unknown. */
internal fun diagnosticNumber(value: Double): Double? = value.takeIf { it.isFinite() }

/** Match the map/archive coordinate validity rule, including the unset (0, 0) pair. */
internal fun diagnosticLocationAvailable(reported: Boolean, latitude: Double, longitude: Double): Boolean =
    reported && validNodeCoordinate(latitude, longitude)

/** JSON exceptions may quote source text. Keep the type, not the text, in shared reports. */
internal fun diagnosticParseSummary(error: String): String = error.substringBefore(':')
