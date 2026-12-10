package net.coraxx.evbatteryinspector.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/**
 * Reads the positions of the made-up recording Tools/replay/location/positions.jsonl and shares it
 * without them, and checks that Android gets exactly what iOS gets
 * (Tools/replay/location-expected.txt, written by Tools/replay/run.sh expect).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PositionsTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "vehicles").isDirectory }

    private val meta = RecordingMeta(id = "fixture", profileID = "ec3", profileName = "Fixture", isDemo = false, start = 0, end = 0)

    private fun samples(data: ByteArray): List<BatterySnapshot> {
        var previous = BatterySnapshot()
        return String(data, Charsets.UTF_8).split('\n').filter { it.isNotBlank() }.mapNotNull { line ->
            RecordedSample.decode(line, previous, 0, meta)?.also { previous = it }
        }
    }

    @Test
    fun positionsLikeIos() {
        val data = File(root, "Tools/replay/location/positions.jsonl").readBytes()
        val before = samples(data)
        val stripped = RecordedSample.withoutLocation(data)
        val after = samples(stripped)
        val out = StringBuilder()
        before.forEachIndexed { i, s ->
            out.append("sample $i\t")
            out.append(s.latitude?.let { "%.5f %.5f".format(Locale.ROOT, it, s.longitude ?: 0.0) } ?: "no position")
            out.append('\n')
        }
        val unchanged = before.size == after.size && before.zip(after).all { (a, b) -> a.copy(latitude = null, longitude = null) == b }
        // Every line apart from lat and lon stays as written.
        val lines = String(data, Charsets.UTF_8).trim().split('\n')
        val shared = String(stripped, Charsets.UTF_8).trim().split('\n')
        val sameKeys = lines.zip(shared).all { (a, b) ->
            val x = JSONObject(a).apply { remove("lat"); remove("lon") }
            x.toString() == JSONObject(b).toString()
        }
        out.append("shared without position\tsamples ${after.size}\tpositions ${after.count { it.latitude != null || it.longitude != null }}")
        out.append("\tother values ${if (unchanged && sameKeys) "unchanged" else "CHANGED"}\n")
        assertEquals(File(root, "Tools/replay/location-expected.txt").readText(), out.toString())
    }
}
