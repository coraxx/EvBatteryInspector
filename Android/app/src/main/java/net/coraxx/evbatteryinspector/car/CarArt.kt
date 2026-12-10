package net.coraxx.evbatteryinspector.car

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.ui.HeatmapMode
import net.coraxx.evbatteryinspector.ui.HeatmapScale
import net.coraxx.evbatteryinspector.ui.mix
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Android Auto only shows Google's templates, so the app's own look comes in as images: the
 * same gauges as on CarPlay (`CarPlayArtwork.swift`), drawn on a canvas in the car's light or
 * dark style.
 */
class CarArt(val dark: Boolean) {
    private val primary = if (dark) 0xFFFFFFFF.toInt() else 0xFF1C1C1E.toInt()
    private val secondary = if (dark) 0x99FFFFFF.toInt() else 0x993C3C43.toInt()
    private val track = if (dark) 0x24FFFFFF else 0x14000000

    private fun render(size: Int, draw: Canvas.(Float) -> Unit): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).draw(size.toFloat())
        return bitmap
    }

    // Cards

    fun socCard(size: Int, soc: Double?, charging: Boolean) = render(size) { full ->
        val side = full * 0.84f
        val line = side * 0.11f
        val value = ((soc ?: 0.0) / 100).coerceIn(0.0, 1.0).toFloat()
        val tint = CarPalette.soc(soc ?: 0.0)
        ring(full, side, line, 0f, 360f, track)
        if (value > 0) ring(full, side, line, -90f, 360f * value, tint.toArgb(), glow = true)
        val c = full / 2
        if (charging) symbol(Icons.Filled.Bolt, c, c - side * 0.24f, side * 0.17f, CarPalette.charge.toArgb())
        val number = soc?.roundToInt()?.toString() ?: "–"
        textPair(number, side * 0.32f, "%", side * 0.14f, c, c + side * 0.11f)
    }

    /**
     * A three-quarter arc centred on zero: charging fills to the left in green, driving fills
     * to the right in amber.
     */
    fun powerCard(size: Int, kW: Double?) = render(size) { full ->
        val side = full * 0.84f
        val line = side * 0.11f
        val power = kW ?: 0.0
        val fraction = min(abs(power) / 80.0, 1.0).toFloat()
        val charging = power < -0.05
        val idle = abs(power) < 0.05
        val tint = if (charging) CarPalette.charge else if (idle) CarPalette.gray else CarPalette.drain
        // The arc runs from 135° to 405°; zero sits at the top (270°).
        ring(full, side, line, 135f, 270f, track)
        if (fraction > 0) {
            val sweep = 135f * fraction
            ring(full, side, line, if (charging) 270f - sweep else 270f, sweep, tint.toArgb(), glow = true)
        }
        val c = full / 2
        fill(primary and 0x80FFFFFF.toInt()).let { p ->
            drawRoundRect(RectF(c - line * 0.09f, c - side / 2 - line * 0.62f, c + line * 0.09f, c - side / 2 + line * 0.62f),
                line * 0.09f, line * 0.09f, p)
        }
        val number = kW?.let { NumberFormat.getNumberInstance().apply {
            maximumFractionDigits = if (abs(it) < 10) 1 else 0
            minimumFractionDigits = maximumFractionDigits
        }.format(abs(it)) } ?: "–"
        text(number, c, c + side * 0.10f, side * 0.27f, primary, bold = true)
        text("kW", c, c + side * 0.24f, side * 0.12f, secondary, bold = true)
        val icon = if (charging) Icons.Filled.Bolt else if (idle) Icons.Filled.Pause else Icons.Filled.DirectionsCar
        symbol(icon, c, c + side * 0.40f, side * 0.13f, tint.toArgb())
    }

    /** A thermometer from −10 to 50 °C, filled up to the warmest sensor, with a tick at the coldest. */
    fun temperatureCard(size: Int, low: Double?, high: Double?) = render(size) { full ->
        val h = full * 0.86f
        val w = h * 0.2f
        val inset = w * 0.2f
        val inner = w - inset * 2
        val usable = h - inset * 2 - inner
        fun fraction(v: Double) = ((v.coerceIn(-10.0, 50.0) + 10) / 60).toFloat()
        val left = full * 0.16f
        val top = (full - h) / 2
        val bottom = top + h
        drawRoundRect(RectF(left, top, left + w, bottom), w / 2, w / 2, fill(track))
        val hi = high ?: low
        val lo = low ?: hi
        if (hi != null && lo != null) {
            val fillTop = bottom - inset - inner - usable * fraction(hi)
            val stops = (generateSequence(-10.0) { it + 5 }.takeWhile { it <= max(hi, -10.0) } + hi)
                .map { CarPalette.temperature(it).toArgb() }.toList().toIntArray()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = if (stops.size > 1) LinearGradient(0f, bottom, 0f, fillTop, stops, null, Shader.TileMode.CLAMP) else null
                if (stops.size == 1) color = stops[0]
            }
            drawRoundRect(RectF(left + inset, fillTop, left + inset + inner, bottom - inset), inner / 2, inner / 2, paint)
            if (hi - lo >= 0.5) {
                val y = bottom - inset - inner / 2 - usable * fraction(lo)
                val tick = max(1.5f, inner * 0.16f)
                drawRoundRect(RectF(left + inset + inner * 0.1f, y - tick / 2, left + inset + inner * 0.9f, y + tick / 2),
                    tick / 2, tick / 2, fill(0xE6FFFFFF.toInt()))
            }
        }
        val x = left + w + h * 0.1f
        text(high?.let { "${it.roundToInt()}°" } ?: "–", x, full / 2 - h * 0.02f, h * 0.25f, primary, bold = true, align = Paint.Align.LEFT)
        text(low?.let { "${it.roundToInt()}°" } ?: "–", x, full / 2 + h * 0.2f, h * 0.17f, secondary, bold = true, align = Paint.Align.LEFT)
    }

    fun healthCard(size: Int, soh: Double?) = render(size) { full ->
        val side = full * 0.84f
        val line = side * 0.11f
        // 70–100 % is the range that matters for a traction battery.
        val value = (((soh ?: 70.0) - 70) / 30).coerceIn(0.0, 1.0).toFloat()
        val s = soh ?: 100.0
        val tint = if (s >= 90) CarPalette.green else if (s >= 80) CarPalette.yellow else CarPalette.red
        ring(full, side, line, 0f, 360f, track)
        if (value > 0) ring(full, side, line, -90f, 360f * value, tint.toArgb(), glow = true)
        val c = full / 2
        symbol(Icons.Filled.Favorite, c, c - side * 0.17f, side * 0.15f, CarPalette.pink.toArgb())
        text(soh?.roundToInt()?.toString() ?: "–", c, c + side * 0.17f, side * 0.28f, primary, bold = true)
    }

    /** Every cell (or sensor) as a small tile, in the colours of the app's heatmap. */
    fun cellMapCard(size: Int, values: List<Double>, mode: HeatmapMode) = render(size) { full ->
        val count = max(values.size, 1)
        val columns = max(1, ceil(sqrt(count.toDouble())).toInt())
        val rows = ceil(count.toDouble() / columns).toInt()
        val pad = full * 0.04f
        val area = full - pad * 2
        val gap = area * 0.025f
        val cell = min((area - gap * (columns - 1)) / columns, (area - gap * (rows - 1)) / rows)
        val x0 = (full - (cell * columns + gap * (columns - 1))) / 2
        val y0 = (full - (cell * rows + gap * (rows - 1))) / 2
        val scale = HeatmapScale(values, mode)
        values.forEachIndexed { i, v ->
            val x = x0 + (i % columns) * (cell + gap)
            val y = y0 + (i / columns) * (cell + gap)
            drawRoundRect(RectF(x, y, x + cell, y + cell), cell * 0.28f, cell * 0.28f, fill(scale.color(v).toArgb()))
        }
    }

    /**
     * A histogram of the cell voltages, not a time series: each bar counts the cells in one
     * voltage band, lowest cell on the left. One tall bar in the middle is a well balanced pack.
     */
    fun spreadCard(size: Int, cells: List<Double>, deltaMV: Double?) = render(size) { full ->
        val h = full
        val bins = histogram(cells, 12)
        val peak = max(bins.maxOrNull() ?: 1, 1).toFloat()
        val d = deltaMV ?: 0.0
        val tint = if (d < 30) CarPalette.green else if (d < 80) CarPalette.yellow else CarPalette.red
        val c = full / 2
        textPair(deltaMV?.roundToInt()?.toString() ?: "–", h * 0.28f, "mV", h * 0.12f, c, h * 0.36f)
        val margin = full * 0.06f
        val barArea = h * 0.36f
        val base = h * 0.80f
        val gap = full * 0.02f
        val bar = (full - margin * 2 - gap * (bins.size - 1)) / bins.size
        bins.forEachIndexed { i, n ->
            val height = max(barArea * 0.1f, barArea * n / peak)
            val x = margin + i * (bar + gap)
            val paint = if (n == 0) fill(track) else Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, base - height, 0f, base,
                    tint.mix(Color.White, 0.15).toArgb(), tint.mix(Color.Black, 0.12).toArgb(), Shader.TileMode.CLAMP)
            }
            drawRoundRect(RectF(x, base - height, x + bar, base), bar / 2, bar / 2, paint)
        }
        val label = h * 0.1f
        cells.minOrNull()?.let { text(fmt(it, 3), margin, h * 0.94f, label, secondary, align = Paint.Align.LEFT) }
        cells.maxOrNull()?.let { text(fmt(it, 3), full - margin, h * 0.94f, label, secondary, align = Paint.Align.RIGHT) }
    }

    /**
     * Charging power over the state of charge, the classic charging curve, with the peak written at
     * the top. The battery temperature ([temps], the warmest sensor) runs along as a thin dashed
     * line with the latest value at the top right, so a power drop can be told apart from a warm or
     * cold pack.
     */
    fun chargeCurveCard(size: Int, points: List<Pair<Double, Double>>, temps: List<Pair<Double, Double>> = emptyList()) = render(size) { full ->
        val pad = full * 0.08f
        val socs = points.map { it.first } + temps.map { it.first }
        val x0 = socs.minOrNull() ?: 0.0
        val x1 = max(socs.maxOrNull() ?: 1.0, x0 + 1)
        val top = max(points.maxOfOrNull { it.second } ?: 1.0, 1.0)
        val area = RectF(pad, full * 0.26f, full - pad, full * 0.88f)
        drawRoundRect(RectF(area.left, area.bottom, area.right, area.bottom + max(1.5f, full * 0.012f)), 2f, 2f, fill(track))
        if (temps.size > 1) {
            val t0 = temps.minOf { it.second } - 2
            val t1 = max(temps.maxOf { it.second } + 2, t0 + 6)
            val path = Path()
            temps.forEachIndexed { i, (soc, t) ->
                val x = area.left + ((soc - x0) / (x1 - x0)).toFloat() * area.width()
                val y = area.bottom - ((t - t0) / (t1 - t0)).toFloat() * area.height()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(1.5f, full * 0.01f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = CarPalette.drain.copy(alpha = 0.85f).toArgb()
                pathEffect = DashPathEffect(floatArrayOf(full * 0.02f, full * 0.02f), 0f)
            })
        }
        temps.lastOrNull()?.let { (_, t) ->
            text("${t.roundToInt()} °C", full - pad, full * 0.21f, full * 0.1f, CarPalette.drain.toArgb(), bold = true, align = Paint.Align.RIGHT)
        }
        if (points.size > 1) {
            val path = Path()
            points.forEachIndexed { i, (soc, kW) ->
                val x = area.left + ((soc - x0) / (x1 - x0)).toFloat() * area.width()
                val y = area.bottom - (kW / top).toFloat() * area.height()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(2f, full * 0.025f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = CarPalette.charge.toArgb()
            }
            drawPath(path, Paint(stroke).apply { maskFilter = BlurMaskFilter(full * 0.02f, BlurMaskFilter.Blur.NORMAL); alpha = 128 })
            drawPath(path, stroke)
        }
        val a = textPaint(full * 0.2f, primary, true)
        val number = if (points.isEmpty()) "–" else top.roundToInt().toString()
        drawText(number, pad, full * 0.21f, a)
        drawText("kW", pad + a.measureText(number) + full * 0.01f, full * 0.21f, textPaint(full * 0.1f, secondary, true))
    }

    fun statusCard(size: Int, icon: ImageVector, tint: Color, busy: Boolean) = render(size) { full ->
        val side = full * 0.8f
        val c = full / 2
        drawCircle(c, c, side * 0.6f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(c, c, side * 0.6f, tint.copy(alpha = 0.45f).toArgb(), tint.copy(alpha = 0f).toArgb(), Shader.TileMode.CLAMP)
        })
        drawCircle(c, c, side * 0.43f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = side * 0.03f
            color = tint.copy(alpha = 0.35f).toArgb()
            if (busy) pathEffect = DashPathEffect(floatArrayOf(side * 0.05f, side * 0.05f), 0f)
        })
        symbol(icon, c, c, side * 0.40f, tint.toArgb())
    }

    // List icons

    /**
     * A rounded square with a gradient and a white symbol, like the icons on CarPlay. Without a
     * symbol it is a plain tile in exactly that colour, like a cell in the map.
     */
    fun icon(icon: ImageVector?, tint: Color, size: Int) = render(size) { full ->
        if (icon == null) {
            val side = full * 0.72f
            val o = (full - side) / 2
            drawRoundRect(RectF(o, o, o + side, o + side), side * 0.28f, side * 0.28f, fill(tint.toArgb()))
            return@render
        }
        drawRoundRect(RectF(0f, 0f, full, full), full * 0.26f, full * 0.26f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, full, tint.mix(Color.White, 0.18).toArgb(), tint.mix(Color.Black, 0.12).toArgb(),
                Shader.TileMode.CLAMP)
        })
        symbol(icon, full / 2, full / 2, full * 0.58f, 0xFFFFFFFF.toInt())
    }

    /** A white symbol on a clear background, for icons the car tints itself (tabs). */
    fun glyph(icon: ImageVector, size: Int) = render(size) { full ->
        symbol(icon, full / 2, full / 2, full * 0.9f, 0xFFFFFFFF.toInt())
    }

    // Drawing helpers

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    private fun Canvas.ring(full: Float, side: Float, line: Float, start: Float, sweep: Float, color: Int, glow: Boolean = false) {
        val o = (full - side) / 2
        val rect = RectF(o, o, o + side, o + side)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = line
            strokeCap = Paint.Cap.ROUND
            this.color = color
        }
        if (glow) {
            val halo = Paint(paint).apply {
                maskFilter = BlurMaskFilter(line * 0.5f, BlurMaskFilter.Blur.NORMAL)
                alpha = (255 * 0.55f).toInt()
            }
            drawArc(rect, start, sweep, false, halo)
        }
        drawArc(rect, start, sweep, false, paint)
    }

    private fun Canvas.text(value: String, x: Float, baseline: Float, size: Float, color: Int,
                            bold: Boolean = false, align: Paint.Align = Paint.Align.CENTER) {
        drawText(value, x, baseline, textPaint(size, color, bold).apply { textAlign = align })
    }

    /** A large number and a small unit on one baseline, centred together. */
    private fun Canvas.textPair(big: String, bigSize: Float, small: String, smallSize: Float, cx: Float, baseline: Float) {
        val a = textPaint(bigSize, primary, true)
        val b = textPaint(smallSize, secondary, true)
        val wa = a.measureText(big)
        val gap = bigSize * 0.04f
        val total = wa + gap + b.measureText(small)
        val x = cx - total / 2
        drawText(big, x, baseline, a)
        drawText(small, x + wa + gap, baseline, b)
    }

    private fun textPaint(size: Float, color: Int, bold: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    /** A Material symbol of [size] centred on (cx, cy). */
    private fun Canvas.symbol(icon: ImageVector, cx: Float, cy: Float, size: Float, color: Int) {
        val path = Path(androidPath(icon))
        val scale = size / max(icon.viewportWidth, icon.viewportHeight)
        path.transform(Matrix().apply {
            setScale(scale, scale)
            postTranslate(cx - icon.viewportWidth * scale / 2, cy - icon.viewportHeight * scale / 2)
        })
        drawPath(path, fill(color))
    }

    companion object {
        private val paths = HashMap<ImageVector, Path>()

        /** The outline of a Material icon, read from its vector without Compose. */
        private fun androidPath(icon: ImageVector): Path = paths.getOrPut(icon) {
            val out = Path()
            fun walk(group: VectorGroup) {
                for (node in group) when (node) {
                    is VectorPath -> out.addPath(node.pathData.toPath().asAndroidPath())
                    is VectorGroup -> walk(node)
                }
            }
            walk(icon.root)
            out
        }

        private fun histogram(cells: List<Double>, count: Int): List<Int> {
            val lo = cells.minOrNull()
            val hi = cells.maxOrNull()
            if (lo == null || hi == null || hi <= lo) {
                return List(count) { if (cells.isNotEmpty() && it == count / 2) cells.size else 0 }
            }
            val bins = IntArray(count)
            for (v in cells) bins[min(count - 1, ((v - lo) / (hi - lo) * count).toInt())] += 1
            return bins.toList()
        }
    }
}
