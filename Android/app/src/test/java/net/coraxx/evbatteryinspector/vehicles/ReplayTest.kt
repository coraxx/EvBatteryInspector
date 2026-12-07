package net.coraxx.evbatteryinspector.vehicles

import kotlinx.coroutines.runBlocking
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError
import net.coraxx.evbatteryinspector.obd.ObdTransport
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Plays the logs in Logs/ and Tools/replay/ through the vehicle files and checks that Android reads
 * exactly what the iOS app reads (Tools/replay/expected.jsonl, written by Tools/replay/run.sh).
 */
class ReplayTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "vehicles").isDirectory }

    /** Answers each request with what the car answered in the log, in order; NO DATA otherwise. */
    private class ReplayTransport(log: String) : ObdTransport {
        override var onData: ((String) -> Unit)? = null
        override var isOpen = true
        private val answers = mutableMapOf<String, MutableList<String>>()
        private val next = mutableMapOf<String, Int>()
        private var header = ""

        init {
            var header = ""
            for (line in log.lines()) {
                val gt = line.indexOf(" > ").takeIf { it >= 0 } ?: continue
                val lt = line.indexOf("  < ", gt + 3).takeIf { it >= 0 } ?: continue
                val command = line.substring(gt + 3, lt).replace(" ", "").uppercase()
                val answer = line.substring(lt + 4).trim().split(Regex("\\s+")).joinToString("\r")
                if (command.startsWith("ATSH")) header = command.drop(4)
                if (command.startsWith("AT") || command.startsWith("ST")) continue
                answers.getOrPut("$header|$command") { mutableListOf() } += answer
            }
        }

        override suspend fun open() {}
        override fun close() { isOpen = false }

        override fun write(text: String) {
            val command = text.trim().replace(" ", "").uppercase()
            val answer = when {
                command == "ATZ" -> "ELM327 v1.4b"
                command.startsWith("ATSH") -> { header = command.drop(4); "OK" }
                command.startsWith("AT") || command.startsWith("ST") -> "OK"
                else -> answers["$header|$command"]?.let { list ->
                    val i = next["$header|$command"] ?: 0
                    next["$header|$command"] = i + 1
                    list[minOf(i, list.size - 1)]
                } ?: "NO DATA"
            }
            onData?.invoke("$answer\r\r>")
        }
    }

    private fun r(v: Double?): Double? = v?.let { Math.signum(it) * Math.floor(Math.abs(it) * 10000 + 0.5) / 10000 }

    /** The same keys the Swift replay tool writes. */
    private fun reading(cycle: Int, s: BatterySnapshot?, error: Boolean): Map<String, Any?> {
        val m = mutableMapOf<String, Any?>("cycle" to cycle)
        if (error) m["error"] = true
        s ?: return m
        if (s.cellVoltages.isNotEmpty()) m["cells"] = s.cellVoltages.map { r(it) }
        if (s.cellHealth.isNotEmpty()) m["health"] = s.cellHealth.map { r(it) }
        if (s.temperatures.isNotEmpty()) m["temps"] = s.temperatures.map { r(it) }
        mapOf("soc" to s.soc, "socDisplay" to s.socDisplay, "soh" to s.soh, "packVoltage" to s.packVoltage,
            "current" to s.current, "energy" to s.energyRemainingKWh, "capacity" to s.capacityKWh, "aux12V" to s.aux12V,
            "tMin" to s.reportedTempMin, "tMax" to s.reportedTempMax, "odometer" to s.odometerKm, "speed" to s.speedKmh,
        ).forEach { (k, v) -> if (v != null) m[k] = r(v) }
        if (s.socDisplayIsEstimate) m["socDisplayEstimate"] = true
        if (s.sohIsEstimate) m["sohEstimate"] = true
        s.vin?.let { m["vin"] = it }
        if (s.extras.isNotEmpty()) m["extras"] = s.extras.associate { "${it.group} / ${it.label}" to it.value }
        return m
    }

    private fun expected(json: JSONObject): Map<String, Any?> {
        val m = mutableMapOf<String, Any?>()
        for (key in json.keys()) {
            m[key] = when (key) {
                "error" -> true
                "cells", "health", "temps" -> json.getJSONArray(key).let { a -> (0 until a.length()).map { a.getDouble(it) } }
                "extras" -> json.getJSONObject(key).let { e -> e.keys().asSequence().associateWith { e.getString(it) } }
                "vin" -> json.getString(key)
                "socDisplayEstimate", "sohEstimate" -> json.getBoolean(key)
                "cycle" -> json.getInt(key)
                else -> json.getDouble(key)
            }
        }
        return m
    }

    @Test
    fun vehicleFilesReadLogsLikeIOS() = runBlocking {
        Locale.setDefault(Locale.GERMANY)
        LabelCatalog.languageOverride = "de"
        LabelCatalog.shared = LabelCatalog.parse(File(root, "vehicles/labels.json").readText())
        val defs = File(root, "vehicles").listFiles { f -> f.name.endsWith(".vehicle.json") }!!
            .map { VehicleDefinition.parse(it.readText()) }.associateBy { it.id }

        val expected = File(root, "Tools/replay/expected.jsonl").readLines().filter { it.isNotBlank() }
            .groupBy({ it.substringBefore('\t') }, { expected(JSONObject(it.substringAfter('\t'))) })
        assertTrue("expected.jsonl is empty", expected.isNotEmpty())

        val failures = mutableListOf<String>()
        for ((name, want) in expected) {
            val file = listOf(File(root, "Logs/$name"), File(root, "Tools/replay/$name"), File(root, "vehicles/$name")).first { it.exists() }
            val id = name.removePrefix("obd-log-").substringBefore('-')
            val def = defs.getValue(id)
            val profile = DefinitionProfile(def, def.nominalOptions.lastOrNull())
            val client = ElmClient(ReplayTransport(file.readText()))
            val got = mutableListOf<Map<String, Any?>>()
            try {
                profile.setup(client)
                var snapshot = BatterySnapshot()
                for (cycle in 0 until 15) {
                    try {
                        snapshot = profile.poll(client, snapshot, cycle)
                        got += reading(cycle, snapshot, false)
                    } catch (e: ObdError) {
                        got += reading(cycle, null, true)
                    }
                }
            } catch (e: ObdError) {
                got += reading(-1, null, true)
            }
            val diff = want.zip(got).firstOrNull { (a, b) -> a != b }
            if (want.size != got.size || diff != null) {
                val (a, b) = diff ?: (want.lastOrNull() to got.lastOrNull())
                val keys = ((a?.keys ?: emptySet()) + (b?.keys ?: emptySet())).filter { a?.get(it) != b?.get(it) }
                failures += "$name cycle ${a?.get("cycle")}: " + keys.joinToString("; ") { "$it iOS=${a?.get(it)} Android=${b?.get(it)}".take(300) }
            }
        }
        assertTrue("${failures.size} of ${expected.size} logs differ from iOS:\n" + failures.joinToString("\n"), failures.isEmpty())
        println("${expected.size} logs read the same on Android as on iOS.")
    }
}
