package net.coraxx.evbatteryinspector.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater

/**
 * Finds the charges in the real recordings and the made-up ones in Tools/replay/charge/ and checks
 * that Android finds exactly what iOS finds (Tools/replay/charge-expected.txt, written by
 * Tools/replay/run.sh expect).
 */
class ChargeAnalysisTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "vehicles").isDirectory }

    private fun inflate(packed: ByteArray): ByteArray {
        val inflater = Inflater(true)
        inflater.setInput(packed)
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(chunk)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(chunk, 0, n)
        }
        inflater.end()
        return out.toByteArray()
    }

    private fun charges(metaFile: File): List<String> {
        val meta = RecordingMeta.fromJson(JSONObject(metaFile.readText()))
            ?: return listOf("${metaFile.name}\tunreadable")
        val base = metaFile.path.removeSuffix(".meta.json")
        val plain = File("$base.jsonl")
        val packed = File("$base.jsonl.zlib")
        val data = when {
            plain.exists() -> plain.readBytes()
            packed.exists() -> inflate(packed.readBytes())
            else -> ByteArray(0)
        }
        val inputs = mutableListOf<ChargeInput>()
        var previous = BatterySnapshot()
        for (line in String(data, Charsets.UTF_8).split('\n')) {
            if (line.isBlank()) continue
            previous = RecordedSample.decode(line, previous, meta.start, meta) ?: continue
            inputs += ChargeInput(previous)
        }
        val sessions = ChargeAnalysis.sessions(inputs, meta.chargeMarks.orEmpty())
        if (sessions.isEmpty()) return listOf("${meta.id}\tnone")
        return sessions.map { "${meta.id}\t" + ChargeAnalysis.summary(it, meta.start / 1000.0) }
    }

    @Test
    fun findsTheSameChargesAsIos() {
        // Same order as the shell glob in run.sh: each folder sorted by name.
        val files = listOf(File(root, "Logs/Aufnahmen"), File(root, "Tools/replay/charge")).flatMap { dir ->
            (dir.listFiles() ?: emptyArray()).filter { it.name.endsWith(".meta.json") }.sortedBy { it.name }
        }
        val actual = files.flatMap(::charges).joinToString("\n")
        val expected = File(root, "Tools/replay/charge-expected.txt").readText().trimEnd()
        assertEquals(expected, actual)
    }
}
