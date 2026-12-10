package net.coraxx.evbatteryinspector.ui

import net.coraxx.evbatteryinspector.i18n.L
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import net.coraxx.evbatteryinspector.model.CellAnomaly
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.model.median
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class HeatmapMode {
    Voltage, Temperature, Health;

    val title: String get() = when (this) {
        Voltage -> L.heatmapVoltage
        Temperature -> L.heatmapTemperature
        Health -> L.heatmapHealth
    }
}

/** The grid of all cells (or temperature sensors), coloured by how far each one is from the rest. */
@Composable
fun HeatmapCard(
    snapshot: BatterySnapshot,
    pins: HeatmapPins? = null,
    /** Cells that stood out in several earlier readings of this car ([CellAnomalies]). */
    anomalies: List<CellAnomaly> = emptyList(),
) {
    var mode by remember { mutableStateOf(HeatmapMode.Voltage) }
    var selected by remember { mutableStateOf<Int?>(null) }

    val modes = buildList {
        if (snapshot.cellVoltages.isNotEmpty()) add(HeatmapMode.Voltage)
        if (snapshot.temperatures.isNotEmpty()) add(HeatmapMode.Temperature)
        if (snapshot.cellHealth.isNotEmpty()) add(HeatmapMode.Health)
    }
    val active = if (mode in modes) mode else modes.firstOrNull() ?: HeatmapMode.Voltage
    val values = when (active) {
        HeatmapMode.Voltage -> snapshot.cellVoltages
        HeatmapMode.Temperature -> snapshot.temperatures
        HeatmapMode.Health -> snapshot.cellHealth
    }

    // Only for the cells shown now; a recording of another pack size has none.
    val shownAnomalies = if (active == HeatmapMode.Voltage) anomalies.filter { it.cell < values.size } else emptyList()

    // Voltage cells can show their distance from the median in mV instead of their own voltage.
    val showsDelta = AppModel.heatmapShowsDelta
    // The reference all deviations refer to: the median, so one odd cell does not shift it.
    val median = values.median() ?: 0.0
    fun short(v: Double) = when (active) {
        HeatmapMode.Voltage -> if (showsDelta) {
            // Whole millivolts with a sign; the minus is the typographic one, as in the legend.
            val mv = Math.round((v - median) * 1000).toInt()
            if (mv > 0) "+$mv" else if (mv < 0) "−${-mv}" else "0"
        } else String.format("%.0f", v * 1000)
        HeatmapMode.Temperature -> String.format("%.0f°", v)
        HeatmapMode.Health -> String.format("%.0f", v)
    }
    fun long(v: Double) = when (active) {
        HeatmapMode.Voltage -> fmt(v, 3, "V")
        HeatmapMode.Temperature -> fmt(v, 1, "°C")
        HeatmapMode.Health -> fmt(v, 1, "%")
    }

    Card {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (active == HeatmapMode.Temperature) L.heatmapSensors(values.size) else L.heatmapCells(values.size),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                InfoButton(L.heatmapInfo)
                Spacer(Modifier.weight(1f))
                if (active == HeatmapMode.Voltage && values.isNotEmpty()) {
                    SingleChoiceSegmentedButtonRow(Modifier.width(150.dp).height(34.dp)) {
                        listOf(false to "mV", true to L.heatmapDeltaMedian).forEachIndexed { i, (delta, label) ->
                            SegmentedButton(
                                selected = showsDelta == delta,
                                onClick = { AppModel.heatmapShowsDelta = delta; AppModel.saveSettings() },
                                shape = SegmentedButtonDefaults.itemShape(i, 2), colors = segmentColors, icon = {},
                            ) { Text(label, fontSize = 12.sp, maxLines = 1) }
                        }
                    }
                }
            }
            if (modes.size > 1) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = m == active,
                            onClick = { mode = m; selected = null },
                            shape = SegmentedButtonDefaults.itemShape(i, modes.size), colors = segmentColors, icon = {},
                        ) { Text(m.title, fontSize = 12.sp, maxLines = 1) }
                    }
                }
            }
            if (values.isEmpty()) {
                Text(L.heatmapNone, color = Theme.secondary)
            } else {
                val scale = HeatmapScale(values, active, pins)
                val columns = if (values.size > 40) 9 else 6
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    values.indices.chunked(columns).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (index in row) {
                                val v = values[index]
                                val shape = RoundedCornerShape(7.dp)
                                Column(
                                    Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                        .let {
                                            val anomaly = shownAnomalies.firstOrNull { a -> a.cell == index }
                                            if (selected != index && anomaly != null) it.drawWithContent {
                                                drawContent()
                                                drawRoundRect(anomaly.tone, cornerRadius = CornerRadius(7.dp.toPx()),
                                                    style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
                                            } else it
                                        }
                                        .clip(shape)
                                        .background(scale.color(v))
                                        .let { if (selected == index) it.border(2.dp, Color.White, shape) else it }
                                        .clickable { selected = if (selected == index) null else index },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    val text = scale.textColor(v)
                                    Text("${index + 1}", fontSize = 8.sp, color = text.copy(alpha = 0.65f), lineHeight = 9.sp)
                                    Text(short(v), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = text,
                                        style = Tabular, maxLines = 1, lineHeight = 11.sp)
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                // Legend
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        .background(Brush.horizontalGradient(scale.gradient)))
                    Row(Modifier.fillMaxWidth()) {
                        // In playback the voltage span is fixed and only the median moves with the charge,
                        // so the ends are given as the fixed distance from the median.
                        val relative = pins != null && active == HeatmapMode.Voltage
                        val span = (scale.upper - scale.middle) * 1000
                        val small = MaterialTheme.typography.labelSmall.merge(Tabular)
                        Text(if (relative) "−" + fmt(span, 0, "mV") else long(scale.lower), style = small, color = Theme.secondary)
                        Spacer(Modifier.weight(1f))
                        if (active == HeatmapMode.Voltage) Text(L.heatmapMedian(long(scale.middle)), style = small, color = Theme.secondary)
                        Spacer(Modifier.weight(1f))
                        Text(if (relative) "+" + fmt(span, 0, "mV") else long(scale.upper), style = small, color = Theme.secondary)
                    }
                    if (pins != null) {
                        Text(L.heatmapFixedScale, style = MaterialTheme.typography.labelSmall,
                            color = Theme.tertiary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    }
                }
                selected?.takeIf { it < values.size }?.let { i ->
                    val v = values[i]
                    val deviation = when (active) {
                        HeatmapMode.Voltage -> fmt((v - median) * 1000, 0, "mV")
                        HeatmapMode.Temperature -> fmt(v - median, 1, "°C")
                        HeatmapMode.Health -> fmt(v - median, 1, "%")
                    }
                    Row(
                        Modifier.fillMaxWidth().background(Theme.neutral.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (active == HeatmapMode.Temperature) L.heatmapSensor(i + 1) else L.heatmapCell(i + 1), fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        Text(long(v), style = Tabular)
                        Spacer(Modifier.width(8.dp))
                        Text(L.heatmapFromMedian((if (v >= median) "+" else "") + deviation), style = MaterialTheme.typography.bodySmall.merge(Tabular),
                            color = Theme.secondary)
                    }
                }
                if (shownAnomalies.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().background(shownAnomalies.tone.copy(alpha = 0.1f), RoundedCornerShape(12.dp)).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Warning, null, tint = shownAnomalies.tone, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(L.heatmapAnomalyTitle, fontWeight = FontWeight.SemiBold)
                            InfoButton(L.heatmapAnomalyInfo(fmt(shownAnomalies.first().limitMV, 0)))
                        }
                        for (a in shownAnomalies.take(5)) {
                            Row(
                                Modifier.fillMaxWidth().clickable { selected = if (selected == a.cell) null else a.cell },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(L.heatmapCell(a.cell + 1))
                                Spacer(Modifier.weight(1f))
                                Text((if (a.offsetMV > 0) "+" else "−") + fmt(kotlin.math.abs(a.offsetMV), 0, "mV"),
                                    fontWeight = FontWeight.SemiBold, style = Tabular, color = if (a.offsetMV < 0) Theme.low else Theme.high)
                                Spacer(Modifier.width(8.dp))
                                Text(L.heatmapAnomalyCount(a.count, a.readings), style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
                            }
                        }
                        Text(if (shownAnomalies.any { it.strong }) L.heatmapAnomalyStrong else L.heatmapAnomalyWatch,
                            style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
                    }
                }
            }
        }
    }
}

/** Colour ranges taken from a whole recording, so that playback colours do not jump around. */
class HeatmapPins(snapshots: List<BatterySnapshot>) {
    val voltageSpan: Double?                // largest distance of a cell from the median, V
    val temperature: ClosedFloatingPointRange<Double>?
    val health: ClosedFloatingPointRange<Double>?

    init {
        var span = 0.0
        var tLo = Double.POSITIVE_INFINITY
        var tHi = Double.NEGATIVE_INFINITY
        var hLo = Double.POSITIVE_INFINITY
        var hHi = Double.NEGATIVE_INFINITY
        for (s in snapshots) {
            val median = s.cellMedian
            val lo = s.cellMin
            val hi = s.cellMax
            if (median != null && lo != null && hi != null) span = maxOf(span, hi - median, median - lo)
            for (t in s.temperatures) { tLo = min(tLo, t); tHi = max(tHi, t) }
            for (h in s.cellHealth) { hLo = min(hLo, h); hHi = max(hHi, h) }
        }
        voltageSpan = if (span > 0) span else null
        temperature = if (tLo <= tHi) tLo..tHi else null
        health = if (hLo <= hHi) hLo..hHi else null
    }
}

/**
 * Maps values to colours. Voltage is shown as distance from the median (blue below, orange
 * above). Temperature and health use one fixed palette over a wide range, and the card shows
 * the part of it around the current values.
 */
class HeatmapScale(values: List<Double>, val mode: HeatmapMode, pins: HeatmapPins? = null) {
    val lower: Double
    val middle: Double
    val upper: Double

    init {
        val lo = values.minOrNull() ?: 0.0
        val hi = values.maxOrNull() ?: 1.0
        val median = values.median() ?: 0.0
        fun window(range: ClosedFloatingPointRange<Double>, minimum: Double): Pair<Double, Double> {
            val pad = max(0.0, minimum - (range.endInclusive - range.start)) / 2
            return (range.start - pad) to (range.endInclusive + pad)
        }
        when (mode) {
            HeatmapMode.Voltage -> {
                // At least ±10 mV so that measurement noise does not look like a fault.
                val span = maxOf(pins?.voltageSpan ?: 0.0, hi - median, median - lo, 0.010)
                lower = median - span
                upper = median + span
                middle = median
            }
            HeatmapMode.Temperature -> {
                val (a, b) = window(pins?.temperature ?: lo..hi, 10.0)
                lower = a; upper = b; middle = (a + b) / 2
            }
            HeatmapMode.Health -> {
                val (a, b) = window(pins?.health ?: lo..hi, 6.0)
                lower = a; upper = b; middle = (a + b) / 2
            }
        }
    }

    val gradient: List<Color>
        get() = when (mode) {
            HeatmapMode.Voltage -> listOf(Theme.low, Theme.neutral, Theme.high)
            else -> (0..8).map { color(lower + (upper - lower) * it / 8) }
        }

    /** White on dark cells, near-black on light ones (green, yellow), whichever contrasts more. */
    fun textColor(value: Double): Color {
        val c = color(value)
        fun linear(v: Float): Double = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        val luminance = 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
        return if (luminance > 0.3) Color(0.08f, 0.08f, 0.08f) else Color.White
    }

    fun color(value: Double): Color = when (mode) {
        HeatmapMode.Voltage -> {
            val t = if (upper > lower) ((value - lower) / (upper - lower)).coerceIn(0.0, 1.0) else 0.5
            if (t < 0.5) Theme.low.mix(Theme.neutral, t * 2) else Theme.neutral.mix(Theme.high, (t - 0.5) * 2)
        }
        HeatmapMode.Temperature -> temperatureColor(value)
        HeatmapMode.Health -> palette(HEALTH_STOPS, value)
    }

    companion object {
        /** Palette stops in °C. Green is the comfortable range for the battery. */
        private val TEMPERATURE_STOPS = listOf(
            -10.0 to Color(0.32f, 0.30f, 0.95f),
            5.0 to Theme.low,
            15.0 to Theme.cool,
            25.0 to Theme.accent,
            35.0 to Color(0.95f, 0.82f, 0.25f),
            45.0 to Theme.high,
            55.0 to Theme.hot,
        )
        private val HEALTH_STOPS = listOf(70.0 to Theme.hot, 85.0 to Theme.high, 100.0 to Theme.accent)

        fun temperatureColor(value: Double): Color = palette(TEMPERATURE_STOPS, value)

        private fun palette(stops: List<Pair<Double, Color>>, value: Double): Color {
            if (value <= stops.first().first) return stops.first().second
            for ((a, b) in stops.zipWithNext()) {
                if (value <= b.first) return a.second.mix(b.second, (value - a.first) / (b.first - a.first))
            }
            return stops.last().second
        }
    }
}

/** Yellow while only worth watching, red when far and lasting. */
val CellAnomaly.tone: Color get() = if (strong) Theme.hot else Theme.yellow

/** The tone of the strongest cell in the list. */
val List<CellAnomaly>.tone: Color get() = if (any { it.strong }) Theme.hot else Theme.yellow
