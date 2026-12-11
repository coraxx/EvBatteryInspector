package net.coraxx.evbatteryinspector.ui

import net.coraxx.evbatteryinspector.vehicles.LabelCatalog
import net.coraxx.evbatteryinspector.i18n.L
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.Sample
import net.coraxx.evbatteryinspector.model.fmt
import kotlin.math.abs

@Composable
fun DetailsScreen() {
    val s = AppModel.snapshot
    Screen(L.detailsTitle) {
        if (s == null) {
            item { Unavailable(L.commonNoData, L.detailsEmptyHint) }
            return@Screen
        }
        fun section(title: String, rows: List<Pair<String, String>>) {
            val visible = rows.filter { it.second != "–" }
            if (visible.isEmpty()) return
            item { Section(title) { visible.forEach { LabeledRow(it.first, it.second) } } }
        }
        section(LabelCatalog.shared.group("vehicle"), listOf(
            "VIN" to (s.vin ?: "–"),
            L.valueOdometer to fmt(s.odometerKm, 0, "km"),
        ) + listOfNotNull(s.speedKmh?.let { L.detailsSpeed to fmt(it, 0, "km/h") })
            + s.extras.filter { it.groupKey == "vehicle" }.map { it.label to it.value })
        section(L.detailsCharge, listOf(
            (if (s.socDisplayIsEstimate) L.detailsSocDisplayEstimate else L.detailsSocDisplay) to fmt(s.socDisplay, 1, "%"),
            "SOC BMS" to fmt(s.soc, 1, "%"),
            L.valueEnergyRemaining to fmt(s.energyRemainingKWh, 1, "kWh"),
            L.detailsCapacityNow to fmt(s.capacityKWh, 1, "kWh"),
            (if (s.sohIsEstimate) L.valueSohEstimate else "SOH") to fmt(s.soh, 1, "%"),
        ))
        section(L.detailsPack, listOf(
            L.valueVoltage to fmt(s.packVoltage, 1, "V"),
            L.valueCurrent to (s.current?.let { if (it < 0) L.detailsWhileCharging(fmt(abs(it), 1, "A")) else fmt(abs(it), 1, "A") } ?: "–"),
            L.valuePower to fmt(s.powerKW?.let { abs(it) }, 2, "kW"),
            L.detailsAux to fmt(s.aux12V, 2, "V"),
        ))
        section(L.detailsCells, listOf(
            L.detailsCount to if (s.cellVoltages.isEmpty()) "–" else "${s.cellVoltages.size}",
            L.detailsMinimum to cellText(s, s.cellMin),
            L.detailsMaximum to cellText(s, s.cellMax),
            L.detailsMedian to fmt(s.cellMedian, 3, "V"),
            L.detailsAverage to fmt(s.cellAverage, 3, "V"),
            L.detailsDelta to fmt(s.cellDeltaMV, 0, "mV"),
        ))
        section(L.valueTemperature, listOf(
            L.detailsSensors to if (s.temperatures.isEmpty()) "–" else "${s.temperatures.size}",
            L.detailsMinimum to fmt(s.tempMin, 1, "°C"),
            L.detailsMaximum to fmt(s.tempMax, 1, "°C"),
        ))
        val groups = s.extras.filter { it.groupKey != "vehicle" }.map { it.group }.distinct()
        for (g in groups) section(g, s.extras.filter { it.group == g }.map { it.label to it.value })
    }
}

private fun cellText(s: BatterySnapshot, value: Double?): String {
    value ?: return "–"
    val index = s.cellVoltages.indexOf(value)
    if (index < 0) return "–"
    return L.detailsCellAt(fmt(value, 3, "V"), index + 1)
}

@Composable
fun Unavailable(title: String, text: String) {
    Column(Modifier.fillMaxWidth().padding(top = 80.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(text, color = Theme.secondary, textAlign = TextAlign.Center)
    }
}

/** Charts of the running session since the connection started. */
@Composable
fun HistoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val history = AppModel.history.toList()
    Screen(L.historyTitle, onBack = onBack, actions = {
        IconButton(onClick = { share(context, AppModel.exportCSV()) }, enabled = history.isNotEmpty()) {
            Icon(Icons.Default.Share, L.historyExportCsv)
        }
    }) {
        if (history.size < 2) {
            item { Unavailable(L.historyEmpty, L.historyEmptyHint) }
            return@Screen
        }
        item { SessionChart(history, L.valuePower, "kW", Theme.accent) { it.powerKW?.let { p -> abs(p) } } }
        item { SessionChart(history, L.valueSoc, "%", Theme.low) { it.soc } }
        item { SessionChart(history, L.valueCellDelta, "mV", Theme.high) { it.deltaMV } }
        item { SessionChart(history, L.valueTempMax, "°C", Theme.hot) { it.tempMax } }
        // Only when heights are recorded (Settings: record altitude).
        if (history.any { it.altitudeM != null }) {
            item { SessionChart(history, L.recAltitude, "m", Theme.cool) { it.altitudeM } }
        }
    }
}

@Composable
private fun SessionChart(history: List<Sample>, title: String, unit: String, color: Color, value: (Sample) -> Double?) {
    val start = history.first().time
    val points = history.mapNotNull { s -> value(s)?.let { (s.time - start) / 60000.0 to it } }
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(fmt(points.lastOrNull()?.second, 1, unit), fontWeight = FontWeight.SemiBold, style = Tabular)
            }
            if (points.size < 2) {
                Text(L.commonNoValues, color = Theme.secondary)
            } else {
                val span = points.last().first
                LineChart(points, color, xLabel = { fmt(it, if (span < 5) 1 else 0, "min") })
            }
        }
    }
}
