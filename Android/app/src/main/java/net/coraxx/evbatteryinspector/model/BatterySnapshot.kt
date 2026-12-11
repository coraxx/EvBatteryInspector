package net.coraxx.evbatteryinspector.model

import net.coraxx.evbatteryinspector.vehicles.LabelCatalog
import java.text.NumberFormat
import java.util.Locale

/**
 * One extra value a vehicle reports beyond the common set. [groupKey] and [key] are the keys in
 * vehicles/labels.json, so code can find a value whatever language it is shown in.
 */
data class Metric(
    val group: String, val label: String, val value: String, val groupKey: String? = null, val key: String? = null,
    /** The value for the car report: English, with a decimal point. Null when [value] is already that. */
    val report: String? = null,
) {
    val id: String get() = "$group/$label"
}

/**
 * Everything known about the pack at one moment. Missing values stay null.
 * Lists are never changed in place, so [copy] gives an independent snapshot.
 */
data class BatterySnapshot(
    var timestamp: Long = System.currentTimeMillis(),   // ms since 1970
    var cellVoltages: List<Double> = emptyList(),       // V, index 0 = cell 1
    var cellHealth: List<Double> = emptyList(),         // %, per cell (only some vehicles)
    var temperatures: List<Double> = emptyList(),       // °C, one per sensor

    var soc: Double? = null,                            // % as the BMS sees it
    var socDisplay: Double? = null,                     // % as shown in the car
    var socDisplayIsEstimate: Boolean = false,
    var soh: Double? = null,
    var sohIsEstimate: Boolean = false,
    var packVoltage: Double? = null,                    // V
    var current: Double? = null,                        // A, positive = discharge
    var energyRemainingKWh: Double? = null,
    var capacityKWh: Double? = null,
    var aux12V: Double? = null,
    var reportedTempMin: Double? = null,
    var reportedTempMax: Double? = null,
    var extras: List<Metric> = emptyList(),
    var vin: String? = null,
    var odometerKm: Double? = null,
    var speedKmh: Double? = null,
    /** m above the start of the session, from the phone's barometer (opt-in). */
    var altitudeM: Double? = null,
    /** The phone's position ("Record position", opt-in). */
    var latitude: Double? = null,
    var longitude: Double? = null,
) {
    val powerKW: Double?
        get() {
            val v = packVoltage ?: return null
            val a = current ?: return null
            return v * a / 1000
        }
    val cellMin: Double? get() = cellVoltages.minOrNull()
    val cellMax: Double? get() = cellVoltages.maxOrNull()
    val cellAverage: Double? get() = if (cellVoltages.isEmpty()) null else cellVoltages.average()
    /** The middle cell voltage: the typical cell, which a single outlier does not pull along. */
    val cellMedian: Double? get() = cellVoltages.median()
    val cellDeltaMV: Double?
        get() {
            val lo = cellMin ?: return null
            val hi = cellMax ?: return null
            return (hi - lo) * 1000
        }
    val tempMin: Double? get() = temperatures.minOrNull() ?: reportedTempMin
    val tempMax: Double? get() = temperatures.maxOrNull() ?: reportedTempMax

    fun set(group: String, label: String, value: String, groupKey: String? = null, key: String? = null, report: String? = null) {
        val m = Metric(group, label, value, groupKey, key, report)
        val i = extras.indexOfFirst { it.id == m.id }
        extras = if (i >= 0) extras.toMutableList().also { it[i] = m } else extras + m
    }

    /** Sets an extra value by its keys in vehicles/labels.json, named in the user's language. */
    fun setByKey(groupKey: String, key: String, value: String, labels: LabelCatalog = LabelCatalog.shared, report: String? = null) =
        set(labels.group(groupKey), labels.label(key), value, groupKey, key, report)

    /** The extra value with this label key, e.g. "fullCycles". */
    fun extra(key: String): Metric? = extras.firstOrNull { it.key == key }
}

/** One point of the session history used for charts and CSV export. */
data class Sample(
    val time: Long,
    val soc: Double?,
    val powerKW: Double?,
    val packVoltage: Double?,
    val current: Double?,
    val cellMin: Double?,
    val cellMax: Double?,
    val deltaMV: Double?,
    val tempMin: Double?,
    val tempMax: Double?,
    val altitudeM: Double?,
) {
    constructor(s: BatterySnapshot) : this(
        s.timestamp, s.soc ?: s.socDisplay, s.powerKW, s.packVoltage, s.current,
        s.cellMin, s.cellMax, s.cellDeltaMV, s.tempMin, s.tempMax, s.altitudeM,
    )
}

/** Formats a number the way the phone's language does (German: 1.234,5). */
fun fmt(value: Double?, digits: Int = 1, unit: String = ""): String {
    if (value == null || value.isNaN()) return "–"
    val f = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
        minimumFractionDigits = digits
        maximumFractionDigits = digits
    }
    val n = f.format(value)
    return if (unit.isEmpty()) n else "$n $unit"
}

/** Plain number with a dot, for CSV files (same as the iOS export). */
fun plain(value: Double?, digits: Int): String = value?.let { String.format(Locale.ROOT, "%.${digits}f", it) } ?: ""

// Answer bytes are kept as ints 0..255.
fun IntArray.u8(i: Int): Int? = if (i < size) this[i] else null
fun IntArray.u16(i: Int): Int? = if (i + 1 < size) (this[i] shl 8) or this[i + 1] else null
fun IntArray.u32(i: Int): Long? =
    if (i + 3 < size) (this[i].toLong() shl 24) or (this[i + 1].toLong() shl 16) or (this[i + 2].toLong() shl 8) or this[i + 3].toLong() else null
fun IntArray.s16(i: Int): Int? = u16(i)?.toShort()?.toInt()
fun IntArray.s32(i: Int): Long? = u32(i)?.toInt()?.toLong()
val IntArray.hex: String get() = joinToString("") { String.format("%02X", it) }

/** The middle value (mean of the two middle ones for an even count); null when empty. */
fun List<Double>.median(): Double? {
    if (isEmpty()) return null
    val sorted = sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
}
