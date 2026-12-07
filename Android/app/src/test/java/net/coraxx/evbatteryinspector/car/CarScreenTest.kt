package net.coraxx.evbatteryinspector.car

import android.app.Application
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.TabTemplate
import androidx.car.app.testing.TestCarContext
import androidx.test.core.app.ApplicationProvider
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.app.Phase
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.ChargeInput
import net.coraxx.evbatteryinspector.model.ChargeSession
import net.coraxx.evbatteryinspector.model.Metric
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Builds every Android Auto screen in every connection state. The Car App Library checks its
 * template rules when a template is built (allowed rows, images, tabs), so a screen that Android
 * Auto would refuse fails here instead of on the car screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarScreenTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val car = TestCarContext.createCarContext(app)
    private val model = AppModel.also { it.init(app) }

    private fun fullSnapshot() = BatterySnapshot(
        cellVoltages = List(96) { 3.70 + (it % 7) * 0.004 },
        cellHealth = List(96) { 95.0 + it % 3 },
        temperatures = List(8) { 18.0 + it },
        soc = 63.4, socDisplay = 65.0, soh = 94.0,
        packVoltage = 356.2, current = -120.0,
        energyRemainingKWh = 31.0, capacityKWh = 48.0,
        aux12V = 12.6, odometerKm = 23456.0,
        extras = listOf(
            Metric("Limits", "Max. charge power", "100 kW", "limits", "maxChargePower"),
            Metric("Cooling", "Coolant", "20 °C", "cooling", "coolantTemp"),
            Metric("Battery", "Full cycles", "120", "battery", "fullCycles"),
            Metric("History", "Charged", "4.2 MWh", "history", "chargedEnergy"),
        ),
    )

    private val states: List<Pair<String, () -> Unit>> = listOf(
        "idle" to { set(Phase.Idle, null) },
        "connecting" to { set(Phase.Connecting("Opening"), null) },
        "failed" to { set(Phase.Failed("No adapter"), null) },
        "live" to { set(Phase.Live, fullSnapshot()) },
        "charging" to { set(Phase.Live, fullSnapshot(), charge = charging(ongoing = true)) },
        "charge finished" to { set(Phase.Live, fullSnapshot(), charge = charging(ongoing = false)) },
        "demo with notice" to { set(Phase.Live, fullSnapshot(), demo = true, notice = "No answer") },
        "live without cells" to { set(Phase.Live, BatterySnapshot(soc = 50.0)) },
        "live, one cell" to { set(Phase.Live, BatterySnapshot(cellVoltages = listOf(3.7), temperatures = listOf(20.0))) },
    )

    /** Ten minutes of 50 kW from 30 % with readings every 10 s. */
    private fun charging(ongoing: Boolean): ChargeSession {
        val points = (0..60).map { i ->
            ChargeInput(time = 1_700_000_000.0 + i * 10, powerKW = -50.0, speedKmh = 0.0, odometerKm = 1000.0,
                soc = 30.0 + i * 0.3, voltage = 380.0, current = -131.0, tempMin = 20.0, tempMax = 22.0 + i * 0.1,
                cellMin = 3.7, cellMax = 3.71, capacityKWh = 50.0)
        }
        return ChargeSession(points, ongoing)
    }

    private fun set(phase: Phase, snapshot: BatterySnapshot?, demo: Boolean = false, notice: String? = null,
                    charge: ChargeSession? = null) {
        model.charge = charge
        model.phase = phase
        model.snapshot = snapshot
        model.isDemo = demo
        model.notice = notice
    }

    @Test
    fun everyTabBuildsInEveryState() {
        for ((name, apply) in states) {
            apply()
            val screen = CarDashboardScreen(car, CarShared(car))
            for (tab in listOf(CarDashboardScreen.TAB_CHARGE, CarDashboardScreen.TAB_BATTERY, CarDashboardScreen.TAB_CELLS, CarDashboardScreen.TAB_CONNECTION)) {
                screen.activeTab = tab
                val template = screen.onGetTemplate() as TabTemplate
                assertEquals("$name/$tab: four tabs", 4, template.tabs.size)
                val list = template.tabContents.template as ListTemplate
                val rows = rows(list)
                assertTrue("$name/$tab: something to show", rows.isNotEmpty() || list.singleList?.noItemsMessage != null)
            }
        }
    }

    @Test
    fun everyDetailPageBuilds() {
        for ((name, apply) in states) {
            apply()
            for (card in listOf("soc", "power", "temp", "temps", "soh", "map", "spread", "status")) {
                val template = CarDetailScreen(car, CarShared(car), card).onGetTemplate() as ListTemplate
                assertTrue("$name/$card has a title", template.header?.title != null)
            }
        }
    }

    @Test
    fun valueRowsKeepTheirTitlesWhenValuesChange() {
        set(Phase.Live, fullSnapshot())
        val screen = CarDashboardScreen(car, CarShared(car))
        screen.activeTab = CarDashboardScreen.TAB_BATTERY
        val before = rows(screen.onGetTemplate().let { (it as TabTemplate).tabContents.template as ListTemplate }).map { it.title.toString() }
        set(Phase.Live, fullSnapshot().copy(soc = 70.0, packVoltage = 360.0, current = -80.0))
        val after = rows(screen.onGetTemplate().let { (it as TabTemplate).tabContents.template as ListTemplate }).map { it.title.toString() }
        assertEquals("a refresh, not a new step for Android Auto", before, after)
    }

    @Test
    fun artworkDrawsInBothStyles() {
        for (dark in listOf(false, true)) {
            val a = CarArt(dark)
            val s = fullSnapshot()
            listOf(
                a.socCard(256, s.soc, true), a.powerCard(256, -42.0), a.powerCard(256, null),
                a.temperatureCard(256, s.tempMin, s.tempMax), a.healthCard(256, s.soh),
                a.cellMapCard(256, s.cellVoltages, net.coraxx.evbatteryinspector.ui.HeatmapMode.Voltage),
                a.spreadCard(256, s.cellVoltages, s.cellDeltaMV), a.spreadCard(256, emptyList(), null),
                a.icon(null, CarPalette.red, 96), a.chargeCurveCard(256, listOf(20.0 to 50.0, 60.0 to 55.0, 80.0 to 25.0)),
                a.chargeCurveCard(256, emptyList()),
            ).forEach { assertTrue(it.width > 0 && it.width == it.height) }
        }
    }

    @Test
    fun chargeRowsKeepTheirTitlesWhileCharging() {
        val screen = CarDashboardScreen(car, CarShared(car))
        set(Phase.Live, fullSnapshot(), charge = charging(ongoing = true))
        val before = rows((screen.onGetTemplate() as TabTemplate).tabContents.template as ListTemplate).map { it.title.toString() }
        val longer = charging(ongoing = true).let { ChargeSession(it.points + it.points.last().copy(time = it.points.last().time + 10, soc = 48.5), true) }
        set(Phase.Live, fullSnapshot(), charge = longer)
        val after = rows((screen.onGetTemplate() as TabTemplate).tabContents.template as ListTemplate).map { it.title.toString() }
        assertTrue("charge tab shows rows", before.isNotEmpty())
        assertEquals("a refresh, not a new step for Android Auto", before, after)
    }

    private fun rows(list: ListTemplate): List<Row> {
        val items = list.singleList?.items ?: list.sectionedLists.flatMap { it.itemList.items }
        return items.map { it as Row }
    }
}
