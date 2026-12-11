package net.coraxx.evbatteryinspector.model

import net.coraxx.evbatteryinspector.vehicles.VehicleDefinition
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Works out the arrival forecast for the made-up route in Tools/replay/forecast/route-fixture.json
 * with every vehicle file's mass and checks that Android gets exactly what iOS gets
 * (Tools/replay/forecast-expected.txt, written by Tools/replay/run.sh expect).
 */
class ArrivalForecastTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "vehicles").isDirectory }

    private fun f(v: Double, digits: Int) = "%.${digits}f".format(Locale.ROOT, v)

    @Test
    fun forecastsLikeIos() {
        val o = JSONObject(File(root, "Tools/replay/forecast/route-fixture.json").readText())
        val socStart = o.getDouble("socStart")
        val usable = o.getDouble("usableKWh")
        val history = o.getJSONArray("history").let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { d -> ArrivalForecast.PastDrive(d.getDouble("km"), d.getDouble("kWh"), d.getDouble("hours")) } }
        }
        val route = o.getJSONArray("route").let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { s -> ArrivalForecast.Segment(s.getDouble("km"), s.getDouble("climbM"), s.getDouble("speedKmh")) } }
        }
        val checkpoints = o.getJSONArray("checkpoints").let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { c -> c.getDouble("km") to (if (c.has("usedKWh")) c.getDouble("usedKWh") else null) } }
        }

        fun line(name: String, mass: Double, drives: List<ArrivalForecast.PastDrive>): String {
            val extra = ArrivalForecast.calibration(drives, mass)
            val plan = ArrivalForecast.plan(route, mass, extra)
            val out = StringBuilder("$name\tmass ${f(mass, 0)}\textra ${f(extra, 4)}\tplan ${f(plan.totalKWh, 2)} kWh / ${f(plan.totalKm, 1)} km")
            for ((km, used) in checkpoints) {
                val soc = socStart - (used ?: 0.0) / usable * 100
                val r = ArrivalForecast.forecast(plan, km, used, soc, usable)
                out.append("\t${f(km, 0)} km${if (used == null) "?" else ""} ${f(r.soc, 1)} (${f(r.socLow, 1)}..${f(r.socHigh, 1)})")
            }
            return out.toString()
        }

        val defs = File(root, "vehicles").listFiles { file -> file.name.endsWith(".vehicle.json") }!!
            .map { VehicleDefinition.parse(it.readText()) }.sortedBy { it.id }
        val got = defs.map { line(it.id, it.massKg ?: ArrivalForecast.DEFAULT_MASS_KG, history) } +
            line("no-history", ArrivalForecast.DEFAULT_MASS_KG, emptyList())
        val expected = File(root, "Tools/replay/forecast-expected.txt").readLines().filter { !it.startsWith("route\t") && !it.startsWith("heights\t") }
        assertEquals(expected.joinToString("\n").trimEnd(), got.joinToString("\n"))
    }

    /** Heights of the geometry fixture: 40 m per km up to km 10, then 25 m per km down. */
    private fun fixtureHeight(km: Double) = if (km < 10) 300 + 40 * km else 700 - 25 * (km - 10)

    @Test
    fun routeGeometryLikeIos() {
        val o = JSONObject(File(root, "Tools/replay/forecast/route-geometry.json").readText())
        fun points(name: String) = o.getJSONArray(name).let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { p -> RoutePoint(p.getDouble("lat"), p.getDouble("lon")) } }
        }
        val line = points("line")
        val speeds = o.getJSONArray("speeds").let { a -> (0 until a.length()).map { a.getDouble(it) } }
        var total = 0.0
        for (i in 1 until line.size) total += RouteProfile.distanceM(line[i - 1], line[i])
        val r = RouteProfile.resample(line, speeds, 60.0, RouteProfile.spacingM(total))
        val heights = RouteProfile.smooth(r.km.map(::fixtureHeight))
        val (up, down) = RouteProfile.climb(heights)
        val plan = ArrivalForecast.plan(RouteProfile.segments(r.km, heights, r.speeds), o.getDouble("massKg"), 0.0)
        val out = StringBuilder("route\tpoints ${r.points.size}\tkm ${f(r.km.last(), 2)}\tup ${f(up, 1)} down ${f(down, 1)}\tplan ${f(plan.totalKWh, 2)} kWh")
        for (p in points("positions")) {
            val (km, off) = RouteProfile.progress(p, r.points, r.km)
            out.append("\tat ${f(km, 2)} km off ${f(off, 0)} m")
        }
        val expected = File(root, "Tools/replay/forecast-expected.txt").readLines().first { it.startsWith("route\t") }
        assertEquals(expected, out.toString())
    }

    /** Heights of the geometry fixture's points for the height request. */
    private fun fixturePointHeight(p: RoutePoint) = 300 + 5000 * (p.lat - 46.5) + 2000 * Math.abs(p.lon - 11.38)

    @Test
    fun heightRequestLikeIos() {
        val o = JSONObject(File(root, "Tools/replay/forecast/route-geometry.json").readText())
        fun points(name: String) = o.getJSONArray(name).let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { p -> RoutePoint(p.getDouble("lat"), p.getDouble("lon")) } }
        }
        val lines = listOf(points("line"), points("alternative")).map { line ->
            var total = 0.0
            for (i in 1 until line.size) total += RouteProfile.distanceM(line[i - 1], line[i])
            RouteProfile.resample(line, null, 60.0, RouteProfile.spacingM(total))
        }
        val got = listOf(500, 40).map { limit ->
            val request = RouteProfile.heightRequest(lines.map { it.points }, lines.map { it.km }, limit)
            val all = RouteProfile.heights(request, lines.map { it.km }, request.asked.map(::fixturePointHeight))
            val out = StringBuilder("heights\tlimit $limit\tasked ${request.asked.size}")
            lines.forEachIndexed { i, l ->
                val shared = request.onFirst[i].count { it != null }
                val (up, down) = RouteProfile.climb(RouteProfile.smooth(all[i]))
                out.append("\troute $i points ${l.points.size} on first $shared up ${f(up, 1)} down ${f(down, 1)}")
            }
            out.toString()
        }
        val expected = File(root, "Tools/replay/forecast-expected.txt").readLines().filter { it.startsWith("heights\t") }
        assertEquals(expected, got)
    }
}
