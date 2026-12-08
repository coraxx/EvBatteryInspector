package net.coraxx.evbatteryinspector.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.ChargeSession
import net.coraxx.evbatteryinspector.model.fmt
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One charge: key numbers, the charging curve over the state of charge and, while it runs, the
 * estimated time to 80 and 100 %. Shown live on the overview and for every charge found in a
 * recording. iOS has the same card in ChargeCard.swift.
 */
@Composable
fun ChargeCard(
    session: ChargeSession,
    live: Boolean = false,
    /** Usable capacity to estimate times with when the car does not report one. */
    fallbackCapacity: Double? = null,
    onExport: (() -> Unit)? = null,
    /** Ends the charge mode; shown while a charge-mode charge runs. */
    onEnd: (() -> Unit)? = null,
) {
    var curve by remember { mutableIntStateOf(0) }   // 0 power, 1 temperature, 2 cell spread
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Bolt, null, tint = Theme.accent)
                Spacer(Modifier.width(8.dp))
                Text(if (!live) L.chargeTitle else if (session.waiting) L.chargeWaiting else if (session.ongoing) L.chargeNow else L.chargeFinished,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                InfoButton(L.chargeInfo)
            }
            val range = "${timeShort(session.start)} – ${timeShort(session.end)}" +
                if (session.marked) " · ${L.chargeModeTag}" else ""
            Text(if (!live && session.ongoing) "$range · ${L.chargeCutOff}" else range,
                color = Theme.secondary, style = MaterialTheme.typography.bodyMedium)

            StatPair(L.chargeDuration, durationText(session.duration), L.chargeEnergy, fmt(session.energyKWh, 2, "kWh"))
            StatPair(L.chargeAverage, fmt(session.averageKW, 1, "kW"), L.chargePeak, fmt(session.maxKW, 1, "kW"))
            StatPair(L.valueSoc, "${fmt(session.socStart, 0)} → ${fmt(session.socEnd, 0, "%")}",
                L.valueTemperature, "${fmt(session.tempStart, 0)} → ${fmt(session.tempEnd, 0, "°C")}")

            if (live && session.ongoing) {
                val to80 = session.minutesTo(80.0, fallbackCapacity)
                val to100 = session.minutesTo(100.0, fallbackCapacity)
                if (to80 != null || to100 != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        StatPair(L.chargeTo("80 %"), to80?.let { "≈ " + minutesText(it) } ?: "–",
                            L.chargeTo("100 %"), to100?.let { "≈ " + minutesText(it) } ?: "–")
                        Text(L.chargeEstimate, color = Theme.tertiary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.chargeCurve, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                SingleChoiceSegmentedButtonRow(Modifier.width(190.dp)) {
                    listOf("kW", "°C", "Δ mV").forEachIndexed { i, label ->
                        SegmentedButton(curve == i, { curve = i }, SegmentedButtonDefaults.itemShape(i, 3),
                            colors = segmentColors, icon = {}) { Text(label) }
                    }
                }
            }
            // Charging power, warmest sensor or cell spread against the state of charge.
            val step = max(1, session.points.size / 400)
            val points = (session.points.indices step step).mapNotNull { i ->
                val p = session.points[i]
                val soc = p.soc ?: return@mapNotNull null
                val y = when (curve) {
                    0 -> p.powerKW?.let { max(0.0, -it) }
                    1 -> p.tempMax
                    else -> p.deltaMV
                }
                y?.let { soc to it }
            }
            if (points.size < 2) {
                Text(L.commonNoValues, color = Theme.secondary, style = MaterialTheme.typography.bodyMedium)
            } else {
                LineChart(points, when (curve) { 0 -> Theme.accent; 1 -> Theme.high; else -> Theme.low }, height = 150.dp,
                    xLabel = { fmt(it, 0, "%") }, includeZero = curve == 0)
            }

            if (onExport != null) {
                TextButton(onClick = onExport) {
                    Icon(Icons.Filled.TableChart, null)
                    Spacer(Modifier.width(6.dp))
                    Text(L.chargeExport)
                }
            }
            if (onEnd != null && live && session.marked && session.ongoing) {
                TextButton(onClick = onEnd) {
                    Icon(Icons.Filled.StopCircle, null)
                    Spacer(Modifier.width(6.dp))
                    Text(L.chargeModeEnd, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun StatPair(label1: String, value1: String, label2: String, value2: String) {
    Row(Modifier.fillMaxWidth()) {
        Stat(label1, value1, Modifier.weight(1f))
        Stat(label2, value2, Modifier.weight(1f))
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
        Text(value, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium.merge(Tabular))
    }
}

private fun minutesText(minutes: Double): String {
    val m = minutes.roundToInt()
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

private fun timeShort(ms: Long): String =
    java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
