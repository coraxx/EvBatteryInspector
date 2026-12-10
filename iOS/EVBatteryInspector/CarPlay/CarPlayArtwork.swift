import SwiftUI
import UIKit

/// CarPlay only shows Apple's templates, so the app's own look comes in as images: SwiftUI
/// graphics rendered at the car screen's scale and in the car's light or dark style.
@MainActor
struct CarArtist {
    var scale: CGFloat
    var dark: Bool

    func render<V: View>(_ size: CGSize, @ViewBuilder _ content: () -> V) -> UIImage {
        let view = content()
            .frame(width: size.width, height: size.height)
            .environment(\.colorScheme, dark ? .dark : .light)
        let renderer = ImageRenderer(content: view)
        renderer.scale = scale
        renderer.isOpaque = false
        return renderer.uiImage ?? UIImage()
    }

    // MARK: - Cards

    func socCard(_ size: CGSize, soc: Double?, charging: Bool) -> UIImage {
        render(size) { SOCGauge(soc: soc, charging: charging) }
    }

    func powerCard(_ size: CGSize, kW: Double?) -> UIImage {
        render(size) { PowerGauge(kW: kW) }
    }

    func temperatureCard(_ size: CGSize, min: Double?, max: Double?) -> UIImage {
        render(size) { ThermoGauge(low: min, high: max) }
    }

    func healthCard(_ size: CGSize, soh: Double?) -> UIImage {
        render(size) { HealthGauge(soh: soh) }
    }

    func cellMapCard(_ size: CGSize, values: [Double], mode: HeatmapMode) -> UIImage {
        render(size) { CellMap(values: values, mode: mode) }
    }

    func spreadCard(_ size: CGSize, cells: [Double], deltaMV: Double?) -> UIImage {
        render(size) { SpreadChart(cells: cells, deltaMV: deltaMV) }
    }

    /// `temps` is the warmest sensor over the state of charge; `bottom` keeps that share of the
    /// height free for the labels CarPlay lays over a full-height card.
    func chargeCurveCard(_ size: CGSize, points: [(Double, Double)], temps: [(Double, Double)] = [],
                         bottom: CGFloat = 0) -> UIImage {
        render(size) { ChargeCurveArt(points: points, temps: temps, bottom: bottom) }
    }

    func statusCard(_ size: CGSize, symbol: String, tint: Color, busy: Bool) -> UIImage {
        render(size) { StatusArt(symbol: symbol, tint: tint, busy: busy) }
    }

    // MARK: - List icons

    /// A rounded square with a gradient and a white symbol, like the icons in Settings.
    /// Without a symbol it is a plain tile in exactly that colour, like a cell in the map.
    func icon(_ symbol: String, _ tint: Color, size: CGSize) -> UIImage {
        if symbol.isEmpty {
            return render(size) {
                let side = min(size.width, size.height) * 0.72
                RoundedRectangle(cornerRadius: side * 0.28, style: .continuous)
                    .fill(tint)
                    .frame(width: side, height: side)
            }
        }
        return render(size) {
            let side = min(size.width, size.height)
            RoundedRectangle(cornerRadius: side * 0.26, style: .continuous)
                .fill(LinearGradient(colors: [tint.mix(with: .white, by: 0.18), tint.mix(with: .black, by: 0.12)],
                                     startPoint: .top, endPoint: .bottom))
                .overlay {
                    Image(systemName: symbol)
                        .font(.system(size: side * 0.5, weight: .semibold))
                        .foregroundStyle(.white)
                        .symbolRenderingMode(.monochrome)
                }
                .frame(width: side, height: side)
        }
    }
}

// MARK: - Palette

enum CarPalette {
    static let green = Theme.accent
    static let charge = Color(red: 0.28, green: 0.85, blue: 0.55)
    static let drain = Color(red: 1.0, green: 0.62, blue: 0.22)
    static let blue = Color(red: 0.25, green: 0.55, blue: 1.0)
    static let teal = Color(red: 0.16, green: 0.70, blue: 0.80)
    static let purple = Color(red: 0.58, green: 0.42, blue: 0.98)
    static let pink = Color(red: 1.0, green: 0.36, blue: 0.52)
    static let yellow = Color(red: 1.0, green: 0.80, blue: 0.20)
    static let red = Color(red: 0.96, green: 0.33, blue: 0.30)
    static let gray = Color(red: 0.52, green: 0.55, blue: 0.60)

    /// Red when nearly empty, then amber, then green.
    static func soc(_ value: Double) -> Color {
        value < 15 ? red : value < 30 ? drain : green
    }

    /// The app's fixed temperature palette, so the car and the phone agree.
    static func temperature(_ value: Double) -> Color {
        HeatmapScale.temperatureColor(value)
    }
}

/// The unfilled part of a gauge.
private struct Track: ShapeStyle {
    func resolve(in environment: EnvironmentValues) -> some ShapeStyle {
        environment.colorScheme == .dark ? Color.white.opacity(0.14) : Color.black.opacity(0.08)
    }
}

// MARK: - State of charge

private struct SOCGauge: View {
    let soc: Double?
    let charging: Bool

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height) * 0.84
            let line = side * 0.11
            let value = min(max((soc ?? 0) / 100, 0), 1)
            let tint = CarPalette.soc(soc ?? 0)
            ZStack {
                Circle().stroke(Track(), lineWidth: line)
                Circle()
                    .trim(from: 0, to: value)
                    .stroke(
                        AngularGradient(colors: [tint.mix(with: .black, by: 0.25), tint, tint.mix(with: .white, by: 0.3)],
                                        center: .center, startAngle: .degrees(0), endAngle: .degrees(360 * value)),
                        style: StrokeStyle(lineWidth: line, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    .shadow(color: tint.opacity(0.55), radius: line * 0.5)
                VStack(spacing: -side * 0.02) {
                    if charging {
                        Image(systemName: "bolt.fill")
                            .font(.system(size: side * 0.13, weight: .bold))
                            .foregroundStyle(CarPalette.charge)
                    }
                    HStack(alignment: .firstTextBaseline, spacing: 1) {
                        Text(soc.map { String(Int($0.rounded())) } ?? "–")
                            .font(.system(size: side * 0.32, weight: .bold, design: .rounded))
                        Text(verbatim: "%")
                            .font(.system(size: side * 0.14, weight: .semibold, design: .rounded))
                            .foregroundStyle(.secondary)
                    }
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                }
            }
            .frame(width: side, height: side)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

// MARK: - Power

/// A three-quarter arc centred on zero: charging fills to the left in green,
/// driving fills to the right in amber.
private struct PowerGauge: View {
    let kW: Double?

    private let limit = 80.0

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height) * 0.84
            let line = side * 0.11
            let power = kW ?? 0
            let fraction = min(abs(power) / limit, 1)
            let charging = power < -0.05
            let tint = charging ? CarPalette.charge : abs(power) < 0.05 ? CarPalette.gray : CarPalette.drain
            // The arc runs from 135° to 405° (270° in total); zero sits at the top.
            let span = 0.75
            ZStack {
                Circle().trim(from: 0, to: span)
                    .stroke(Track(), style: StrokeStyle(lineWidth: line, lineCap: .round))
                    .rotationEffect(.degrees(135))
                Circle()
                    .trim(from: span / 2 - (charging ? fraction * span / 2 : 0),
                          to: span / 2 + (charging ? 0 : fraction * span / 2))
                    .stroke(tint, style: StrokeStyle(lineWidth: line, lineCap: .round))
                    .rotationEffect(.degrees(135))
                    .shadow(color: tint.opacity(0.55), radius: line * 0.5)
                Capsule().fill(.primary.opacity(0.5))
                    .frame(width: line * 0.18, height: line * 1.25)
                    .offset(y: -side / 2)
                VStack(spacing: 0) {
                    Text(kW.map { abs($0).formatted(.number.precision(.fractionLength(abs($0) < 10 ? 1 : 0))) } ?? "–")
                        .font(.system(size: side * 0.27, weight: .bold, design: .rounded))
                        .monospacedDigit()
                    Text(verbatim: "kW")
                        .font(.system(size: side * 0.12, weight: .semibold, design: .rounded))
                        .foregroundStyle(.secondary)
                }
                .offset(y: side * 0.04)
                Image(systemName: charging ? "bolt.fill" : abs(power) < 0.05 ? "pause.fill" : "car.side.fill")
                    .font(.system(size: side * 0.12, weight: .bold))
                    .foregroundStyle(tint)
                    .offset(y: side * 0.40)
            }
            .frame(width: side, height: side)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

// MARK: - Temperature

/// A thermometer from −10 to 50 °C, filled up to the warmest sensor, with a tick at the coldest.
private struct ThermoGauge: View {
    let low: Double?
    let high: Double?

    private let range = -10.0...50.0

    private func fraction(_ v: Double) -> Double {
        (min(max(v, range.lowerBound), range.upperBound) - range.lowerBound) / (range.upperBound - range.lowerBound)
    }

    var body: some View {
        GeometryReader { geo in
            let h = min(geo.size.height * 0.9, geo.size.width * 1.1)
            let w = h * 0.2
            let inset = w * 0.2
            let inner = w - inset * 2
            let usable = h - inset * 2 - inner
            let hi = high ?? low ?? 0
            let lo = low ?? hi
            HStack(spacing: h * 0.08) {
                ZStack(alignment: .bottom) {
                    Capsule().fill(Track()).frame(width: w, height: h)
                    if low != nil || high != nil {
                        Capsule()
                            .fill(LinearGradient(colors: stride(from: range.lowerBound, through: max(hi, range.lowerBound), by: 5).map(CarPalette.temperature) + [CarPalette.temperature(hi)],
                                                 startPoint: .bottom, endPoint: .top))
                            .frame(width: inner, height: inner + usable * fraction(hi))
                            .padding(.bottom, inset)
                            .shadow(color: CarPalette.temperature(hi).opacity(0.5), radius: w * 0.3)
                        if hi - lo >= 0.5 {
                            Capsule().fill(.white.opacity(0.9))
                                .frame(width: inner * 0.8, height: max(1.5, inner * 0.16))
                                .padding(.bottom, inset + inner / 2 + usable * fraction(lo))
                        }
                    }
                }
                .frame(height: h)
                VStack(alignment: .leading, spacing: h * 0.02) {
                    Text(high.map { "\(Int($0.rounded()))°" } ?? "–")
                        .font(.system(size: h * 0.25, weight: .bold, design: .rounded))
                    Text(low.map { "\(Int($0.rounded()))°" } ?? "–")
                        .font(.system(size: h * 0.17, weight: .semibold, design: .rounded))
                        .foregroundStyle(.secondary)
                }
                .monospacedDigit()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

// MARK: - Health

private struct HealthGauge: View {
    let soh: Double?

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height) * 0.84
            let line = side * 0.11
            // 70–100 % is the range that matters for a traction battery.
            let value = min(max(((soh ?? 70) - 70) / 30, 0), 1)
            let tint = (soh ?? 100) >= 90 ? CarPalette.green : (soh ?? 100) >= 80 ? CarPalette.yellow : CarPalette.red
            ZStack {
                Circle().stroke(Track(), lineWidth: line)
                Circle()
                    .trim(from: 0, to: value)
                    .stroke(tint, style: StrokeStyle(lineWidth: line, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    .shadow(color: tint.opacity(0.5), radius: line * 0.5)
                VStack(spacing: 0) {
                    Image(systemName: "heart.fill")
                        .font(.system(size: side * 0.13, weight: .bold))
                        .foregroundStyle(CarPalette.pink)
                    Text(soh.map { String(Int($0.rounded())) } ?? "–")
                        .font(.system(size: side * 0.28, weight: .bold, design: .rounded))
                        .monospacedDigit()
                }
            }
            .frame(width: side, height: side)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

// MARK: - Cells

/// Every cell (or sensor) as a small tile, coloured by how far it is from the rest.
/// Uses the app's heatmap scale: cells by distance from the median (blue below, grey around,
/// orange above), sensors on the fixed temperature palette.
private struct CellMap: View {
    let values: [Double]
    let mode: HeatmapMode

    var body: some View {
        GeometryReader { geo in
            let count = max(values.count, 1)
            let aspect = geo.size.width / max(geo.size.height, 1)
            let columns = max(1, Int((Double(count) * aspect).squareRoot().rounded(.up)))
            let rows = Int((Double(count) / Double(columns)).rounded(.up))
            let gap = min(geo.size.width, geo.size.height) * 0.025
            let cell = min((geo.size.width - gap * Double(columns - 1)) / Double(columns),
                           (geo.size.height - gap * Double(rows - 1)) / Double(rows))
            let scale = HeatmapScale(values: values, mode: mode)
            VStack(spacing: gap) {
                ForEach(0..<rows, id: \.self) { row in
                    HStack(spacing: gap) {
                        ForEach(0..<columns, id: \.self) { column in
                            let i = row * columns + column
                            RoundedRectangle(cornerRadius: cell * 0.28, style: .continuous)
                                .fill(i < values.count ? scale.color(values[i]) : .clear)
                                .frame(width: cell, height: cell)
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

/// A histogram of the cell voltages, not a time series: each bar counts the cells in one
/// voltage band, from the lowest cell on the left to the highest on the right. One tall bar
/// in the middle is a well balanced pack.
private struct SpreadChart: View {
    let cells: [Double]
    let deltaMV: Double?

    var body: some View {
        GeometryReader { geo in
            let h = geo.size.height
            let bins = histogram(12)
            let peak = Double(bins.max() ?? 1)
            let tint = (deltaMV ?? 0) < 30 ? CarPalette.green : (deltaMV ?? 0) < 80 ? CarPalette.yellow : CarPalette.red
            let barArea = h * 0.36
            VStack(spacing: h * 0.04) {
                HStack(alignment: .firstTextBaseline, spacing: 2) {
                    Text(deltaMV.map { String(Int($0.rounded())) } ?? "–")
                        .font(.system(size: h * 0.28, weight: .bold, design: .rounded))
                        .monospacedDigit()
                    Text(verbatim: "mV")
                        .font(.system(size: h * 0.12, weight: .semibold, design: .rounded))
                        .foregroundStyle(.secondary)
                }
                HStack(alignment: .bottom, spacing: geo.size.width * 0.02) {
                    ForEach(Array(bins.enumerated()), id: \.offset) { _, n in
                        let height: CGFloat = max(barArea * 0.1, barArea * CGFloat(n) / CGFloat(peak))
                        let style: AnyShapeStyle = n == 0 ? AnyShapeStyle(Track()) : AnyShapeStyle(tint.gradient)
                        Capsule().fill(style).frame(height: height)
                    }
                }
                .frame(height: barArea, alignment: .bottom)
                HStack {
                    Text(cells.min().map { fmt($0, 3) } ?? "")
                    Spacer(minLength: 0)
                    Text(cells.max().map { fmt($0, 3) } ?? "")
                }
                .font(.system(size: h * 0.1, weight: .medium, design: .rounded))
                .monospacedDigit()
                .foregroundStyle(.secondary)
            }
            .padding(.horizontal, geo.size.width * 0.06)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func histogram(_ count: Int) -> [Int] {
        guard let lo = cells.min(), let hi = cells.max(), hi > lo else {
            return cells.isEmpty ? Array(repeating: 0, count: count)
                : (0..<count).map { $0 == count / 2 ? cells.count : 0 }
        }
        var bins = Array(repeating: 0, count: count)
        for v in cells {
            bins[min(count - 1, Int((v - lo) / (hi - lo) * Double(count)))] += 1
        }
        return bins
    }
}

// MARK: - Charging curve

/// Charging power over the state of charge, the classic charging curve, with the peak written at
/// the top. The battery temperature runs along as a thin dashed line with the latest value at the
/// top right, so a power drop can be told apart from a warm or cold pack.
private struct ChargeCurveArt: View {
    let points: [(Double, Double)]
    var temps: [(Double, Double)] = []
    var bottom: CGFloat = 0

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width, full = geo.size.height
            let h = full * (1 - bottom)
            let pad = w * 0.08
            let socs = points.map(\.0) + temps.map(\.0), kWs = points.map(\.1)
            let x0 = socs.min() ?? 0, x1 = max(socs.max() ?? 1, x0 + 1)
            let top = max(kWs.max() ?? 1, 1)
            let degrees = temps.map(\.1)
            let t0 = (degrees.min() ?? 0) - 2, t1 = max((degrees.max() ?? 1) + 2, t0 + 6)
            let area = CGRect(x: pad, y: h * 0.26, width: w - pad * 2, height: h * 0.62)
            let x = { (soc: Double) in area.minX + (soc - x0) / (x1 - x0) * area.width }
            let line = Path { path in
                for (i, p) in points.enumerated() {
                    let pt = CGPoint(x: x(p.0), y: area.maxY - p.1 / top * area.height)
                    if i == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
                }
            }
            let tempLine = Path { path in
                for (i, p) in temps.enumerated() {
                    let pt = CGPoint(x: x(p.0), y: area.maxY - (p.1 - t0) / (t1 - t0) * area.height)
                    if i == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
                }
            }
            let size = min(h * 0.2, w * 0.14)
            ZStack(alignment: .topLeading) {
                RoundedRectangle(cornerRadius: 2).fill(Track()).frame(width: area.width, height: max(1.5, h * 0.012))
                    .offset(x: area.minX, y: area.maxY)
                if temps.count > 1 {
                    tempLine.stroke(CarPalette.drain.opacity(0.85),
                                    style: StrokeStyle(lineWidth: max(1.5, w * 0.01), lineCap: .round, lineJoin: .round,
                                                       dash: [w * 0.02, w * 0.02]))
                }
                if points.count > 1 {
                    line.stroke(CarPalette.charge, style: StrokeStyle(lineWidth: max(2, w * 0.025), lineCap: .round, lineJoin: .round))
                        .shadow(color: CarPalette.charge.opacity(0.5), radius: w * 0.02)
                }
                HStack(alignment: .firstTextBaseline, spacing: 2) {
                    Text(verbatim: points.isEmpty ? "–" : String(Int(top.rounded())))
                        .font(.system(size: size, weight: .bold, design: .rounded))
                    Text(verbatim: "kW").font(.system(size: size * 0.5, weight: .semibold, design: .rounded)).foregroundStyle(.secondary)
                    Spacer(minLength: 0)
                    if let t = degrees.last {
                        Text(verbatim: "\(Int(t.rounded())) °C")
                            .font(.system(size: size * 0.5, weight: .semibold, design: .rounded))
                            .foregroundStyle(CarPalette.drain)
                    }
                }
                .monospacedDigit()
                .padding(.horizontal, pad)
                .padding(.top, h * 0.02)
            }
            .frame(width: w, height: full, alignment: .topLeading)
        }
    }
}

// MARK: - Status

private struct StatusArt: View {
    let symbol: String
    let tint: Color
    let busy: Bool

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height) * 0.8
            ZStack {
                Circle()
                    .fill(RadialGradient(colors: [tint.opacity(0.45), tint.opacity(0.0)],
                                         center: .center, startRadius: 0, endRadius: side * 0.6))
                Circle()
                    .stroke(tint.opacity(0.35), style: StrokeStyle(lineWidth: side * 0.03, dash: busy ? [side * 0.05, side * 0.05] : []))
                    .frame(width: side * 0.86, height: side * 0.86)
                Image(systemName: symbol)
                    .font(.system(size: side * 0.36, weight: .semibold))
                    .foregroundStyle(tint)
            }
            .frame(width: side, height: side)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}
