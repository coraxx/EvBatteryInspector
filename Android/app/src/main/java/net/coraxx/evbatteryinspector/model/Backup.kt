package net.coraxx.evbatteryinspector.model

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.time.LocalDate
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Everything the app keeps, in one file to take to another phone, Android or iPhone.
 *
 * A plain ZIP archive (entries stored, the recordings are compressed already):
 *   backup.json                    format, date and the settings worth taking along
 *   Fahrzeuge/<VIN>.json           one car with its history, as [GarageStore] writes it
 *   Aufnahmen/<id>.meta.json       one recording's description, as [RecordingStore] writes it
 *   Aufnahmen/<id>.jsonl.zlib      its data, raw DEFLATE
 * The iOS app writes and reads the same file (`Backup.swift`).
 */
object Backup {
    const val FORMAT = 1
    const val MANIFEST = "backup.json"
    /** Its own ending, like the iOS app; older backups ending in .zip are still read. */
    const val FILE_EXTENSION = "evbibackup"

    class Failure(val newer: Boolean = false) : Exception()

    data class Restored(val vehicles: Int, val recordings: Int)

    /** The settings worth taking to another phone; adapter pairings belong to this phone. */
    data class Settings(
        val profileID: String?,
        val nominalKWh: Double?,
        val keepAwake: Boolean?,
        val wifiHost: String?,
        val wifiPort: Int?,
    )

    /** File names inside the archive come from outside: nothing that could leave its folder. */
    fun isSafeName(name: String): Boolean =
        name.isNotEmpty() && !name.startsWith(".") && name.length <= 120 &&
            name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-" }

    fun fileName(): String = "EV-Battery-Inspector-${LocalDate.now()}.$FILE_EXTENSION"

    // Writing

    /** Writes the backup; reads only files, so it can run off the main thread. */
    fun create(out: File, settings: Settings, garageFolder: File, recordings: List<RecordingMeta>, store: RecordingStore) {
        val manifest = JSONObject()
            .put("format", FORMAT)
            .put("created", isoDate(System.currentTimeMillis()))
            .put("settings", JSONObject()
                .putOpt("profileID", settings.profileID)
                .putOpt("nominalKWh", settings.nominalKWh)
                .put("keepAwake", settings.keepAwake)
                .putOpt("wifiHost", settings.wifiHost)
                .put("wifiPort", settings.wifiPort))

        ZipOutputStream(FileOutputStream(out).buffered()).use { zip ->
            fun add(name: String, bytes: ByteArray) {
                val entry = ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    compressedSize = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            add(MANIFEST, manifest.toString(2).toByteArray())
            for (f in (garageFolder.listFiles() ?: emptyArray()).sortedBy { it.name }) {
                if (f.extension != "json" || !isSafeName(f.name)) continue
                val bytes = try { f.readBytes() } catch (_: Exception) { continue }
                add("Fahrzeuge/${f.name}", bytes)
            }
            // A recording still being written has no packed file yet and stays out.
            for (meta in recordings) {
                if (!isSafeName(meta.id)) continue
                val metaBytes = try { store.metaFile(meta.id).readBytes() } catch (_: Exception) { continue }
                val packed = try { store.packedFile(meta.id).readBytes() } catch (_: Exception) { continue }
                add("Aufnahmen/${meta.id}.meta.json", metaBytes)
                add("Aufnahmen/${meta.id}.jsonl.zlib", packed)
            }
        }
    }

    // Reading

    /** Unpacks the archive; can run off the main thread. */
    fun read(input: InputStream): Map<String, ByteArray> {
        val entries = mutableMapOf<String, ByteArray>()
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) entries[entry.name] = zip.readBytes()
                }
            }
        } catch (_: Exception) {
            throw Failure()
        }
        return entries
    }

    /** Takes the unpacked archive into the stores; on the main thread. Returns the settings to apply. */
    fun restore(entries: Map<String, ByteArray>, garage: GarageStore, store: RecordingStore): Pair<Restored, Settings> {
        val manifest = try { JSONObject(String(entries[MANIFEST] ?: throw Failure())) } catch (_: Exception) { throw Failure() }
        val format = manifest.optInt("format", -1)
        if (format < 1) throw Failure()
        if (format > FORMAT) throw Failure(newer = true)

        var vehicles = 0
        for ((name, bytes) in entries.toSortedMap()) {
            if (!name.startsWith("Fahrzeuge/") || !name.endsWith(".json")) continue
            if (!isSafeName(name.removePrefix("Fahrzeuge/"))) continue
            if (garage.restore(bytes)) vehicles++
        }
        var recordings = 0
        for ((name, meta) in entries) {
            if (!name.startsWith("Aufnahmen/") || !name.endsWith(".meta.json")) continue
            val id = name.removePrefix("Aufnahmen/").removeSuffix(".meta.json")
            if (!isSafeName(id)) continue
            val packed = entries["Aufnahmen/$id.jsonl.zlib"] ?: continue
            if (store.restore(id, meta, packed)) recordings++
        }

        val s = manifest.optJSONObject("settings") ?: JSONObject()
        val settings = Settings(
            profileID = s.string("profileID"),
            nominalKWh = s.double("nominalKWh"),
            keepAwake = if (s.has("keepAwake") && !s.isNull("keepAwake")) s.optBoolean("keepAwake") else null,
            wifiHost = s.string("wifiHost"),
            wifiPort = if (s.has("wifiPort") && !s.isNull("wifiPort")) s.optInt("wifiPort") else null,
        )
        return Restored(vehicles, recordings) to settings
    }

    // Single recordings

    /**
     * Reads a recording shared from the list ([RecordingStore.exportFile], `exportURL` on iOS):
     * the description on the first line, then one line per moment. False when the file is no
     * recording of this app or the recording is already here.
     */
    fun importRecording(bytes: ByteArray, store: RecordingStore): Boolean {
        val (meta, metaBytes, body) = sharedRecording(bytes) ?: return false
        return store.restore(meta.id, metaBytes, deflateRaw(body))
    }

    /** Whether the file is a recording shared from the list, here already or not. */
    fun isRecording(bytes: ByteArray): Boolean = sharedRecording(bytes) != null

    /** A backup is a ZIP archive: it starts with a local file header. */
    fun isArchive(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

    private fun sharedRecording(bytes: ByteArray): Triple<RecordingMeta, ByteArray, ByteArray>? {
        val end = bytes.indexOf('\n'.code.toByte())
        if (end < 0) return null
        val metaBytes = bytes.copyOfRange(0, end)
        val body = bytes.copyOfRange(end + 1, bytes.size)
        val meta = try { RecordingMeta.fromJson(JSONObject(String(metaBytes))) } catch (_: Exception) { null } ?: return null
        if (!isSafeName(meta.id)) return null
        val first = String(body).lineSequence().firstOrNull { it.isNotEmpty() } ?: return null
        RecordedSample.decode(first, BatterySnapshot(), meta.start, meta) ?: return null
        return Triple(meta, metaBytes, body)
    }
}
