package net.coraxx.evbatteryinspector.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.app.TripPlanner
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.RoutePoint
import net.coraxx.evbatteryinspector.model.RouteProfile
import net.coraxx.evbatteryinspector.model.fmt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * The arrival forecast on the overview: turn it on, pick a destination, then the charge on arrival
 * with its range, the height profile and a sketch of the route. iOS has the same card in TripCard.swift.
 */
@Composable
fun TripCard() {
    val trip = AppModel.trip
    val context = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { trip.refreshAccess() }
    fun askLocation() = permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))

    Card {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Flag, null, tint = Theme.accent)
                Spacer(Modifier.width(8.dp))
                Text(L.tripTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f))
                InfoButton(L.tripInfo)
            }
            when {
                !trip.enabled -> {
                    Text(L.tripOffHint, color = Theme.secondary, style = MaterialTheme.typography.bodyMedium)
                    ActionButton(Icons.Filled.LocationOn, L.tripTurnOn) { asking = true }
                }
                !trip.hasAccess -> {
                    Text(L.tripLocationDenied, color = Theme.high, style = MaterialTheme.typography.bodyMedium)
                    Row {
                        ActionButton(Icons.Filled.LocationOn, L.tripTurnOn) { askLocation() }
                        TextButton(onClick = {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        }) { Text(L.connectionAltitudeOpenSettings) }
                    }
                }
                else -> when (val state = trip.state) {
                    TripPlanner.State.None -> ActionButton(Icons.Filled.Search, L.tripChoose) { searching = true }
                    TripPlanner.State.Routing -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(color = Theme.accent, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(L.tripRouting, color = Theme.secondary)
                        }
                        trip.destination?.let { Text(it) }
                    }
                    is TripPlanner.State.Failed -> {
                        Text(state.why, color = Theme.high, style = MaterialTheme.typography.bodyMedium)
                        ActionButton(Icons.Filled.Search, L.tripChoose) { searching = true }
                    }
                    TripPlanner.State.Ready -> Ready(trip) { searching = true }
                }
            }
        }
    }

    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(L.tripTitle) },
            text = { Text(L.tripInfo) },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    trip.enabled = true
                    askLocation()
                }) { Text(L.tripTurnOn) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(L.commonCancel) } },
            containerColor = Theme.card,
        )
    }
    if (searching) DestinationSearch { searching = false }
}

@Composable
private fun ActionButton(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(icon, null, tint = Theme.accent)
        Spacer(Modifier.width(6.dp))
        Text(text, color = Theme.accent, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Ready(trip: TripPlanner, choose: () -> Unit) {
    trip.destination?.let { Text(it, maxLines = 2) }
    val r = trip.result
    Row(verticalAlignment = Alignment.Bottom) {
        Column {
            Text(L.tripArrival, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
            Text(r?.let { if (it.soc < 0) "< 0 %" else "≈ " + fmt(it.soc, 0, "%") } ?: "–", fontSize = 34.sp,
                fontWeight = FontWeight.Bold, style = Tabular, color = if (r != null && r.soc < 0) Theme.hot else Color.White)
        }
        if (r != null && r.soc >= 0) {
            Spacer(Modifier.width(10.dp))
            Text("${fmt(maxOf(r.socLow, 0.0), 0)}–${fmt(r.socHigh, 0, "%")}", color = Theme.secondary, style = Tabular,
                modifier = Modifier.padding(bottom = 6.dp))
        }
    }
    if (trip.rerouting) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Theme.secondary)
            Spacer(Modifier.width(8.dp))
            Text(L.tripRerouting, color = Theme.secondary)
        }
    }
    if (r != null && r.soc < 0) Text(L.tripNotEnough, color = Theme.hot)
    val (up, down) = RouteProfile.climb(trip.heights)
    Text("${fmt(max(trip.totalKm - trip.drivenKm, 0.0), 0, "km")} · ${minutesText(trip.minutes)} · ↑ ${fmt(up, 0, "m")} ↓ ${fmt(down, 0, "m")}",
        color = Theme.secondary, style = Tabular)
    HeightProfile(trip.km, trip.heights, trip.drivenKm)
    RouteSketch(trip.points, trip.km, trip.drivenKm)
    Text(L.tripRouteSource + " · " + L.tripHeightsSource, color = Theme.tertiary, style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        ActionButton(Icons.Filled.Search, L.tripOther, choose)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { trip.clear() }) {
            Icon(Icons.Filled.Close, null, tint = Theme.red)
            Spacer(Modifier.width(4.dp))
            Text(L.tripRemove, color = Theme.red)
        }
    }
}

private fun minutesText(minutes: Double): String {
    val m = Math.round(minutes).toInt()
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

/** Height over distance; the part already driven in the accent colour. */
@Composable
private fun HeightProfile(km: List<Double>, heights: List<Double>, drivenKm: Double) {
    if (km.size < 2 || heights.size != km.size) return
    val low = (heights.minOrNull() ?: 0.0) - 20
    val high = (heights.maxOrNull() ?: 0.0) + 20
    Column {
        Row {
            Text(fmt(high, 0, "m"), color = Theme.tertiary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        }
        Canvas(Modifier.fillMaxWidth().height(100.dp)) {
            val total = km.last()
            fun x(k: Double) = (k / total * size.width).toFloat()
            fun y(h: Double) = (size.height - (h - low) / (high - low) * size.height).toFloat()
            for (part in listOf(false, true)) {
                val path = Path()
                var started = false
                var lastX = 0f
                for (i in km.indices) {
                    if (part && km[i] > drivenKm) break
                    if (!started) { path.moveTo(x(km[i]), size.height); started = true }
                    path.lineTo(x(km[i]), y(heights[i]))
                    lastX = x(km[i])
                }
                if (!started) continue
                path.lineTo(lastX, size.height)
                path.close()
                drawPath(path, if (part) Theme.accent.copy(alpha = 0.45f) else Theme.neutral.copy(alpha = 0.7f))
            }
            val at = x(min(drivenKm, total))
            drawLine(Theme.accent, Offset(at, 0f), Offset(at, size.height), strokeWidth = 2.dp.toPx())
        }
        Row {
            Text(fmt(low, 0, "m"), color = Theme.tertiary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(fmt(km.last(), 0, "km"), color = Theme.tertiary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * The route as a line, without a map: north up, the driven part in the accent colour. Also draws
 * the route of a recording, with the moment being played as the driven part.
 */
@Composable
fun RouteSketch(points: List<RoutePoint>, km: List<Double>, drivenKm: Double, height: Dp = 90.dp) {
    if (points.size < 2) return
    Canvas(Modifier.fillMaxWidth().height(height)) {
        val scaleX = cos(points[0].lat * Math.PI / 180)
        val xs = points.map { it.lon * scaleX }
        val ys = points.map { it.lat }
        val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
        val span = maxOf(maxX - minX, maxY - minY, 1e-6)
        val scale = min(size.width, size.height) / span * 0.9
        val offX = (size.width - (maxX - minX) * scale) / 2
        val offY = (size.height - (maxY - minY) * scale) / 2
        fun at(i: Int) = Offset((offX + (xs[i] - minX) * scale).toFloat(), (size.height - offY - (ys[i] - minY) * scale).toFloat())
        val all = Path().apply { moveTo(at(0).x, at(0).y) }
        val done = Path().apply { moveTo(at(0).x, at(0).y) }
        var here = at(0)
        for (i in 1 until points.size) {
            val p = at(i)
            all.lineTo(p.x, p.y)
            if (km[i] <= drivenKm) { done.lineTo(p.x, p.y); here = p }
        }
        val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(all, Theme.neutral, style = stroke)
        drawPath(done, Theme.accent, style = stroke)
        drawCircle(Color.White, 5.dp.toPx(), at(points.size - 1))
        drawCircle(Theme.accent, 6.dp.toPx(), here)
    }
}

/** Search for a destination with the phone's geocoder. */
@Composable
private fun DestinationSearch(close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<TripPlanner.Place>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun search() {
        if (text.isBlank() || busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                results = AppModel.trip.search(text.trim())
            } catch (e: Exception) {
                problem = e.message
            }
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(L.tripChoose) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(L.tripSearch) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                    trailingIcon = {
                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Filled.Search, null, modifier = Modifier.clickable { search() })
                    },
                    modifier = Modifier.fillMaxWidth())
                problem?.let { Text(it, color = Theme.high, style = MaterialTheme.typography.bodySmall) }
                if (results?.isEmpty() == true) Text(L.tripNoResults, color = Theme.secondary)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(results ?: emptyList()) { place ->
                        Column(Modifier.fillMaxWidth().clickable {
                            AppModel.planTrip(place, appVersion(context))
                            close()
                        }.padding(vertical = 8.dp)) {
                            Text(place.title)
                            if (place.subtitle.isNotEmpty()) Text(place.subtitle, color = Theme.secondary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = close) { Text(L.commonCancel) } },
        containerColor = Theme.card,
    )
}
