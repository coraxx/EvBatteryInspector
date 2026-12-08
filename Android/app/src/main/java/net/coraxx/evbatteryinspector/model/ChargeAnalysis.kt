package net.coraxx.evbatteryinspector.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** One moment as the charge analysis sees it. Built from a live snapshot or a recorded one. */
data class ChargeInput(
    val time: Double,               // seconds since 1970
    val powerKW: Double?,           // positive = discharge
    val speedKmh: Double?,
    val odometerKm: Double?,
    val soc: Double?,
    val voltage: Double?,
    val current: Double?,
    val tempMin: Double?,
    val tempMax: Double?,
    val cellMin: Double?,
    val cellMax: Double?,
    val capacityKWh: Double?,
) {
    constructor(s: BatterySnapshot) : this(
        time = s.timestamp / 1000.0,
        powerKW = s.powerKW,
        speedKmh = s.speedKmh,
        odometerKm = s.odometerKm,
        soc = s.socDisplay ?: s.soc,
        voltage = s.packVoltage,
        current = s.current,
        tempMin = s.tempMin,
        tempMax = s.tempMax,
        cellMin = s.cellMin,
        cellMax = s.cellMax,
        capacityKWh = s.capacityKWh,
    )

    val deltaMV: Double?
        get() {
            val lo = cellMin ?: return null
            val hi = cellMax ?: return null
            return (hi - lo) * 1000
        }
}

/**
 * A stretch the user marked as one charge with "Start charge" (charge mode). Seconds since 1970;
 * no end while the charge mode runs, or when the app was stopped before it ended.
 */
data class ChargeMark(
    val start: Double,
    val end: Double? = null,
    /** "ac" or "dc": suggested from the power once current flows, changeable by the user. */
    val kind: String? = null,
    /** The user's name for the charger. Stays on the phone like the rest of the recording. */
    val place: String? = null,
)

/** A stretch of a recording or of the live session in which the car was charged. */
class ChargeSession(
    val points: List<ChargeInput>,
    /** Still going on: the last moment of the data belongs to it. */
    val ongoing: Boolean,
    /** The user's mark (charge mode), when the charge was marked rather than found in the data. */
    val mark: ChargeMark? = null,
) {
    val marked: Boolean get() = mark != null
    /** Milliseconds since 1970, like the rest of the app. */
    val start: Long get() = ((points.firstOrNull()?.time ?: 0.0) * 1000).toLong()
    val end: Long get() = ((points.lastOrNull()?.time ?: 0.0) * 1000).toLong()
    val duration: Double get() = (points.lastOrNull()?.time ?: 0.0) - (points.firstOrNull()?.time ?: 0.0)

    /** Energy into the pack, from voltage times current (charger losses are not included). */
    val energyKWh: Double get() = ChargeAnalysis.energy(points)
    val averageKW: Double? get() = if (duration > 0) energyKWh / (duration / 3600) else null
    val maxKW: Double? get() = points.mapNotNull { it.powerKW?.let { p -> -p } }.maxOrNull()
    val nowKW: Double? get() = points.lastOrNull()?.powerKW?.let { -it }
    /** In charge mode, but no current flows yet (or the charger paused). */
    val waiting: Boolean get() = marked && ongoing && (nowKW ?: 0.0) < -ChargeAnalysis.CHARGE_KW
    val socStart: Double? get() = points.firstOrNull { it.soc != null }?.soc
    val socEnd: Double? get() = points.lastOrNull { it.soc != null }?.soc
    val tempStart: Double? get() = points.firstOrNull { it.tempMax != null }?.tempMax
    val tempEnd: Double? get() = points.lastOrNull { it.tempMax != null }?.tempMax
    val tempPeak: Double? get() = points.mapNotNull { it.tempMax }.maxOrNull()
    val maxDeltaMV: Double? get() = points.mapNotNull { it.deltaMV }.maxOrNull()

    /**
     * Minutes until [target] % at the present power, or null when there is no sensible answer.
     * Only an estimate: most cars charge slower towards the top.
     */
    fun minutesTo(target: Double, fallbackCapacityKWh: Double?): Double? {
        val soc = socEnd ?: return null
        val kW = nowKW ?: return null
        val capacity = points.lastOrNull()?.capacityKWh ?: fallbackCapacityKWh ?: return null
        if (soc >= target || kW <= 0.5 || capacity <= 0) return null
        return (target - soc) / 100 * capacity / kW * 60
    }
}

/**
 * Finds charging in a series of moments. Negative power alone is not enough: recuperation on a
 * long descent looks the same. A stretch counts as charging when the car stands still (speed 0,
 * odometer unchanged), nothing is drawn from the pack in between, and it lasts a few minutes.
 * Without speed and odometer the power must also be steady, which recuperation never is.
 *
 * iOS has the same code in ChargeAnalysis.swift; Tools/replay/charge-expected.txt keeps both equal.
 */
object ChargeAnalysis {
    /** At or below this the pack takes energy in (charging or recuperating). */
    const val CHARGE_KW = -0.5
    /** At or above this the pack gives energy off, which ends a charge. */
    const val DRAIN_KW = 0.5
    /** Moving faster than this is driving. */
    const val MOVING_KMH = 1.0
    /** A longer silence (car asleep, app stopped) ends a charge. */
    const val MAX_GAP = 300.0
    /** A pause without charge (e.g. the charger restarting) may last this long inside one charge. */
    const val MAX_PAUSE = 120.0
    /** A finished charge must last this long; a running one is shown after [MIN_ONGOING]. */
    const val MIN_DURATION = 180.0
    const val MIN_ONGOING = 60.0
    /**
     * Typical step from one reading to the next, relative to the power. Recuperation jumps around
     * with every touch of the pedal, a charger holds its power.
     */
    const val MAX_JITTER = 0.15
    /** Above this the charge is suggested as DC; AC chargers give at most 22 kW. */
    const val DC_KW = 23.0

    /** AC or DC from the power, once current has flowed for a minute; null before. */
    fun suggestedKind(s: ChargeSession): String? {
        val charging = s.points.filter { (it.powerKW ?: 0.0) <= CHARGE_KW }
        val a = charging.firstOrNull() ?: return null
        val b = charging.last()
        val peak = s.maxKW ?: return null
        if (b.time - a.time < 60) return null
        return if (peak > DC_KW) "dc" else "ac"
    }

    /**
     * The charges in [inputs]. A stretch inside one of the [marks] is one charge however it looks:
     * pauses of any length, the minutes before the current flows and short charges all belong to
     * it. Only moving ends it early. The rest is searched as described above.
     */
    fun sessions(inputs: List<ChargeInput>, marks: List<ChargeMark> = emptyList()): List<ChargeSession> {
        val result = mutableListOf<ChargeSession>()
        var from = 0    // first moment not yet handed out
        for (mark in marks.sortedBy { it.start }) {
            val endTime = mark.end ?: Double.POSITIVE_INFINITY
            val first = (from until inputs.size).firstOrNull { inputs[it].time >= mark.start } ?: break
            if (inputs[first].time > endTime || isMoving(inputs[first])) continue
            var last = first
            var cut = false
            while (last + 1 < inputs.size && inputs[last + 1].time <= endTime) {
                if (isMoving(inputs[last + 1])) { cut = true; break }
                last++
            }
            val start = chargeStart(inputs, first, from)
            result += automatic(inputs.subList(from, start).toList())
            result += ChargeSession(inputs.subList(start, last + 1).toList(), ongoing = mark.end == null && !cut, mark = mark)
            from = last + 1
        }
        result += automatic(inputs.subList(from, inputs.size).toList())
        return result
    }

    private fun isMoving(p: ChargeInput) = (p.speedKmh ?: 0.0) > MOVING_KMH

    /**
     * A charge already running when the mark began belongs to it: walks back over charging
     * moments and short pauses, but not over driving or drawing power.
     */
    private fun chargeStart(inputs: List<ChargeInput>, index: Int, floor: Int): Int {
        var start = index
        var lastCharge = inputs[index].time
        var i = index - 1
        while (i >= floor) {
            val p = inputs[i]
            if (lastCharge - p.time > MAX_PAUSE || isMoving(p) || (p.powerKW ?: 0.0) >= DRAIN_KW) break
            val kW = p.powerKW
            if (kW != null && kW <= CHARGE_KW) {
                start = i
                lastCharge = p.time
            }
            i--
        }
        return start
    }

    private fun automatic(inputs: List<ChargeInput>): List<ChargeSession> {
        val result = mutableListOf<ChargeSession>()
        var first: Int? = null
        var lastCharge = 0

        fun close(ongoing: Boolean) {
            val f = first ?: return
            first = null
            val run = inputs.subList(f, lastCharge + 1).toList()
            if (accept(run, ongoing)) result += ChargeSession(run, ongoing)
        }

        for ((i, p) in inputs.withIndex()) {
            if (first != null && i > 0 && p.time - inputs[i - 1].time > MAX_GAP) close(ongoing = false)
            val moving = (p.speedKmh ?: 0.0) > MOVING_KMH
            val kW = p.powerKW
            if (kW != null && kW <= CHARGE_KW && !moving) {
                if (first == null) first = i
                lastCharge = i
            } else if (first != null) {
                val draining = (p.powerKW ?: 0.0) >= DRAIN_KW
                if (moving || draining || p.time - inputs[lastCharge].time > MAX_PAUSE) close(ongoing = false)
            }
        }
        if (first != null) {
            // Still charging when the data ends, unless the charge stopped a while ago.
            close(ongoing = inputs[inputs.size - 1].time - inputs[lastCharge].time <= MAX_PAUSE)
        }
        return result
    }

    /** The charge going on at the end of [inputs], if any. */
    fun ongoing(inputs: List<ChargeInput>, marks: List<ChargeMark> = emptyList()): ChargeSession? =
        sessions(inputs, marks).lastOrNull()?.takeIf { it.ongoing }

    private fun accept(run: List<ChargeInput>, ongoing: Boolean): Boolean {
        val a = run.firstOrNull() ?: return false
        val b = run.last()
        if (b.time - a.time < (if (ongoing) MIN_ONGOING else MIN_DURATION)) return false
        val odometers = run.mapNotNull { it.odometerKm }
        val lo = odometers.minOrNull()
        val hi = odometers.maxOrNull()
        if (lo != null && hi != null && hi - lo >= 1) return false
        if (energy(run) < 0.05) return false
        val knowsMotion = run.any { it.speedKmh != null } || odometers.isNotEmpty()
        if (!knowsMotion && jitter(run) > MAX_JITTER) return false
        return true
    }

    /** Median step between consecutive charging readings, relative to the power. */
    fun jitter(run: List<ChargeInput>): Double {
        val kW = run.mapNotNull { it.powerKW }.filter { it <= CHARGE_KW }
        val steps = kW.zipWithNext { a, b -> abs(b - a) / max(abs(a), 1.0) }.sorted()
        if (steps.isEmpty()) return 0.0
        return steps[steps.size / 2]
    }

    /** kWh taken in over the points, trapezoids between readings; gaps longer than [MAX_GAP] are skipped. */
    fun energy(points: List<ChargeInput>): Double {
        var kWh = 0.0
        for ((a, b) in points.zipWithNext()) {
            val dt = b.time - a.time
            val pa = a.powerKW ?: continue
            val pb = b.powerKW ?: continue
            if (dt <= 0 || dt > MAX_GAP) continue
            kWh -= (pa + pb) / 2 * dt / 3600
        }
        return kWh
    }

    /** One line per charge for the shared test (Tools/replay/charge-expected.txt), in a fixed format. */
    fun summary(s: ChargeSession, origin: Double): String {
        fun f(v: Double?, digits: Int) = v?.let { String.format(Locale.ROOT, "%.${digits}f", it) } ?: "-"
        return listOf(f((s.points.firstOrNull()?.time ?: 0.0) - origin, 1), f(s.duration, 1), f(s.energyKWh, 2), f(s.averageKW, 1),
            f(s.maxKW, 1), f(s.socStart, 1), f(s.socEnd, 1), f(s.tempStart, 1), f(s.tempEnd, 1),
            f(s.maxDeltaMV, 0), "${s.points.size}", if (s.ongoing) "ongoing" else "done").joinToString("\t") +
            (s.mark?.let { "\tmarked\t${it.kind ?: "-"}\t${it.place ?: "-"}" } ?: "")
    }

    /** The charge as a table for spreadsheets. Column names stay English. */
    fun csv(s: ChargeSession): String {
        fun f(v: Double?, digits: Int) = v?.let { String.format(Locale.ROOT, "%.${digits}f", it) } ?: ""
        val t0 = s.points.firstOrNull()?.time ?: 0.0
        /** Quoted when it holds a comma, quote or line break. */
        fun text(v: String?): String {
            if (v == null) return ""
            return if (v.any { it in ",\"\n\r" }) "\"" + v.replace("\"", "\"\"") + "\"" else v
        }
        val kind = text(s.mark?.kind)
        val place = text(s.mark?.place)
        val lines = mutableListOf("time_s,soc_pct,charge_power_kw,voltage_v,charge_current_a,temp_min_c,temp_max_c,cell_min_v,cell_max_v,cell_delta_mv,kind,place")
        for (p in s.points) {
            lines += listOf(f(p.time - t0, 1), f(p.soc, 1), f(p.powerKW?.let { -it }, 2), f(p.voltage, 1), f(p.current?.let { -it }, 1),
                f(p.tempMin, 1), f(p.tempMax, 1), f(p.cellMin, 4), f(p.cellMax, 4), f(p.deltaMV, 0), kind, place).joinToString(",")
        }
        return lines.joinToString("\n") + "\n"
    }
}
