package net.coraxx.evbatteryinspector.ui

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
fun ConnectionScreen(startAdapter: () -> Unit, askBluetooth: () -> Unit, openDiagnostics: () -> Unit) {
    val model = AppModel
    val context = LocalContext.current
    val phase = model.phase
    val editable = phase == Phase.Idle || phase is Phase.Failed
    val info = model.profileInfo

    Screen("Verbindung") {
        item {
            Section("Fahrzeug") {
                Picker("Profil", info.name, ProfileInfo.all.map { it.id to it.name }, enabled = editable) {
                    model.profileID = it
                    model.saveSettings()
                }
                Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(info.models, style = MaterialTheme.typography.bodyMedium)
                    Text(info.status.text, color = Theme.yellow, style = MaterialTheme.typography.bodySmall)
                    if (info.note.isNotEmpty()) Text(info.note, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
                }
                if (info.nominalOptions.isNotEmpty()) {
                    HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                    Picker("Nennkapazität (netto)", "${model.nominalKWh.toInt()} kWh",
                        info.nominalOptions.map { it.toString() to "${it.toInt()} kWh" }) {
                        model.nominalKWh = it.toDouble()
                        model.saveSettings()
                    }
                }
            }
        }
        item {
            val kinds = listOf("bt" to "Bluetooth (klassisch)", "ble" to "Bluetooth LE", "wifi" to "WLAN")
            Section("Adapter", footer = when (model.adapterKind) {
                "wifi" -> "Für WLAN-Adapter, z. B. Vgate iCar Pro WiFi. Das Handy muss mit dem WLAN des Adapters verbunden sein. Die meisten Adapter nutzen 192.168.0.10 und Port 35000."
                "ble" -> "Für Adapter mit Bluetooth Low Energy, z. B. Vgate iCar Pro BLE, OBDLink CX, Veepeak BLE oder vLinker. Sie werden nicht in den Android-Einstellungen gekoppelt, sondern hier gesucht."
                else -> "Für klassische Bluetooth-Adapter, z. B. OBDLink MX+, OBDLink LX oder ELM327-Dongles. Sie werden zuerst in den Android-Bluetooth-Einstellungen gekoppelt."
            }) {
                Picker("Adapter", kinds.first { it.first == model.adapterKind }.second, kinds, enabled = editable) {
                    model.stopBLEScan()
                    model.adapterKind = it
                    model.saveSettings()
                    model.refreshDevices()
                }
                if (model.adapterKind == "wifi") {
                    HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                    FieldRow("Adresse", model.wifiHost, KeyboardType.Uri) { model.wifiHost = it; model.saveSettings() }
                    FieldRow("Port", model.wifiPort.toString(), KeyboardType.Number) {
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
                Section("Gekoppelte Geräte",
                    footer = "Den Bluetooth-Dongle zuerst in den Android-Bluetooth-Einstellungen koppeln (beim OBDLink den Knopf am Dongle drücken; viele andere nutzen die PIN 1234 oder 0000). Hier dann das Gerät antippen, das die App nutzen soll.") {
                    if (!model.bluetoothAllowed) {
                        Text("Die App braucht die Berechtigung „Geräte in der Nähe“, um gekoppelte Geräte zu sehen.",
                            color = Theme.secondary, modifier = Modifier.padding(vertical = 10.dp))
                    } else if (model.pairedDevices.isEmpty()) {
                        Text("Keine gekoppelten Geräte", color = Theme.secondary, modifier = Modifier.padding(vertical = 10.dp))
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
                            Icon(Icons.Default.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Aktualisieren")
                        }
                        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) {
                            Icon(Icons.Default.Bluetooth, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Bluetooth-Einstellungen")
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
                Section("Bluetooth-LE-Adapter",
                    footer = "Dongle einstecken, Zündung an, dann suchen. Adapter mit OBD-typischem Namen stehen oben. Das Gerät antippen, das die App nutzen soll.") {
                    model.bleProblem?.let { Text(it, color = Theme.red, modifier = Modifier.padding(vertical = 10.dp)) }
                    if (!model.bluetoothAllowed && model.bleProblem == null) {
                        Text("Die App braucht die Berechtigung „Geräte in der Nähe“, um Adapter zu finden.",
                            color = Theme.secondary, modifier = Modifier.padding(vertical = 10.dp))
                    }
                    val devices = model.bleDevices
                    if (model.bleAddress.isNotEmpty() && devices.none { it.address == model.bleAddress }) {
                        BleRow(model.bleName.ifEmpty { "Adapter" }, model.bleAddress, null, chosen = true, enabled = false) {}
                    }
                    for (device in devices) {
                        BleRow(device.name, device.address, device.rssi, device.address == model.bleAddress, editable) { model.chooseBLE(device) }
                    }
                    if (model.bleScanning) {
                        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Theme.accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Suche läuft …", color = Theme.secondary)
                        }
                    } else {
                        TextButton(onClick = { if (model.bluetoothAllowed) model.scanBLE() else askBluetooth() }, enabled = editable) {
                            Icon(Icons.Default.Search, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Nach Adaptern suchen")
                        }
                    }
                }
            }
        }
        item {
            Section("Verbindung",
                footer = "„Bildschirm anlassen“ verhindert die automatische Sperre, solange die App verbunden ist. Bei einem Scan bleibt der Bildschirm immer an. Die App nimmt auch bei gesperrtem Bildschirm oder in einer anderen App weiter auf (Hinweis in der Benachrichtigungsleiste). Die App liest nur; sie löscht keine Fehler und schreibt nichts ins Fahrzeug.") {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Bildschirm anlassen", Modifier.weight(1f))
                    Switch(model.keepAwake, { model.keepAwake = it; model.saveSettings() },
                        colors = SwitchDefaults.colors(checkedTrackColor = Theme.accent, checkedThumbColor = Color.White))
                }
                HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                when (phase) {
                    Phase.Idle, is Phase.Failed -> {
                        if (phase is Phase.Failed) Text(phase.why, color = Theme.red, modifier = Modifier.padding(top = 10.dp))
                        ActionRow(Icons.Default.Sensors, "Mit Adapter verbinden", onClick = startAdapter)
                        ActionRow(Icons.Default.PlayCircle, "Demo starten") { model.start(demo = true) }
                    }
                    is Phase.Connecting -> {
                        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(phase.step)
                        }
                        ActionRow(null, "Abbrechen", Theme.red) { model.stop() }
                    }
                    Phase.Live -> {
                        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CheckCircle, null, tint = Theme.accent)
                            Spacer(Modifier.width(10.dp))
                            Text(if (model.isDemo) "Demo läuft" else "Verbunden", color = Theme.accent)
                        }
                        ActionRow(null, "Trennen", Theme.red) { model.stop() }
                    }
                }
            }
        }
        item {
            Section("Werkzeuge") {
                Row(Modifier.fillMaxWidth().clickable(onClick = openDiagnostics).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Diagnose und Scanner", Modifier.weight(1f))
                    Icon(Icons.Default.ChevronRight, null, tint = Theme.tertiary)
                }
            }
        }
        item {
            Section("App") { LabeledRow("Version", appVersion(context)) }
        }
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

    Screen("Diagnose", onBack = onBack) {
        item {
            Section("Unbekanntes Fahrzeug erkunden",
                footer = "Der Komplett-Scan sucht alle Steuergeräte und fragt Batterie und Fahrzeugsteuerung im üblichen Bereich ab (etwa 15 Minuten). Der erweiterte Scan fragt die Fahrzeugsteuerung vollständig ab (etwa 70 Minuten); er merkt sich seine Position und lässt sich fortsetzen. Zündung an und App geöffnet lassen. Nur lesend.") {
                if (model.fullScanRunning) {
                    Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(model.scanPhase, fontWeight = FontWeight.SemiBold)
                        LinearProgressIndicator({ model.scanProgress.toFloat() }, Modifier.fillMaxWidth(), color = Theme.accent)
                        Text("${model.scanResults.size} Treffer bisher", color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
                    }
                    ActionRow(null, "Abbrechen", Theme.red) { model.cancelScan() }
                } else {
                    val can = model.isConnected && !model.scanRunning
                    ActionRow(Icons.Default.Search, "Komplett-Scan starten", if (can) Theme.accent else Theme.tertiary) {
                        if (can) model.launch { model.fullScan() }
                    }
                    val next = model.extendedScanNext
                    val label = when {
                        next == 0 -> "Erweiterter Scan Fahrzeugsteuerung"
                        next <= 0xFFFF -> String.format("Erweiterten Scan fortsetzen (ab %04X)", next)
                        else -> "Erweiterter Scan abgeschlossen"
                    }
                    val canExtended = can && next <= 0xFFFF
                    ActionRow(Icons.Default.Sensors, label, if (canExtended) Theme.accent else Theme.tertiary) {
                        if (canExtended) model.launch { model.extendedScan() }
                    }
                    if (next > 0) {
                        ActionRow(null, "Erweiterten Scan von vorn beginnen", Theme.red) { model.extendedScanNext = 0; model.saveSettings() }
                    }
                }
            }
        }
        item {
            Section(footer = if (model.isConnected || model.pollingPaused) "Terminal und Scanner brauchen eine pausierte Live-Abfrage."
                else "Erst unter „Verbindung“ verbinden.") {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Live-Abfrage pausieren", Modifier.weight(1f))
                    Switch(model.pollingPaused, { model.pollingPaused = it }, enabled = !model.fullScanRunning,
                        colors = SwitchDefaults.colors(checkedTrackColor = Theme.accent, checkedThumbColor = Color.White))
                }
            }
        }
        item {
            Section("Terminal") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlainField(command, { command = it }, Modifier.weight(1f), "z. B. ATRV oder 22D410", caps = true, mono = true)
                    TextButton(onClick = { val text = command; model.launch { output = model.terminal(text) } },
                        enabled = command.isNotEmpty() && model.pollingPaused) { Text("Senden") }
                }
                if (output.isNotEmpty()) Text(output, style = Mono, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
        item {
            Section("Scanner", footer = "Der Scan fragt nur lesend ab, welche Datenpunkte das Steuergerät kennt. Die Treffer landen auch im Protokoll.") {
                FieldRow2("Protokoll (ATSP)", protocolNumber) { protocolNumber = it }
                FieldRow2("Anfrage-Adresse", tx) { tx = it }
                FieldRow2("Antwort-Adresse", rx) { rx = it }
                FieldRow2("Bereich von", from) { from = it }
                FieldRow2("Bereich bis", to) { to = it }
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (start in listOf("D400", "D800", "F100")) {
                        OutlinedButton(onClick = { from = start; to = start.take(2) + "FF" }) { Text(start, fontSize = 12.sp) }
                    }
                    OutlinedButton(onClick = { from = "D000"; to = "DFFF" }) { Text("Alles D…", fontSize = 12.sp) }
                }
                when {
                    model.fullScanRunning -> Text("Komplett-Scan läuft …", color = Theme.secondary, modifier = Modifier.padding(vertical = 10.dp))
                    model.scanRunning -> {
                        LinearProgressIndicator({ model.scanProgress.toFloat() }, Modifier.fillMaxWidth().padding(vertical = 10.dp), color = Theme.accent)
                        ActionRow(null, "Scan abbrechen", Theme.red) { model.cancelScan() }
                    }
                    else -> {
                        val ok = model.pollingPaused
                        ActionRow(null, "Datenpunkte scannen", if (ok) Theme.accent else Theme.tertiary) {
                            val a = from.toIntOrNull(16)
                            val b = to.toIntOrNull(16)
                            if (ok && a != null && b != null) model.launch { model.scanIdentifiers(protocolNumber, tx, rx, a, b) }
                        }
                        ActionRow(null, "Steuergeräte suchen (ca. 1 min)", if (ok) Theme.accent else Theme.tertiary) {
                            if (ok) model.launch { model.scanControlUnits(protocolNumber) }
                        }
                    }
                }
            }
        }
        if (model.scanResults.isNotEmpty()) {
            item {
                Section("Treffer (${model.scanResults.size})") {
                    for (line in model.scanResults.toList()) Text(line, style = Mono.copy(fontSize = 11.sp), modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
        item {
            Section("Protokoll", footer = "Alle Protokolle liegen auf dem Handy unter Android/data/net.coraxx.evbatteryinspector/files (per USB oder adb erreichbar).") {
                model.logFile?.let { file ->
                    ActionRow(Icons.Default.Share, "Protokoll teilen") { share(context, file) }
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
        if (rssi != null) Text("$rssi dBm", style = Tabular, color = Theme.tertiary)
    }
}

/** Version name and build number, e.g. "1.8 (30)". */
private fun appVersion(context: android.content.Context): String = try {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    "${info.versionName} (${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)})"
} catch (_: Exception) {
    "?"
}
