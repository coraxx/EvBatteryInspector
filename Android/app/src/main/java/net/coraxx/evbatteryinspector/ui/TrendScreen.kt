package net.coraxx.evbatteryinspector.ui

import net.coraxx.evbatteryinspector.i18n.L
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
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
import net.coraxx.evbatteryinspector.model.BatteryCheck
import net.coraxx.evbatteryinspector.model.CellAnomalies
import net.coraxx.evbatteryinspector.model.LogPoint
import net.coraxx.evbatteryinspector.model.PointKind
import net.coraxx.evbatteryinspector.model.RecordingMeta
import net.coraxx.evbatteryinspector.model.Vehicle
import net.coraxx.evbatteryinspector.vehicles.ProfileInfo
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

    Screen(L.trendTitle, actions = {
        if (vehicle != null) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, L.trendVehicle) }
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
                    DropdownMenuItem(text = { Text(L.trendRenameShort) }, leadingIcon = { Icon(Icons.Default.Edit, null) },
                        onClick = { newName = vehicle.name; renaming = true; menu = false })
                    DropdownMenuItem(text = { Text(L.trendShareCsv) }, leadingIcon = { Icon(Icons.Default.Share, null) },
                        onClick = { menu = false; share(context, garage.exportCSV(vehicle, AppModel.cacheDir)) })
                    DropdownMenuItem(text = { Text(L.trendDeleteVehicle, color = Theme.red) },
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
                        Text(L.trendNoVehicle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(L.trendNoVehicleHint,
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
                        Text(L.trendReadings(vehicle.id, points.size), color = Theme.secondary,
                            style = MaterialTheme.typography.bodySmall.merge(Tabular), maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    InfoButton(L.trendInfo)
                }
            }
        }
        item {
            val chemistry = ProfileInfo.chemistry(vehicle.profileID)
            BatteryCheckCard(BatteryCheck.rows(points, chemistry), CellAnomalies.limitMV(chemistry))
        }
        item { Tiles(points) }
        item { CellAnomalyCard(points, ProfileInfo.chemistry(vehicle.profileID)) }
        if (hasKm) {
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(!byTime, { byTime = false; prefs(context).edit().putBoolean("trendAxis", false).apply() },
                        SegmentedButtonDefaults.itemShape(0, 2), colors = segmentColors, icon = {}) { Text(L.trendByKm) }
                    SegmentedButton(byTime, { byTime = true; prefs(context).edit().putBoolean("trendAxis", true).apply() },
                        SegmentedButtonDefaults.itemShape(1, 2), colors = segmentColors, icon = {}) { Text(L.trendByTime) }
                }
            }
        }
        item { TrendChart(L.valueCapacity, "kWh", 1, Theme.accent, points, overTime) { it.capacityKWh } }
        item { TrendChart("SOH", "%", 0, Theme.low, points, overTime, stepped = true) { it.soh } }
        item { ConsumptionChart(points) }
        item { TrendChart(L.valueCellDelta, "mV", 0, Theme.high, points, overTime) { it.cellDeltaMV } }
        item { TrendChart(L.valueFullCycles, "", 0, Theme.cool, points, overTime, stepped = true) { it.cycles } }
        item {
            Card(onClick = { openPoints(vehicle) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.List, null, tint = Theme.accent)
                    Spacer(Modifier.width(12.dp))
                    Text(L.trendAllPoints, Modifier.weight(1f))
                    Icon(Icons.Default.ChevronRight, null, tint = Theme.tertiary)
                }
            }
        }
    }

    if (renaming && vehicle != null) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(L.trendRename) },
            text = { OutlinedTextField(newName, { newName = it }, singleLine = true, label = { Text(L.commonName) }) },
            confirmButton = { TextButton(onClick = { garage.rename(vehicle.id, newName); renaming = false }) { Text(L.commonSave) } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(L.commonCancel) } },
        )
    }
    if (confirmDelete && vehicle != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(L.trendDeleteTitle) },
            text = { Text(L.trendDeleteKeeps) },
            confirmButton = { TextButton(onClick = { garage.delete(vehicle); confirmDelete = false }) { Text(L.commonDelete, color = Theme.red) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(L.commonCancel) } },
        )
    }
}

@Composable
private fun Tiles(points: List<LogPoint>) {
    fun change(value: (LogPoint) -> Double?, digits: Int): String {
        val values = points.mapNotNull(value)
        if (values.size < 2) return L.trendFirstValue
        val d = values.last() - values.first()
        return L.trendSinceStart((if (d > 0) "+" else if (d < 0) "−" else "±") + fmt(abs(d), digits))
    }
    val drives = points.filter { it.consumption != null }
    val km = drives.mapNotNull { it.kmDriven }.sum()
    val energy = drives.mapNotNull { it.energyKWh }.sum()
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TrendTile(Modifier.weight(1f), "SOH", fmt(points.mapNotNull { it.soh }.lastOrNull(), 0, "%"), change({ it.soh }, 0))
        TrendTile(Modifier.weight(1f), L.valueCapacity, fmt(points.mapNotNull { it.capacityKWh }.lastOrNull(), 1, "kWh"), change({ it.capacityKWh }, 1))
        TrendTile(Modifier.weight(1f), L.valueConsumption, if (km > 0) fmt(energy / km * 100, 1) else "–",
            if (km > 0) "kWh/100 km" else L.trendNoTrip)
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

/**
 * "Is my battery fine?" at a glance: one row per check, with a mark for fine, worth watching or
 * not enough data yet. An estimate from the stored sessions, never a diagnosis.
 */
@Composable
private fun BatteryCheckCard(rows: List<BatteryCheck.Row>, limitMV: Double) {
    if (rows.isEmpty()) return
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(L.checkTitle, fontWeight = FontWeight.SemiBold)
                    Text(L.checkSubtitle, style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
                }
                InfoButton(L.checkInfo(BatteryCheck.WINDOW, fmt(BatteryCheck.SOH_SCATTER, 0),
                    fmt(BatteryCheck.CAPACITY_SCATTER, 0), fmt(BatteryCheck.WARRANTY_RATE, 2),
                    fmt(limitMV, 0), fmt(BatteryCheck.AUX_LOW, 1),
                    BatteryCheck.MIN_READINGS, fmt(BatteryCheck.MIN_DAYS, 0)))
            }
            for (row in rows) {
                val (title, text, value) = checkTexts(row)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (icon, tint) = when (row.state) {
                        BatteryCheck.State.OK -> Icons.Filled.CheckCircle to Theme.accent
                        BatteryCheck.State.WATCH -> Icons.Filled.Error to Theme.yellow
                        BatteryCheck.State.STRONG -> Icons.Filled.Warning to Theme.hot
                        BatteryCheck.State.WAIT -> Icons.Filled.HourglassEmpty to Theme.secondary
                    }
                    Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title)
                        Text(text, style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
                    }
                    if (value != null) Text(value, fontWeight = FontWeight.SemiBold, style = Tabular, color = Theme.secondary)
                }
            }
        }
    }
}

/** Title, state text and value (if any) of one row. */
private fun checkTexts(row: BatteryCheck.Row): Triple<String, String, String?> {
    fun few(readings: Int, needed: Int) = L.heatmapAnomalyFewDetail(readings, needed)
    return when (row) {
        is BatteryCheck.Row.Cells -> {
            val list = row.cells.take(3).joinToString(", ") + if (row.cells.size > 3) ", …" else ""
            Triple(L.checkCells, when (row.state) {
                BatteryCheck.State.OK -> L.checkCellsOk
                BatteryCheck.State.WATCH -> L.checkCellsWatch(list)
                BatteryCheck.State.STRONG -> L.checkCellsStrong(list)
                BatteryCheck.State.WAIT -> few(row.readings, CellAnomalies.MIN_READINGS)
            }, null)
        }
        is BatteryCheck.Row.Capacity -> Triple(if (row.soh) L.checkCapacity else L.valueCapacity, when (row.state) {
            BatteryCheck.State.WAIT -> if (row.readings < BatteryCheck.MIN_READINGS) few(row.readings, BatteryCheck.MIN_READINGS)
                else L.checkWaitDays(row.days, fmt(BatteryCheck.MIN_DAYS, 0))
            BatteryCheck.State.OK -> if (row.falling) L.checkCapacityUsual else L.checkCapacityStable
            else -> L.checkCapacityFast
        }, null)
        is BatteryCheck.Row.Delta -> Triple(L.valueCellDelta, when (row.state) {
            BatteryCheck.State.WAIT -> few(row.readings, BatteryCheck.MIN_READINGS)
            BatteryCheck.State.OK -> L.checkDeltaOk
            else -> L.checkDeltaRising
        }, fmt(row.latestMV, 0, "mV"))
        is BatteryCheck.Row.Aux -> Triple(L.checkAux, if (row.state == BatteryCheck.State.OK) L.checkAuxOk else L.checkAuxLow,
            fmt(row.volts, 1, "V"))
    }
}

/**
 * Cells that stood out in several sessions of this car, and one cell's distance from the median
 * session by session: was it always a little off, or is it getting worse? When none stands out, a
 * short line says so, or that there are not enough readings yet. Hidden for cars without cell values.
 */
@Composable
private fun CellAnomalyCard(points: List<LogPoint>, chemistry: String?) {
    val cells = CellAnomalies.cellCount(points)
    val limit = CellAnomalies.limitMV(chemistry)
    val anomalies = CellAnomalies.find(points, cells, limit)
    val first = anomalies.firstOrNull() ?: return CellsQuiet(points, cells, limit)
    var selected by remember { mutableStateOf<Int?>(null) }
    val cell = selected?.takeIf { s -> anomalies.any { it.cell == s } } ?: first.cell
    val history = CellAnomalies.history(points, cell, cells)
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, null, tint = anomalies.tone, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(L.heatmapAnomalyTitle, fontWeight = FontWeight.SemiBold)
                InfoButton(L.heatmapAnomalyInfo(fmt(limit, 0)))
            }
            for (a in anomalies.take(5)) {
                Row(Modifier.fillMaxWidth().clickable { selected = a.cell }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (a.cell == cell) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked, null,
                        tint = if (a.cell == cell) Theme.accent else Theme.secondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(L.heatmapCell(a.cell + 1))
                    Spacer(Modifier.weight(1f))
                    Text((if (a.offsetMV > 0) "+" else "−") + fmt(abs(a.offsetMV), 0, "mV"),
                        fontWeight = FontWeight.SemiBold, style = Tabular, color = if (a.offsetMV < 0) Theme.low else Theme.high)
                    Spacer(Modifier.width(8.dp))
                    Text(L.heatmapAnomalyCount(a.count, a.readings), style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
                }
            }
            Text(if (anomalies.any { it.strong }) L.heatmapAnomalyStrong else L.heatmapAnomalyWatch,
                style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
            Text("${L.heatmapCell(cell + 1)} · ${L.trendCellOffset}", color = Theme.secondary,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            LineChart(
                history.map { (p, o) -> p.date / 86_400_000.0 to o }, Theme.accent, height = 150.dp, dots = true, dotRadius = 3.dp,
                xLabel = { x -> shortDate((x * 86_400_000).toLong()) }, zeroLine = true, guides = listOf(-limit, limit),
                dotColor = { if (abs(it) >= limit * 2) Theme.hot else if (abs(it) >= limit) Theme.yellow else Theme.accent },
            )
        }
    }
}

/** No cell stands out: says that all is well, or that there are not enough readings yet. */
@Composable
private fun CellsQuiet(points: List<LogPoint>, cells: Int, limit: Double) {
    if (cells <= 0) return
    val readings = CellAnomalies.readingCount(points, cells)
    val enough = readings >= CellAnomalies.MIN_READINGS
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (enough) Icons.Filled.CheckCircle else Icons.Filled.HourglassEmpty, null,
                tint = if (enough) Theme.accent else Theme.secondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(if (enough) L.heatmapAnomalyOk else L.heatmapAnomalyFew, fontWeight = FontWeight.SemiBold)
                Text(if (enough) L.heatmapAnomalyOkDetail(readings) else L.heatmapAnomalyFewDetail(readings, CellAnomalies.MIN_READINGS),
                    style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
            }
            InfoButton(L.heatmapAnomalyInfo(fmt(limit, 0)))
        }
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
                Text(if (entries.isEmpty()) L.trendNotReported else L.trendNeedTwo,
                    color = Theme.secondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            } else {
                LineChart(
                    entries.map { it.x(overTime) to it.y }, color, height = 150.dp, stepped = stepped, dots = true,
                    dotRadius = if (stepped) 2.dp else 3.dp, marker = hit?.x(overTime),
                    xLabel = if (overTime) { x -> shortDate((x * 86_400_000).toLong()) } else { km -> L.trendThousandKm(fmt(km / 1000, if (km < 5000) 1 else 0)) },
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
            Text(L.trendByTemp, fontWeight = FontWeight.SemiBold)
            if (trips.size < 2) {
                Text(L.trendByTempEmpty, color = Theme.secondary,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            } else {
                LineChart(trips.sortedBy { it.first }, Theme.low, height = 150.dp, line = false, dotRadius = 4.dp,
                    xLabel = { fmt(it, 0, "°C") })
                Text(L.trendByTempNote, color = Theme.secondary, fontSize = 11.sp)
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
    Screen(L.trendPoints, onBack = onBack) {
        item {
            Section {
                points.forEachIndexed { i, point ->
                    if (i > 0) HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                    val meta = AppModel.recordings.recordings.firstOrNull { it.id == point.id }
                    Row(Modifier.fillMaxWidth().let { if (meta != null) it.clickable { openRecording(meta) } else it }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        PointRow(point, Modifier.weight(1f))
                        IconButton(onClick = { confirm = point }) { Icon(Icons.Default.Delete, L.commonDelete, tint = Theme.tertiary) }
                    }
                }
            }
        }
    }
    confirm?.let { point ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(L.trendDeletePointConfirm) },
            text = { Text(dateTimeText(point.date)) },
            confirmButton = {
                TextButton(onClick = { AppModel.garage.remove(point, vehicle.id); confirm = null }) { Text(L.commonDelete, color = Theme.red) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(L.commonCancel) } },
        )
    }
}

@Composable
private fun PointRow(point: LogPoint, modifier: Modifier) {
    val soc = if (point.socStart != null && point.socEnd != null) "${fmt(point.socStart, 0)} → ${fmt(point.socEnd, 0)} %" else null
    val session = when (point.kind) {
        PointKind.Drive -> (listOf(L.trendDrive) + listOfNotNull(point.kmDriven?.let { fmt(it, 0, "km") }, point.energyKWh?.let { fmt(it, 1, "kWh") },
            point.consumption?.let { fmt(it, 1, "kWh/100 km") })).joinToString(" · ")
        PointKind.Charge -> (listOf(L.trendCharge) + listOfNotNull(point.energyKWh?.let { "+" + fmt(-it, 1, "kWh") },
            point.maxChargeKW?.let { L.trendMax(fmt(it, 1, "kW")) }, soc)).joinToString(" · ")
        PointKind.Parked -> (listOf(L.trendParked) + listOfNotNull(soc)).joinToString(" · ")
    }
    val state = listOfNotNull(point.odometerKm?.let { fmt(it, 0, "km") }, point.soh?.let { "SOH " + fmt(it, 0, "%") },
        point.capacityKWh?.let { fmt(it, 1, "kWh") }, point.tempC?.let { fmt(it, 0, "°C") }).joinToString(" · ")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(dateTimeText(point.date), fontWeight = FontWeight.SemiBold)
        Text(session, style = MaterialTheme.typography.bodyMedium)
        Text(state, color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular), maxLines = 1)
    }
}
