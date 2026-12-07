package net.coraxx.evbatteryinspector.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.model.LogPoint
import net.coraxx.evbatteryinspector.model.PointKind
import net.coraxx.evbatteryinspector.model.RecordingMeta
import net.coraxx.evbatteryinspector.model.Vehicle
import net.coraxx.evbatteryinspector.model.fmt
import kotlin.math.abs

private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

/** The "Verlauf" tab: how one car's battery develops over months and kilometres. */
@Composable
fun TrendScreen(openPoints: (Vehicle) -> Unit) {
    val context = LocalContext.current
    val garage = AppModel.garage
    @Suppress("UNUSED_VARIABLE") val revision = garage.revision
    var selectedVIN by remember { mutableStateOf(prefs(context).getString("trendVehicle", "") ?: "") }
    var byTime by remember { mutableStateOf(prefs(context).getBoolean("trendAxis", false)) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }

    val cars = garage.vehicles
    // Without a choice of your own, the car that is connected right now comes first.
    val vehicle = cars.firstOrNull { it.id == selectedVIN } ?: cars.firstOrNull { it.id == AppModel.snapshot?.vin } ?: cars.firstOrNull()

    Screen("Verlauf", actions = {
        if (vehicle != null) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Fahrzeug") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (cars.size > 1) {
                        for (car in cars) {
                            DropdownMenuItem(
                                text = { Text(car.name) },
                                leadingIcon = { if (car.id == vehicle.id) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                                onClick = {
                                    selectedVIN = car.id
                                    prefs(context).edit().putString("trendVehicle", car.id).apply()
                                    menu = false
                                })
                        }
                        HorizontalDivider()
                    }
                    DropdownMenuItem(text = { Text("Umbenennen") }, leadingIcon = { Icon(Icons.Default.Edit, null) },
                        onClick = { newName = vehicle.name; renaming = true; menu = false })
                    DropdownMenuItem(text = { Text("Als CSV teilen") }, leadingIcon = { Icon(Icons.Default.Share, null) },
                        onClick = { menu = false; share(context, garage.exportCSV(vehicle, AppModel.cacheDir)) })
                    DropdownMenuItem(text = { Text("Fahrzeug löschen", color = Theme.red) },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = Theme.red) },
                        onClick = { menu = false; confirmDelete = true })
                }
            }
        }
    }) {
        if (vehicle == null) {
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ShowChart, null, tint = Theme.accent, modifier = Modifier.size(44.dp))
                        Text("Noch kein Fahrzeug", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("Bei jeder Verbindung merkt sich die App den Zustand der Batterie. Nach einigen Wochen entsteht hier der Verlauf.",
                            color = Theme.secondary, textAlign = TextAlign.Center)
                    }
                }
            }
            return@Screen
        }
        val points = garage.points(vehicle.id)
        val hasKm = points.any { it.odometerKm != null }
        val overTime = byTime || !hasKm
        item {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.DirectionsCar, null, tint = Theme.accent, modifier = Modifier.size(30.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(vehicle.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            if (vehicle.isDemo) Badge("DEMO")
                        }
                        Text("${vehicle.id} · ${points.size} Messpunkte", color = Theme.secondary,
                            style = MaterialTheme.typography.bodySmall.merge(Tabular), maxLines = 1)
                    }
                }
            }
        }
        item { Tiles(points) }
        if (hasKm) {
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(!byTime, { byTime = false; prefs(context).edit().putBoolean("trendAxis", false).apply() },
                        SegmentedButtonDefaults.itemShape(0, 2), colors = segmentColors, icon = {}) { Text("Über Kilometer") }
                    SegmentedButton(byTime, { byTime = true; prefs(context).edit().putBoolean("trendAxis", true).apply() },
                        SegmentedButtonDefaults.itemShape(1, 2), colors = segmentColors, icon = {}) { Text("Über Zeit") }
                }
            }
        }
        item { TrendChart("Kapazität", "kWh", 1, Theme.accent, points, overTime) { it.capacityKWh } }
        item { TrendChart("SOH", "%", 0, Theme.low, points, overTime, stepped = true) { it.soh } }
        item { ConsumptionChart(points) }
        item { TrendChart("Zell-Delta", "mV", 0, Theme.high, points, overTime) { it.cellDeltaMV } }
        item { TrendChart("Vollzyklen", "", 0, Theme.cool, points, overTime, stepped = true) { it.cycles } }
        item {
            Card(onClick = { openPoints(vehicle) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.List, null, tint = Theme.accent)
                    Spacer(Modifier.width(12.dp))
                    Text("Alle Messpunkte", Modifier.weight(1f))
                    Icon(Icons.Default.ChevronRight, null, tint = Theme.tertiary)
                }
            }
        }
    }

    if (renaming && vehicle != null) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Fahrzeug umbenennen") },
            text = { OutlinedTextField(newName, { newName = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { garage.rename(vehicle.id, newName); renaming = false }) { Text("Sichern") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Abbrechen") } },
        )
    }
    if (confirmDelete && vehicle != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Verlauf dieses Fahrzeugs löschen?") },
            text = { Text("Die Aufnahmen bleiben erhalten.") },
            confirmButton = { TextButton(onClick = { garage.delete(vehicle); confirmDelete = false }) { Text("Löschen", color = Theme.red) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun Tiles(points: List<LogPoint>) {
    fun change(value: (LogPoint) -> Double?, digits: Int): String {
        val values = points.mapNotNull(value)
        if (values.size < 2) return "erster Wert"
        val d = values.last() - values.first()
        return (if (d > 0) "+" else if (d < 0) "−" else "±") + fmt(abs(d), digits) + " seit Start"
    }
    val drives = points.filter { it.consumption != null }
    val km = drives.mapNotNull { it.kmDriven }.sum()
    val energy = drives.mapNotNull { it.energyKWh }.sum()
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TrendTile(Modifier.weight(1f), "SOH", fmt(points.mapNotNull { it.soh }.lastOrNull(), 0, "%"), change({ it.soh }, 0))
        TrendTile(Modifier.weight(1f), "Kapazität", fmt(points.mapNotNull { it.capacityKWh }.lastOrNull(), 1, "kWh"), change({ it.capacityKWh }, 1))
        TrendTile(Modifier.weight(1f), "Verbrauch", if (km > 0) fmt(energy / km * 100, 1) else "–",
            if (km > 0) "kWh/100 km" else "noch keine Fahrt")
    }
}

@Composable
private fun TrendTile(modifier: Modifier, label: String, value: String, note: String) {
    Column(modifier.fillMaxHeight().background(Theme.card, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
        Text(value, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, maxLines = 1, style = Tabular)
        Text(note, color = Theme.secondary, fontSize = 10.sp, maxLines = 1)
    }
}

/** One value over the odometer or over time. Touching the chart shows the nearest point. */
@Composable
private fun TrendChart(
    title: String, unit: String, digits: Int, color: Color, points: List<LogPoint>, overTime: Boolean,
    stepped: Boolean = false, value: (LogPoint) -> Double?,
) {
    data class Entry(val date: Long, val km: Double, val y: Double) {
        fun x(overTime: Boolean) = if (overTime) date / 86_400_000.0 else km
    }
    val entries = points.mapNotNull { p ->
        val y = value(p) ?: return@mapNotNull null
        if (!overTime && p.odometerKm == null) return@mapNotNull null
        Entry(p.date, p.odometerKm ?: 0.0, y)
    }.let { if (overTime) it else it.sortedBy { e -> e.km } }
    var picked by remember(overTime) { mutableStateOf<Double?>(null) }
    val hit = picked?.let { x -> entries.minByOrNull { abs(it.x(overTime) - x) } }

    Card {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (unit.isEmpty()) title else "$title ($unit)", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                val small = MaterialTheme.typography.bodySmall.merge(Tabular)
                if (hit != null) {
                    Text("${fmt(hit.y, digits, unit)} · ${if (overTime) dateText(hit.date) else fmt(hit.km, 0, "km")}", color = Theme.secondary, style = small)
                } else entries.lastOrNull()?.let {
                    Text(fmt(it.y, digits, unit), color = Theme.secondary, style = small)
                }
            }
            if (entries.size < 2) {
                Text(if (entries.isEmpty()) "Dieses Fahrzeug liefert den Wert nicht." else "Ab dem zweiten Messpunkt entsteht hier eine Kurve.",
                    color = Theme.secondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            } else {
                LineChart(
                    entries.map { it.x(overTime) to it.y }, color, height = 150.dp, stepped = stepped, dots = true,
                    dotRadius = if (stepped) 2.dp else 3.dp, marker = hit?.x(overTime),
                    xLabel = if (overTime) { x -> shortDate((x * 86_400_000).toLong()) } else { km -> fmt(km / 1000, if (km < 5000) 1 else 0) + " Tkm" },
                    onPick = { picked = it },
                )
            }
        }
    }
}

private fun shortDate(ms: Long): String =
    java.text.SimpleDateFormat("MMM yy", java.util.Locale.getDefault()).format(java.util.Date(ms))

/** Every trip as a dot: colder battery, higher consumption. */
@Composable
private fun ConsumptionChart(points: List<LogPoint>) {
    val trips = points.mapNotNull { p -> p.consumption?.let { c -> p.tempC?.let { it to c } } }
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Verbrauch je Fahrt nach Akkutemperatur", fontWeight = FontWeight.SemiBold)
            if (trips.size < 2) {
                Text("Erscheint nach zwei aufgezeichneten Fahrten ab 5 km.", color = Theme.secondary,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            } else {
                LineChart(trips.sortedBy { it.first }, Theme.low, height = 150.dp, line = false, dotRadius = 4.dp,
                    xLabel = { fmt(it, 0, "°C") })
                Text("kWh/100 km, nur aufgezeichnete Fahrten", color = Theme.secondary, fontSize = 11.sp)
            }
        }
    }
}

/** Every stored point, newest first, with a way into its recording. */
@Composable
fun PointListScreen(vehicle: Vehicle, onBack: () -> Unit, openRecording: (RecordingMeta) -> Unit) {
    @Suppress("UNUSED_VARIABLE") val revision = AppModel.garage.revision
    val points = AppModel.garage.points(vehicle.id).reversed()
    var confirm by remember { mutableStateOf<LogPoint?>(null) }
    Screen("Messpunkte", onBack = onBack) {
        item {
            Section {
                points.forEachIndexed { i, point ->
                    if (i > 0) HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                    val meta = AppModel.recordings.recordings.firstOrNull { it.id == point.id }
                    Row(Modifier.fillMaxWidth().let { if (meta != null) it.clickable { openRecording(meta) } else it }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        PointRow(point, Modifier.weight(1f))
                        IconButton(onClick = { confirm = point }) { Icon(Icons.Default.Delete, "Löschen", tint = Theme.tertiary) }
                    }
                }
            }
        }
    }
    confirm?.let { point ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Messpunkt löschen?") },
            text = { Text(dateTimeText(point.date)) },
            confirmButton = {
                TextButton(onClick = { AppModel.garage.remove(point, vehicle.id); confirm = null }) { Text("Löschen", color = Theme.red) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun PointRow(point: LogPoint, modifier: Modifier) {
    val soc = if (point.socStart != null && point.socEnd != null) "${fmt(point.socStart, 0)} → ${fmt(point.socEnd, 0)} %" else null
    val session = when (point.kind) {
        PointKind.Drive -> (listOf("Fahrt") + listOfNotNull(point.kmDriven?.let { fmt(it, 0, "km") }, point.energyKWh?.let { fmt(it, 1, "kWh") },
            point.consumption?.let { fmt(it, 1, "kWh/100 km") })).joinToString(" · ")
        PointKind.Charge -> (listOf("Laden") + listOfNotNull(point.energyKWh?.let { "+" + fmt(-it, 1, "kWh") },
            point.maxChargeKW?.let { "max. " + fmt(it, 1, "kW") }, soc)).joinToString(" · ")
        PointKind.Parked -> (listOf("Stand") + listOfNotNull(soc)).joinToString(" · ")
    }
    val state = listOfNotNull(point.odometerKm?.let { fmt(it, 0, "km") }, point.soh?.let { "SOH " + fmt(it, 0, "%") },
        point.capacityKWh?.let { fmt(it, 1, "kWh") }, point.tempC?.let { fmt(it, 0, "°C") }).joinToString(" · ")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(dateTimeText(point.date), fontWeight = FontWeight.SemiBold)
        Text(session, style = MaterialTheme.typography.bodyMedium)
        Text(state, color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular), maxLines = 1)
    }
}
