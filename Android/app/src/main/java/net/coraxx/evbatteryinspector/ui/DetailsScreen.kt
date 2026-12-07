package net.coraxx.evbatteryinspector.ui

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
    Screen("Details") {
        if (s == null) {
            item { Unavailable("Noch keine Daten", "Verbinde den Dongle oder starte den Demo-Modus.") }
            return@Screen
        }
        fun section(title: String, rows: List<Pair<String, String>>) {
            val visible = rows.filter { it.second != "–" }
            if (visible.isEmpty()) return
            item { Section(title) { visible.forEach { LabeledRow(it.first, it.second) } } }
        }
        section("Fahrzeug", listOf(
            "VIN" to (s.vin ?: "–"),
            "Kilometerstand" to fmt(s.odometerKm, 0, "km"),
        ) + listOfNotNull(s.speedKmh?.let { "Geschwindigkeit" to fmt(it, 0, "km/h") })
            + s.extras.filter { it.group == "Fahrzeug" }.map { it.label to it.value })
        section("Ladung", listOf(
            (if (s.socDisplayIsEstimate) "SOC Anzeige (geschätzt)" else "SOC Anzeige") to fmt(s.socDisplay, 1, "%"),
            "SOC BMS" to fmt(s.soc, 1, "%"),
            "Restenergie" to fmt(s.energyRemainingKWh, 1, "kWh"),
            "Kapazität aktuell" to fmt(s.capacityKWh, 1, "kWh"),
            (if (s.sohIsEstimate) "SOH (geschätzt)" else "SOH") to fmt(s.soh, 1, "%"),
        ))
        section("Pack", listOf(
            "Spannung" to fmt(s.packVoltage, 1, "V"),
            "Strom" to (s.current?.let { fmt(abs(it), 1, "A") + if (it < 0) " (Laden)" else "" } ?: "–"),
            "Leistung" to fmt(s.powerKW?.let { abs(it) }, 2, "kW"),
            "12-V-Batterie" to fmt(s.aux12V, 2, "V"),
        ))
        section("Zellen", listOf(
            "Anzahl" to if (s.cellVoltages.isEmpty()) "–" else "${s.cellVoltages.size}",
            "Minimum" to cellText(s, s.cellMin),
            "Maximum" to cellText(s, s.cellMax),
            "Median" to fmt(s.cellMedian, 3, "V"),
            "Mittelwert" to fmt(s.cellAverage, 3, "V"),
            "Delta" to fmt(s.cellDeltaMV, 0, "mV"),
        ))
        section("Temperatur", listOf(
            "Fühler" to if (s.temperatures.isEmpty()) "–" else "${s.temperatures.size}",
            "Minimum" to fmt(s.tempMin, 1, "°C"),
            "Maximum" to fmt(s.tempMax, 1, "°C"),
        ))
        val groups = s.extras.map { it.group }.filter { it != "Fahrzeug" }.distinct()
        for (g in groups) section(g, s.extras.filter { it.group == g }.map { it.label to it.value })
    }
}

private fun cellText(s: BatterySnapshot, value: Double?): String {
    value ?: return "–"
    val index = s.cellVoltages.indexOf(value)
    if (index < 0) return "–"
    return "${fmt(value, 3, "V")} · Zelle ${index + 1}"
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
    Screen("Verlauf", onBack = onBack, actions = {
        IconButton(onClick = { share(context, AppModel.exportCSV()) }, enabled = history.isNotEmpty()) {
            Icon(Icons.Default.Share, "CSV exportieren")
        }
    }) {
        if (history.size < 2) {
            item { Unavailable("Noch kein Verlauf", "Der Verlauf füllt sich, sobald Daten ankommen.") }
            return@Screen
        }
        item { SessionChart(history, "Leistung", "kW", Theme.accent) { it.powerKW?.let { p -> abs(p) } } }
        item { SessionChart(history, "Ladestand", "%", Theme.low) { it.soc } }
        item { SessionChart(history, "Zell-Delta", "mV", Theme.high) { it.deltaMV } }
        item { SessionChart(history, "Höchste Temperatur", "°C", Theme.hot) { it.tempMax } }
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
                Text("Keine Werte", color = Theme.secondary)
            } else {
                val span = points.last().first
                LineChart(points, color, xLabel = { fmt(it, if (span < 5) 1 else 0, "min") })
            }
        }
    }
}
