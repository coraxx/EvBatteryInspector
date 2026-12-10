package net.coraxx.evbatteryinspector.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cells that stand out over several sessions: a session keeps each cell's distance from the
 * median (at rest where there was rest), and a cell is listed once it was off in at least 3 and
 * at least 60 % of the latest 10 sessions. iOS has the same rules in Garage.swift.
 */
class CellAnomaliesTest {
    /** One session of 3 samples: cell 2 sits [weakMV] below the others, more while under load. */
    private fun session(id: String, day: Int, weakMV: Double): LogPoint {
        val summary = SessionSummary()
        for ((i, amps) in listOf(2.0, 80.0, 3.0).withIndex()) {
            val load = if (amps > 15) 0.02 else 0.0
            summary.add(BatterySnapshot(
                timestamp = day * 86_400_000L + i * 1000L,
                cellVoltages = listOf(3.70, 3.70, 3.70 - weakMV / 1000 - load, 3.70, 3.70),
                current = amps, soh = 95.0,
            ))
        }
        return summary.point(id)!!
    }

    @Test
    fun keepsOffsetsAtRest() {
        val p = session("a", 1, 15.0)
        // The sample under load is left out, so the weak cell is exactly 15 mV down.
        assertEquals(listOf(0.0, 0.0, -15.0, 0.0, 0.0), p.cellOffsetsMV)
    }

    @Test
    fun listsACellThatIsLowAgainAndAgain() {
        val points = listOf(session("a", 1, 4.0), session("b", 2, 12.0), session("c", 3, 14.0), session("d", 4, 16.0))
        val found = CellAnomalies.find(points, 5)
        assertEquals(1, found.size)
        assertEquals(2, found[0].cell)
        assertEquals(3, found[0].count)
        assertEquals(4, found[0].readings)
        assertEquals(-11.5, found[0].offsetMV, 1e-9)
    }

    @Test
    fun ignoresTooFewOrMixedReadings() {
        assertTrue(CellAnomalies.find(listOf(session("a", 1, 20.0), session("b", 2, 20.0)), 5).isEmpty())
        // 3 of 6 is only half.
        val mixed = (1..6).map { session("p$it", it, if (it % 2 == 0) 20.0 else 0.0) }
        assertTrue(CellAnomalies.find(mixed, 5).isEmpty())
        // Another pack size does not count.
        assertTrue(CellAnomalies.find((1..4).map { session("q$it", it, 20.0) }, 6).isEmpty())
    }

    @Test
    fun survivesTheGarageFile() {
        val p = session("a", 1, 15.0)
        assertEquals(p.cellOffsetsMV, LogPoint.fromJson(p.toJson()).cellOffsetsMV)
    }
}
