package net.coraxx.evbatteryinspector.ui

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
import androidx.compose.material3.AlertDialog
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
import net.coraxx.evbatteryinspector.model.RecordingMeta
import net.coraxx.evbatteryinspector.model.drivenDistances
import net.coraxx.evbatteryinspector.model.fmt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The "Aufnahmen" tab: the running session on top, saved recordings below. */
@Composable
fun RecordingsScreen(openHistory: () -> Unit, openRecording: (RecordingMeta) -> Unit) {
    val context = LocalContext.current
    val recordings = AppModel.recordings.recordings
    var confirmDelete by remember { mutableStateOf<RecordingMeta?>(null) }
    Screen("Aufnahmen") {
        item {
            Section("Aktuelle Sitzung") {
                Row(Modifier.fillMaxWidth().clickable(onClick = openHistory).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.ShowChart, null, tint = Theme.accent)
                    Spacer(Modifier.width(12.dp))
                    Text(if (AppModel.history.isEmpty()) "Noch keine Daten" else "Verlauf seit Verbindungsstart")
                }
            }
        }
        item {
            Section("Gespeichert") {
                if (recordings.isEmpty()) {
                    Text("Jede Sitzung wird automatisch aufgenommen und erscheint hier.", color = Theme.secondary,
                        modifier = Modifier.padding(vertical = 10.dp))
                }
                recordings.forEachIndexed { i, meta ->
                    if (i > 0) HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                    RecordingRow(meta, onOpen = { openRecording(meta) },
                        onShare = { share(context, AppModel.recordings.exportFile(meta, AppModel.cacheDir)) },
                        onDelete = { confirmDelete = meta })
                }
            }
        }
    }
    confirmDelete?.let { meta ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Aufnahme löschen?") },
            text = { Text("${dateTimeText(meta.start)} · ${meta.profileName}") },
            confirmButton = {
                TextButton(onClick = { AppModel.recordings.delete(meta); confirmDelete = null }) { Text("Löschen", color = Theme.red) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun RecordingRow(meta: RecordingMeta, onOpen: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val summary = listOfNotNull(
        if (meta.socStart != null && meta.socEnd != null) "${fmt(meta.socStart, 0)} → ${fmt(meta.socEnd, 0)} %" else null,
        meta.distanceKm?.takeIf { it >= 0.1 }?.let { fmt(it, 1, "km") },
        meta.maxDeltaMV?.let { "max. Δ ${fmt(it, 0)} mV" },
    ).joinToString(" · ")
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(dateTimeText(meta.start), fontWeight = FontWeight.SemiBold)
                if (meta.isDemo) Badge("DEMO")
                Spacer(Modifier.weight(1f))
                Text(durationText(meta.durationSeconds), color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular))
            }
            Text(meta.profileName, style = MaterialTheme.typography.bodyMedium)
            Text((listOf(meta.vin ?: "VIN unbekannt") + listOfNotNull(meta.odometerKm?.let { fmt(it, 0, "km") })).joinToString(" · "),
                color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular), maxLines = 1)
            if (summary.isNotEmpty()) {
                Text(summary, color = Theme.secondary, style = MaterialTheme.typography.bodySmall.merge(Tabular), maxLines = 1)
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Mehr", tint = Theme.secondary) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Teilen") }, leadingIcon = { Icon(Icons.Default.Share, null) },
                    onClick = { menu = false; onShare() })
                DropdownMenuItem(text = { Text("Löschen", color = Theme.red) }, leadingIcon = { Icon(Icons.Default.Delete, null, tint = Theme.red) },
                    onClick = { menu = false; onDelete() })
            }
        }
    }
}

/** Replays one recording: the same cards as the live view, driven by a slider. */
@Composable
fun PlaybackScreen(meta: RecordingMeta, onBack: () -> Unit) {
    val context = LocalContext.current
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

    LaunchedEffect(meta.id) {
        val loadedSnapshots = withContext(Dispatchers.IO) { AppModel.recordings.load(meta) }
        snapshots = loadedSnapshots
        distances = drivenDistances(loadedSnapshots)
        kmFromSpeed = loadedSnapshots.any { (it.speedKmh ?: 0.0) > 0 }
        energyKWh = Playback.energy(loadedSnapshots)
        pins = HeatmapPins(loadedSnapshots)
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
        IconButton(onClick = { share(context, AppModel.recordings.exportFile(meta, AppModel.cacheDir)) }) {
            Icon(Icons.Default.Share, "Teilen")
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
                        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Abspielen",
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
                    Text("VIN: ${meta.vin ?: "unbekannt"}", color = Theme.secondary, style = info)
                    meta.odometerKm?.let { Text("Kilometerstand: ${fmt(it, 0, "km")}", color = Theme.secondary, style = info) }
                    Text("Dauer: ${durationText(meta.durationSeconds)} · ${meta.samples} Messpunkte", color = Theme.secondary, style = info)
                    if (totalKm >= 0.1) {
                        Text("Strecke: ${fmt(totalKm, if (kmFromSpeed) 1 else 0, "km")}" + if (kmFromSpeed) "" else " (laut Kilometerstand)",
                            color = Theme.secondary, style = info)
                    }
                    energyKWh?.let { e ->
                        if (e > 0.05) {
                            Text("Energie aus dem Akku: ${fmt(e, 2, "kWh")}" + (consumption?.let { " · ${fmt(it, 1, "kWh/100 km")}" } ?: ""),
                                color = Theme.secondary, style = info)
                        }
                    }
                }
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
                            Text("${if (showSOC) "SoC" else "Zell-Delta"} über ${if (useKm) "Strecke" else "Zeit"}",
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
            item { HeatmapCard(current, pins) }
        } else if (loaded) {
            item { Card { Text("Diese Aufnahme enthält keine lesbaren Daten.", color = Theme.secondary) } }
        } else {
            item { Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        }
    }
}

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
