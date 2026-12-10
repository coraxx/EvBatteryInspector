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
    private fun session(id: String, day: Int, weakMV: Double, soc: Double? = null): LogPoint {
        val summary = SessionSummary()
        for ((i, amps) in listOf(2.0, 80.0, 3.0).withIndex()) {
            val load = if (amps > 15) 0.02 else 0.0
            summary.add(BatterySnapshot(
                timestamp = day * 86_400_000L + i * 1000L,
                cellVoltages = listOf(3.70, 3.70, 3.70 - weakMV / 1000 - load, 3.70, 3.70),
                current = amps, soh = 95.0, soc = soc,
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
        val found = CellAnomalies.find(points, 5, 10.0)
        assertEquals(1, found.size)
        assertEquals(2, found[0].cell)
        assertEquals(3, found[0].count)
        assertEquals(4, found[0].readings)
        assertEquals(-11.5, found[0].offsetMV, 1e-9)
    }

    @Test
    fun ignoresTooFewOrMixedReadings() {
        assertTrue(CellAnomalies.find(listOf(session("a", 1, 20.0), session("b", 2, 20.0)), 5, 10.0).isEmpty())
        // 3 of 6 is only half.
        val mixed = (1..6).map { session("p$it", it, if (it % 2 == 0) 20.0 else 0.0) }
        assertTrue(CellAnomalies.find(mixed, 5, 10.0).isEmpty())
        // Another pack size does not count.
        assertTrue(CellAnomalies.find((1..4).map { session("q$it", it, 20.0) }, 6, 10.0).isEmpty())
    }

    @Test
    fun limitDependsOnTheCellType() {
        assertEquals(10.0, CellAnomalies.limitMV("lfp"), 0.0)
        assertEquals(20.0, CellAnomalies.limitMV("nmc"), 0.0)
        assertEquals(20.0, CellAnomalies.limitMV(null), 0.0)
        val points = listOf(session("a", 1, 14.0), session("b", 2, 15.0), session("c", 3, 16.0))
        // 15 mV stands out among LFP cells, not among NMC cells.
        assertEquals(1, CellAnomalies.find(points, 5, 10.0).size)
        assertTrue(CellAnomalies.find(points, 5, 20.0).isEmpty())
        // Twice the limit on average is strong, less is only worth watching.
        assertTrue(!CellAnomalies.find(points, 5, 10.0)[0].strong)
        val far = listOf(session("a", 1, 22.0), session("b", 2, 25.0), session("c", 3, 21.0))
        assertTrue(CellAnomalies.find(far, 5, 10.0)[0].strong)
    }

    @Test
    fun skipsNearlyFullOrEmpty() {
        assertEquals(null, session("full", 1, 15.0, soc = 97.0).cellOffsetsMV)
        assertEquals(null, session("empty", 1, 15.0, soc = 8.0).cellOffsetsMV)
        assertEquals(-15.0, session("mid", 1, 15.0, soc = 55.0).cellOffsetsMV!![2], 1e-9)
    }

    @Test
    fun givesOneCellsHistoryForTheLatestPackSize() {
        // Listed out of order on purpose; an old session without offsets is skipped.
        val points = listOf(session("c", 3, 14.0), session("a", 1, 4.0), session("b", 2, 12.0),
            LogPoint(id = "old", date = 0L, duration = 60.0, kind = PointKind.values().first()))
        assertEquals(5, CellAnomalies.cellCount(points))
        assertEquals(listOf(-4.0, -12.0, -14.0), CellAnomalies.history(points, 2, 5).map { it.second })
        assertEquals(listOf("a", "b", "c"), CellAnomalies.history(points, 2, 5).map { it.first.id })
        assertTrue(CellAnomalies.history(points, 2, 6).isEmpty())
        assertEquals(0, CellAnomalies.cellCount(emptyList()))
    }

    @Test
    fun survivesTheGarageFile() {
        val p = session("a", 1, 15.0)
        assertEquals(p.cellOffsetsMV, LogPoint.fromJson(p.toJson()).cellOffsetsMV)
    }
}
