package net.coraxx.evbatteryinspector.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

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
}
