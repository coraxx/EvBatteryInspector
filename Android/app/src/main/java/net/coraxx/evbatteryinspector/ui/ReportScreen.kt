package net.coraxx.evbatteryinspector.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.EvStation
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.LocalParking
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FindInPage
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.app.ReportSender
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.ReportData
import net.coraxx.evbatteryinspector.model.ReportReason
import net.coraxx.evbatteryinspector.model.ReportSituation
import net.coraxx.evbatteryinspector.model.ReportText
import net.coraxx.evbatteryinspector.model.ReportVerdict
import java.io.File

/** "Report my car": checks the adapter, reads the car once and shows the report before sending. */
@Composable
fun ReportScreen(onBack: () -> Unit) {
    val model = AppModel
    val context = LocalContext.current
    var car by rememberSaveable { mutableStateOf("") }
    var battery by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var preview by rememberSaveable { mutableStateOf(false) }

    val report = model.report
    // For a car without a vehicle file the report is only useful with the car's name.
    val needsCar = model.profileInfo.adapterOnly && car.isBlank()
    if (preview && report != null) {
        // The report with what is in the fields now, so edits after creating it still count.
        ReportPreview(report.copy(car = car, battery = battery, note = note), onBack = { preview = false })
        return
    }

    Screen(L.reportTitle, onBack = onBack) {
        item {
            Section(footer = L.reportHint, info = L.reportInfo) {
                LabeledField(L.reportCar, car, { car = it }, L.reportCarPlaceholder)
                LabeledField(L.reportBattery, battery, { battery = it }, L.reportBatteryPlaceholder)
                TextField(
                    note, { note = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
                    placeholder = { Text(L.reportNotePlaceholder, color = Theme.tertiary) },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Theme.accent, unfocusedIndicatorColor = Color.Transparent),
                )
            }
        }
        item {
            Section(footer = when {
                model.reportRunning -> null
                !model.isConnected -> L.reportConnectFirst
                needsCar -> L.reportCarRequired
                else -> null
            }) {
                if (model.reportRunning) {
                    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = Theme.accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(model.reportStep)
                    }
                } else {
                    val can = model.isConnected && !model.scanRunning && !model.fullScanRunning && !needsCar
                    val color = if (can) Theme.accent else Theme.tertiary
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = can) {
                            model.launch { model.createReport(car, battery, note, appVersion(context)) }
                        }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.FindInPage, null, tint = color)
                        Spacer(Modifier.width(12.dp))
                        Text(L.reportCreate, color = color)
                    }
                }
            }
        }
        if (report != null) {
            item {
                Section(L.reportAdapter) {
                    val verdict = report.verdict
                    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(verdictIcon(verdict), null, tint = verdictColor(verdict))
                        Spacer(Modifier.width(10.dp))
                        Text(verdictText(verdict), color = verdictColor(verdict))
                    }
                    for (reason in report.reasons) {
                        Text(reasonText(reason), Modifier.padding(bottom = 10.dp),
                            color = Theme.secondary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (!model.profileInfo.listenOnly) {
                item { Situations(report) }
            }
            item {
                Section {
                    NavRow(Icons.Outlined.Description, L.reportShow) { preview = true }
                }
            }
        }
    }
}

/** The guided test: the same reading in a few everyday situations. */
@Composable
private fun Situations(report: ReportData) {
    val model = AppModel
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var thorough by rememberSaveable { mutableStateOf(false) }
    // Seconds left before the "rolling" reading starts.
    var countdown by remember { mutableStateOf<Int?>(null) }
    val started = report.situations.any { it.id == "parked" }

    fun read(id: String) {
        scope.launch {
            if (id == "rolling") {
                // Time to put the phone away and start rolling; a vibration says when it is done.
                for (left in 5 downTo 1) {
                    countdown = left
                    delay(1000)
                }
                countdown = null
            }
            model.readSituation(id, thorough)
            if (id == "rolling") haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    Section(L.situationTitle, footer = L.situationHint, info = L.situationInfo) {
        if (model.profileInfo.adapterOnly) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(L.situationThorough)
                    Text(L.situationThoroughHint, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
                }
                Switch(thorough, { thorough = it }, enabled = !model.reportRunning,
                    colors = SwitchDefaults.colors(checkedTrackColor = Theme.accent, checkedThumbColor = Color.White))
            }
        }
        for (id in ReportSituation.ORDER) {
            val done = report.situations.any { it.id == id }
            val running = model.situationRunning == id
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (done) Icons.Default.CheckCircle else situationIcon(id), null, tint = Theme.accent)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(situationTitle(id))
                    val left = countdown
                    when {
                        running -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(12.dp), color = Theme.accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(model.reportStep, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
                        }
                        id == "rolling" && left != null ->
                            Text(L.situationRollIn(left), color = Theme.high, style = MaterialTheme.typography.bodySmall)
                        else -> Text(situationHow(id), color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (running && id == "parked" && thorough && model.profileInfo.adapterOnly) {
                    OutlinedButton(onClick = { model.situationStop = true }, enabled = !model.situationStop) {
                        Text(L.situationStop)
                    }
                } else {
                    OutlinedButton(
                        onClick = { read(id) },
                        enabled = !model.reportRunning && countdown == null && model.isConnected && (id == "parked" || started),
                    ) { Text(if (done) L.situationAgain else L.situationRead) }
                }
            }
        }
    }
}

private fun situationIcon(id: String) = when (id) {
    "heater" -> Icons.Default.LocalFireDepartment
    "charging" -> Icons.Default.EvStation
    "rolling" -> Icons.Default.DirectionsCar
    else -> Icons.Default.LocalParking
}

private fun situationTitle(id: String) = when (id) {
    "heater" -> L.situationHeater
    "charging" -> L.situationCharging
    "rolling" -> L.situationRolling
    else -> L.situationParked
}

private fun situationHow(id: String) = when (id) {
    "heater" -> L.situationHeaterHow
    "charging" -> L.situationChargingHow
    "rolling" -> L.situationRollingHow
    else -> L.situationParkedHow
}

@Composable
private fun LabeledField(label: String, value: String, onChange: (String) -> Unit, placeholder: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(96.dp))
        PlainField(value, onChange, Modifier.weight(1f), placeholder = placeholder)
    }
}

/** The report exactly as it would be sent, with the removed parts highlighted. */
@Composable
private fun ReportPreview(data: ReportData, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val text = remember(data) { ReportText.markdown(data) }
    var confirm by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var issueURL by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

    BackHandler(onBack = onBack)

    Screen(L.reportShow, onBack = onBack, bottom = {
        Column(
            Modifier.fillMaxWidth().background(Theme.card).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (sent) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CheckCircle, null, tint = Theme.accent)
                    Spacer(Modifier.width(8.dp))
                    Text(L.reportSent, color = Theme.accent)
                }
                issueURL?.let { url ->
                    TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, null)
                        Spacer(Modifier.width(8.dp))
                        Text(L.reportOpenIssue)
                    }
                }
            } else if (failure != null) {
                Text(failure!!, color = Theme.red, style = MaterialTheme.typography.bodySmall)
            }
            if (data.demo) {
                Text(L.reportDemoNoSend, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { share(context, file(context.cacheDir, data, text)) }) {
                    Icon(Icons.Default.Share, null)
                    Spacer(Modifier.width(8.dp))
                    Text(L.commonShare)
                }
                Button(onClick = { confirm = true }, enabled = !data.demo && !sending && !sent, colors = accentButton) {
                    Icon(Icons.AutoMirrored.Filled.Send, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (sending) L.reportSending else L.reportSend)
                }
            }
        }
    }) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.VisibilityOff, null, tint = Theme.high)
                Spacer(Modifier.width(8.dp))
                Text(L.reportMasked, color = Theme.high, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            SelectionContainer {
                Text(highlighted(text), Modifier.fillMaxWidth(),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp))
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(L.reportSendConfirm) },
            text = { Text(L.reportSendPublic) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    sending = true
                    failure = null
                    scope.launch {
                        try {
                            issueURL = ReportSender.send(data, appVersion(context))
                            sent = true
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            failure = L.reportSendFailed(e.message ?: e.toString())
                        } finally {
                            sending = false
                        }
                    }
                }) { Text(L.reportSend) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(L.commonCancel) } },
        )
    }
}

private fun file(dir: File, data: ReportData, text: String): File? = try {
    File(dir, "car-report-${data.profileID}.md").apply { writeText(text) }
} catch (e: Exception) {
    null
}

private fun highlighted(text: String): AnnotatedString = buildAnnotatedString {
    append(text)
    var start = text.indexOf(ReportText.MASK)
    while (start >= 0) {
        addStyle(SpanStyle(color = Theme.high, background = Theme.high.copy(alpha = 0.35f)), start, start + ReportText.MASK.length)
        start = text.indexOf(ReportText.MASK, start + ReportText.MASK.length)
    }
}

fun verdictText(verdict: ReportVerdict): String = when (verdict) {
    ReportVerdict.good -> L.reportVerdictGood
    ReportVerdict.limited -> L.reportVerdictLimited
    ReportVerdict.unsuitable -> L.reportVerdictUnsuitable
    ReportVerdict.unknown -> L.reportVerdictUnknown
}

private fun verdictIcon(verdict: ReportVerdict) = when (verdict) {
    ReportVerdict.good -> Icons.Default.CheckCircle
    ReportVerdict.limited -> Icons.Default.Warning
    ReportVerdict.unsuitable -> Icons.Default.Cancel
    ReportVerdict.unknown -> Icons.AutoMirrored.Filled.Help
}

private fun verdictColor(verdict: ReportVerdict): Color = when (verdict) {
    ReportVerdict.good -> Theme.accent
    ReportVerdict.limited -> Theme.high
    ReportVerdict.unsuitable -> Theme.red
    ReportVerdict.unknown -> Theme.secondary
}

fun reasonText(reason: ReportReason): String = when (reason) {
    ReportReason.noAnswer -> L.reportReasonNoAnswer
    ReportReason.noFlowControl -> L.reportReasonNoFlowControl
    ReportReason.adapterErrors -> L.reportReasonAdapterErrors
    ReportReason.slow -> L.reportReasonSlow
    ReportReason.lowVoltage -> L.reportReasonLowVoltage
}
