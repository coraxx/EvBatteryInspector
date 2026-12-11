package net.coraxx.evbatteryinspector.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Rough forecast of the charge left on arrival, from the route's length, speed and climbs, the
 * car's mass and how much more (or less) than the plain physics the car used on its last drives. During the drive the energy measured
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
    /** Further from the route than this, three times in a row, and a new route is worked out. */
    const val OFF_ROUTE_M = 150.0
    const val DEFAULT_MASS_KG = 1800.0
    // A typical car; how much the user's car differs is learned from its drives (calibration),
    // as energy per km on top, so city drives do not inflate the air resistance at motorway speed.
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
     * kWh per km this car used beyond the plain physics on its last 10 drives of at least 5 km
     * (heating, stop and go, the car itself). 0 until there are 20 km together; kept between
     * -0.04 and 0.10.
     */
    fun calibration(drives: List<PastDrive>, massKg: Double): Double {
        val usable = drives.filter { it.km >= 5 && it.kWh > 0 && it.hours > 0 }.takeLast(10)
        val km = usable.fold(0.0) { a, d -> a + d.km }
        if (km < 20) return 0.0
        var predicted = 0.0
        var measured = 0.0
        for (d in usable) {
            val (wheel, aux) = level(d.km / d.hours, massKg)
            predicted += d.km * (wheel / DRIVE_EFFICIENCY + aux)
            measured += d.kWh
        }
        return min(max((measured - predicted) / km, -0.04), 0.10)
    }

    /**
     * Battery energy of one segment in kWh (whole, level part); negative when a descent gives back
     * more than the stretch costs. Going down, gravity first pays for rolling and air; only the
     * rest is recovered.
     */
    fun energy(s: Segment, massKg: Double, extra: Double): Pair<Double, Double> {
        val (perKmWheel, perKmAux) = level(s.speedKmh, massKg)
        val wheel = perKmWheel * s.km
        val aux = max(perKmAux + extra, 0.0) * s.km
        val levelKWh = wheel / DRIVE_EFFICIENCY + aux
        val height = massKg * GRAVITY * abs(s.climbM) / 3_600_000
        if (s.climbM >= 0) return Pair((wheel + height) / DRIVE_EFFICIENCY + aux, levelKWh)
        if (height <= wheel) return Pair((wheel - height) / DRIVE_EFFICIENCY + aux, levelKWh)
        return Pair(aux - (height - wheel) * RECOVERY, levelKWh)
    }

    fun plan(route: List<Segment>, massKg: Double, extra: Double): Plan {
        val parts = route.map { energy(it, massKg, extra) }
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

/** A point of a route, in degrees. */
data class RoutePoint(val lat: Double, val lon: Double)

/**
 * Turns a route line from a routing service into evenly spaced points, which get their heights
 * from an elevation service, and those into forecast segments. Also finds how far along the
 * route a position is. iOS has the same in ArrivalForecast.swift (RouteProfile).
 */
object RouteProfile {
    const val EARTH_RADIUS_M = 6_371_000.0

    class Resampled(val points: List<RoutePoint>, val km: List<Double>, val speeds: List<Double>)

    /** Great-circle distance in metres. */
    fun distanceM(a: RoutePoint, b: RoutePoint): Double {
        val rad = Math.PI / 180
        val dLat = (b.lat - a.lat) * rad
        val dLon = (b.lon - a.lon) * rad
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(a.lat * rad) * cos(b.lat * rad) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Spacing of the points: 200 m, wider on long routes so there are at most about 400 points. */
    fun spacingM(totalM: Double): Double = max(200.0, totalM / 400)

    /**
     * Points every [spacingM] along the line plus its end, with the distance from the start in km
     * and the speed of the stretch each lies on. [speeds] gives the speed of the stretch that
     * starts at each point of [line]; null means [defaultSpeedKmh] everywhere.
     */
    fun resample(line: List<RoutePoint>, speeds: List<Double>?, defaultSpeedKmh: Double, spacingM: Double): Resampled {
        if (line.isEmpty()) return Resampled(emptyList(), emptyList(), emptyList())
        fun speed(i: Int): Double = if (speeds == null || i >= speeds.size || speeds[i] <= 0) defaultSpeedKmh else speeds[i]
        val points = mutableListOf(line[0])
        val km = mutableListOf(0.0)
        val out = mutableListOf(speed(0))
        var travelled = 0.0
        var next = spacingM
        for (i in 1 until line.size) {
            val a = line[i - 1]
            val b = line[i]
            val length = distanceM(a, b)
            if (length <= 0) continue
            while (next <= travelled + length) {
                val t = (next - travelled) / length
                points += RoutePoint(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
                km += next / 1000
                out += speed(i - 1)
                next += spacingM
            }
            travelled += length
        }
        if (travelled > km.last() * 1000 + 1) {
            points += line.last()
            km += travelled / 1000
            out += speed(line.size - 2)
        }
        return Resampled(points, km, out)
    }

    /**
     * Heights without the elevation model's spikes (a bridge, a slope beside the road: the median
     * of five points) and evened out over five points, so small steps do not add up to climbs
     * that are not there.
     */
    fun smooth(heights: List<Double>): List<Double> {
        val median = heights.indices.map { i ->
            val sorted = heights.subList(max(0, i - 2), min(heights.size - 1, i + 2) + 1).sorted()
            if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
        }
        return median.indices.map { i ->
            val lo = max(0, i - 2)
            val hi = min(median.size - 1, i + 2)
            var sum = 0.0
            for (j in lo..hi) sum += median[j]
            sum / (hi - lo + 1)
        }
    }

    /** One segment between each two neighbouring points. */
    fun segments(km: List<Double>, heights: List<Double>, speeds: List<Double>): List<ArrivalForecast.Segment> {
        if (km.size < 2 || heights.size != km.size || speeds.size != km.size) return emptyList()
        return (1 until km.size).map { i -> ArrivalForecast.Segment(km[i] - km[i - 1], heights[i] - heights[i - 1], speeds[i - 1]) }
    }

    /** Metres up and down along the heights. */
    fun climb(heights: List<Double>): Pair<Double, Double> {
        var up = 0.0
        var down = 0.0
        for (i in 1 until heights.size) {
            val a = heights[i - 1]
            val b = heights[i]
            if (b > a) up += b - a else down += a - b
        }
        return Pair(up, down)
    }

    /** The points whose heights are asked for when several routes are planned at once. */
    class HeightRequest(
        val asked: List<RoutePoint>,
        /** For each route and point: its place in [asked], or null. */
        val index: List<List<Int?>>,
        /** For each route and point: where it lies on the first route (km), if it does. */
        val onFirst: List<List<Double?>>,
    )

    /**
     * The elevation service counts every point, so few are asked for: a point of another route
     * that lies on the first one (within 30 m) takes the first route's height there, and when more
     * than [limit] points are left, only every n-th of each stretch is asked for, plus its end.
     */
    fun heightRequest(points: List<List<RoutePoint>>, km: List<List<Double>>, limit: Int): HeightRequest {
        val onFirst: List<List<Double?>> = points.indices.map { r ->
            if (r == 0) List(points[r].size) { null }
            else points[r].map { p ->
                val (at, off) = progress(p, points[0], km[0])
                if (off <= 30) at else null
            }
        }
        // Stretches of neighbouring points that need their own height.
        val runs = mutableListOf<Triple<Int, Int, Int>>()
        for (r in points.indices) {
            var start: Int? = null
            for (i in points[r].indices) {
                if (onFirst[r][i] == null) {
                    if (start == null) start = i
                } else if (start != null) {
                    runs += Triple(r, start, i - 1)
                    start = null
                }
            }
            if (start != null) runs += Triple(r, start, points[r].size - 1)
        }
        fun pick(step: Int): List<Pair<Int, Int>> = runs.flatMap { (route, from, to) ->
            val out = (from..to step step).map { Pair(route, it) }.toMutableList()
            if (out.lastOrNull()?.second != to) out += Pair(route, to)
            out
        }
        var step = 1
        var chosen = pick(1)
        while (chosen.size > limit && step < 1000) {
            step += 1
            chosen = pick(step)
        }
        val index = points.map { MutableList<Int?>(it.size) { null } }
        val asked = mutableListOf<RoutePoint>()
        for ((r, i) in chosen) {
            index[r][i] = asked.size
            asked += points[r][i]
        }
        return HeightRequest(asked, index, onFirst)
    }

    /** The heights of every route from the answers to a height request: asked points have theirs, points on the first route take its height there, the others follow linearly along the route. */
    fun heights(request: HeightRequest, km: List<List<Double>>, answers: List<Double>): List<List<Double>> {
        val out = mutableListOf<List<Double>>()
        for (r in km.indices) {
            val known: List<Double?> = km[r].indices.map { i ->
                val a = request.index[r][i]
                val at = request.onFirst[r][i]
                when {
                    a != null && a < answers.size -> answers[a]
                    r > 0 && at != null && out.isNotEmpty() -> value(at, km[0], out[0])
                    else -> null
                }
            }
            out += filled(known, km[r])
        }
        return out
    }

    /** The value at [at] km, linear between the neighbouring points. */
    fun value(at: Double, km: List<Double>, values: List<Double>): Double {
        if (km.isEmpty() || values.isEmpty()) return 0.0
        if (at <= km.first()) return values.first()
        if (at >= km.last()) return values.last()
        var lo = 0
        var hi = km.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (km[mid] <= at) lo = mid else hi = mid
        }
        val t = if (km[hi] > km[lo]) (at - km[lo]) / (km[hi] - km[lo]) else 0.0
        return values[lo] + t * (values[hi] - values[lo])
    }

    /** Missing values linear between the known neighbours along the route; before the first and after the last known one the nearest known value. */
    fun filled(known: List<Double?>, km: List<Double>): List<Double> {
        val have = known.indices.filter { known[it] != null }
        if (have.isEmpty()) return List(known.size) { 0.0 }
        val firstKnown = have.first()
        val lastKnown = have.last()
        val out = MutableList(known.size) { 0.0 }
        var prev = firstKnown
        for (i in known.indices) {
            val v = known[i]
            when {
                v != null -> { out[i] = v; prev = i }
                i < firstKnown -> out[i] = known[firstKnown]!!
                i > lastKnown -> out[i] = known[lastKnown]!!
                else -> {
                    val next = have.first { it > i }
                    val t = if (km[next] > km[prev]) (km[i] - km[prev]) / (km[next] - km[prev]) else 0.0
                    out[i] = known[prev]!! + t * (known[next]!! - known[prev]!!)
                }
            }
        }
        return out
    }

    /** How far along the route [position] is (km) and how far it is from the route (m). */
    fun progress(position: RoutePoint, points: List<RoutePoint>, km: List<Double>): Pair<Double, Double> {
        if (points.isEmpty() || points.size != km.size) return Pair(0.0, Double.POSITIVE_INFINITY)
        var nearest = 0
        var best = Double.POSITIVE_INFINITY
        for ((i, p) in points.withIndex()) {
            val d = distanceM(position, p)
            if (d < best) { best = d; nearest = i }
        }
        var resultKm = km[nearest]
        var resultOff = best
        // Closer still on the stretch before or after the nearest point, in a flat local frame.
        val rad = Math.PI / 180
        val scale = cos(position.lat * rad) * EARTH_RADIUS_M * rad
        for (j in listOf(nearest - 1, nearest)) {
            if (j < 0 || j + 1 >= points.size) continue
            val a = points[j]
            val b = points[j + 1]
            val bx = (b.lon - a.lon) * scale
            val by = (b.lat - a.lat) * EARTH_RADIUS_M * rad
            val px = (position.lon - a.lon) * scale
            val py = (position.lat - a.lat) * EARTH_RADIUS_M * rad
            val length2 = bx * bx + by * by
            if (length2 <= 0) continue
            val t = min(max((px * bx + py * by) / length2, 0.0), 1.0)
            val dx = px - t * bx
            val dy = py - t * by
            val d = sqrt(dx * dx + dy * dy)
            if (d < resultOff) { resultKm = km[j] + t * (km[j + 1] - km[j]); resultOff = d }
        }
        return Pair(resultKm, resultOff)
    }
}
