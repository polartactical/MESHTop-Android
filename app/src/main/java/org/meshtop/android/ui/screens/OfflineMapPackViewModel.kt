package org.meshtop.android.ui.screens

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

internal const val BASEMAP_ONLINE = "online"
internal const val BASEMAP_RADIO_ONLY = "radio-only"
private const val MIN_FREE_BYTES = 64L * 1024 * 1024
private const val MAX_METADATA_BYTES = 256 * 1024

internal data class OfflineMapPack(
    val id: String,
    val name: String,
    val file: File,
    val sizeBytes: Long,
    val header: PmTilesHeader,
    val attribution: String
)

internal data class OfflineMapState(
    val packs: List<OfflineMapPack> = emptyList(),
    val selectedId: String = BASEMAP_ONLINE,
    val loading: Boolean = true,
    val importing: Boolean = false,
    val copiedBytes: Long = 0L,
    val expectedBytes: Long? = null,
    val freeBytes: Long = 0L,
    val message: String? = null
)

private class OfflinePackStore(context: Context) {
    private val resolver: ContentResolver = context.contentResolver
    private val folder = File(context.filesDir, "offline_maps")

    private fun ensureFolder() {
        check(folder.isDirectory || folder.mkdirs()) { "Could not create offline map directory." }
    }

    fun freeBytes(): Long {
        ensureFolder()
        return folder.usableSpace
    }

    fun list(): List<OfflineMapPack> {
        ensureFolder()
        // Only committed archives appear in the catalog. Recover interrupted imports.
        folder.listFiles()?.filter { it.isFile && it.name.endsWith(".part") }?.forEach { it.delete() }
        return folder.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".pmtiles") }
            .mapNotNull { runCatching { readPack(it) }.getOrNull() }
            .sortedBy { it.name.lowercase() }
    }

    private fun sourceInfo(uri: Uri): Pair<String, Long?> {
        var name = "Offline map"
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameAt = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeAt = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameAt >= 0 && !cursor.isNull(nameAt)) name = cursor.getString(nameAt)
                    if (sizeAt >= 0 && !cursor.isNull(sizeAt)) {
                        size = cursor.getLong(sizeAt).takeIf { it >= 0L }
                    }
                }
            }
        return name.removeSuffix(".pmtiles").replace(Regex("[^A-Za-z0-9 _.-]"), "_")
            .trim().trim('.').take(80).ifBlank { "Offline map" } to size
    }

    suspend fun importPack(uri: Uri, progress: (Long, Long?) -> Unit): OfflineMapPack {
        ensureFolder()
        val (name, expected) = sourceInfo(uri)
        if (expected != null) {
            require(expected in PMTILES_HEADER_BYTES.toLong()..MAX_OFFLINE_PACK_BYTES) {
                "Choose a raster PMTiles file up to 2 GiB."
            }
            require(expected <= (folder.usableSpace - MIN_FREE_BYTES).coerceAtLeast(0L)) {
                "Not enough free storage for a private copy of this pack."
            }
        }
        // Never reuse a user-controlled path or overwrite an existing archive.
        val stem = "${UUID.randomUUID()}__${name.replace(' ', '_')}"
        val temporary = File(folder, "$stem.part")
        val destination = File(folder, "$stem.pmtiles")
        try {
            val input = resolver.openInputStream(uri) ?: error("Could not open selected document.")
            DataInputStream(input.buffered()).use { source ->
                val prefix = ByteArray(PMTILES_HEADER_BYTES)
                source.readFully(prefix)
                inspectRasterPmTiles(prefix, expected)
                temporary.outputStream().buffered().use { output ->
                    output.write(prefix)
                    var copied = prefix.size.toLong()
                    var lastReport = 0L
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        require(copied + count <= MAX_OFFLINE_PACK_BYTES) { "Pack exceeds 2 GiB." }
                        require(folder.usableSpace >= MIN_FREE_BYTES + count) { "Storage is nearly full." }
                        output.write(buffer, 0, count)
                        copied += count
                        if (copied - lastReport >= 2L * 1024 * 1024) {
                            progress(copied, expected)
                            lastReport = copied
                        }
                    }
                    if (expected != null) require(copied == expected) { "Document size changed during import." }
                    progress(copied, expected)
                }
            }
            val inspected = readPack(temporary)
            coroutineContext.ensureActive()
            check(temporary.renameTo(destination)) { "Could not finalize offline pack." }
            return inspected.copy(id = destination.name, file = destination)
        } finally {
            temporary.delete()
        }
    }

    private fun readPack(file: File): OfflineMapPack = RandomAccessFile(file, "r").use { input ->
        val prefix = ByteArray(PMTILES_HEADER_BYTES)
        input.readFully(prefix)
        val header = inspectRasterPmTiles(prefix, input.length())
        val meta = readMetadata(input, header) ?: error("Malformed or oversized PMTiles metadata.")
        val name = file.name.substringAfter("__").substringBeforeLast('.').replace('_', ' ')
        val rawAttribution = meta.optString("attribution")
        // Attribution is a label, never executable HTML. Escape it when supplied to the style.
        val attribution = rawAttribution.replace(Regex("<[^>]*>"), "").replace(Regex("[\\r\\n]+"), " ")
            .trim().take(300).ifBlank { "Source attribution not included in pack" }
        OfflineMapPack(file.name, name, file, input.length(), header, attribution)
    }

    private fun readMetadata(input: RandomAccessFile, header: PmTilesHeader): JSONObject? = runCatching {
        if (header.metadataLength !in 1L..MAX_METADATA_BYTES.toLong()) return@runCatching null
        val bytes = ByteArray(header.metadataLength.toInt())
        input.seek(header.metadataOffset)
        input.readFully(bytes)
        val raw = ByteArrayInputStream(bytes)
        val stream = if (header.internalCompression == 2) GZIPInputStream(raw) else raw
        val output = ByteArrayOutputStream()
        stream.use {
            val buffer = ByteArray(4096)
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                require(output.size() + n <= MAX_METADATA_BYTES) { "Metadata too large." }
                output.write(buffer, 0, n)
            }
        }
        JSONObject(output.toString("UTF-8"))
    }.getOrNull()

    fun delete(pack: OfflineMapPack) {
        check(pack.file.parentFile == folder && pack.file.name == pack.id &&
            pack.file.name.endsWith(".pmtiles")) { "Not a managed map pack." }
        check(pack.file.delete() || !pack.file.exists()) { "Could not delete map pack." }
    }
}

internal class OfflineMapPackViewModel(app: Application) : AndroidViewModel(app) {
    private val store = OfflinePackStore(app.applicationContext)
    private val prefs = app.getSharedPreferences("meshtop_offline_maps", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(OfflineMapState(
        selectedId = prefs.getString("basemap", BASEMAP_ONLINE) ?: BASEMAP_ONLINE
    ))
    val state = _state.asStateFlow()
    private var operation: Job? = null

    init { refresh() }

    private fun refresh() {
        if (operation?.isActive == true) return
        operation = viewModelScope.launch {
            try {
                val (packs, free) = withContext(Dispatchers.IO) { store.list() to store.freeBytes() }
                val current = _state.value.selectedId
                val missing = current != BASEMAP_ONLINE && current != BASEMAP_RADIO_ONLY &&
                    packs.none { it.id == current }
                val selection = if (missing) BASEMAP_RADIO_ONLY else current
                if (missing) prefs.edit().putString("basemap", selection).apply()
                _state.update { it.copy(packs = packs, freeBytes = free, selectedId = selection,
                    loading = false, message = if (missing) "Selected pack is unavailable. Using radio-only map." else it.message) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, message = e.message ?: "Could not read offline packs.") }
            }
        }
    }

    fun select(id: String) {
        if (id != BASEMAP_ONLINE && id != BASEMAP_RADIO_ONLY && _state.value.packs.none { it.id == id }) return
        prefs.edit().putString("basemap", id).apply()
        _state.update { it.copy(selectedId = id) }
    }

    fun importDocument(uri: Uri) {
        if (operation?.isActive == true || _state.value.importing) return
        _state.update { it.copy(importing = true, copiedBytes = 0L, expectedBytes = null, message = null) }
        operation = viewModelScope.launch {
            try {
                val pack = withContext(Dispatchers.IO) {
                    store.importPack(uri) { copied, expected ->
                        _state.update { it.copy(copiedBytes = copied, expectedBytes = expected) }
                    }
                }
                _state.update { it.copy(packs = (it.packs + pack).sortedBy { p -> p.name.lowercase() },
                    message = "Imported ${pack.name}. Choose Use map to activate it.") }
            } catch (cancelled: CancellationException) {
                _state.update { it.copy(message = "Import cancelled.") }
                throw cancelled
            } catch (e: Exception) {
                _state.update { it.copy(message = e.message ?: "Map import failed.") }
            } finally {
                _state.update { it.copy(importing = false) }
                // Refresh disk after a completed/cancelled import to recover an archive
                // committed just before cancellation, and update free space.
                operation = null
                refresh()
            }
        }
    }

    fun cancelImport() {
        if (_state.value.importing) operation?.cancel()
    }

    // The UI requires switching away from the selected pack before deletion.
    fun delete(id: String) {
        if (operation?.isActive == true || _state.value.selectedId == id) return
        val pack = _state.value.packs.firstOrNull { it.id == id } ?: return
        operation = viewModelScope.launch {
            _state.update { it.copy(loading = true, message = null) }
            try {
                val free = withContext(Dispatchers.IO) { store.delete(pack); store.freeBytes() }
                _state.update { it.copy(packs = it.packs.filterNot { p -> p.id == id },
                    freeBytes = free, message = "Removed ${pack.name}.") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _state.update { it.copy(message = e.message ?: "Could not remove map.") }
            } finally {
                _state.update { it.copy(loading = false) }
            }
        }
    }
}
