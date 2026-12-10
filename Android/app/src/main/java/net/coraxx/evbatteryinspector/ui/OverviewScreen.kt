package net.coraxx.evbatteryinspector.ui

import net.coraxx.evbatteryinspector.i18n.L
import androidx.compose.foundation.Canvas
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.outlined.CarRepair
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ElectricCar
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.app.Phase
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.fmt
import kotlin.math.abs

@Composable
fun OverviewScreen(showConnection: () -> Unit, startAdapter: () -> Unit, openReport: () -> Unit) {
    val model = AppModel
    Screen(L.overviewTitle) {
        item { StatusBar(showConnection) }
        val s = model.snapshot
        if (s != null) {
            item { HeroCard(s) }
            if (model.isConnected && model.chargeModeSince != null) item { ChargeModeCard() }
            AppModel.charge?.let { charge ->
                item {
                    ChargeCard(charge, live = true, fallbackCapacity = AppModel.nominalKWh,
                        target = if (model.chargeModeSince != null) model.chargeTarget else null,
                        vin = s.vin, profileID = model.profileID, recordingID = model.recordingID)
                }
            }
            if (model.isConnected && model.chargeModeSince == null) {
                item { TripCard() }
                item { ChargeModeCard() }
            }
            item { StatRow(s) }
            item { HeatmapCard(s, anomalies = model.cellAnomalies) }
        } else if (model.isConnected && model.profileInfo.adapterOnly) {
            item { OtherCarCard(openReport) }
        } else {
            item { EmptyState(showConnection, startAdapter) }
        }
    }
}

/** Starts the charge mode; while it runs, its settings and the end. */
@Composable
private fun ChargeModeCard() {
    val model = AppModel
    val charge = model.charge
    val mark = model.activeChargeMark
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    if (mark == null) {
        Card {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        model.startChargeMode()
                    }, modifier = Modifier.weight(1f, fill = false)) {
                        Icon(Icons.Filled.Bolt, null, tint = Theme.accent)
                        Spacer(Modifier.width(6.dp))
                        Text(L.chargeModeStart, color = Theme.accent, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.weight(1f))
                    InfoButton(L.chargeModeInfo)
                }
                Text(L.chargeModeHint, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        return
    }
    var place by remember(mark.start) { mutableStateOf(mark.place ?: "") }
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Bolt, null, tint = Theme.accent)
                Spacer(Modifier.width(8.dp))
                Text(L.chargeModeTag, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f))
                InfoButton(L.chargeSettingsInfo)
            }
            if (!(charge != null && charge.marked && charge.ongoing)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Theme.accent, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(L.chargeWaiting, color = Theme.secondary, style = MaterialTheme.typography.bodyMedium)
                }
            }
            ChoiceRow(L.chargeTarget, "${model.chargeTarget.toInt()} %",
                listOf(50, 60, 70, 80, 90, 100).map { "$it %" to it.toDouble() }) {
                model.chargeTarget = it
                model.saveSettings()
            }
            ChoiceRow(L.chargeAlarm, if (model.chargeAlarmKW > 0) "< ${model.chargeAlarmKW.toInt()} kW" else L.chargeAlarmOff,
                listOf(L.chargeAlarmOff to 0.0) + listOf(5, 10, 20, 30, 50, 100).map { "< $it kW" to it.toDouble() }) {
                model.chargeAlarmKW = it
                model.saveSettings()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.chargeKind, modifier = Modifier.weight(1f))
                SingleChoiceSegmentedButtonRow(Modifier.width(140.dp)) {
                    listOf("ac", "dc").forEachIndexed { i, kind ->
                        SegmentedButton(mark.kind == kind, { model.setChargeKind(kind) }, SegmentedButtonDefaults.itemShape(i, 2),
                            colors = segmentColors, icon = {}) { Text(kind.uppercase()) }
                    }
                }
            }
            OutlinedTextField(place, {
                place = it
                model.setChargePlace(it)
            }, singleLine = true, label = { Text(L.chargePlace) }, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = { model.endChargeMode() }) {
                Icon(Icons.Filled.StopCircle, null)
                Spacer(Modifier.width(6.dp))
                Text(L.chargeModeEnd, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** A label with the chosen value; tapping opens the choices. */
@Composable
private fun ChoiceRow(label: String, value: String, options: List<Pair<String, Double>>, onPick: (Double) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) { Text(value) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (text, v) ->
                    DropdownMenuItem(text = { Text(text) }, onClick = {
                        onPick(v)
                        open = false
                    })
                }
            }
        }
    }
}

@Composable
private fun StatusBar(showConnection: () -> Unit) {
    val model = AppModel
    val phase = model.phase
    val color = when (phase) {
        Phase.Live -> if (model.isDemo || model.notice != null) Theme.yellow else Theme.accent
        is Phase.Connecting -> Theme.yellow
        is Phase.Failed -> Theme.red
        Phase.Idle -> Color.Gray
    }
    val text = when (phase) {
        Phase.Live -> model.notice ?: if (model.isDemo) L.statusDemo else L.statusLive
        is Phase.Connecting -> phase.step
        is Phase.Failed -> L.statusError
        Phase.Idle -> L.statusIdle
    }
    Row(
        Modifier.fillMaxWidth().background(Theme.card, RoundedCornerShape(50)).clickable(onClick = showConnection)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(text, fontWeight = FontWeight.Medium, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.weight(1f))
        Text(model.profileInfo.name, color = Theme.secondary, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
        Icon(Icons.Default.ChevronRight, null, tint = Theme.tertiary, modifier = Modifier.size(18.dp))
    }
}

/** Connected with "Other car": no values to show, but the car can be reported. */
@Composable
private fun OtherCarCard(openReport: () -> Unit) {
    Card {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(Icons.Outlined.CarRepair, null, tint = Theme.accent, modifier = Modifier.size(48.dp))
            Text(L.overviewOtherTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(L.overviewOtherHint, color = Theme.secondary, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = openReport, colors = accentButton) { Text(L.connectionReport) }
        }
    }
}

@Composable
private fun EmptyState(showConnection: () -> Unit, startAdapter: () -> Unit) {
    val model = AppModel
    Card {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(Icons.Default.ElectricCar, null, tint = Theme.accent, modifier = Modifier.size(48.dp))
            val phase = model.phase
            if (phase is Phase.Connecting) {
                CircularProgressIndicator(color = Theme.accent)
                Text(phase.step, color = Theme.secondary)
            } else {
                Text(L.commonNoData, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                if (phase is Phase.Failed) {
                    Text(phase.why, color = Theme.red, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(L.overviewEmptyHint, Modifier.weight(1f, fill = false),
                            color = Theme.secondary, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                        InfoButton(L.overviewEmptyInfo)
                    }
                }
                Button(onClick = startAdapter, colors = accentButton) { Text(L.overviewConnect) }
                TextButton(onClick = { model.start(demo = true) }) { Text(L.overviewDemo) }
                TextButton(onClick = showConnection) { Text(L.overviewChooseVehicle, color = Theme.secondary) }
            }
        }
    }
}

@Composable
fun HeroCard(snapshot: BatterySnapshot) {
    val soc = snapshot.socDisplay ?: snapshot.soc
    val p = snapshot.powerKW
    // Which way energy flows: a green bolt while energy goes into the pack (charging, or
    // recuperating while the car moves), a white arrow while it comes out.
    val flow: Triple<Boolean, String, Boolean>? = when {
        p == null || abs(p) < 0.05 -> null
        p > 0 -> Triple(false, L.flowDischarging, false)
        else -> Triple(true, if ((snapshot.speedKmh ?: 0.0) > 1) L.flowRegen else L.flowCharging, true)
    }
    Card {
      // Full width, so the ⓘ sits in the card's corner; the values leave room for it.
      Box(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(end = 32.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Box(Modifier.size(118.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(118.dp)) {
                    val stroke = 10.dp.toPx()
                    val inset = stroke / 2
                    val arc = Size(size.width - stroke, size.height - stroke)
                    drawArc(Theme.neutral.copy(alpha = 0.6f), 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(stroke))
                    drawArc(Theme.accent, -90f, (360 * ((soc ?: 0.0) / 100)).toFloat(), false, Offset(inset, inset), arc,
                        style = Stroke(stroke, cap = StrokeCap.Round))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(fmt(soc, 1), fontSize = 28.sp, fontWeight = FontWeight.SemiBold, style = Tabular)
                    Text(if (snapshot.socDisplayIsEstimate) "% SOC ≈" else "% SOC", color = Theme.secondary,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column {
                    val tint = if (flow?.third == true) Theme.accent else Color.White
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (flow != null) {
                            Icon(if (flow.first) Icons.Default.Bolt else Icons.Default.ArrowDownward, null, tint = tint,
                                modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(fmt(p?.let { abs(it) }, 1, "kW"), fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = tint,
                            style = Tabular)
                    }
                    Text(flow?.second ?: L.valuePower, color = Theme.secondary, style = MaterialTheme.typography.labelSmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Small(L.valueVoltage, fmt(snapshot.packVoltage, 1, "V"))
                    Small(L.valueCurrent, fmt(snapshot.current?.let { abs(it) }, 1, "A"))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Small(if (snapshot.sohIsEstimate) L.valueSohEstimate else "SOH", fmt(snapshot.soh, 1, "%"))
                    val bms = snapshot.soc
                    if (bms != null && snapshot.socDisplay != null) Small("SOC BMS", fmt(bms, 1, "%"))
                }
            }
        }
        InfoButton(L.valueOverviewInfo, Modifier.align(Alignment.TopEnd))
      }
    }
}

@Composable
private fun Small(label: String, value: String) {
    Column {
        Text(value, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium.merge(Tabular))
        Text(label, color = Theme.secondary, fontSize = 11.sp)
    }
}

@Composable
fun StatRow(snapshot: BatterySnapshot) {
    val d = snapshot.cellDeltaMV
    val deltaColor = when {
        d == null -> Color.White
        d < 30 -> Theme.accent
        d < 80 -> Theme.yellow
        else -> Theme.red
    }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Tile(Modifier.weight(1f), L.valueCellDelta, fmt(d, 0), "mV", deltaColor)
        Tile(Modifier.weight(1f), L.valueCellMinMax, "${fmt(snapshot.cellMin, 3)} / ${fmt(snapshot.cellMax, 3)}", "V", Color.White)
        Tile(Modifier.weight(1f), L.valueTemperature, "${fmt(snapshot.tempMin, 0)} – ${fmt(snapshot.tempMax, 0)}", "°C", Color.White)
    }
}

@Composable
private fun Tile(modifier: Modifier, title: String, value: String, unit: String, tint: Color) {
    Column(
        modifier.fillMaxHeight().background(Theme.card, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, color = Theme.secondary, fontSize = 11.sp, maxLines = 1)
        Text(value, color = tint, fontWeight = FontWeight.SemiBold, fontSize = if (value.length > 11) 12.sp else 15.sp,
            maxLines = 1, style = Tabular)
        Text(unit, color = Theme.tertiary, fontSize = 11.sp)
    }
}
