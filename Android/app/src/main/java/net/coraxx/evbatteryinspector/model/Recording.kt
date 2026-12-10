package net.coraxx.evbatteryinspector.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.setValue
import net.coraxx.evbatteryinspector.vehicles.ProfileInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.concurrent.thread

/** What the list of recordings shows without opening the data file. */
data class RecordingMeta(
    val id: String,
    val profileID: String,
    val profileName: String,
    val isDemo: Boolean,
    var vin: String? = null,
    var odometerKm: Double? = null,
    var start: Long,
    var end: Long,
    var samples: Int = 0,
    var socStart: Double? = null,
    var socEnd: Double? = null,
    var cellCount: Int = 0,
    var maxDeltaMV: Double? = null,
    /** Driven during the recording; null in old files until worked out. */
    var distanceKm: Double? = null,
    /** Taken in by all charges found in it (0 = none); null until worked out. */
    var chargedKWh: Double? = null,
    /** Stretches the user marked as a charge (charge mode). */
    var chargeMarks: List<ChargeMark>? = null,
    /** Holds positions ("Record position"); asked about before sharing. */
    var hasLocation: Boolean? = null,
) {
    val durationSeconds: Double get() = (end - start) / 1000.0

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("profileID", profileID).put("profileName", profileName).put("isDemo", isDemo)
        .putOpt("vin", vin).putOpt("odometerKm", odometerKm)
        .put("start", isoDate(start)).put("end", isoDate(end)).put("samples", samples)
        .putOpt("socStart", socStart).putOpt("socEnd", socEnd).put("cellCount", cellCount)
        .putOpt("maxDeltaMV", maxDeltaMV).putOpt("distanceKm", distanceKm).putOpt("chargedKWh", chargedKWh)
        .putOpt("chargeMarks", chargeMarks?.let { marks ->
            JSONArray().also { a ->
                marks.forEach { a.put(JSONObject().put("start", it.start).putOpt("end", it.end).putOpt("kind", it.kind).putOpt("place", it.place)) }
            }
        })
        .putOpt("hasLocation", hasLocation)

    companion object {
        fun fromJson(o: JSONObject): RecordingMeta? = try {
            RecordingMeta(
                id = o.getString("id"), profileID = o.getString("profileID"), profileName = o.getString("profileName"),
                isDemo = o.getBoolean("isDemo"), vin = o.string("vin"), odometerKm = o.double("odometerKm"),
                start = parseIsoDate(o.getString("start")) ?: return null,
                end = parseIsoDate(o.getString("end")) ?: return null,
                samples = o.getInt("samples"), socStart = o.double("socStart"), socEnd = o.double("socEnd"),
                cellCount = o.getInt("cellCount"), maxDeltaMV = o.double("maxDeltaMV"),
                distanceKm = o.double("distanceKm"),
                chargedKWh = o.double("chargedKWh"),
                chargeMarks = o.optJSONArray("chargeMarks")?.let { a ->
                    (0 until a.length()).map { i -> a.getJSONObject(i).let { ChargeMark(it.getDouble("start"), it.double("end"), it.string("kind"), it.string("place")) } }
                },
                hasLocation = if (o.optBoolean("hasLocation", false)) true else null,
            )
        } catch (_: Exception) {
            null
        }
    }
}

/** One stored moment, in the same line format as the iOS app. */
object RecordedSample {
    private fun r(value: Double?): Double? = value?.let { (it * 1000).roundToLong() / 1000.0 }

    fun encode(s: BatterySnapshot, start: Long, extras: List<Metric>?, odometer: Double?): String {
        val o = JSONObject()
        o.put("t", ((s.timestamp - start) / 100.0).roundToLong() / 10.0)       // seconds since the start
        o.put("v", s.cellVoltages.map { (it * 10_000).roundToInt() }.toJson())  // 0.1 mV
        o.put("c", s.temperatures.map { (it * 10).roundToInt() }.toJson())      // 0.1 °C
        if (s.cellHealth.isNotEmpty()) o.put("h", s.cellHealth.map { (it * 10).roundToInt() }.toJson())
        o.putOpt("soc", r(s.soc)).putOpt("socD", r(s.socDisplay)).putOpt("soh", r(s.soh))
        if (s.sohIsEstimate) o.put("sohEst", true)
        o.putOpt("pv", r(s.packVoltage)).putOpt("cur", r(s.current)).putOpt("en", r(s.energyRemainingKWh))
            .putOpt("cap", r(s.capacityKWh)).putOpt("a12", r(s.aux12V))
            .putOpt("tmin", r(s.reportedTempMin)).putOpt("tmax", r(s.reportedTempMax))
            .putOpt("odo", odometer).putOpt("spd", s.speedKmh?.let { (it * 10).roundToLong() / 10.0 })
            .putOpt("alt", s.altitudeM?.let { roundHalfAway(it, 10.0) })
            // The phone's position, 5 decimals (about 1 m), "Record position" (opt-in).
            .putOpt("lat", s.latitude?.let { roundHalfAway(it, 100_000.0) })
            .putOpt("lon", s.longitude?.let { roundHalfAway(it, 100_000.0) })
        if (extras != null) {
            o.put("x", JSONArray().also { a -> extras.forEach { m -> a.put(JSONArray(listOf(m.group, m.label, m.value) + (m.key?.let { listOf(m.groupKey ?: "", it) } ?: emptyList()))) } })
        }
        return o.toString()
    }

    /** The recording's lines without `lat` and `lon`; everything else stays as written. */
    fun withoutLocation(data: ByteArray): ByteArray {
        val out = StringBuilder()
        for (line in String(data, Charsets.UTF_8).split('\n')) {
            if (line.isBlank()) continue
            val o = try { JSONObject(line) } catch (_: Exception) { continue }
            if (o.has("lat") || o.has("lon")) {
                o.remove("lat")
                o.remove("lon")
                out.append(o.toString())
            } else {
                out.append(line)
            }
            out.append('\n')
        }
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /** Rebuilds the full picture; extras carry over from the moment before. */
    fun decode(line: String, previous: BatterySnapshot, start: Long, meta: RecordingMeta): BatterySnapshot? = try {
        val o = JSONObject(line)
        BatterySnapshot(
            timestamp = start + (o.getDouble("t") * 1000).roundToLong(),
            cellVoltages = o.getJSONArray("v").ints().map { it / 10_000.0 },
            temperatures = o.getJSONArray("c").ints().map { it / 10.0 },
            cellHealth = o.optJSONArray("h")?.ints()?.map { it / 10.0 } ?: emptyList(),
            soc = o.double("soc"), socDisplay = o.double("socD"), soh = o.double("soh"),
            sohIsEstimate = o.optBoolean("sohEst", false),
            packVoltage = o.double("pv"), current = o.double("cur"), energyRemainingKWh = o.double("en"),
            capacityKWh = o.double("cap"), aux12V = o.double("a12"),
            reportedTempMin = o.double("tmin"), reportedTempMax = o.double("tmax"),
            vin = meta.vin,
            // Older recordings only kept the last reading for the whole session.
            odometerKm = o.double("odo") ?: previous.odometerKm ?: meta.odometerKm,
            speedKmh = o.double("spd"),
            altitudeM = o.double("alt"),
            latitude = o.double("lat"),
            longitude = o.double("lon"),
            extras = o.optJSONArray("x")?.let { x ->
                (0 until x.length()).mapNotNull { i ->
                    val a = x.getJSONArray(i).strings()
                    if (a.size >= 3) Metric(a[0], a[1], a[2], a.getOrNull(3).takeIf { a.size >= 5 }, a.getOrNull(4)) else null
                }
            } ?: previous.extras,
        )
    } catch (_: Exception) {
        null
    }
}

/** Keeps the recordings folder: one small description file and one data file per session. */
class RecordingStore(base: File) {
    var recordings by mutableStateOf(listOf<RecordingMeta>())
        private set
    val folder = File(base, "Aufnahmen").apply { mkdirs() }

    init {
        reload()
    }

    fun metaFile(id: String) = File(folder, "$id.meta.json")
    fun liveFile(id: String) = File(folder, "$id.jsonl")
    /** Raw DEFLATE, the same as Apple's "zlib" compression, so files move between both apps. */
    fun packedFile(id: String) = File(folder, "$id.jsonl.zlib")

    fun reload() {
        recordings = (folder.listFiles() ?: emptyArray())
            .filter { it.name.endsWith(".meta.json") }
            .mapNotNull { f -> try { RecordingMeta.fromJson(JSONObject(f.readText())) } catch (_: Exception) { null } }
            .sortedByDescending { it.start }
        fillInSummaries()
    }

    /**
     * Recordings from before the distance or the charged energy was stored get them worked out
     * once from their data. Runs only when the store is created, before anything records, so a
     * plain file found here was left by an app that was stopped mid-recording: it gets packed.
     * Long recordings take seconds to read, so this runs in the background.
     */
    private fun fillInSummaries() {
        val todo = recordings
        val main = Handler(Looper.getMainLooper())
        thread(name = "recording-summaries", priority = Thread.MIN_PRIORITY) {
            for (meta in todo) {
                val orphan = liveFile(meta.id).exists()
                if ((meta.distanceKm == null || meta.chargedKWh == null) && (orphan || packedFile(meta.id).exists())) {
                    val snapshots = load(meta)
                    val updated = meta.copy(distanceKm = meta.distanceKm ?: drivenDistances(snapshots).lastOrNull() ?: 0.0,
                        chargedKWh = chargedEnergy(snapshots, meta.chargeMarks.orEmpty()))
                    // Deleted in the meantime: leave it gone.
                    main.post { if (recordings.any { it.id == updated.id }) save(updated) }
                }
                if (orphan) pack(meta.id)
            }
        }
    }

    fun save(meta: RecordingMeta) {
        val copy = meta.copy()
        writeAtomic(metaFile(copy.id), copy.toJson().toString().toByteArray())
        val i = recordings.indexOfFirst { it.id == copy.id }
        recordings = if (i >= 0) recordings.toMutableList().also { it[i] = copy } else listOf(copy) + recordings
    }

    fun delete(meta: RecordingMeta) {
        listOf(metaFile(meta.id), liveFile(meta.id), packedFile(meta.id)).forEach { it.delete() }
        recordings = recordings.filter { it.id != meta.id }
    }

    /**
     * Takes in a recording from a backup unless it is already here. Returns whether it was new.
     * [id] comes from the archive and was checked by the caller; the description must match it.
     */
    fun restore(id: String, metaBytes: ByteArray, packed: ByteArray): Boolean {
        val meta = try { RecordingMeta.fromJson(JSONObject(String(metaBytes))) } catch (_: Exception) { null } ?: return false
        if (meta.id != id || recordings.any { it.id == meta.id }) return false
        try { writeAtomic(packedFile(meta.id), packed) } catch (_: Exception) { return false }
        save(meta)
        recordings = recordings.sortedByDescending { it.start }
        return true
    }

    /** Shrinks a finished recording; the plain file is kept only while it is being written. */
    fun pack(id: String) {
        val plain = try { liveFile(id).readBytes() } catch (_: Exception) { return }
        try {
            writeAtomic(packedFile(id), deflateRaw(plain))
            liveFile(id).delete()
        } catch (_: Exception) {
        }
    }

    private fun rawData(id: String): ByteArray? {
        liveFile(id).takeIf { it.exists() }?.let { return it.readBytes() }
        val packed = packedFile(id).takeIf { it.exists() }?.readBytes() ?: return null
        return try {
            // Raw inflate wants one extra byte at the end.
            val inflater = Inflater(true)
            inflater.setInput(packed + byteArrayOf(0))
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(chunk)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(chunk, 0, n)
            }
            inflater.end()
            out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    fun load(meta: RecordingMeta): List<BatterySnapshot> {
        val data = rawData(meta.id) ?: return emptyList()
        val result = mutableListOf<BatterySnapshot>()
        var previous = BatterySnapshot()
        for (line in String(data, Charsets.UTF_8).split('\n')) {
            if (line.isBlank()) continue
            val s = RecordedSample.decode(line, previous, meta.start, meta) ?: continue
            previous = s
            result.add(s)
        }
        return result
    }

    /**
     * A plain-text copy for sharing: the description on the first line, then one line per moment.
     * Without [location] the positions are left out (the default when sharing).
     */
    fun exportFile(meta: RecordingMeta, cache: File, location: Boolean = false): File? {
        var data = rawData(meta.id) ?: return null
        var shared = meta
        if (!location && meta.hasLocation == true) {
            data = RecordedSample.withoutLocation(data)
            shared = meta.copy(hasLocation = null)
        }
        val file = File(cache, meta.id + ".jsonl")
        return try {
            file.writeBytes(shared.toJson().toString().toByteArray() + "\n".toByteArray() + data)
            file
        } catch (_: Exception) {
            null
        }
    }
}

/** Raw DEFLATE, the same as Apple's "zlib" compression. */
fun deflateRaw(plain: ByteArray): ByteArray {
    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
    deflater.setInput(plain)
    deflater.finish()
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(16 * 1024)
    while (!deflater.finished()) out.write(chunk, 0, deflater.deflate(chunk))
    deflater.end()
    return out.toByteArray()
}

fun writeAtomic(file: File, bytes: ByteArray) {
    val tmp = File(file.parentFile, file.name + ".tmp")
    tmp.writeBytes(bytes)
    if (!tmp.renameTo(file)) {
        file.writeBytes(bytes)
        tmp.delete()
    }
}

/** Energy taken in by all charges in the snapshots, 0 when there was none. */
fun chargedEnergy(snapshots: List<BatterySnapshot>, marks: List<ChargeMark>): Double {
    val kWh = ChargeAnalysis.sessions(snapshots.map(::ChargeInput), marks).sumOf { it.energyKWh }
    return Math.round(kWh * 100) / 100.0
}

/** Rounds like Swift's `rounded()`: halves away from zero, so both apps write the same numbers. */
fun roundHalfAway(value: Double, scale: Double): Double {
    val y = value * scale
    return (if (y < 0) -floor(-y + 0.5) else floor(y + 0.5)) / scale
}

/**
 * Acceleration in m/s² for each moment, from the speed of the moments before and after it
 * (positive = speeding up). Null where the speed or a neighbour is missing, or across a gap.
 */
fun accelerations(snapshots: List<BatterySnapshot>): List<Double?> = snapshots.indices.map { i ->
    val a = snapshots[max(i - 1, 0)]
    val b = snapshots[minOf(i + 1, snapshots.size - 1)]
    val dt = (b.timestamp - a.timestamp) / 1000.0
    val va = a.speedKmh
    val vb = b.speedKmh
    if (dt > 0 && dt < 30 && va != null && vb != null) roundHalfAway((vb - va) / 3.6 / dt, 100.0) else null
}

/**
 * Metres climbed and descended. A change only counts once it reaches 3 m, so the barometer's
 * small jitter does not add up over a long drive.
 */
fun climb(snapshots: List<BatterySnapshot>): Pair<Double, Double>? {
    val heights = snapshots.mapNotNull { it.altitudeM }
    var anchor = heights.firstOrNull() ?: return null
    var up = 0.0
    var down = 0.0
    for (h in heights.drop(1)) {
        if (h - anchor >= 3) { up += h - anchor; anchor = h }
        else if (anchor - h >= 3) { down += anchor - h; anchor = h }
    }
    return roundHalfAway(up, 10.0) to roundHalfAway(down, 10.0)
}

/**
 * Kilometres since the start for each moment, added up from the speed. Recordings without speed
 * fall back to the odometer, which on the ë-C3 only moves when a drive ends.
 */
fun drivenDistances(snapshots: List<BatterySnapshot>): List<Double> {
    val first = snapshots.firstOrNull() ?: return emptyList()
    if (snapshots.any { (it.speedKmh ?: 0.0) > 0 }) {
        var km = 0.0
        val result = mutableListOf(0.0)
        for ((a, b) in snapshots.zipWithNext()) {
            val dt = (b.timestamp - a.timestamp) / 1000.0
            val va = a.speedKmh
            val vb = b.speedKmh
            // A long gap means the car stopped answering; nothing is guessed across it.
            if (dt > 0 && dt < 30 && va != null && vb != null) km += (va + vb) / 2 * dt / 3600
            result.add(km)
        }
        return result
    }
    val start = first.odometerKm
    return snapshots.map { s ->
        val now = s.odometerKm
        if (start == null || now == null) 0.0 else max(0.0, now - start)
    }
}

/** Writes the running session to disk, one line per poll. */
class Recorder(private val store: RecordingStore, info: ProfileInfo, demo: Boolean) {
    private val now = System.currentTimeMillis()
    private var meta = RecordingMeta(
        id = "rec-${info.id}-${fileStamp(now)}", profileID = info.id, profileName = info.name, isDemo = demo,
        start = now, end = now, distanceKm = 0.0,
    )
    private var out: FileOutputStream? = null
    private var lastExtras: List<Metric> = emptyList()
    private var lastOdometer: Double? = null
    private var lastMoment: Pair<Long, Double>? = null   // time, speed

    val id: String get() = meta.id

    fun append(s: BatterySnapshot) {
        if (out == null) {
            // The file only appears once the car has actually delivered something.
            meta.start = s.timestamp
            out = try { FileOutputStream(store.liveFile(meta.id), true) } catch (_: Exception) { null }
        }
        val extras = if (s.extras == lastExtras && meta.samples > 0) null else s.extras
        lastExtras = s.extras
        val odometer = if (s.odometerKm == lastOdometer) null else s.odometerKm
        lastOdometer = s.odometerKm
        try {
            out?.write((RecordedSample.encode(s, meta.start, extras, odometer) + "\n").toByteArray())
        } catch (_: Exception) {
        }

        val soc = s.socDisplay ?: s.soc
        meta.samples += 1
        meta.end = s.timestamp
        meta.vin = s.vin ?: meta.vin
        meta.odometerKm = s.odometerKm ?: meta.odometerKm
        meta.socStart = meta.socStart ?: soc
        meta.socEnd = soc ?: meta.socEnd
        meta.cellCount = max(meta.cellCount, s.cellVoltages.size)
        s.cellDeltaMV?.let { meta.maxDeltaMV = max(meta.maxDeltaMV ?: 0.0, it) }
        if (s.latitude != null && meta.hasLocation != true) {
            meta.hasLocation = true
            store.save(meta)
        }
        // Same rule as drivenDistances(), so the list and the playback agree.
        val v = s.speedKmh
        if (v != null) {
            lastMoment?.let { (time, speed) ->
                val dt = (s.timestamp - time) / 1000.0
                if (dt > 0 && dt < 30) meta.distanceKm = (meta.distanceKm ?: 0.0) + (speed + v) / 2 * dt / 3600
            }
            lastMoment = s.timestamp to v
        } else {
            lastMoment = null
        }
        if (meta.samples == 1 || meta.samples % 20 == 0) store.save(meta)
    }

    /** The charge mode began: the stretch from now on is one charge. */
    fun startChargeMark(time: Long) {
        meta.chargeMarks = meta.chargeMarks.orEmpty() + ChargeMark(time / 1000.0)
        checkpoint()
    }

    /** The charge mode ended (or the session did): closes the open mark. */
    fun endChargeMark(time: Long) {
        val marks = meta.chargeMarks ?: return
        val i = marks.indexOfLast { it.end == null }
        if (i < 0) return
        meta.chargeMarks = marks.toMutableList().also { it[i] = it[i].copy(end = time / 1000.0) }
        checkpoint()
    }

    /** The user changed the charge type or the charger name of a mark. */
    fun updateChargeMark(mark: ChargeMark) {
        val marks = meta.chargeMarks ?: return
        val i = marks.indexOfLast { it.start == mark.start }
        if (i < 0) return
        meta.chargeMarks = marks.toMutableList().also { it[i] = it[i].copy(kind = mark.kind, place = mark.place) }
        checkpoint()
    }

    /** Writes the description so far, for when Android may stop the app without warning. */
    fun checkpoint() {
        if (meta.samples > 0) store.save(meta)
        try { out?.fd?.sync() } catch (_: Exception) {}
    }

    fun finish() {
        try { out?.close() } catch (_: Exception) {}
        out = null
        if (meta.samples == 0) return
        if (meta.samples < 3) {
            store.delete(meta)
        } else {
            meta.chargedKWh = chargedEnergy(store.load(meta), meta.chargeMarks.orEmpty())
            store.save(meta)
            store.pack(meta.id)
        }
    }
}
