package org.meshtop.android.ui.screens

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlin.math.cos

internal const val PMTILES_HEADER_BYTES = 127
internal const val MAX_OFFLINE_PACK_BYTES = 2L * 1024 * 1024 * 1024

/** Minimal PMTiles v3 header inspection. MapLibre reads the actual directories and tiles. */
internal data class PmTilesHeader(
    val minZoom: Int, val maxZoom: Int,
    val west: Double, val south: Double, val east: Double, val north: Double,
    val metadataOffset: Long, val metadataLength: Long, val internalCompression: Int,
    val addressedTiles: Long
)

internal fun inspectRasterPmTiles(bytes: ByteArray, fileLength: Long? = null): PmTilesHeader {
    require(bytes.size >= PMTILES_HEADER_BYTES) { "Incomplete PMTiles header." }
    require(bytes.copyOfRange(0, 7).contentEquals("PMTiles".toByteArray(Charsets.US_ASCII))) {
        "Not a PMTiles archive."
    }
    val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun unsigned(at: Int) = b.get(at).toInt() and 0xff
    require(unsigned(7) == 3) { "Only PMTiles version 3 is supported." }
    require(unsigned(99) in 2..4) {
        "Import a raster PNG, JPEG or WebP PMTiles pack. Vector PMTiles need a different style."
    }
    require(unsigned(97) in 1..2 && unsigned(98) == 1) {
        "Unsupported archive compression. Use a raster pack from the MESHTop map pack maker."
    }
    if (fileLength != null) require(fileLength in PMTILES_HEADER_BYTES.toLong()..MAX_OFFLINE_PACK_BYTES) {
        "Archive is incomplete or exceeds the 2 GiB per-pack limit."
    }
    // Bound checks avoid integer overflow and reject references outside the copied file.
    for (offset in listOf(8, 24, 40, 56)) {
        val start = b.getLong(offset)
        val length = b.getLong(offset + 8)
        require(start >= 0 && length >= 0 &&
            (length == 0L || start >= PMTILES_HEADER_BYTES) &&
            start <= Long.MAX_VALUE - length &&
            start + length <= MAX_OFFLINE_PACK_BYTES &&
            (fileLength == null || start + length <= fileLength)) {
            "Truncated or invalid PMTiles section."
        }
    }
    require(b.getLong(16) in 1L..(16_384L - PMTILES_HEADER_BYTES) &&
        b.getLong(64) > 0L) { "Archive has no valid tile directory or tile data." }
    require(b.getLong(32) in 1L..262_144L) { "Invalid or oversized PMTiles metadata." }
    val low = unsigned(100)
    val high = unsigned(101)
    require(low in 0..22 && high in low..22) { "Unsupported zoom range." }
    val west = b.getInt(102) / 1e7
    val south = b.getInt(106) / 1e7
    val east = b.getInt(110) / 1e7
    val north = b.getInt(114) / 1e7
    require(west in -180.0..180.0 && east in -180.0..180.0 &&
        west < east && south in -85.051129..85.051129 && north in -85.051129..85.051129 && south < north) {
        "Invalid or antimeridian-crossing pack bounds."
    }
    return PmTilesHeader(low, high, west, south, east, north,
        b.getLong(24), b.getLong(32), unsigned(97), b.getLong(72).coerceAtLeast(0L))
}

/** Produce a PC pack-maker command only; no user coordinates leave the app. */
internal fun visibleRegionPackCommand(west: Double, south: Double, east: Double, north: Double): String? {
    if (!listOf(west, south, east, north).all { it.isFinite() } ||
        west < -180 || east > 180 || east <= west || north <= south ||
        south < -85.051129 || north > 85.051129 || east - west > 60 || north - south > 45) return null
    // Choose an upper zoom that keeps the estimated pyramid reasonably sized.
    // The upstream maker does its own exact sizing and confirmation.
    fun countThrough(maxZoom: Int): Long {
        var total = 0L
        for (z in 6..maxZoom) {
            val n = 1 shl z
            fun x(lon: Double) = ((lon + 180) / 360 * n)
            fun y(lat: Double): Double {
                val radians = lat * PI / 180
                return (1 - ln(tan(radians) + 1 / cos(radians)) / PI) / 2 * n
            }
            val width = (ceil(x(east)) - floor(x(west))).toLong().coerceAtLeast(1L)
            val height = (ceil(y(south)) - floor(y(north))).toLong().coerceAtLeast(1L)
            total += width * height
        }
        return total
    }
    val maxZoom = (14 downTo 6).firstOrNull { countThrough(it) <= 35_000L } ?: return null
    val bbox = listOf(west, south, east, north).joinToString(",") { String.format(Locale.ROOT, "%.6f", it) }
    return "node make-map-pack.mjs --name android-region --bbox=$bbox --zoom 6-$maxZoom --style dark"
}

