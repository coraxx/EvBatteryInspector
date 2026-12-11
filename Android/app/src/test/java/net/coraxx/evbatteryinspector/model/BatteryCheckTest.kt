package net.coraxx.evbatteryinspector.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/**
 * The battery check for the made-up cars in Tools/replay/check/cases.json, which must come out
 * exactly as on iOS (Tools/replay/check-expected.txt, written by Tools/replay/run.sh expect).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BatteryCheckTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "vehicles").isDirectory }

    private fun JSONObject.number(key: String): Double? = if (has(key) && !isNull(key)) getDouble(key) else null

    @Test
    fun checksLikeIos() {
        val cases = JSONArray(File(root, "Tools/replay/check/cases.json").readText())
        val out = StringBuilder()
        for (c in 0 until cases.length()) {
            val case = cases.getJSONObject(c)
            val name = case.getString("name")
            val list = case.getJSONArray("points")
            val points = (0 until list.length()).map { i ->
                val p = list.getJSONObject(i)
                LogPoint(
                    id = "$name-$i", date = Math.round(p.getDouble("day") * 86_400_000), duration = 600.0, kind = PointKind.Parked,
                    soh = p.number("soh"), capacityKWh = p.number("capacityKWh"), cellDeltaMV = p.number("cellDeltaMV"),
                    aux12V = p.number("aux12V"), socStart = p.number("socStart"), socEnd = p.number("socEnd"),
                    cellOffsetsMV = p.optJSONArray("cellOffsetsMV")?.let { a -> (0 until a.length()).map { a.getDouble(it) } },
                )
            }
            out.append(name)
            val chemistry = if (case.has("chemistry")) case.getString("chemistry") else null
            for (row in BatteryCheck.rows(points, chemistry)) {
                val state = row.state.name.lowercase(Locale.ROOT)
                out.append('\t').append(when (row) {
                    is BatteryCheck.Row.Cells -> "cells $state ${row.cells} readings ${row.readings}"
                    is BatteryCheck.Row.Capacity ->
                        "capacity $state ${if (row.soh) "soh" else "kWh"} ${if (row.falling) "falling" else "steady"} readings ${row.readings} days ${row.days}"
                    is BatteryCheck.Row.Delta -> "delta $state ${"%.1f".format(Locale.ROOT, row.latestMV)} mV readings ${row.readings}"
                    is BatteryCheck.Row.Aux -> "aux $state ${"%.2f".format(Locale.ROOT, row.volts)} V"
                })
            }
            out.append('\n')
        }
        assertEquals(File(root, "Tools/replay/check-expected.txt").readText(), out.toString())
    }
}
