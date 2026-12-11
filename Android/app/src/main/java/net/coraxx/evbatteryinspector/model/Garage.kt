package net.coraxx.evbatteryinspector.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.coraxx.evbatteryinspector.vehicles.ProfileInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/** One car, recognised by its VIN. */
data class Vehicle(val id: String, val name: String, val profileID: String, val isDemo: Boolean, val added: Long) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("profileID", profileID)
        .put("isDemo", isDemo).put("added", isoDate(added))

    companion object {
        fun fromJson(o: JSONObject) = Vehicle(
            o.getString("id"), o.getString("name"), o.getString("profileID"), o.getBoolean("isDemo"),
            parseIsoDate(o.getString("added")) ?: 0,
        )
    }
}

enum class PointKind(val raw: String) { Drive("drive"), Charge("charge"), Parked("parked") }

/**
 * What one connection left behind for the long-term view: the state of the battery at that
 * time and, if the car moved or charged meanwhile, what that cost or brought.
 */
data class LogPoint(
    val id: String,               // same as the recording it came from
    val date: Long,
    val duration: Double,         // seconds
    val kind: PointKind,
    val odometerKm: Double? = null,
    val soh: Double? = null,
    val sohResistance: Double? = null,
    val capacityKWh: Double? = null,
    val cycles: Double? = null,
    val cellDeltaMV: Double? = null,   // average over the session
    val tempC: Double? = null,         // average of all battery sensors over the session
    val aux12V: Double? = null,
    val software: String? = null,
    val socStart: Double? = null,
    val socEnd: Double? = null,
    val kmDriven: Double? = null,
    /** Energy taken out of the battery, negative when it gained energy. */
    val energyKWh: Double? = null,
    val maxChargeKW: Double? = null,
    /** Each cell's average distance from the median cell in mV, at rest where there was rest. */
    val cellOffsetsMV: List<Double>? = null,
) {
    /** Only for trips long enough that the whole-kilometre odometer does not spoil the figure. */
    val consumption: Double?
        get() {
            val km = kmDriven ?: return null
            val e = energyKWh ?: return null
            return if (kind == PointKind.Drive && km >= 5 && e > 0) e / km * 100 else null
        }

    val hasContent: Boolean get() = soh != null || capacityKWh != null || odometerKm != null

    fun toJson(): JSONObject = JSONObject().put("id", id).put("date", isoDate(date)).put("duration", duration)
        .put("kind", kind.raw).putOpt("odometerKm", odometerKm).putOpt("soh", soh).putOpt("sohResistance", sohResistance)
        .putOpt("capacityKWh", capacityKWh).putOpt("cycles", cycles).putOpt("cellDeltaMV", cellDeltaMV)
        .putOpt("tempC", tempC).putOpt("aux12V", aux12V).putOpt("software", software)
        .putOpt("socStart", socStart).putOpt("socEnd", socEnd).putOpt("kmDriven", kmDriven)
        .putOpt("energyKWh", energyKWh).putOpt("maxChargeKW", maxChargeKW)
        .also { o -> cellOffsetsMV?.let { o.put("cellOffsetsMV", JSONArray(it)) } }

    companion object {
        fun fromJson(o: JSONObject) = LogPoint(
            id = o.getString("id"), date = parseIsoDate(o.getString("date")) ?: 0, duration = o.getDouble("duration"),
            kind = PointKind.entries.firstOrNull { it.raw == o.getString("kind") } ?: PointKind.Parked,
            odometerKm = o.double("odometerKm"), soh = o.double("soh"), sohResistance = o.double("sohResistance"),
            capacityKWh = o.double("capacityKWh"), cycles = o.double("cycles"), cellDeltaMV = o.double("cellDeltaMV"),
            tempC = o.double("tempC"), aux12V = o.double("aux12V"), software = o.string("software"),
            socStart = o.double("socStart"), socEnd = o.double("socEnd"), kmDriven = o.double("kmDriven"),
            energyKWh = o.double("energyKWh"), maxChargeKW = o.double("maxChargeKW"),
            cellOffsetsMV = o.optJSONArray("cellOffsetsMV")?.let { a -> (0 until a.length()).map { a.getDouble(it) } },
        )
    }
}

/**
 * A cell that sits apart from the others in reading after reading. One reading can be off for
 * many reasons (load, temperature, balancing); a cell that is low every time is worth watching.
 */
data class CellAnomaly(
    val cell: Int,              // index, 0 = cell 1
    /** Average distance from the median over the readings looked at, mV. */
    val offsetMV: Double,
    /** Readings in which the cell was at least [limitMV] off, in the same direction. */
    val count: Int,
    val readings: Int,
    /** The distance that counted as off for this car ([CellAnomalies.limitMV]). */
    val limitMV: Double,
) {
    /** Far and lasting: twice the limit on average. Below that the cell is only worth watching. */
    val strong: Boolean get() = abs(offsetMV) >= limitMV * 2
}

object CellAnomalies {
    /**
     * A cell counts as off in a reading from this distance to the median. LFP cells sit very close
     * together over most of the charge, so 10 mV already stands out; other cells drift more.
     */
    fun limitMV(chemistry: String?): Double = if (chemistry == "lfp") 10.0 else 20.0
    /** Only readings between these charge levels count: near full or empty healthy cells part too. */
    val SOC_RANGE = 15.0..90.0
    /** Only the latest readings count, so that a cell that has recovered drops out again. */
    const val LATEST = 10
    const val MIN_READINGS = 3

    /**
     * The cells that were off in at least 3 and at least 60 % of the latest readings of this car
     * with the same number of cells, the farthest first.
     */
    fun find(points: List<LogPoint>, cells: Int, limitMV: Double): List<CellAnomaly> {
        val readings = points.sortedBy { it.date }.mapNotNull { it.cellOffsetsMV }.filter { it.size == cells }.takeLast(LATEST)
        if (cells <= 0 || readings.size < MIN_READINGS) return emptyList()
        val found = mutableListOf<CellAnomaly>()
        for (cell in 0 until cells) {
            val offsets = readings.map { it[cell] }
            val low = offsets.count { it <= -limitMV }
            val high = offsets.count { it >= limitMV }
            val count = max(low, high)
            if (count < MIN_READINGS || count * 10 < readings.size * 6) continue
            found += CellAnomaly(cell, offsets.sum() / offsets.size, count, readings.size, limitMV)
        }
        return found.sortedByDescending { abs(it.offsetMV) }
    }

    /** How many of the latest readings with this number of cells [find] looks at, at most [LATEST]. */
    fun readingCount(points: List<LogPoint>, cells: Int): Int =
        min(LATEST, points.mapNotNull { it.cellOffsetsMV }.count { it.size == cells })

    /** The number of cells in the latest reading that kept the cells' distances, 0 without one. */
    fun cellCount(points: List<LogPoint>): Int =
        points.filter { it.cellOffsetsMV != null }.maxByOrNull { it.date }?.cellOffsetsMV?.size ?: 0

    /** One cell's distance from the median in every reading with this number of cells, oldest first. */
    fun history(points: List<LogPoint>, cell: Int, cells: Int): List<Pair<LogPoint, Double>> =
        points.sortedBy { it.date }.mapNotNull { p ->
            val o = p.cellOffsetsMV ?: return@mapNotNull null
            if (o.size != cells || cell >= o.size) null else p to o[cell]
        }
}

/** Rounds to 0.1, half away from zero like Swift's rounded(). */
private fun tenth(v: Double) = Math.signum(v) * kotlin.math.floor(abs(v) * 10 + 0.5) / 10

/** Collects one session as it happens (or as a recording is read back) and turns it into a point. */
class SessionSummary {
    var samples = 0
        private set
    private var first: BatterySnapshot? = null
    private var last: BatterySnapshot? = null
    private var odoStart: Double? = null
    private var energyStart: Double? = null
    private var socStart: Double? = null
    private var integratedKWh = 0.0
    private var integrated = false
    private var deltaSum = 0.0
    private var deltaCount = 0.0
    private var calmDeltaSum = 0.0
    private var calmDeltaCount = 0.0
    private var tempSum = 0.0
    private var tempCount = 0.0
    private var maxChargeKW: Double? = null
    private var previousPower: Pair<Long, Double>? = null
    private var offsetSum = DoubleArray(0)
    private var offsetCount = 0.0
    private var calmOffsetSum = DoubleArray(0)
    private var calmOffsetCount = 0.0

    fun add(s: BatterySnapshot) {
        samples++
        if (first == null) first = s
        last = s
        if (odoStart == null) odoStart = s.odometerKm
        if (energyStart == null) energyStart = s.energyRemainingKWh
        if (socStart == null) socStart = s.socDisplay ?: s.soc
        s.cellMedian?.takeIf { (s.soc ?: s.socDisplay)?.let { it in CellAnomalies.SOC_RANGE } ?: true }?.let { median ->
            val offsets = s.cellVoltages.map { (it - median) * 1000 }
            if (offsets.size != offsetSum.size) {
                // A different number of cells is a different reading; start again.
                offsetSum = DoubleArray(offsets.size)
                calmOffsetSum = DoubleArray(offsets.size)
                offsetCount = 0.0
                calmOffsetCount = 0.0
            }
            offsets.forEachIndexed { i, o -> offsetSum[i] += o }
            offsetCount++
            val a = s.current
            if (a != null && abs(a) < 15) {
                offsets.forEachIndexed { i, o -> calmOffsetSum[i] += o }
                calmOffsetCount++
            }
        }
        s.cellDeltaMV?.let { d ->
            deltaSum += d
            deltaCount++
            // Load pulls the cells apart; only near rest is the spread comparable between days.
            val a = s.current
            if (a != null && abs(a) < 15) {
                calmDeltaSum += d
                calmDeltaCount++
            }
        }
        if (s.temperatures.isNotEmpty()) {
            tempSum += s.temperatures.average()
            tempCount++
        } else {
            val lo = s.tempMin
            val hi = s.tempMax
            if (lo != null && hi != null) {
                tempSum += (lo + hi) / 2
                tempCount++
            }
        }
        s.powerKW?.let { p ->
            if (p < 0) maxChargeKW = max(maxChargeKW ?: 0.0, -p)
            // Longer silences are not bridged; nobody knows what the car did meanwhile.
            previousPower?.let { (time, before) ->
                val dt = (s.timestamp - time) / 1000.0
                if (dt > 0 && dt < 30) {
                    integratedKWh += (p + before) / 2 * dt / 3600
                    integrated = true
                }
            }
            previousPower = s.timestamp to p
        }
    }

    fun point(id: String): LogPoint? {
        val first = first ?: return null
        val last = last ?: return null
        fun number(key: String): Double? {
            val text = last.extra(key)?.value ?: return null
            return text.takeWhile { it.isDigit() }.toDoubleOrNull()
        }
        val socEnd = last.socDisplay ?: last.soc
        val start = odoStart
        val now = last.odometerKm
        val km = if (start != null && now != null) now - start else null
        // The battery's own energy counter beats adding up power from a poll every second or
        // slower, which misses most of what happens while driving.
        val energyStart = energyStart
        val energyEnd = last.energyRemainingKWh
        val energy = if (energyStart != null && energyEnd != null) energyStart - energyEnd else if (integrated) integratedKWh else null
        val gained = (energy ?: 0.0) < -0.1 || ((socEnd ?: 0.0) - (socStart ?: 0.0)) >= 0.5
        val kind = if ((km ?: 0.0) >= 1) PointKind.Drive else if (gained) PointKind.Charge else PointKind.Parked

        return LogPoint(
            id = id, date = first.timestamp, duration = (last.timestamp - first.timestamp) / 1000.0, kind = kind,
            odometerKm = last.odometerKm, soh = if (last.sohIsEstimate) null else last.soh,
            sohResistance = number("sohResistance"),
            capacityKWh = last.capacityKWh, cycles = number("fullCycles"),
            cellDeltaMV = if (calmDeltaCount > 0) calmDeltaSum / calmDeltaCount else if (deltaCount > 0) deltaSum / deltaCount else null,
            tempC = if (tempCount > 0) tempSum / tempCount else null,
            aux12V = last.aux12V,
            software = last.extra("unitSoftware")?.value,
            socStart = socStart, socEnd = socEnd,
            kmDriven = km?.takeIf { it >= 1 },
            energyKWh = energy, maxChargeKW = if (kind == PointKind.Charge) maxChargeKW else null,
            cellOffsetsMV = cellOffsets(),
        )
    }

    /** Rounded to 0.1 mV; that is far below what one reading can tell. */
    private fun cellOffsets(): List<Double>? {
        val (sum, count) = if (calmOffsetCount > 0) calmOffsetSum to calmOffsetCount else offsetSum to offsetCount
        if (count <= 0 || sum.isEmpty()) return null
        return sum.map { tenth(it / count) }
    }
}

/** Keeps one file per car with its points, independent of the recordings. */
class GarageStore(base: File) {
    private data class CarFile(val vehicle: Vehicle, val points: List<LogPoint>, val removed: List<String>)

    var vehicles by mutableStateOf(listOf<Vehicle>())
        private set
    /** Bumped on every change, so screens that read points redraw. */
    var revision by mutableIntStateOf(0)
        private set
    private val files = mutableMapOf<String, CarFile>()
    val folder = File(base, "Fahrzeuge").apply { mkdirs() }

    init {
        for (f in folder.listFiles() ?: emptyArray()) {
            if (f.extension != "json") continue
            try {
                val o = JSONObject(f.readText())
                val pts = o.getJSONArray("points")
                val file = CarFile(
                    Vehicle.fromJson(o.getJSONObject("vehicle")),
                    (0 until pts.length()).map { LogPoint.fromJson(pts.getJSONObject(it)) },
                    o.getJSONArray("removed").strings(),
                )
                files[file.vehicle.id] = file
            } catch (_: Exception) {
            }
        }
        refresh()
    }

    private fun refresh() {
        vehicles = files.values.map { it.vehicle }.sortedByDescending { it.added }
        revision++
    }

    private fun write(vin: String) {
        val file = files[vin] ?: return
        val o = JSONObject()
            .put("vehicle", file.vehicle.toJson())
            .put("points", JSONArray().also { a -> file.points.forEach { a.put(it.toJson()) } })
            .put("removed", JSONArray(file.removed))
        try { writeAtomic(File(folder, "$vin.json"), o.toString().toByteArray()) } catch (_: Exception) {}
    }

    fun points(vin: String): List<LogPoint> = files[vin]?.points ?: emptyList()

    /** Adds the point or replaces the earlier state of the same session. */
    fun record(point: LogPoint, vin: String, profile: ProfileInfo, demo: Boolean) {
        if (vin.isEmpty() || !point.hasContent) return
        val existing = files[vin]
        var file = existing ?: CarFile(
            Vehicle(vin, profile.name, profile.id, demo, System.currentTimeMillis()),
            if (demo) demoHistory(point) else emptyList(), emptyList(),
        )
        if (point.id in file.removed) return
        val i = file.points.indexOfFirst { it.id == point.id }
        file = if (i >= 0) {
            file.copy(points = file.points.toMutableList().also { it[i] = point })
        } else {
            file.copy(points = (file.points + point).sortedBy { it.date })
        }
        files[vin] = file
        refresh()
        write(vin)
    }

    fun rename(vin: String, name: String) {
        val trimmed = name.trim()
        val file = files[vin] ?: return
        if (trimmed.isEmpty()) return
        files[vin] = file.copy(vehicle = file.vehicle.copy(name = trimmed))
        refresh()
        write(vin)
    }

    fun remove(point: LogPoint, vin: String) {
        val file = files[vin] ?: return
        files[vin] = file.copy(points = file.points.filter { it.id != point.id }, removed = file.removed + point.id)
        refresh()
        write(vin)
    }

    fun delete(vehicle: Vehicle) {
        files.remove(vehicle.id)
        File(folder, vehicle.id + ".json").delete()
        refresh()
    }

    /**
     * Takes in a car file from a backup. A car already here keeps its name and gets the points
     * it lacks; points removed on either phone stay removed.
     */
    fun restore(bytes: ByteArray): Boolean {
        val incoming = try {
            val o = JSONObject(String(bytes))
            val pts = o.getJSONArray("points")
            CarFile(
                Vehicle.fromJson(o.getJSONObject("vehicle")),
                (0 until pts.length()).map { LogPoint.fromJson(pts.getJSONObject(it)) },
                o.getJSONArray("removed").strings(),
            )
        } catch (_: Exception) {
            return false
        }
        val vin = incoming.vehicle.id
        if (!Backup.isSafeName(vin)) return false
        val mine = files[vin]
        files[vin] = if (mine != null) {
            val removed = mine.removed + incoming.removed.filter { it !in mine.removed }
            val points = mine.points.filter { it.id !in removed }.toMutableList()
            for (point in incoming.points) {
                if (point.id !in removed && points.none { it.id == point.id }) points.add(point)
            }
            mine.copy(points = points.sortedBy { it.date }, removed = removed)
        } else {
            incoming
        }
        refresh()
        write(vin)
        return true
    }

    /** Reads recordings made before this view existed. Each one is only looked at once. */
    fun importRecordings(store: RecordingStore, profileFor: (String) -> ProfileInfo) {
        for (meta in store.recordings) {
            // Demo sessions are left out: their car gets an invented past when it first connects.
            val vin = meta.vin
            if (meta.isDemo || vin.isNullOrEmpty()) continue
            val file = files[vin]
            if (file != null && (meta.id in file.removed || file.points.any { it.id == meta.id })) continue
            val summary = SessionSummary()
            store.load(meta).forEach { summary.add(it) }
            if (summary.samples < 3) continue
            val point = summary.point(meta.id) ?: continue
            record(point, vin, profileFor(meta.profileID), meta.isDemo)
        }
    }

    fun exportCSV(vehicle: Vehicle, cache: File): File? {
        val text = StringBuilder(
            "Date;Kind;Odometer km;SOH %;SOH resistance %;Capacity kWh;Full cycles;Cell delta mV;Battery temp °C;12 V;" +
                "SOC start %;SOC end %;Distance km;Energy kWh;Consumption kWh/100 km;Max. charge power kW;Software\n")
        for (p in points(vehicle.id)) {
            text.append(listOf(isoDate(p.date), p.kind.raw, plain(p.odometerKm, 0), plain(p.soh, 1), plain(p.sohResistance, 0),
                plain(p.capacityKWh, 2), plain(p.cycles, 0), plain(p.cellDeltaMV, 1), plain(p.tempC, 1), plain(p.aux12V, 2),
                plain(p.socStart, 1), plain(p.socEnd, 1), plain(p.kmDriven, 0), plain(p.energyKWh, 2), plain(p.consumption, 1),
                plain(p.maxChargeKW, 1), p.software ?: "").joinToString(";")).append("\n")
        }
        val file = File(cache, "history-${vehicle.id}.csv")
        return try { file.writeText(text.toString()); file } catch (_: Exception) { null }
    }

    companion object {
        /**
         * An invented past for the demo car, so the charts have something to show.
         * It ends where the demo car stands now, whatever its size.
         */
        private fun demoHistory(now: LogPoint): List<LogPoint> {
            val count = 30
            val end = now.date
            val capacity = now.capacityKWh ?: 35.4
            val sohNow = now.soh ?: 95.0
            val kmNow = max(2000.0, now.odometerKm ?: 21_480.0)
            val delta = now.cellDeltaMV ?: 12.0
            return (0 until count).map { i ->
                val progress = i.toDouble() / (count - 1)
                val date = end - ((1 - progress) * 420 * 86400 * 1000).toLong() - 3_600_000
                val day = Instant.ofEpochMilli(date).atZone(ZoneId.systemDefault()).dayOfYear
                val season = cos((day - 200.0) / 365 * 2 * PI)
                val temp = 13 + 11 * season + sin(i * 2.3) * 2.5
                val wobble = sin(i * 1.7) * 0.12
                val charging = i % 5 == 3
                val km = (18 + (i * 37) % 55).toDouble()
                val perKm = 14.2 + max(0.0, 20 - temp) * 0.34 + sin(i * 3.1) * 0.7
                LogPoint(
                    id = "demo-$i", date = date, duration = if (charging) 5400.0 else km * 75,
                    kind = if (charging) PointKind.Charge else PointKind.Drive,
                    odometerKm = (300 + progress * (kmNow - 450)).roundToLong().toDouble(),
                    soh = (sohNow + 2.2 - progress * 2.2).roundToLong().toDouble(), sohResistance = 100.0,
                    capacityKWh = capacity * (1.03 - progress * 0.03 + (temp - 13) * 0.001 + wobble / 36),
                    cycles = (2 + progress * 93).roundToLong().toDouble(),
                    cellDeltaMV = delta * (0.55 + progress * 0.4 + abs(sin(i * 1.3)) * 0.12), tempC = temp, aux12V = 14.6,
                    software = "CB_014_IFX3E2H_8.12.00",
                    socStart = if (charging) 32.0 else 78.0, socEnd = if (charging) 80.0 else 78 - km * perKm / capacity,
                    kmDriven = if (charging) null else km, energyKWh = if (charging) -17.3 else km * perKm / 100,
                    maxChargeKW = if (charging) 9.4 else null,
                    // The demo's weak cells were less weak a year ago.
                    cellOffsetsMV = now.cellOffsetsMV?.mapIndexed { c, o -> tenth(o * (0.5 + progress * 0.5) + sin((i * 7 + c).toDouble()) * 1.5) },
                )
            }
        }
    }
}
