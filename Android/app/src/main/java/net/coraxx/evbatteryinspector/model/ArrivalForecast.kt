package net.coraxx.evbatteryinspector.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Rough forecast of the charge left on arrival, from the route's length, speed and climbs, the
 * car's mass and how much the car used on its last drives. During the drive the energy measured
 * so far takes over step by step, so the forecast and its range get closer the further one gets.
 * iOS has the same arithmetic in ArrivalForecast.swift; Tools/replay checks both give the same
 * numbers (forecast-expected.txt).
 */
object ArrivalForecast {
    /** One stretch of the route: length, height gained (negative = lost) and the expected speed. */
    data class Segment(val km: Double, val climbM: Double, val speedKmh: Double)

    /** One earlier drive from the history: distance, energy taken from the battery and time. */
    data class PastDrive(val km: Double, val kWh: Double, val hours: Double)

    /**
     * What the route will cost: per segment the whole energy and the part that does not depend on
     * height, which sets how wide the range is.
     */
    data class Plan(val segments: List<Segment>, val energyKWh: List<Double>, val flatKWh: List<Double>) {
        val totalKWh: Double get() = energyKWh.fold(0.0) { a, b -> a + b }
        val totalKm: Double get() = segments.fold(0.0) { a, s -> a + s.km }
    }

    data class Result(
        /** Energy still needed to the destination and its range, in kWh. */
        val restKWh: Double,
        val restLowKWh: Double,
        val restHighKWh: Double,
        /** Charge on arrival in %, with the range (low = the case that needs more energy). */
        val soc: Double,
        val socLow: Double,
        val socHigh: Double,
    )

    /** Used when the vehicle file gives no mass ("Other car"). */
    const val DEFAULT_MASS_KG = 1800.0
    // A typical car; how much the user's car differs is learned from its drives (calibration).
    private const val ROLLING_RESISTANCE = 0.010
    private const val DRAG_AREA_M2 = 0.70
    private const val AIR_DENSITY = 1.2
    private const val GRAVITY = 9.81
    /** Battery to wheels. */
    private const val DRIVE_EFFICIENCY = 0.88
    /** Share of the energy of a descent that comes back into the battery beyond what rolling needs. */
    private const val RECOVERY = 0.60
    /** Heating, cooling, electronics. */
    private const val AUX_KW = 0.6
    /** The measured energy of this drive counts half once this many km are driven. */
    private const val HALF_WEIGHT_KM = 15.0

    /** Energy per km on a level road: what reaches the wheels, and what the rest of the car uses. */
    fun level(speedKmh: Double, massKg: Double): Pair<Double, Double> {
        val speed = max(speedKmh, 5.0)
        val v = speed / 3.6
        val force = ROLLING_RESISTANCE * massKg * GRAVITY + 0.5 * AIR_DENSITY * DRAG_AREA_M2 * v * v
        return Pair(force / 3600, AUX_KW / speed)
    }

    /**
     * How much this car uses compared with the plain physics, from the last 10 drives of at least
     * 5 km. 1 until there are 20 km together; kept between 0.6 and 1.8.
     */
    fun calibration(drives: List<PastDrive>, massKg: Double): Double {
        val usable = drives.filter { it.km >= 5 && it.kWh > 0 && it.hours > 0 }.takeLast(10)
        val km = usable.fold(0.0) { a, d -> a + d.km }
        if (km < 20) return 1.0
        var predicted = 0.0
        var measured = 0.0
        for (d in usable) {
            val (wheel, aux) = level(d.km / d.hours, massKg)
            predicted += d.km * (wheel / DRIVE_EFFICIENCY + aux)
            measured += d.kWh
        }
        return min(max(measured / predicted, 0.6), 1.8)
    }

    /**
     * Battery energy of one segment in kWh (whole, level part); negative when a descent gives back
     * more than the stretch costs. Going down, gravity first pays for rolling and air; only the
     * rest is recovered.
     */
    fun energy(s: Segment, massKg: Double, factor: Double): Pair<Double, Double> {
        val (perKmWheel, perKmAux) = level(s.speedKmh, massKg)
        val wheel = perKmWheel * s.km * factor
        val aux = perKmAux * s.km * factor
        val levelKWh = wheel / DRIVE_EFFICIENCY + aux
        val height = massKg * GRAVITY * abs(s.climbM) / 3_600_000
        if (s.climbM >= 0) return Pair((wheel + height) / DRIVE_EFFICIENCY + aux, levelKWh)
        if (height <= wheel) return Pair((wheel - height) / DRIVE_EFFICIENCY + aux, levelKWh)
        return Pair(aux - (height - wheel) * RECOVERY, levelKWh)
    }

    fun plan(route: List<Segment>, massKg: Double, factor: Double): Plan {
        val parts = route.map { energy(it, massKg, factor) }
        return Plan(route, parts.map { it.first }, parts.map { it.second })
    }

    /** Planned energy (whole, level part) up to [km] along the route, the last segment counted in part. */
    fun planned(plan: Plan, km: Double): Pair<Double, Double> {
        var left = km
        var all = 0.0
        var levelKWh = 0.0
        for (i in plan.segments.indices) {
            if (left <= 0) break
            val s = plan.segments[i]
            val share = if (s.km > 0) min(left / s.km, 1.0) else 1.0
            all += plan.energyKWh[i] * share
            levelKWh += plan.flatKWh[i] * share
            left -= s.km
        }
        return Pair(all, levelKWh)
    }

    /**
     * The forecast at one moment of the drive.
     * [drivenKm]: distance covered along the route so far. [usedKWh]: energy taken from the battery
     * since the start, null when the car does not tell. [socNow]: the charge now in %;
     * [usableKWh]: the battery's usable energy.
     */
    fun forecast(plan: Plan, drivenKm: Double, usedKWh: Double?, socNow: Double, usableKWh: Double): Result {
        val (doneAll, doneLevel) = planned(plan, drivenKm)
        val rest = plan.totalKWh - doneAll
        val restLevel = plan.flatKWh.fold(0.0) { a, b -> a + b } - doneLevel
        // Only compare once the planned part is large enough to say something.
        var weight = 0.0
        var ratio = 1.0
        if (usedKWh != null && drivenKm > 0 && doneLevel >= 0.3) {
            weight = drivenKm / (drivenKm + HALF_WEIGHT_KM)
            // A stretch that went mostly downhill must not make the ratio explode.
            ratio = min(max(usedKWh / max(doneAll, doneLevel * 0.3), 0.5), 2.0)
        }
        val factor = 1 + weight * (ratio - 1)
        val restKWh = rest * factor
        val spread = (0.15 * (1 - weight) + 0.03) * max(restLevel, 0.0) * factor
        val perKWh = 100 / max(usableKWh, 1.0)
        return Result(
            restKWh = restKWh, restLowKWh = restKWh - spread, restHighKWh = restKWh + spread,
            soc = socNow - restKWh * perKWh,
            socLow = socNow - (restKWh + spread) * perKWh,
            socHigh = socNow - (restKWh - spread) * perKWh,
        )
    }
}
