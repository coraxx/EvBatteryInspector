package net.coraxx.evbatteryinspector.car

import android.graphics.Bitmap
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Battery5Bar
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.ElectricCar
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Height
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.app.Phase
import net.coraxx.evbatteryinspector.app.TripPlanner
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.ChargeSession
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.ui.HeatmapMode
import net.coraxx.evbatteryinspector.ui.HeatmapScale
import net.coraxx.evbatteryinspector.ui.durationText
import net.coraxx.evbatteryinspector.vehicles.LabelCatalog
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What the car screen shows, as plain blocks: the Android Auto counterpart of `CarScreens` in
 * `CarDashboard.swift`. Kept apart from the template objects so both apps describe the same
 * screens; [CarDashboardScreen] turns the blocks into Android Auto lists.
 */
class CarScreens(private val model: AppModel, private val debug: Boolean) {

    // Battery

    fun batteryBlocks(): List<Block> {
        val s = model.snapshot ?: return statusBlocks()
        val soc = s.socDisplay ?: s.soc
        val power = s.powerKW
        val charging = (power ?: 0.0) < -0.05

        val cards = mutableListOf(
            CardSpec("soc", L.valueSoc,
                if (s.socDisplay != null && s.soc != null) L.cpBms(fmt(s.soc, 1, "%"))
                else if (s.socDisplayIsEstimate) L.commonEstimated else L.cpDisplay) { a, size ->
                a.socCard(size, soc, charging)
            },
            CardSpec("power", L.valuePower, powerLabel(power)) { a, size -> a.powerCard(size, power) },
            CardSpec("temp", L.valueTemperature,
                if (s.temperatures.isEmpty()) L.cpPack else L.cpSensors(s.temperatures.size)) { a, size ->
                a.temperatureCard(size, s.tempMin, s.tempMax)
            },
        )
        s.soh?.let { soh ->
            cards += CardSpec("soh", L.valueHealth, if (s.sohIsEstimate) L.commonEstimated else "SOH ${fmt(soh, 1, "%")}") { a, size ->
                a.healthCard(size, soh)
            }
        }

        val rows = mutableListOf<RowSpec>()
        model.notice?.let { rows += RowSpec("notice", Icons.Filled.Warning, CarPalette.yellow, it, L.statusStale) }
        tripRow()?.let { rows += it }
        s.packVoltage?.let { rows += RowSpec("volt", Icons.Filled.Bolt, CarPalette.blue, fmt(it, 1, "V"), L.valuePackVoltage) }
        s.current?.let {
            rows += RowSpec("amp", Icons.Filled.SwapHoriz, CarPalette.teal, fmt(abs(it), 1, "A"),
                if (it < -0.05) L.valueChargeCurrent else L.valueDischargeCurrent)
        }
        val energy = s.energyRemainingKWh
        val capacity = s.capacityKWh
        if (energy != null) {
            rows += RowSpec("energy", Icons.Filled.Battery5Bar, CarPalette.green, fmt(energy, 1, "kWh"),
                capacity?.let { L.cpEnergyOf(fmt(it, 1, "kWh")) } ?: L.valueEnergyRemaining)
        } else if (capacity != null) {
            rows += RowSpec("energy", Icons.Filled.BatteryFull, CarPalette.green, fmt(capacity, 1, "kWh"), L.valueCapacityBms)
        }
        s.aux12V?.let { rows += RowSpec("aux", Icons.Filled.Power, CarPalette.yellow, fmt(it, 2, "V"), L.cpAux) }
        s.odometerKm?.let {
            rows += RowSpec("odo", Icons.Filled.Speed, CarPalette.gray,
                "${NumberFormat.getIntegerInstance().format(it.toLong())} km", L.valueOdometer)
        }

        val blocks = mutableListOf<Block>(Block.Cards(null, cards))
        if (rows.isNotEmpty()) blocks += Block.Rows(L.cpPack, rows)
        return blocks
    }

    /** "≈ 18 %, arrival at …, 62 km to go" while a destination is set (arrival forecast). */
    private fun tripRow(): RowSpec? {
        val trip = model.trip
        val r = trip.result
        val name = trip.destination
        if (trip.state != TripPlanner.State.Ready || r == null || name == null) return null
        val short = r.soc < 0
        return RowSpec("trip", Icons.Filled.Flag, if (short) CarPalette.red else CarPalette.green,
            if (short) "< 0 %" else "≈ " + fmt(r.soc, 0, "%"), L.cpTrip(name, fmt(trip.remainingKm, 0, "km")))
    }

    private fun powerLabel(kW: Double?): String = when {
        kW == null -> "–"
        abs(kW) < 0.05 -> L.flowIdle
        kW < 0 -> L.flowCharging
        else -> L.flowDischarging
    }

    // Charging

    /**
     * The charge of this session: its curve, power and state of charge, then the key numbers.
     * Empty while connected without a charge (the tab then says "Not charging").
     */
    fun chargeBlocks(): List<Block> {
        if (model.snapshot == null) return statusBlocks()
        val c = model.charge ?: return emptyList()
        val (curve, temps) = chargeCurve(c)
        val cards = listOf(
            CardSpec("chargeCurve", L.chargeCurve, "${L.chargePeak} ${fmt(c.maxKW, 0, "kW")}") { a, size ->
                a.chargeCurveCard(size, curve, temps)
            },
            CardSpec("power", if (c.waiting) L.chargeWaiting else if (c.ongoing) L.chargeNow else L.chargeFinished, fmt(if (c.ongoing) c.nowKW else null, 1, "kW")) { a, size ->
                a.powerCard(size, if (c.ongoing) c.points.lastOrNull()?.powerKW else 0.0)
            },
            CardSpec("soc", L.valueSoc, "${fmt(c.socStart, 0)} → ${fmt(c.socEnd, 0, "%")}") { a, size ->
                a.socCard(size, c.socEnd, c.ongoing)
            },
        )
        val rows = mutableListOf(
            RowSpec("energy", Icons.Filled.Bolt, CarPalette.charge, fmt(c.energyKWh, 2, "kWh"), L.chargeEnergy),
            RowSpec("duration", Icons.Filled.Schedule, CarPalette.blue, durationText(c.duration), L.chargeDuration),
            RowSpec("average", Icons.Filled.Speed, CarPalette.teal, fmt(c.averageKW, 1, "kW"), L.chargeAverage),
        )
        if (c.ongoing) {
            for (target in listOf(80, 100)) {
                c.minutesTo(target.toDouble(), model.nominalKWh)?.let { m ->
                    rows += RowSpec("to$target", Icons.Filled.Flag, CarPalette.green, "≈ " + minutesText(m), L.chargeTo("$target %"))
                }
            }
        }
        rows += RowSpec("ctemp", Icons.Filled.Thermostat, CarPalette.drain,
            "${fmt(c.tempStart, 0)} → ${fmt(c.tempEnd, 0, "°C")}", L.valueTemperature)
        return listOf(Block.Cards(null, cards), Block.Rows(L.cpCharge, rows))
    }

    /** Power and the warmest sensor over the state of charge. */
    private fun chargeCurve(c: ChargeSession): Pair<List<Pair<Double, Double>>, List<Pair<Double, Double>>> {
        val curve = c.points.mapNotNull { p ->
            val soc = p.soc ?: return@mapNotNull null
            val kW = p.powerKW ?: return@mapNotNull null
            soc to maxOf(0.0, -kW)
        }
        val temps = c.points.mapNotNull { p ->
            val soc = p.soc ?: return@mapNotNull null
            val t = p.tempMax ?: return@mapNotNull null
            soc to t
        }
        return curve to temps
    }

    /** The charging curve as large as the car allows, with the numbers that explain it. */
    private fun chargeCurveDetail(): DetailPage? {
        val c = model.charge ?: return null
        val (curve, temps) = chargeCurve(c)
        val card = CardSpec("chargeCurveLarge", L.chargeCurve, "${fmt(c.socStart, 0)} → ${fmt(c.socEnd, 0, "%")}",
            opensDetail = false, large = true) { a, size -> a.chargeCurveCard(size, curve, temps) }
        val rows = mutableListOf(
            RowSpec("peak", Icons.Filled.Bolt, CarPalette.charge, fmt(c.maxKW, 1, "kW"), L.chargePeak),
            RowSpec("average", Icons.Filled.Speed, CarPalette.teal, fmt(c.averageKW, 1, "kW"), L.chargeAverage),
            RowSpec("ctemp", Icons.Filled.Thermostat, CarPalette.drain,
                "${fmt(c.tempStart, 0)} → ${fmt(c.tempEnd, 0, "°C")}", L.valueTemperature),
        )
        c.tempPeak?.let { rows += RowSpec("tpeak", Icons.Filled.LocalFireDepartment, CarPalette.red, fmt(it, 0, "°C"), L.cpWarmest) }
        return DetailPage(L.chargeCurve, listOf(Block.Cards(null, listOf(card)), Block.Rows(null, rows)))
    }

    private fun minutesText(minutes: Double): String {
        val m = Math.round(minutes).toInt()
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    // Cells

    fun cellBlocks(): List<Block> {
        val s = model.snapshot ?: return emptyList()
        if (s.cellVoltages.isEmpty() && s.temperatures.isEmpty()) return emptyList()
        val cards = mutableListOf<CardSpec>()
        if (s.cellVoltages.isNotEmpty()) {
            cards += CardSpec("map", L.heatmapCells(s.cellVoltages.size), L.heatmapMedian(fmt(s.cellMedian, 3, "V"))) { a, size ->
                a.cellMapCard(size, s.cellVoltages, HeatmapMode.Voltage)
            }
            cards += CardSpec("spread", L.valueCellDelta, balanceText(s.cellDeltaMV)) { a, size ->
                a.spreadCard(size, s.cellVoltages, s.cellDeltaMV)
            }
        }
        if (s.temperatures.isNotEmpty()) {
            cards += CardSpec("temps", L.cpSensors(s.temperatures.size), "${fmt(s.tempMin, 0)} – ${fmt(s.tempMax, 0)} °C") { a, size ->
                a.cellMapCard(size, s.temperatures, HeatmapMode.Temperature)
            }
        }

        val rows = mutableListOf<RowSpec>()
        val cells = s.cellVoltages
        if (cells.isNotEmpty()) {
            val lo = cells.indices.minBy { cells[it] }
            val hi = cells.indices.maxBy { cells[it] }
            rows += RowSpec("lo", Icons.Filled.ArrowDownward, CarPalette.blue, fmt(cells[lo], 3, "V"), L.cpLowestCell(lo + 1))
            rows += RowSpec("hi", Icons.Filled.ArrowUpward, CarPalette.drain, fmt(cells[hi], 3, "V"), L.cpHighestCell(hi + 1))
            rows += RowSpec("avg", Icons.Filled.DragHandle, CarPalette.gray, fmt(s.cellMedian, 3, "V"), L.detailsMedian)
        }
        val temps = s.temperatures
        if (temps.isNotEmpty()) {
            val cold = temps.indices.minBy { temps[it] }
            val warm = temps.indices.maxBy { temps[it] }
            rows += RowSpec("cold", Icons.Filled.AcUnit, CarPalette.teal, fmt(temps[cold], 0, "°C"), L.cpColdestSensor(cold + 1))
            rows += RowSpec("warm", Icons.Filled.LocalFireDepartment, CarPalette.red, fmt(temps[warm], 0, "°C"), L.cpWarmestSensor(warm + 1))
        }

        val blocks = mutableListOf<Block>(Block.Cards(null, cards))
        if (rows.isNotEmpty()) blocks += Block.Rows(L.cpExtremes, rows)
        return blocks
    }

    private fun balanceText(delta: Double?): String = when {
        delta == null -> "–"
        delta < 30 -> L.cpBalanceGood
        delta < 80 -> L.cpBalanceRaised
        else -> L.cpBalanceHigh
    }

    // Connection

    fun connectionBlocks(): List<Block> = statusBlocks()

    /** Status card and the actions that fit the current state, like on CarPlay. */
    private fun statusBlocks(): List<Block> {
        val info = model.profileInfo
        val status = when (val phase = model.phase) {
            Phase.Idle -> statusCard(L.statusIdle, info.name, Icons.Filled.ElectricCar, CarPalette.gray)
            is Phase.Connecting -> statusCard(L.statusConnecting, phase.step, Icons.Filled.Sensors, CarPalette.yellow, busy = true)
            Phase.Live -> {
                val notice = model.notice
                when {
                    notice != null -> statusCard(notice, info.name, Icons.Filled.Warning, CarPalette.yellow)
                    model.isDemo -> statusCard(L.statusDemo, info.name, Icons.Filled.PlayCircle, CarPalette.yellow)
                    else -> statusCard(L.statusLive, info.name, Icons.Filled.CheckCircle, CarPalette.green)
                }
            }
            is Phase.Failed -> statusCard(L.statusFailed, phase.why, Icons.Filled.Report, CarPalette.red)
        }

        val active = model.phase == Phase.Live || model.phase is Phase.Connecting
        val rows = mutableListOf<RowSpec>()
        if (active) {
            rows += RowSpec("stop", Icons.Filled.Stop, CarPalette.red,
                if (model.isDemo) L.cpStopDemo else L.connectionDisconnect, L.cpStopReading) { model.stop() }
        } else {
            val adapter = when (model.adapterKind) {
                "wifi" -> L.cpWifiAdapter
                "ble" -> L.cpBleAdapter
                else -> L.cpBtAdapter
            }
            rows += RowSpec("connect", if (model.adapterKind == "wifi") Icons.Filled.Wifi else Icons.Filled.Bluetooth,
                CarPalette.green, L.overviewConnect, adapter) { model.start(demo = false) }
            // Only for trying the car screen in the Desktop Head Unit; release builds show no demo in the car.
            if (debug) {
                rows += RowSpec("demo", Icons.Filled.PlayArrow, CarPalette.purple, L.overviewDemo, L.cpDemoHint) { model.start(demo = true) }
            }
        }
        // Read only: settings stay off the car screen, the profile is chosen on the phone.
        rows += RowSpec("profile", Icons.Filled.DirectionsCar, CarPalette.blue, info.name, L.cpProfileHintAndroid)
        return listOf(Block.Cards(null, listOf(status)), Block.Rows(L.cpActions, rows))
    }

    private fun statusCard(title: String, subtitle: String, icon: ImageVector, tint: Color, busy: Boolean = false) =
        CardSpec("status", title, subtitle, opensDetail = false) { a, size -> a.statusCard(size, icon, tint, busy) }

    // Detail pages

    class DetailPage(val title: String, val blocks: List<Block>)

    /** The page behind a card, or null when a card has nothing more to show. */
    fun detail(cardID: String): DetailPage? {
        val s = model.snapshot ?: return if (cardID == "status") null else DetailPage(L.detailsTitle, emptyList())
        return when (cardID) {
            "chargeCurve" -> chargeCurveDetail()
            "soc" -> socDetail(s)
            "power" -> powerDetail(s)
            "temp", "temps" -> temperatureDetail(s)
            "soh" -> healthDetail(s)
            "map" -> cellDetail(s)
            "spread" -> spreadDetail(s)
            else -> null
        }
    }

    private fun socDetail(s: BatterySnapshot): DetailPage {
        val rows = mutableListOf<RowSpec>()
        s.socDisplay?.let {
            rows += RowSpec("disp", Icons.Filled.Speed, CarPalette.green, fmt(it, 1, "%"),
                if (s.socDisplayIsEstimate) L.cpShownInCarEstimate else L.cpShownInCar)
        }
        s.soc?.let { rows += RowSpec("bms", Icons.Filled.Memory, CarPalette.teal, fmt(it, 1, "%"), L.cpSocBms) }
        s.energyRemainingKWh?.let { rows += RowSpec("energy", Icons.Filled.Battery5Bar, CarPalette.green, fmt(it, 1, "kWh"), L.valueEnergyRemaining) }
        s.capacityKWh?.let { rows += RowSpec("cap", Icons.Filled.BatteryFull, CarPalette.blue, fmt(it, 1, "kWh"), L.valueCapacityBms) }
        rows += metrics("battery", listOf("cellSocMin", "cellSocMax"))
        return DetailPage(L.valueSoc, listOf(Block.Rows(null, rows)))
    }

    private fun powerDetail(s: BatterySnapshot): DetailPage {
        val rows = mutableListOf<RowSpec>()
        s.powerKW?.let { p ->
            val charging = p < -0.05
            rows += RowSpec("kw", if (charging) Icons.Filled.Bolt else Icons.Filled.DirectionsCar,
                if (charging) CarPalette.charge else CarPalette.drain, fmt(abs(p), 1, "kW"), powerLabel(p))
        }
        s.current?.let {
            rows += RowSpec("amp", Icons.Filled.SwapHoriz, CarPalette.teal, fmt(abs(it), 1, "A"),
                if (it < -0.05) L.valueChargeCurrent else L.valueDischargeCurrent)
        }
        s.packVoltage?.let { rows += RowSpec("volt", Icons.Filled.ElectricBolt, CarPalette.blue, fmt(it, 1, "V"), L.valuePackVoltage) }
        val blocks = mutableListOf<Block>(Block.Rows(null, rows))
        val limits = metrics("limits")
        if (limits.isNotEmpty()) blocks += Block.Rows(L.cpLimits, limits)
        return DetailPage(L.valuePower, blocks)
    }

    private fun temperatureDetail(s: BatterySnapshot): DetailPage {
        val summary = mutableListOf<RowSpec>()
        val hi = s.tempMax
        val lo = s.tempMin
        hi?.let { summary += RowSpec("warm", Icons.Filled.LocalFireDepartment, CarPalette.red, fmt(it, 1, "°C"), L.cpWarmest) }
        lo?.let { summary += RowSpec("cold", Icons.Filled.AcUnit, CarPalette.teal, fmt(it, 1, "°C"), L.cpColdest) }
        if (hi != null && lo != null) {
            summary += RowSpec("span", Icons.Filled.Height, CarPalette.gray, fmt(hi - lo, 1, "K"), L.cpTempSpread)
        }
        val blocks = mutableListOf<Block>(Block.Rows(null, summary))
        for (group in listOf("driveTemps", "cooling")) {
            val rows = metrics(group)
            if (rows.isNotEmpty()) blocks += Block.Rows(if (group == "cooling") LabelCatalog.shared.group("cooling") else L.cpDrive, rows)
        }
        val sensors = s.temperatures.mapIndexed { i, t ->
            swatch("t$i", CarPalette.temperature(t), fmt(t, 1, "°C"), L.heatmapSensor(i + 1))
        }
        if (sensors.isNotEmpty()) blocks += Block.Rows(L.cpAllSensors, sensors)
        return DetailPage(L.cpTemperatures, blocks)
    }

    private fun healthDetail(s: BatterySnapshot): DetailPage {
        val rows = mutableListOf<RowSpec>()
        s.soh?.let {
            rows += RowSpec("soh", Icons.Filled.Favorite, CarPalette.pink, fmt(it, 1, "%"),
                if (s.sohIsEstimate) L.cpSohEstimate else L.cpSohBms)
        }
        s.capacityKWh?.let { rows += RowSpec("cap", Icons.Filled.BatteryFull, CarPalette.blue, fmt(it, 1, "kWh"), L.valueCapacityBms) }
        val lo = s.cellHealth.minOrNull()
        val hi = s.cellHealth.maxOrNull()
        if (lo != null && hi != null) {
            rows += RowSpec("cells", Icons.Filled.GridView, CarPalette.green, "${fmt(lo, 1)} – ${fmt(hi, 1, "%")}", L.heatmapHealth)
        }
        rows += metrics("battery", listOf("sohResistance", "fullCycles"))
        rows += metrics("history")
        return DetailPage(L.valueHealth, listOf(Block.Rows(null, rows)))
    }

    /** The cells furthest below and above the median, in the colours of the cell map. */
    private fun cellDetail(s: BatterySnapshot): DetailPage {
        val cells = s.cellVoltages
        val median = s.cellMedian ?: return DetailPage(L.detailsCells, emptyList())
        val scale = HeatmapScale(cells, HeatmapMode.Voltage)
        val order = cells.indices.sortedBy { cells[it] }
        fun cellRow(i: Int): RowSpec {
            val off = (cells[i] - median) * 1000
            val sign = if (off >= 0.5) "+" else if (off <= -0.5) "−" else "±"
            return swatch("c$i", scale.color(cells[i]), fmt(cells[i], 3, "V"), L.cpCellOffset(i + 1, sign + fmt(abs(off), 0, "mV")))
        }
        val summary = listOf(
            RowSpec("avg", Icons.Filled.DragHandle, CarPalette.gray, fmt(median, 3, "V"), L.cpMedianAll(cells.size)),
            RowSpec("delta", Icons.Filled.Height, CarPalette.green, fmt(s.cellDeltaMV, 0, "mV"), L.cpDeltaExplain),
        )
        val n = min(4, cells.size / 2)
        return DetailPage(L.detailsCells, listOf(
            Block.Rows(null, summary),
            Block.Rows(L.cpLowest, order.take(n).map(::cellRow)),
            Block.Rows(L.cpHighest, order.takeLast(n).reversed().map(::cellRow)),
        ))
    }

    private fun spreadDetail(s: BatterySnapshot): DetailPage {
        val cells = s.cellVoltages
        val mean = s.cellAverage
        val median = s.cellMedian
        val lo = s.cellMin
        val hi = s.cellMax
        if (mean == null || median == null || lo == null || hi == null) return DetailPage(L.valueCellDelta, emptyList())
        val sd = sqrt(cells.sumOf { (it - mean) * (it - mean) } / cells.size) * 1000
        val near = cells.count { abs(it - median) <= 0.005 }
        val far = cells.count { abs(it - median) > 0.010 }
        val rows = listOf(
            RowSpec("delta", Icons.Filled.Height, CarPalette.green, fmt(s.cellDeltaMV, 0, "mV"), L.cpDeltaFull),
            RowSpec("sd", Icons.Filled.MonitorHeart, CarPalette.teal, fmt(sd, 1, "mV"), L.cpSd),
            RowSpec("near", Icons.Filled.CheckCircle, CarPalette.green, L.commonNOfM(near, cells.size), L.cpNear),
            RowSpec("far", Icons.Filled.Error, if (far > 0) CarPalette.drain else CarPalette.gray, "$far", L.cpFar),
        )
        val help = listOf(
            RowSpec("read", Icons.Filled.BarChart, CarPalette.purple, L.cpHistogram, L.cpHistogramHint),
            RowSpec("axis", Icons.Filled.SwapHoriz, CarPalette.gray, L.cpRange(fmt(lo, 3), fmt(hi, 3, "V")), L.cpRangeHint),
        )
        return DetailPage(L.valueCellDelta, listOf(Block.Rows(null, rows), Block.Rows(L.cpHowToRead, help)))
    }

    // Row helpers

    /** A plain colour square as the icon, for single cells and sensors. */
    private fun swatch(id: String, color: Color, text: String, detail: String) = RowSpec(id, null, color, text, detail)

    /** Extra values a profile reports under one group key of vehicles/labels.json, optionally only some keys. */
    private fun metrics(group: String, keys: List<String>? = null): List<RowSpec> {
        val s = model.snapshot ?: return emptyList()
        val (icon, tint) = when (group) {
            "limits" -> Icons.Filled.Speed to CarPalette.drain
            "driveTemps" -> Icons.Filled.Thermostat to CarPalette.teal
            "cooling" -> Icons.Filled.AcUnit to CarPalette.blue
            "history" -> Icons.Filled.History to CarPalette.purple
            else -> Icons.Filled.Info to CarPalette.gray
        }
        return s.extras
            .filter { m -> m.groupKey == group && (keys == null || keys.any { k -> m.key?.contains(k) == true }) }
            .map { RowSpec("x:" + it.id, icon, tint, it.value, it.label) }
    }
}

// Screen description

class CardSpec(
    val id: String,
    val title: String,
    val subtitle: String?,
    /** Status cards only show; the value cards open a detail page. */
    val opensDetail: Boolean = true,
    /** Drawn as large as the car allows: a page with this card shows it beside its rows. */
    val large: Boolean = false,
    val draw: (CarArt, Int) -> Bitmap,
)

/**
 * One list row. [text] is the value and [detail] what it is, as on CarPlay. Android Auto shows
 * [detail] as the row title for value rows, so a refresh with new values keeps every title.
 */
class RowSpec(
    val id: String,
    /** Null draws a plain colour square (cells, sensors). */
    val icon: ImageVector?,
    val tint: Color,
    val text: String,
    val detail: String?,
    val action: (() -> Unit)? = null,
)

sealed class Block {
    class Cards(val header: String?, val cards: List<CardSpec>) : Block()
    class Rows(val header: String?, val rows: List<RowSpec>) : Block()
}

/** The car screen's colours, the same as on CarPlay. */
object CarPalette {
    val green = Color(0.30f, 0.88f, 0.66f)
    val charge = Color(0.28f, 0.85f, 0.55f)
    val drain = Color(1.0f, 0.62f, 0.22f)
    val blue = Color(0.25f, 0.55f, 1.0f)
    val teal = Color(0.16f, 0.70f, 0.80f)
    val purple = Color(0.58f, 0.42f, 0.98f)
    val pink = Color(1.0f, 0.36f, 0.52f)
    val yellow = Color(1.0f, 0.80f, 0.20f)
    val red = Color(0.96f, 0.33f, 0.30f)
    val gray = Color(0.52f, 0.55f, 0.60f)

    /** Red when nearly empty, then amber, then green. */
    fun soc(value: Double): Color = if (value < 15) red else if (value < 30) drain else green

    /** The app's fixed temperature palette, so the car and the phone agree. */
    fun temperature(value: Double): Color = HeatmapScale.temperatureColor(value)
}
