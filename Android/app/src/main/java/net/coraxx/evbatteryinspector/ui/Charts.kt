package net.coraxx.evbatteryinspector.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.coraxx.evbatteryinspector.model.fmt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * A small line or dot chart drawn by hand, in the spirit of the Swift Charts used on iOS.
 * The y axis never forces zero in, like `.automatic(includesZero: false)`.
 */
@Composable
fun LineChart(
    points: List<Pair<Double, Double>>,
    color: Color,
    modifier: Modifier = Modifier,
    height: Dp = 130.dp,
    stepped: Boolean = false,
    line: Boolean = true,
    dots: Boolean = false,
    dotRadius: Dp = 2.5.dp,
    marker: Double? = null,
    xLabel: ((Double) -> String)? = null,
    onPick: ((Double?) -> Unit)? = null,
    /** Starts the y axis at zero, so small changes do not look like big swings (charging power). */
    includeZero: Boolean = false,
    /** Draws a line at y = 0 (acceleration: above speeding up, below braking). */
    zeroLine: Boolean = false,
    /** A second series to compare with, drawn as a dashed grey line behind the first on the same axes. */
    compare: List<Pair<Double, Double>> = emptyList(),
    /** Dashed yellow lines at these y values, always within the range (limits). */
    guides: List<Double> = emptyList(),
    /** Draws each dot in this colour instead of [color] (dots outside the limits). */
    dotColor: ((Double) -> Color)? = null,
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Theme.secondary, fontSize = 10.sp, fontFeatureSettings = "tnum")
    var pickModifier: Modifier = Modifier
    if (onPick != null && points.size > 1) {
        pickModifier = Modifier
            .pointerInput(points) {
                detectTapGestures { onPick(xAt(it.x, size.width.toFloat(), 40.dp.toPx(), points)) }
            }
            .pointerInput(points) {
                detectDragGestures(onDragEnd = { onPick(null) }, onDragCancel = { onPick(null) }) { change, _ ->
                    onPick(xAt(change.position.x, size.width.toFloat(), 40.dp.toPx(), points))
                }
            }
    }
    Canvas(modifier.fillMaxWidth().height(height).then(pickModifier)) {
        if (points.isEmpty()) return@Canvas
        val xs = points.map { it.first } + compare.map { it.first }
        val ys = points.map { it.second } + compare.map { it.second } + guides
        var x0 = xs.min()
        var x1 = xs.max()
        if (x1 - x0 < 1e-9) { x0 -= 1; x1 += 1 }
        val (y0, y1, ticks) = niceRange(if (includeZero) minOf(ys.min(), 0.0) else ys.min(), ys.max())

        val left = 40.dp.toPx()
        val bottom = if (xLabel != null) 16.dp.toPx() else 4.dp.toPx()
        val top = 6.dp.toPx()
        val w = size.width - left - 6.dp.toPx()
        val h = size.height - top - bottom
        fun px(x: Double) = left + ((x - x0) / (x1 - x0) * w).toFloat()
        fun py(y: Double) = top + (h - ((y - y0) / (y1 - y0) * h)).toFloat()

        // Grid and y labels
        for (t in ticks) {
            val y = py(t)
            drawLine(Color.White.copy(alpha = 0.08f), Offset(left, y), Offset(left + w, y), 1f)
            val digits = if (ticks.size > 1 && abs(ticks[1] - ticks[0]) < 1) (if (abs(ticks[1] - ticks[0]) < 0.1) 2 else 1) else 0
            val text = measurer.measure(fmt(t, digits), labelStyle)
            drawText(text, topLeft = Offset(left - text.size.width - 6.dp.toPx(), y - text.size.height / 2))
        }
        if (xLabel != null) {
            var previous: String? = null
            for (i in 0..3) {
                val x = x0 + (x1 - x0) * i / 3
                val label = xLabel(x)
                if (label == previous) continue     // short spans would repeat "0 min"
                previous = label
                val text = measurer.measure(label, labelStyle)
                val px = (px(x) - text.size.width / 2).coerceIn(left, size.width - text.size.width)
                drawText(text, topLeft = Offset(px, size.height - text.size.height))
            }
        }

        for (g in guides) {
            drawLine(Theme.yellow.copy(alpha = 0.6f), Offset(left, py(g)), Offset(left + w, py(g)), 1.dp.toPx(),
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
        }
        if (compare.size > 1) {
            val path = Path()
            compare.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(px(x), py(y)) else path.lineTo(px(x), py(y)) }
            drawPath(path, Theme.secondary, style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round,
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
        }
        if (line && points.size > 1) {
            val path = Path()
            points.forEachIndexed { i, (x, y) ->
                if (i == 0) path.moveTo(px(x), py(y))
                else {
                    if (stepped) path.lineTo(px(x), py(points[i - 1].second))
                    path.lineTo(px(x), py(y))
                }
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (dots || !line) {
            for ((x, y) in points) drawCircle(dotColor?.invoke(y) ?: color, dotRadius.toPx(), Offset(px(x), py(y)))
        }
        if (zeroLine && y0 < 0 && y1 > 0) {
            drawLine(Theme.secondary.copy(alpha = 0.5f), Offset(left, py(0.0)), Offset(left + w, py(0.0)), 1f)
        }
        if (marker != null) {
            val mx = px(marker.coerceIn(x0, x1))
            drawLine(Color.White.copy(alpha = 0.7f), Offset(mx, top), Offset(mx, top + h), 1.5f)
        }
    }
}

private fun xAt(px: Float, width: Float, left: Float, points: List<Pair<Double, Double>>): Double {
    val xs = points.map { it.first }
    val x0 = xs.min()
    val x1 = xs.max()
    val t = ((px - left) / max(1f, width - left)).coerceIn(0f, 1f)
    return x0 + (x1 - x0) * t
}

/** Rounded axis range with 3–5 tick values. */
private fun niceRange(lo: Double, hi: Double): Triple<Double, Double, List<Double>> {
    var a = lo
    var b = hi
    if (b - a < 1e-9) {
        val pad = max(abs(a) * 0.01, 0.5)
        a -= pad
        b += pad
    }
    val rough = (b - a) / 3
    val mag = 10.0.pow(floor(log10(rough)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * mag }.first { it >= rough }
    val start = floor(a / step) * step
    val end = ceil(b / step) * step
    val ticks = generateSequence(start) { it + step }.takeWhile { it <= end + step / 2 }.toList()
    return Triple(start, end, ticks)
}
