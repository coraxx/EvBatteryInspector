package net.coraxx.evbatteryinspector.model

import kotlin.math.min

/**
 * The "is my battery fine" checklist at the top of the history: a rough look at the stored
 * sessions of one car, row by row. An estimate from the car's own values, never a diagnosis.
 * iOS has the same rules in BatteryCheck.swift.
 */
object BatteryCheck {
    enum class State {
        /** Nothing stands out. */
        OK,
        /** Worth watching. */
        WATCH,
        /** Clearly off (only the cells). */
        STRONG,
        /** Not enough data yet. */
        WAIT,
    }

    sealed class Row {
        abstract val state: State

        /** Cells that stand out ([CellAnomalies], numbers from 1, the farthest first), [readings] looked at. */
        data class Cells(override val state: State, val cells: List<Int>, val readings: Int) : Row()

        /**
         * SOH or, without it, the capacity estimate. [falling] is set when it fell beyond the
         * day-to-day scatter, at a pace below the warranty line (OK) or above it (WATCH).
         */
        data class Capacity(override val state: State, val soh: Boolean, val falling: Boolean, val readings: Int, val days: Int) : Row()

        /** The cells' spread at rest, median of the latest readings in mV. */
        data class Delta(override val state: State, val latestMV: Double, val readings: Int) : Row()

        /** The latest 12 V reading. */
        data class Aux(override val state: State, val volts: Double) : Row()
    }

    /** Below this many readings (sessions) a trend is not told. */
    const val MIN_READINGS = 5
    /** …nor over a shorter time. */
    const val MIN_DAYS = 30.0
    /** The first and the latest this many readings are compared, by their median. */
    const val WINDOW = 5
    /** Smaller SOH drops count as stable: the car reports whole percent and rounds. */
    const val SOH_SCATTER = 2.0
    /**
     * The BMS capacity estimate moved between 34.8 and 37.0 kWh with temperature on the ë-C3
     * within days (Logs/Aufnahmen, 2026-11), about 6 %; smaller drops count as stable.
     */
    const val CAPACITY_SCATTER = 6.0
    /**
     * Percent a year. At this pace a battery is at 70 % after 8 years, the usual limit of the
     * makers' battery warranty; faster is worth watching.
     */
    const val WARRANTY_RATE = 30.0 / 8
    /**
     * Volts. A resting 12 V lead-acid battery below this is less than about three quarters
     * charged; with the car switched on, the ë-C3 showed 14.6–15.3 V.
     */
    const val AUX_LOW = 12.4

    private const val DAY_MS = 86_400_000.0

    /** The rows for this car, in display order. Rows without any data are left out. */
    fun rows(points: List<LogPoint>, chemistry: String?): List<Row> {
        val sorted = points.sortedBy { it.date }
        return listOfNotNull(cells(sorted, chemistry), capacity(sorted), delta(sorted, chemistry), aux(sorted))
    }

    fun cells(points: List<LogPoint>, chemistry: String?): Row? {
        val cells = CellAnomalies.cellCount(points)
        if (cells <= 0) return null
        val readings = CellAnomalies.readingCount(points, cells)
        val found = CellAnomalies.find(points, cells, CellAnomalies.limitMV(chemistry))
        val state = when {
            found.any { it.strong } -> State.STRONG
            found.isNotEmpty() -> State.WATCH
            readings < CellAnomalies.MIN_READINGS -> State.WAIT
            else -> State.OK
        }
        return Row.Cells(state, found.map { it.cell + 1 }, readings)
    }

    fun capacity(points: List<LogPoint>): Row? {
        val soh = points.mapNotNull { p -> p.soh?.let { p.date to it } }
        val useSOH = soh.isNotEmpty()
        val series = if (useSOH) soh else points.mapNotNull { p -> p.capacityKWh?.let { p.date to it } }
        if (series.isEmpty()) return null
        val days = ((series.last().first - series.first().first) / DAY_MS).toInt()
        if (series.size < MIN_READINGS || days < MIN_DAYS) return Row.Capacity(State.WAIT, useSOH, false, series.size, days)
        val n = min(WINDOW, series.size / 2)
        val start = median(series.take(n).map { it.second })
        val end = median(series.takeLast(n).map { it.second })
        if (start <= 0) return null
        val drop = (start - end) / start * 100
        if (drop < (if (useSOH) SOH_SCATTER else CAPACITY_SCATTER)) return Row.Capacity(State.OK, useSOH, false, series.size, days)
        val years = (series.takeLast(n).map { it.first.toDouble() }.average() -
            series.take(n).map { it.first.toDouble() }.average()) / (365.25 * DAY_MS)
        val fast = years <= 0 || drop / years > WARRANTY_RATE
        return Row.Capacity(if (fast) State.WATCH else State.OK, useSOH, true, series.size, days)
    }

    fun delta(points: List<LogPoint>, chemistry: String?): Row? {
        // Near full or empty healthy cells part too, so sessions there are left out.
        val values = points.filter { p ->
            listOf(p.socStart, p.socEnd).all { it == null || it in CellAnomalies.SOC_RANGE }
        }.mapNotNull { it.cellDeltaMV }
        if (values.isEmpty()) return null
        val latest = median(values.takeLast(WINDOW))
        if (values.size < MIN_READINGS) return Row.Delta(State.WAIT, latest, values.size)
        val n = min(WINDOW, values.size / 2)
        val rising = median(values.takeLast(n)) - median(values.take(n)) >= CellAnomalies.limitMV(chemistry)
        return Row.Delta(if (rising) State.WATCH else State.OK, latest, values.size)
    }

    fun aux(points: List<LogPoint>): Row? {
        val volts = points.lastOrNull { it.aux12V != null }?.aux12V ?: return null
        return Row.Aux(if (volts < AUX_LOW) State.WATCH else State.OK, volts)
    }

    fun median(values: List<Double>): Double {
        val s = values.sorted()
        if (s.isEmpty()) return 0.0
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}
