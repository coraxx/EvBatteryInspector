package net.coraxx.evbatteryinspector.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Checks that Android writes exactly the report text iOS writes for the same data
 * (Tools/replay/report-expected.md, written by Tools/replay/run.sh), and that the full VIN never
 * gets into it.
 */
class ReportTextTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "vehicles").isDirectory }

    @Test
    fun sameTextAsIOS() {
        val data = ReportData.fromJson(File(root, "Tools/replay/report-fixture.json").readText())
        val text = ReportText.markdown(data)
        assertEquals(File(root, "Tools/replay/report-expected.md").readText(), text)
        assertFalse("full VIN in the report", text.contains(data.vin!!, ignoreCase = true))
        assertFalse("full VIN in the title", ReportText.title(data).contains(data.vin!!, ignoreCase = true))
    }

    /** "Other car": no vehicle file, so the report says so and does not name one. */
    @Test
    fun otherCarSameTextAsIOS() {
        val data = ReportData.fromJson(File(root, "Tools/replay/report-fixture-other.json").readText())
        assertEquals(File(root, "Tools/replay/report-expected-other.md").readText(), ReportText.markdown(data))
        assertEquals("Car report: unknown car", ReportText.title(data))
    }

    /** With very many raw lines the report is shortened exactly like on iOS and fits a GitHub issue. */
    @Test
    fun longReportShortenedLikeIOS() {
        val data = ReportData.fromJson(File(root, "Tools/replay/report-fixture.json").readText())
        val long = data.copy(raw = List(3000) { data.raw }.flatten())
        val text = ReportText.markdown(long)
        assertTrue(text.length < 60_000)
        assertTrue(text.contains("more lines left out"))
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(File(root, "Tools/replay/report-expected-long.sha256").readText().trim(), hash)
    }
}
