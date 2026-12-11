package net.coraxx.evbatteryinspector.ui

import net.coraxx.evbatteryinspector.i18n.L
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.Download
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.ChargeAnalysis
import net.coraxx.evbatteryinspector.model.ChargeInput
import net.coraxx.evbatteryinspector.model.ChargeSession
import net.coraxx.evbatteryinspector.model.RecordingMeta
import net.coraxx.evbatteryinspector.model.accelerations
import net.coraxx.evbatteryinspector.model.climb
import net.coraxx.evbatteryinspector.model.drivenDistances
import net.coraxx.evbatteryinspector.model.fmt
import androidx.compose.foundation.layout.height
import net.coraxx.evbatteryinspector.model.RoutePoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The "Aufnahmen" tab: the running session on top, saved recordings below. "Select" marks
 * several recordings to delete or share at once.
 */
@Composable
fun RecordingsScreen(openHistory: () -> Unit, openRecording: (RecordingMeta) -> Unit) {
    val context = LocalContext.current
    val recordings = AppModel.recordings.recordings
    var confirmDelete by remember { mutableStateOf<List<RecordingMeta>?>(null) }
    var askLocation by remember { mutableStateOf<List<RecordingMeta>?>(null) }
    val offerShare = { metas: List<RecordingMeta> ->
        if (metas.any { it.hasLocation == true }) askLocation = metas
        else shareAll(context, metas.mapNotNull { AppModel.recordings.exportFile(it, AppModel.cacheDir) })
    }
    var selecting by remember { mutableStateOf(false) }
    val selection = remember { mutableStateListOf<String>() }
    val selected = recordings.filter { it.id in selection }
    BackHandler(enabled = selecting) { selecting = false; selection.clear() }
    val scope = rememberCoroutineScope()
    var importMessage by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val files = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    try { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (_: Exception) { null }
                }
            }
            val imported = AppModel.importRecordings(files)
            importMessage = L.recImported(imported, uris.size) + if (imported < uris.size) "\n\n" + L.recImportSkipped else ""
        }
    }
    importMessage?.let { text ->
        AlertDialog(
            onDismissRequest = { importMessage = null },
            confirmButton = { TextButton(onClick = { importMessage = null }) { Text(L.commonOk, color = Theme.accent) } },
            text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
            containerColor = Theme.card,
        )
    }
    Screen(
        if (selecting) L.recSelected(selection.size) else L.recTitle,
        actions = {
            if (selecting) {
                TextButton(onClick = { selection.clear(); selection.addAll(recordings.map { it.id }) }) { Text(L.commonSelectAll) }
            } else {
                IconButton(onClick = { pick.launch(arrayOf("*/*")) }) { Icon(Icons.Default.Download, L.recImport, tint = Theme.accent) }
            }
            if (recordings.isNotEmpty()) {
                TextButton(onClick = { selecting = !selecting; selection.clear() }) {
                    Text(if (selecting) L.commonDone else L.commonSelect)
                }
            }
        },
        bottom = {
            if (selecting) {
                Row(Modifier.fillMaxWidth().background(Theme.card).navigationBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = selected.isNotEmpty(), onClick = {
                        offerShare(selected)
                    }) {
                        Icon(Icons.Default.Share, null)
                        Spacer(Modifier.width(6.dp))
                        Text(L.commonShare)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(enabled = selected.isNotEmpty(), onClick = { confirmDelete = selected }) {
                        Icon(Icons.Default.Delete, null, tint = if (selected.isEmpty()) Theme.tertiary else Theme.red)
                        Spacer(Modifier.width(6.dp))
                        Text(L.commonDelete, color = if (selected.isEmpty()) Theme.tertiary else Theme.red)
                    }
                }
            }
        },
    ) {
        if (!selecting) {
            item {
                Section(L.recCurrent) {
                    Row(Modifier.fillMaxWidth().clickable(onClick = openHistory).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.ShowChart, null, tint = Theme.accent)
                        Spacer(Modifier.width(12.dp))
                        Text(if (AppModel.history.isEmpty()) L.commonNoData else L.recSinceStart)
                    }
                }
            }
        }
        item {
            Section(L.recSaved, info = L.recSavedInfo) {
                if (recordings.isEmpty()) {
                    Text(L.recEmpty, color = Theme.secondary,
                        modifier = Modifier.padding(vertical = 10.dp))
                }
                recordings.forEachIndexed { i, meta ->
                    if (i > 0) HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                    RecordingRow(meta,
                        selected = if (selecting) meta.id in selection else null,
                        onOpen = {
                            if (!selecting) openRecording(meta)
                            else if (meta.id in selection) selection.remove(meta.id) else selection.add(meta.id)
                        },
                        onShare = { offerShare(listOf(meta)) },
                        onDelete = { confirmDelete = listOf(meta) })
                }
            }
        }
    }
    askLocation?.let { metas ->
        LocationShareDialog({ askLocation = null }) { location ->
            askLocation = null
            shareAll(context, metas.mapNotNull { AppModel.recordings.exportFile(it, AppModel.cacheDir, location) })
        }
    }
    confirmDelete?.let { metas ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(if (metas.size == 1) L.recDeleteConfirm else L.recDeleteMany(metas.size)) },
            text = { if (metas.size == 1) Text("${dateTimeText(metas[0].start)} · ${metas[0].profileName}") },
            confirmButton = {
                TextButton(onClick = {
                    metas.forEach { AppModel.recordings.delete(it) }
                    selection.removeAll(metas.map { it.id })
                    if (metas.size > 1) selecting = false
                    confirmDelete = null
                }) { Text(L.commonDelete, color = Theme.red) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(L.commonCancel) } },
        )
    }
}

@Composable
/** [selected] is null outside selection mode; then the row has its own menu. */
private fun RecordingRow(meta: RecordingMeta, selected: Boolean?, onOpen: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val summary = listOfNotNull(
        if (meta.socStart != null && meta.socEnd != null) "${fmt(meta.socStart, 0)} → ${fmt(meta.socEnd, 0)} %" else null,
        meta.chargedKWh?.takeIf { it > 0 }?.let { "⚡︎ " + fmt(it, 1, "kWh") },
        meta.distanceKm?.takeIf { it >= 0.1 }?.let { fmt(it, 1, "km") },
        meta.maxDeltaMV?.let { "max. Δ ${fmt(it, 0)} mV" },
    ).joinToString(" · ")
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (selected != null) {
            Checkbox(checked = selected, onCheckedChange = { onOpen() },
                colors = CheckboxDefaults.colors(checkedColor = Theme.accent, checkmarkColor = Color.Black))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(dateTimeText(meta.start), fontWeight = FontWeight.SemiBold)
                if (meta.isDemo) Badge("DEMO")
                Spacer(Modifier.weight(1f))
                Text(durationText(meta.durationSeconds), color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular))
            }
            Text(meta.profileName, style = MaterialTheme.typography.bodyMedium)
            Text((listOf(meta.vin ?: L.recVinUnknown) + listOfNotNull(meta.odometerKm?.let { fmt(it, 0, "km") })).joinToString(" · "),
                color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular), maxLines = 1)
            if (summary.isNotEmpty()) {
                Text(summary, color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular), maxLines = 1)
            }
        }
        if (selected == null) Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, L.commonMore, tint = Theme.secondary) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(L.commonShare) }, leadingIcon = { Icon(Icons.Default.Share, null) },
                    onClick = { menu = false; onShare() })
                DropdownMenuItem(text = { Text(L.commonDelete, color = Theme.red) }, leadingIcon = { Icon(Icons.Default.Delete, null, tint = Theme.red) },
                    onClick = { menu = false; onDelete() })
            }
        }
    }
}

/** Replays one recording: the same cards as the live view, driven by a slider. */
@Composable
fun PlaybackScreen(meta: RecordingMeta, onBack: () -> Unit) {
    val context = LocalContext.current
    var askLocation by remember { mutableStateOf(false) }
    if (askLocation) {
        LocationShareDialog({ askLocation = false }) { location ->
            askLocation = false
            share(context, AppModel.recordings.exportFile(meta, AppModel.cacheDir, location))
        }
    }
    var snapshots by remember { mutableStateOf<List<BatterySnapshot>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var position by remember { mutableDoubleStateOf(0.0) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableDoubleStateOf(10.0) }
    var distances by remember { mutableStateOf<List<Double>>(emptyList()) }
    var kmFromSpeed by remember { mutableStateOf(false) }
    var energyKWh by remember { mutableStateOf<Double?>(null) }
    var pins by remember { mutableStateOf<HeatmapPins?>(null) }
    var showSOC by remember { mutableStateOf(true) }
    var charges by remember { mutableStateOf<List<ChargeSession>>(emptyList()) }
    var accel by remember { mutableStateOf<List<Double?>>(emptyList()) }
    var heights by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var driveValue by remember { mutableStateOf(DriveValue.Speed) }
    var route by remember { mutableStateOf(RecordedRoute(emptyList())) }

    LaunchedEffect(meta.id) {
        val loadedSnapshots = withContext(Dispatchers.IO) { AppModel.recordings.load(meta) }
        snapshots = loadedSnapshots
        distances = drivenDistances(loadedSnapshots)
        kmFromSpeed = loadedSnapshots.any { (it.speedKmh ?: 0.0) > 0 }
        energyKWh = Playback.energy(loadedSnapshots)
        pins = HeatmapPins(loadedSnapshots)
        charges = withContext(Dispatchers.Default) { ChargeAnalysis.sessions(loadedSnapshots.map(::ChargeInput), meta.chargeMarks.orEmpty()) }
        accel = accelerations(loadedSnapshots)
        heights = climb(loadedSnapshots)
        route = RecordedRoute(loadedSnapshots)
        if (!kmFromSpeed) driveValue = DriveValue.Altitude
        loaded = true
    }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        val last = (snapshots.size - 1).toDouble()
        if (position >= last) position = 0.0
        while (playing) {
            delay(50)
            // Samples arrive about once per second, so "speed" is roughly samples per second.
            position = min(position + speed * 0.05, last)
            if (position >= last) playing = false
        }
    }

    val index = min(max(position.roundToInt(), 0), max(snapshots.size - 1, 0))
    val current = snapshots.getOrNull(index)
    val totalKm = distances.lastOrNull() ?: 0.0
    // The odometer of older recordings only moves when a drive ends, which would draw the whole
    // drive as one vertical step; those stay on a time axis.
    val useKm = kmFromSpeed && totalKm >= 0.5
    val consumption = energyKWh?.let { e -> if (totalKm >= 2 && e > 0) e / totalKm * 100 else null }

    Screen(dateTimeText(meta.start), onBack = onBack, actions = {
        IconButton(onClick = {
            if (meta.hasLocation == true) askLocation = true
            else share(context, AppModel.recordings.exportFile(meta, AppModel.cacheDir))
        }) {
            Icon(Icons.Default.Share, L.commonShare)
        }
    }, bottom = {
        if (snapshots.size > 1) {
            Column(Modifier.fillMaxWidth().background(Theme.card).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Slider(
                    value = position.toFloat(),
                    onValueChange = { playing = false; position = it.toDouble() },
                    valueRange = 0f..(snapshots.size - 1).toFloat(),
                    colors = SliderDefaults.colors(thumbColor = Theme.accent, activeTrackColor = Theme.accent, inactiveTrackColor = Theme.neutral),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { playing = !playing }) {
                        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) L.recPause else L.recPlay,
                            tint = Theme.accent, modifier = Modifier.size(28.dp))
                    }
                    Column {
                        Text(current?.let { timeText(it.timestamp) } ?: "", style = MaterialTheme.typography.bodyMedium.merge(Tabular))
                        if (useKm && index < distances.size) {
                            Text(fmt(distances[index], 1, "km"), color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text("${index + 1} / ${snapshots.size}", color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular))
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { menu = true }) { Text("${speed.roundToInt()}×") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            for (v in listOf(1.0, 10.0, 60.0, 300.0)) {
                                DropdownMenuItem(text = { Text("${v.roundToInt()}×") }, onClick = { speed = v; menu = false })
                            }
                        }
                    }
                }
            }
        }
    }) {
        item {
            Card {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(meta.profileName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (meta.isDemo) Text("Demo", color = Theme.yellow, style = MaterialTheme.typography.bodySmall)
                    }
                    val info = MaterialTheme.typography.bodyMedium.merge(Tabular)
                    Text(L.recVin(meta.vin ?: L.commonUnknown), color = Theme.secondary, style = info)
                    meta.odometerKm?.let { Text(L.recOdometer(fmt(it, 0, "km")), color = Theme.secondary, style = info) }
                    Text(L.recDuration(durationText(meta.durationSeconds), meta.samples), color = Theme.secondary, style = info)
                    if (totalKm >= 0.1) {
                        Text(if (kmFromSpeed) L.recDistance(fmt(totalKm, 1, "km")) else L.recDistanceOdo(fmt(totalKm, 0, "km")),
                            color = Theme.secondary, style = info)
                    }
                    energyKWh?.let { e ->
                        if (e > 0.05) {
                            Text(L.recEnergy(fmt(e, 2, "kWh")) + (consumption?.let { " · ${fmt(it, 1, "kWh/100 km")}" } ?: ""),
                                color = Theme.secondary, style = info)
                        }
                    }
                }
            }
        }
        charges.forEachIndexed { i, charge ->
            item {
                ChargeCard(charge, onExport = {
                    val file = java.io.File(AppModel.cacheDir, "${meta.id}-charge-${i + 1}.csv")
                    try {
                        file.writeText(ChargeAnalysis.csv(charge))
                        share(context, file)
                    } catch (_: Exception) {}
                }, vin = meta.vin, profileID = meta.profileID, recordingID = meta.id)
            }
        }
        if (current != null) {
            item { HeroCard(current) }
            item { StatRow(current) }
            item {
                // SOC or cell spread over the recording, against kilometres when the car moved,
                // with a marker at the current moment.
                val step = max(1, snapshots.size / 300)
                val start = snapshots.first().timestamp
                fun x(i: Int) = if (useKm) distances.getOrElse(i) { 0.0 } else (snapshots[i].timestamp - start) / 60000.0
                val points = (snapshots.indices step step).mapNotNull { i ->
                    val y = if (showSOC) snapshots[i].socDisplay ?: snapshots[i].soc else snapshots[i].cellDeltaMV
                    y?.let { x(i) to it }
                }
                Card {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (showSOC) (if (useKm) L.recSocOverDistance else L.recSocOverTime) else (if (useKm) L.recDeltaOverDistance else L.recDeltaOverTime),
                                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            SingleChoiceSegmentedButtonRow(Modifier.width(140.dp)) {
                                SegmentedButton(showSOC, { showSOC = true }, SegmentedButtonDefaults.itemShape(0, 2), colors = segmentColors, icon = {}) { Text("SoC") }
                                SegmentedButton(!showSOC, { showSOC = false }, SegmentedButtonDefaults.itemShape(1, 2), colors = segmentColors, icon = {}) { Text("Δ mV") }
                            }
                        }
                        val span = points.lastOrNull()?.first ?: 0.0
                        LineChart(points, if (showSOC) Theme.accent else Theme.high, height = 110.dp, marker = x(index),
                            xLabel = { fmt(it, if (useKm || span < 5) 1 else 0, if (useKm) "km" else "min") })
                    }
                }
            }
            item {
                // Speed, acceleration or altitude on the same axis as the chart above, to see what
                // the battery was doing at the time (a climb, hard acceleration, braking).
                val options = (if (kmFromSpeed) listOf(DriveValue.Speed, DriveValue.Accel) else emptyList()) +
                    (if (heights != null) listOf(DriveValue.Altitude) else emptyList())
                if (options.isNotEmpty()) {
                    val value = if (driveValue in options) driveValue else options.first()
                    val step = max(1, snapshots.size / 300)
                    val start = snapshots.first().timestamp
                    fun x(i: Int) = if (useKm) distances.getOrElse(i) { 0.0 } else (snapshots[i].timestamp - start) / 60000.0
                    val points = (snapshots.indices step step).mapNotNull { i ->
                        val y = when (value) {
                            DriveValue.Speed -> snapshots[i].speedKmh
                            DriveValue.Accel -> accel.getOrNull(i)
                            DriveValue.Altitude -> snapshots[i].altitudeM
                        }
                        y?.let { x(i) to it }
                    }
                    val color = when (value) {
                        DriveValue.Speed -> Theme.low
                        DriveValue.Accel -> Theme.high
                        DriveValue.Altitude -> Theme.cool
                    }
                    Card {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(when (value) {
                                    DriveValue.Speed -> L.detailsSpeed
                                    DriveValue.Accel -> L.recAccel
                                    DriveValue.Altitude -> L.recAltitude
                                }, fontWeight = FontWeight.SemiBold)
                                InfoButton(L.recDriveInfo)
                                Spacer(Modifier.weight(1f))
                                val h = heights
                                if (value == DriveValue.Altitude && h != null) {
                                    Text("↑ ${fmt(h.first, 0, "m")}  ↓ ${fmt(h.second, 0, "m")}", color = Theme.secondary,
                                        style = MaterialTheme.typography.bodySmall.merge(Tabular))
                                }
                            }
                            if (options.size > 1) {
                                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                    options.forEachIndexed { i, option ->
                                        SegmentedButton(option == value, { driveValue = option }, SegmentedButtonDefaults.itemShape(i, options.size),
                                            colors = segmentColors, icon = {}) {
                                            Text(when (option) {
                                                DriveValue.Speed -> "km/h"
                                                DriveValue.Accel -> "m/s²"
                                                DriveValue.Altitude -> "m"
                                            })
                                        }
                                    }
                                }
                            }
                            val span = points.lastOrNull()?.first ?: 0.0
                            LineChart(points, color, height = 110.dp, marker = x(index), includeZero = value != DriveValue.Altitude,
                                zeroLine = value == DriveValue.Accel,
                                xLabel = { fmt(it, if (useKm || span < 5) 1 else 0, if (useKm) "km" else "min") })
                        }
                    }
                }
            }
            if (route.shown) item {
                Card {
                    Text(L.recRoute, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    RouteSketch(route.points, route.km, route.kmAt(index), height = 180.dp)
                }
            }
            item { HeatmapCard(current, pins) }
        } else if (loaded) {
            item { Card { Text(L.recNoData, color = Theme.secondary) } }
        } else {
            item { Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        }
    }
}

private enum class DriveValue { Speed, Accel, Altitude }

object Playback {
    /**
     * Net energy out of the pack (charging and recuperation count negative), from voltage times
     * current. The "energy left" value is no use here: on the ë-C3 the BMS raises its capacity
     * estimate as the pack warms up.
     */
    fun energy(snapshots: List<BatterySnapshot>): Double? {
        var kWh = 0.0
        var any = false
        for ((a, b) in snapshots.zipWithNext()) {
            val dt = (b.timestamp - a.timestamp) / 1000.0
            val pa = a.powerKW ?: continue
            val pb = b.powerKW ?: continue
            if (dt <= 0 || dt >= 30) continue
            kWh += (pa + pb) / 2 * dt / 3600
            any = true
        }
        return if (any) kWh else null
    }
}

/** "Share with position?" for recordings that hold positions; without them is the first choice. */
@Composable
private fun LocationShareDialog(onDismiss: () -> Unit, send: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.recShareLocationTitle) },
        text = { Text(L.recShareLocationInfo) },
        confirmButton = { TextButton(onClick = { send(false) }) { Text(L.recShareWithout) } },
        dismissButton = { TextButton(onClick = { send(true) }) { Text(L.recShareWith, color = Theme.secondary) } },
        containerColor = Theme.card,
    )
}

/**
 * The positions of a recording, for the same route sketch as the arrival forecast ([RouteSketch]).
 * iOS has the same in RecordingsView.swift.
 */
class RecordedRoute(snapshots: List<BatterySnapshot>) {
    val points = mutableListOf<RoutePoint>()
    /** Kilometres along the recorded positions up to each of them. */
    val km = mutableListOf<Double>()
    /** For every sample, the last position at or before it; null before the first. */
    private val latest = mutableListOf<Int?>()

    init {
        var last: Int? = null
        for (s in snapshots) {
            val lat = s.latitude
            val lon = s.longitude
            if (lat != null && lon != null) {
                val p = RoutePoint(lat, lon)
                val q = points.lastOrNull()
                if (q != null) {
                    // Near enough flat between two readings a second or two apart.
                    val dx = (p.lon - q.lon) * cos(p.lat * PI / 180) * 111.32
                    val dy = (p.lat - q.lat) * 110.54
                    km.add(km.last() + sqrt(dx * dx + dy * dy))
                } else {
                    km.add(0.0)
                }
                points.add(p)
                last = points.size - 1
            }
            latest.add(last)
        }
    }

    /** Only worth drawing when the car moved more than a few metres. */
    val shown: Boolean get() = points.size >= 2 && (km.lastOrNull() ?: 0.0) >= 0.05

    /** Kilometres along the route at sample [index]. */
    fun kmAt(index: Int): Double = latest.getOrNull(index)?.let { km[it] } ?: -1.0
}
