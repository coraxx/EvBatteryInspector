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
            val factor = ArrivalForecast.calibration(drives, mass)
            val plan = ArrivalForecast.plan(route, mass, factor)
            val out = StringBuilder("$name\tmass ${f(mass, 0)}\tfactor ${f(factor, 3)}\tplan ${f(plan.totalKWh, 2)} kWh / ${f(plan.totalKm, 1)} km")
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
        val expected = File(root, "Tools/replay/forecast-expected.txt").readText().trimEnd()
        assertEquals(expected, got.joinToString("\n"))
    }
}
