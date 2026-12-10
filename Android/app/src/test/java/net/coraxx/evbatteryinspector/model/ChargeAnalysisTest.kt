package net.coraxx.evbatteryinspector.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.Inflater

/**
 * Finds the charges in the real recordings and the made-up ones in Tools/replay/charge/ and checks
 * that Android finds exactly what iOS finds (Tools/replay/charge-expected.txt, written by
 * Tools/replay/run.sh expect). Distance, acceleration and climb of the same recordings must match
 * Tools/replay/drive-expected.txt.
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

    private fun load(metaFile: File): Pair<RecordingMeta, List<BatterySnapshot>>? {
        val meta = RecordingMeta.fromJson(JSONObject(metaFile.readText())) ?: return null
        val base = metaFile.path.removeSuffix(".meta.json")
        val plain = File("$base.jsonl")
        val packed = File("$base.jsonl.zlib")
        val data = when {
            plain.exists() -> plain.readBytes()
            packed.exists() -> inflate(packed.readBytes())
            else -> ByteArray(0)
        }
        val snapshots = mutableListOf<BatterySnapshot>()
        var previous = BatterySnapshot()
        for (line in String(data, Charsets.UTF_8).split('\n')) {
            if (line.isBlank()) continue
            previous = RecordedSample.decode(line, previous, meta.start, meta) ?: continue
            snapshots += previous
        }
        return meta to snapshots
    }

    private fun charges(metaFile: File): List<String> {
        val (meta, snapshots) = load(metaFile) ?: return listOf("${metaFile.name}\tunreadable")
        val inputs = snapshots.map(::ChargeInput)
        val sessions = ChargeAnalysis.sessions(inputs, meta.chargeMarks.orEmpty())
        if (sessions.isEmpty()) return listOf("${meta.id}\tnone")
        return sessions.map { "${meta.id}\t" + ChargeAnalysis.summary(it, meta.start / 1000.0) }
    }

    private fun drive(metaFile: File): String {
        val (meta, snapshots) = load(metaFile) ?: return "${metaFile.name}\tunreadable"
        val km = drivenDistances(snapshots).lastOrNull() ?: 0.0
        val a = accelerations(snapshots).filterNotNull()
        var line = "${meta.id}\tkm ${"%.2f".format(Locale.ROOT, km)}"
        if (a.isNotEmpty()) line += "\taccel ${"%.2f".format(Locale.ROOT, a.min())}..${"%.2f".format(Locale.ROOT, a.max())}"
        climb(snapshots)?.let { (up, down) -> line += "\tclimb +${"%.1f".format(Locale.ROOT, up)} -${"%.1f".format(Locale.ROOT, down)}" }
        return line
    }

    // Same order as the shell glob in run.sh: each folder sorted by name.
    private val files = listOf(File(root, "Logs/Aufnahmen"), File(root, "Tools/replay/charge")).flatMap { dir ->
        (dir.listFiles() ?: emptyArray()).filter { it.name.endsWith(".meta.json") }.sortedBy { it.name }
    }

    @Test
    fun findsTheSameDrivesAsIos() {
        val expected = File(root, "Tools/replay/drive-expected.txt").readText().trimEnd()
        assertEquals(expected, files.joinToString("\n", transform = ::drive))
    }

    @Test
    fun findsTheSameChargesAsIos() {
        val actual = files.flatMap(::charges).joinToString("\n")
        val expected = File(root, "Tools/replay/charge-expected.txt").readText().trimEnd()
        assertEquals(expected, actual)
    }
}
