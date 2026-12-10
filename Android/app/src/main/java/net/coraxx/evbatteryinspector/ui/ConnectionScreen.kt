package net.coraxx.evbatteryinspector.ui

import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.Manifest
import androidx.compose.material.icons.outlined.CarRepair
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.filled.MedicalServices
import net.coraxx.evbatteryinspector.i18n.L
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.app.Phase
import net.coraxx.evbatteryinspector.vehicles.ProfileInfo

private val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp)

@Composable
fun ConnectionScreen(startAdapter: () -> Unit, askBluetooth: () -> Unit, openReport: () -> Unit, openDiagnostics: () -> Unit, openBackup: () -> Unit, openAbout: () -> Unit, openTour: () -> Unit) {
    val model = AppModel
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.trip.refreshAccess() }
    val context = LocalContext.current
    val phase = model.phase
    val editable = phase == Phase.Idle || phase is Phase.Failed
    val info = model.profileInfo

    Screen(L.connectionTitle) {
        item {
            Section(L.connectionVehicle) {
                Picker(L.connectionProfile, info.name, ProfileInfo.all.map { it.id to it.name }, enabled = editable) {
                    model.profileID = it
                    model.saveSettings()
                }
                Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(info.models, style = MaterialTheme.typography.bodyMedium)
                        if (info.status.text.isNotEmpty()) {
                            Text(info.status.text, color = Theme.yellow, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (info.note.isNotEmpty()) InfoButton(info.note)
                }
                if (info.nominalOptions.isNotEmpty()) {
                    HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            Picker(L.connectionNominalCapacity, "${model.nominalKWh.toInt()} kWh",
                                info.nominalOptions.map { it.toString() to "${it.toInt()} kWh" }) {
                                model.nominalKWh = it.toDouble()
                                model.saveSettings()
                            }
                        }
                        InfoButton(L.connectionNominalCapacityInfo)
                    }
                }
            }
        }
        item {
            val kinds = listOf("bt" to L.adapterClassic, "ble" to L.adapterBle, "wifi" to L.adapterWifi)
            val (hint, more) = when (model.adapterKind) {
                "wifi" -> L.adapterWifiHint to L.adapterWifiInfo
                "ble" -> L.adapterBleHint to L.adapterBleInfoAndroid
                else -> L.adapterClassicHint to L.adapterClassicInfoAndroid
            }
            Section(L.connectionAdapter, footer = hint, info = more) {
                Picker(L.connectionAdapter, kinds.first { it.first == model.adapterKind }.second, kinds, enabled = editable) {
                    model.stopBLEScan()
                    model.adapterKind = it
                    model.saveSettings()
                    model.refreshDevices()
                }
                if (model.adapterKind == "wifi") {
                    HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                    FieldRow(L.connectionAddress, model.wifiHost, KeyboardType.Uri) { model.wifiHost = it; model.saveSettings() }
                    FieldRow(L.connectionPort, model.wifiPort.toString(), KeyboardType.Number) {
                        it.toIntOrNull()?.let { p -> model.wifiPort = p; model.saveSettings() }
                    }
                }
            }
        }
        if (model.adapterKind == "bt") {
            item {
                LaunchedEffect(Unit) {
                    model.refreshDevices()
                    askBluetooth()
                }
                Section(L.pairedTitle, footer = L.pairedHint) {
                    if (!model.bluetoothAllowed) {
                        Text(L.permNearby,
                            color = Theme.secondary, modifier = Modifier.padding(vertical = 10.dp))
                    } else if (model.pairedDevices.isEmpty()) {
                        Text(L.pairedNone, color = Theme.secondary, modifier = Modifier.padding(vertical = 10.dp))
                    }
                    for (device in model.pairedDevices) {
                        val chosen = device.address == model.btAddress
                        Row(Modifier.fillMaxWidth().clickable(enabled = editable) { model.btAddress = device.address; model.saveSettings() }
                            .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (chosen) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked, null,
                                tint = if (chosen) Theme.accent else Theme.tertiary)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(device.name)
                                Text(device.address, style = Mono.copy(fontSize = 11.sp), color = Theme.secondary)
                            }
                        }
                    }
                    Row {
                        TextButton(onClick = { model.refreshDevices() }) {
                            Icon(Icons.Default.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(L.commonRefresh)
                        }
                        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) {
                            Icon(Icons.Default.Bluetooth, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(L.pairedSettings)
                        }
                    }
                }
            }
        }
        if (model.adapterKind == "ble") {
            item {
                LaunchedEffect(Unit) {
                    model.refreshDevices()
                    askBluetooth()
                }
                Section(L.bleTitle, footer = L.bleHint) {
                    model.bleProblem?.let { Text(it, color = Theme.red, modifier = Modifier.padding(vertical = 10.dp)) }
                    if (!model.bluetoothAllowed && model.bleProblem == null) {
                        Text(L.permNearby,
                            color = Theme.secondary, modifier = Modifier.padding(vertical = 10.dp))
                    }
                    val devices = model.bleDevices
                    if (model.bleAddress.isNotEmpty() && devices.none { it.address == model.bleAddress }) {
                        BleRow(model.bleName.ifEmpty { L.bleChosen }, model.bleAddress, null, chosen = true, enabled = false) {}
                    }
                    for (device in devices) {
                        BleRow(device.name, device.address, device.rssi, device.address == model.bleAddress, editable) { model.chooseBLE(device) }
                    }
                    if (model.bleScanning) {
                        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Theme.accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(L.bleSearching, color = Theme.secondary)
                        }
                    } else {
                        TextButton(onClick = { if (model.bluetoothAllowed) model.scanBLE() else askBluetooth() }, enabled = editable) {
                            Icon(Icons.Default.Search, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(L.bleSearch)
                        }
                    }
                }
            }
        }
        item {
            Section(L.connectionTitle, footer = L.connectionReadOnly) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    // The info button sits right after the text, well away from the switch.
                    Text(L.connectionKeepAwake)
                    InfoButton(L.connectionKeepAwakeInfo + "\n\n" + L.connectionBackground)
                    Spacer(Modifier.weight(1f))
                    Switch(model.keepAwake, { model.keepAwake = it; model.saveSettings() },
                        colors = SwitchDefaults.colors(checkedTrackColor = Theme.accent, checkedThumbColor = Color.White))
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.connectionAltitude)
                    InfoButton(L.connectionAltitudeInfo)
                    Spacer(Modifier.weight(1f))
                    Switch(model.recordAltitude, { model.recordAltitude = it; model.saveSettings(); model.updateAltimeter() },
                        enabled = model.altimeterAvailable,
                        colors = SwitchDefaults.colors(checkedTrackColor = Theme.accent, checkedThumbColor = Color.White))
                }
                if (!model.altimeterAvailable) {
                    Text(L.connectionAltitudeNone, color = Theme.secondary, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 6.dp))
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.tripTitle)
                    InfoButton(L.tripInfo)
                    Spacer(Modifier.weight(1f))
                    Switch(model.trip.enabled, {
                        model.trip.enabled = it
                        if (it) locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }, colors = SwitchDefaults.colors(checkedTrackColor = Theme.accent, checkedThumbColor = Color.White))
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.connectionLocation)
                    InfoButton(L.connectionLocationInfo)
                    Spacer(Modifier.weight(1f))
                    Switch(model.recordLocation, {
                        model.recordLocation = it
                        model.saveSettings()
                        model.updateAltimeter()
                        if (it) locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }, colors = SwitchDefaults.colors(checkedTrackColor = Theme.accent, checkedThumbColor = Color.White))
                }
                if ((model.trip.enabled || model.recordLocation) && !model.trip.hasAccess) {
                    Text(L.tripLocationDenied, color = Theme.high, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 6.dp))
                }
                HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                when (phase) {
                    Phase.Idle, is Phase.Failed -> {
                        if (phase is Phase.Failed) Text(phase.why, color = Theme.red, modifier = Modifier.padding(top = 10.dp))
                        ActionRow(Icons.Default.Sensors, L.connectionConnect, onClick = startAdapter)
                        ActionRow(Icons.Default.PlayCircle, L.connectionDemo) { model.start(demo = true) }
                    }
                    is Phase.Connecting -> {
                        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(phase.step)
                        }
                        ActionRow(null, L.commonCancel, Theme.red) { model.stop() }
                    }
                    Phase.Live -> {
                        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CheckCircle, null, tint = Theme.accent)
                            Spacer(Modifier.width(10.dp))
                            Text(if (model.isDemo) L.connectionDemoRunning else L.connectionConnected, color = Theme.accent)
                        }
                        ActionRow(null, L.connectionDisconnect, Theme.red) { model.stop() }
                    }
                }
            }
        }
        item {
            Section {
                NavRow(Icons.Outlined.CarRepair, L.connectionReport, openReport)
                HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                NavRow(Icons.Default.MedicalServices, L.connectionDiagnostics, openDiagnostics)
                HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                NavRow(Icons.Outlined.Backup, L.backupTitle, openBackup)
                HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                NavRow(Icons.Outlined.TouchApp, L.tourOpen, openTour)
                HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                NavRow(Icons.Outlined.Info, L.connectionAbout, openAbout)
            }
        }
    }
}

@Composable
fun NavRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Theme.accent)
        Spacer(Modifier.width(12.dp))
        Text(text, Modifier.weight(1f))
        Icon(Icons.Default.ChevronRight, null, tint = Theme.tertiary)
    }
}

@Composable
private fun ActionRow(icon: ImageVector?, text: String, color: Color = Theme.accent, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, null, tint = color)
            Spacer(Modifier.width(12.dp))
        }
        Text(text, color = color)
    }
}

/** A row with the current choice that opens a menu, like an iOS menu picker. */
@Composable
fun Picker(label: String, value: String, options: List<Pair<String, String>>, enabled: Boolean = true, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { open = true }.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Text(value, color = if (enabled) Theme.accent else Theme.secondary, textAlign = TextAlign.End)
            Icon(Icons.Default.UnfoldMore, null, tint = if (enabled) Theme.accent else Theme.tertiary, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((key, title) in options) {
                DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onPick(key) })
            }
        }
    }
}

@Composable
private fun FieldRow(label: String, value: String, keyboard: KeyboardType, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(110.dp))
        PlainField(value, onChange, Modifier.weight(1f), keyboard = keyboard)
    }
}

@Composable
fun PlainField(
    value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "",
    keyboard: KeyboardType = KeyboardType.Ascii, caps: Boolean = false, mono: Boolean = false,
) {
    TextField(
        value, onChange, modifier, singleLine = true,
        placeholder = { Text(placeholder, color = Theme.tertiary) },
        textStyle = if (mono) Mono else LocalTextStyleDefault,
        keyboardOptions = KeyboardOptions(
            capitalization = if (caps) KeyboardCapitalization.Characters else KeyboardCapitalization.None,
            autoCorrectEnabled = false, keyboardType = keyboard),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            disabledContainerColor = Color.Transparent, focusedIndicatorColor = Theme.accent, unfocusedIndicatorColor = Theme.neutral),
    )
}

private val LocalTextStyleDefault = TextStyle(fontSize = 15.sp)

/** Raw access for finding out what an unknown car answers: terminal, scans and the log. */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val model = AppModel
    val context = LocalContext.current
    var command by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    val info = model.profileInfo
    var protocolNumber by remember { mutableStateOf(info.scanProtocol) }
    var tx by remember { mutableStateOf(info.scanTx.ifEmpty { "6B4" }) }
    var rx by remember { mutableStateOf(info.scanRx.ifEmpty { "694" }) }
    var from by remember { mutableStateOf("D400") }
    var to by remember { mutableStateOf("D4FF") }

    Screen(L.diagTitle, onBack = onBack) {
        item {
            Section(L.diagExplore, footer = L.diagExploreHint, info = L.diagExploreInfo) {
                if (model.fullScanRunning) {
                    Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(model.scanPhase, fontWeight = FontWeight.SemiBold)
                        LinearProgressIndicator({ model.scanProgress.toFloat() }, Modifier.fillMaxWidth(), color = Theme.accent)
                        Text(L.diagHitsSoFar(model.scanResults.size), color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
                    }
                    ActionRow(null, L.commonCancel, Theme.red) { model.cancelScan() }
                } else {
                    val can = model.isConnected && !model.scanRunning
                    ActionRow(Icons.Default.Search, L.diagFullScan, if (can) Theme.accent else Theme.tertiary) {
                        if (can) model.launch { model.fullScan() }
                    }
                    val next = model.extendedScanNext
                    val label = when {
                        next == 0 -> L.diagExtended
                        next <= 0xFFFF -> L.diagExtendedContinue(String.format("%04X", next))
                        else -> L.diagExtendedDone
                    }
                    val canExtended = can && next <= 0xFFFF
                    ActionRow(Icons.Default.Sensors, label, if (canExtended) Theme.accent else Theme.tertiary) {
                        if (canExtended) model.launch { model.extendedScan() }
                    }
                    if (next > 0) {
                        ActionRow(null, L.diagExtendedRestart, Theme.red) { model.extendedScanNext = 0; model.saveSettings() }
                    }
                }
            }
        }
        item {
            Section(footer = if (model.isConnected || model.pollingPaused) L.diagPauseHint else L.diagConnectFirst) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.diagPause, Modifier.weight(1f))
                    Switch(model.pollingPaused, { model.pollingPaused = it }, enabled = !model.fullScanRunning,
                        colors = SwitchDefaults.colors(checkedTrackColor = Theme.accent, checkedThumbColor = Color.White))
                }
            }
        }
        item {
            Section(L.diagTerminal) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlainField(command, { command = it }, Modifier.weight(1f), L.diagTerminalPlaceholder, caps = true, mono = true)
                    TextButton(onClick = { val text = command; model.launch { output = model.terminal(text) } },
                        enabled = command.isNotEmpty() && model.pollingPaused) { Text(L.diagSend) }
                }
                if (output.isNotEmpty()) Text(output, style = Mono, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
        item {
            Section(L.diagScanner, footer = L.diagScannerHint) {
                FieldRow2(L.diagProtocol, protocolNumber) { protocolNumber = it }
                FieldRow2(L.diagTx, tx) { tx = it }
                FieldRow2(L.diagRx, rx) { rx = it }
                FieldRow2(L.diagFrom, from) { from = it }
                FieldRow2(L.diagTo, to) { to = it }
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (start in listOf("D400", "D800", "F100")) {
                        OutlinedButton(onClick = { from = start; to = start.take(2) + "FF" }) { Text(start, fontSize = 12.sp) }
                    }
                    OutlinedButton(onClick = { from = "D000"; to = "DFFF" }) { Text(L.diagAllD, fontSize = 12.sp) }
                }
                when {
                    model.fullScanRunning -> Text(L.diagFullScanRunning, color = Theme.secondary, modifier = Modifier.padding(vertical = 10.dp))
                    model.scanRunning -> {
                        LinearProgressIndicator({ model.scanProgress.toFloat() }, Modifier.fillMaxWidth().padding(vertical = 10.dp), color = Theme.accent)
                        ActionRow(null, L.diagCancelScan, Theme.red) { model.cancelScan() }
                    }
                    else -> {
                        val ok = model.pollingPaused
                        ActionRow(null, L.diagScanIds, if (ok) Theme.accent else Theme.tertiary) {
                            val a = from.toIntOrNull(16)
                            val b = to.toIntOrNull(16)
                            if (ok && a != null && b != null) model.launch { model.scanIdentifiers(protocolNumber, tx, rx, a, b) }
                        }
                        ActionRow(null, L.diagScanUnits, if (ok) Theme.accent else Theme.tertiary) {
                            if (ok) model.launch { model.scanControlUnits(protocolNumber) }
                        }
                    }
                }
            }
        }
        if (model.scanResults.isNotEmpty()) {
            item {
                Section(L.diagHits(model.scanResults.size)) {
                    for (line in model.scanResults.toList()) Text(line, style = Mono.copy(fontSize = 11.sp), modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
        item {
            Section(L.diagLog, footer = L.diagLogHintAndroid) {
                model.logFile?.let { file ->
                    ActionRow(Icons.Default.Share, L.diagShareLog) { share(context, file) }
                }
                for (line in model.logTail.takeLast(40)) {
                    Text(line, style = Mono.copy(fontSize = 10.sp), maxLines = 3, modifier = Modifier.padding(vertical = 1.dp))
                }
            }
        }
    }
}

@Composable
private fun FieldRow2(label: String, value: String, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(150.dp))
        PlainField(value, { onChange(it.uppercase()) }, Modifier.weight(1f), caps = true, mono = true)
    }
}

@Composable
private fun BleRow(name: String, address: String, rssi: Int?, chosen: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(if (chosen) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked, null,
            tint = if (chosen) Theme.accent else Theme.tertiary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name)
            Text(address, style = Mono.copy(fontSize = 11.sp), color = Theme.secondary)
        }
        if (rssi != null) Text(L.bleSignal(rssi), style = Tabular, color = Theme.tertiary)
    }
}

/** Version name and build number, e.g. "2026.12.0 (32)". */
fun appVersion(context: android.content.Context): String = try {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    "${info.versionName} (${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)})"
} catch (_: Exception) {
    "?"
}
