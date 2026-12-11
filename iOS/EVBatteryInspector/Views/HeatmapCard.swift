import SwiftUI

enum HeatmapMode: String, CaseIterable, Identifiable {
    case voltage, temperature, health
    var id: String { rawValue }
    var title: String {
        switch self {
        case .voltage: L.heatmapVoltage
        case .temperature: L.heatmapTemperature
        case .health: L.heatmapHealth
        }
    }
}

/// The grid of all cells (or temperature sensors), coloured by how far each one is from the rest.
/// Equatable on what it shows, so a new reading that leaves the cells alone does not redraw it.
struct HeatmapCard: View, Equatable {
    let snapshot: BatterySnapshot
    /// Fixed colour ranges for playback; the live view leaves this nil and follows each reading.
    var pins: HeatmapPins? = nil
    /// Cells that stood out in several earlier readings of this car (`CellAnomalies`).
    var anomalies: [CellAnomaly] = []
    @State private var mode: HeatmapMode = .voltage
    @State private var selected: Int?
    @State private var gridWidth: CGFloat = 0
    /// Voltage cells show their distance from the median in mV instead of their own voltage.
    @AppStorage("heatmapShowsDelta") private var showsDelta = false

    nonisolated static func == (a: HeatmapCard, b: HeatmapCard) -> Bool {
        a.snapshot.cellVoltages == b.snapshot.cellVoltages && a.snapshot.temperatures == b.snapshot.temperatures
            && a.snapshot.cellHealth == b.snapshot.cellHealth && a.pins == b.pins && a.anomalies == b.anomalies
    }

    private var modes: [HeatmapMode] {
        var list: [HeatmapMode] = []
        if !snapshot.cellVoltages.isEmpty { list.append(.voltage) }
        if !snapshot.temperatures.isEmpty { list.append(.temperature) }
        if !snapshot.cellHealth.isEmpty { list.append(.health) }
        return list
    }

    private var activeMode: HeatmapMode { modes.contains(mode) ? mode : (modes.first ?? .voltage) }

    private var values: [Double] {
        switch activeMode {
        case .voltage: snapshot.cellVoltages
        case .temperature: snapshot.temperatures
        case .health: snapshot.cellHealth
        }
    }

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    Text(activeMode == .temperature ? L.heatmapSensors(values.count) : L.heatmapCells(values.count))
                        .font(.headline)
                    InfoButton(text: L.heatmapInfo)
                    Spacer()
                    if activeMode == .voltage, !values.isEmpty {
                        Picker(L.heatmapCellValues, selection: $showsDelta) {
                            Text(verbatim: "mV").tag(false)
                            Text(L.heatmapDeltaMedian).tag(true)
                        }
                        .pickerStyle(.segmented)
                        .frame(width: 140)
                    }
                }
                if modes.count > 1 {
                    Picker(L.heatmapView, selection: $mode) {
                        ForEach(modes) { Text($0.title).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .onChange(of: mode) { selected = nil }
                }
                if values.isEmpty {
                    Text(L.heatmapNone)
                        .font(.subheadline).foregroundStyle(.secondary)
                } else {
                    grid.readWidth($gridWidth)
                    legend
                    if let i = selected, i < values.count { selection(i) }
                    if activeMode == .voltage, !shownAnomalies.isEmpty { anomalyList }
                }
            }
        }
    }

    // MARK: - Grid

    /// The reference all deviations refer to: the median, so one odd cell does not shift it.
    private var median: Double { values.median ?? 0 }

    private var grid: some View {
        let scale = HeatmapScale(values: values, mode: activeMode, pins: pins)
        let median = median
        let marked = activeMode == .voltage ? Dictionary(shownAnomalies.map { ($0.cell, $0.tone) }, uniquingKeysWith: { a, _ in a }) : [:]
        let columns = Array(repeating: GridItem(.flexible(), spacing: 4), count: columnCount)
        return LazyVGrid(columns: columns, spacing: 4) {
            ForEach(Array(values.enumerated()), id: \.offset) { index, value in
                let fill = scale.color(value)
                HeatCell(number: index + 1, text: short(value, median: median), fill: fill,
                         ink: HeatmapScale.textColor(on: fill), selected: selected == index, mark: marked[index]) {
                    selected = selected == index ? nil : index
                }
                .equatable()
                .accessibilityLabel(Text(verbatim: "\(name(index)), \(long(value))"))
            }
        }
    }

    /// 9 or 6 columns as on the phone; a wider card (iPad) gets more, about 58 pt each, spread
    /// so the rows come out even.
    private var columnCount: Int {
        let phone = values.count > 40 ? 9 : 6
        guard gridWidth >= 500, !values.isEmpty else { return phone }
        let most = max(phone, Int(gridWidth / 58))
        let rows = (values.count + most - 1) / most
        return max(phone, (values.count + rows - 1) / rows)
    }

    private var legend: some View {
        let scale = HeatmapScale(values: values, mode: activeMode, pins: pins)
        return VStack(spacing: 4) {
            LinearGradient(colors: scale.gradient, startPoint: .leading, endPoint: .trailing)
                .frame(height: 6)
                .clipShape(Capsule())
            HStack {
                // In playback the voltage span is fixed and only the median moves with the charge,
                // so the ends are given as the fixed distance from the median.
                let relative = pins != nil && activeMode == .voltage
                let span = (scale.upper - scale.middle) * 1000
                Text(relative ? "−" + fmt(span, 0, "mV") : long(scale.lower))
                Spacer()
                if activeMode == .voltage { Text(L.heatmapMedian(long(scale.middle))) }
                Spacer()
                Text(relative ? "+" + fmt(span, 0, "mV") : long(scale.upper))
            }
            .font(.caption2).foregroundStyle(.secondary).monospacedDigit()
            if pins != nil {
                Text(L.heatmapFixedScale)
                    .font(.caption2).foregroundStyle(.tertiary)
                    .frame(maxWidth: .infinity, alignment: .center)
            }
        }
    }

    // MARK: - Cells that stand out over time

    /// Only for the cells shown now; a recording of another pack size has none.
    private var shownAnomalies: [CellAnomaly] { anomalies.filter { $0.cell < values.count } }

    private var anomalyList: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(shownAnomalies.tone)
                Text(L.heatmapAnomalyTitle).font(.subheadline.weight(.semibold))
                InfoButton(text: L.heatmapAnomalyInfo(fmt(shownAnomalies.first?.limitMV ?? 0, 0)))
            }
            ForEach(shownAnomalies.prefix(5), id: \.cell) { a in
                Button {
                    selected = selected == a.cell ? nil : a.cell
                } label: {
                    HStack {
                        Text(L.heatmapCell(a.cell + 1)).font(.subheadline)
                        Spacer()
                        Text(verbatim: (a.offsetMV > 0 ? "+" : "−") + fmt(abs(a.offsetMV), 0, "mV"))
                            .font(.subheadline.weight(.semibold)).monospacedDigit()
                            .foregroundStyle(a.offsetMV < 0 ? Theme.low : Theme.high)
                        Text(L.heatmapAnomalyCount(a.count, a.readings)).font(.caption).foregroundStyle(.secondary)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            Text(shownAnomalies.contains(where: \.strong) ? L.heatmapAnomalyStrong : L.heatmapAnomalyWatch)
                .font(.caption).foregroundStyle(.secondary)
        }
        .padding(12)
        .background(shownAnomalies.tone.opacity(0.1), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private func name(_ index: Int) -> String {
        activeMode == .temperature ? L.heatmapSensor(index + 1) : L.heatmapCell(index + 1)
    }

    private func selection(_ index: Int) -> some View {
        let value = values[index]
        let median = median
        let deviation: String = switch activeMode {
        case .voltage: fmt((value - median) * 1000, 0, "mV")
        case .temperature: fmt(value - median, 1, "°C")
        case .health: fmt(value - median, 1, "%")
        }
        return HStack {
            Text(name(index)).font(.subheadline.weight(.semibold))
            Spacer()
            Text(long(value)).font(.subheadline).monospacedDigit()
            Text(L.heatmapFromMedian((value >= median ? "+" : "") + deviation)).font(.caption).foregroundStyle(.secondary).monospacedDigit()
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(Theme.neutral.opacity(0.35), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private func short(_ value: Double, median: Double) -> String {
        switch activeMode {
        case .voltage where showsDelta:
            // Whole millivolts with a sign; the minus is the typographic one, as in the legend.
            let mv = Int(((value - median) * 1000).rounded())
            return mv > 0 ? "+\(mv)" : mv < 0 ? "−\(-mv)" : "0"
        case .voltage: return String(format: "%.0f", value * 1000)
        case .temperature: return String(format: "%.0f°", value)
        case .health: return String(format: "%.0f", value)
        }
    }

    private func long(_ value: Double) -> String {
        switch activeMode {
        case .voltage: fmt(value, 3, "V")
        case .temperature: fmt(value, 1, "°C")
        case .health: fmt(value, 1, "%")
        }
    }
}

/// One cell of the grid. Equatable on what it shows, so that only the cells whose number or
/// colour changed are drawn again with each reading.
private struct HeatCell: View, Equatable {
    let number: Int
    let text: String
    let fill: Color
    let ink: Color
    let selected: Bool
    /// The tone of a cell that stood out over time, drawn as a dashed frame.
    let mark: Color?
    let action: () -> Void

    nonisolated static func == (a: HeatCell, b: HeatCell) -> Bool {
        a.number == b.number && a.text == b.text && a.fill == b.fill && a.ink == b.ink
            && a.selected == b.selected && a.mark == b.mark
    }

    var body: some View {
        Button(action: action) {
            VStack(spacing: 0) {
                Text(verbatim: "\(number)").font(.system(size: 8, weight: .medium)).opacity(0.65)
                Text(verbatim: text).font(.system(size: 10, weight: .semibold, design: .rounded)).monospacedDigit()
                    .minimumScaleFactor(0.7).lineLimit(1)
            }
            .foregroundStyle(ink)
            .frame(maxWidth: .infinity)
            .frame(height: 34)
            .background(fill, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
            .overlay {
                if selected {
                    RoundedRectangle(cornerRadius: 7, style: .continuous).stroke(.white, lineWidth: 2)
                } else if let mark {
                    RoundedRectangle(cornerRadius: 7, style: .continuous)
                        .stroke(mark, style: StrokeStyle(lineWidth: 2, dash: [4, 3]))
                }
            }
        }
        .buttonStyle(.plain)
    }
}

/// Colour ranges taken from a whole recording, so that playback colours do not jump around.
struct HeatmapPins: Equatable {
    var voltageSpan: Double?                // largest distance of a cell from the median, V
    var temperature: ClosedRange<Double>?
    var health: ClosedRange<Double>?

    init(_ snapshots: [BatterySnapshot]) {
        var span = 0.0, tLo = Double.infinity, tHi = -Double.infinity, hLo = Double.infinity, hHi = -Double.infinity
        for s in snapshots {
            if let median = s.cellMedian, let lo = s.cellMin, let hi = s.cellMax { span = max(span, hi - median, median - lo) }
            for t in s.temperatures { tLo = min(tLo, t); tHi = max(tHi, t) }
            for h in s.cellHealth { hLo = min(hLo, h); hHi = max(hHi, h) }
        }
        voltageSpan = span > 0 ? span : nil
        temperature = tLo <= tHi ? tLo...tHi : nil
        health = hLo <= hHi ? hLo...hHi : nil
    }
}

/// Maps values to colours. Voltage is shown as distance from the median (blue below,
/// orange above). Temperature and health use one fixed palette over a wide range, and the
/// card shows the part of it around the current values: 8 and 10 °C are then both cool
/// colours, just slightly different, while 10 and 40 °C look clearly cold and hot.
/// CarPlay uses the same scale, so cells look alike on the phone and in the car.
struct HeatmapScale {
    let mode: HeatmapMode
    let lower: Double
    let middle: Double
    let upper: Double

    /// Palette stops in °C. Green is the comfortable range for the battery.
    private static let temperatureStops: [(Double, Color)] = [
        (-10, Color(red: 0.32, green: 0.30, blue: 0.95)),
        (5, Theme.low),
        (15, Theme.cool),
        (25, Theme.accent),
        (35, Color(red: 0.95, green: 0.82, blue: 0.25)),
        (45, Theme.high),
        (55, Theme.hot),
    ]
    /// Palette stops in % cell health.
    private static let healthStops: [(Double, Color)] = [
        (70, Theme.hot),
        (85, Theme.high),
        (100, Theme.accent),
    ]

    init(values: [Double], mode: HeatmapMode, pins: HeatmapPins? = nil) {
        self.mode = mode
        let lo = values.min() ?? 0
        let hi = values.max() ?? 1
        let median = values.median ?? 0
        func window(_ range: ClosedRange<Double>, minimum: Double) -> (Double, Double) {
            let pad = max(0, minimum - (range.upperBound - range.lowerBound)) / 2
            return (range.lowerBound - pad, range.upperBound + pad)
        }
        switch mode {
        case .voltage:
            // At least ±10 mV so that measurement noise does not look like a fault.
            let span = max(pins?.voltageSpan ?? 0, hi - median, median - lo, 0.010)
            lower = median - span
            upper = median + span
            middle = median
        case .temperature:
            (lower, upper) = window(pins?.temperature ?? lo...hi, minimum: 10)
            middle = (lower + upper) / 2
        case .health:
            (lower, upper) = window(pins?.health ?? lo...hi, minimum: 6)
            middle = (lower + upper) / 2
        }
    }

    var gradient: [Color] {
        switch mode {
        case .voltage: [Theme.low, Theme.neutral, Theme.high]
        default: (0...8).map { color(lower + (upper - lower) * Double($0) / 8) }
        }
    }

    /// White on dark cells, near-black on light ones (green, yellow), whichever contrasts more.
    func textColor(_ value: Double) -> Color { Self.textColor(on: color(value)) }

    private static let plainEnvironment = EnvironmentValues()

    /// The text colour for a cell filled with [fill].
    static func textColor(on fill: Color) -> Color {
        let c = fill.resolve(in: plainEnvironment)
        // The resolved components are gamma-encoded sRGB; luminance needs them linear.
        func linear(_ v: Float) -> Double {
            let v = Double(v)
            return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
        }
        let luminance = 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
        // Contrast is even at about 0.18; a little above that keeps white on the mid blues and
        // the red, and only the clearly light colours (green, yellow, orange) get dark text.
        return luminance > 0.3 ? Color(white: 0.08) : .white
    }

    func color(_ value: Double) -> Color {
        switch mode {
        case .voltage:
            let t = upper > lower ? min(1, max(0, (value - lower) / (upper - lower))) : 0.5
            return t < 0.5 ? Theme.low.mix(with: Theme.neutral, by: t * 2) : Theme.neutral.mix(with: Theme.high, by: (t - 0.5) * 2)
        case .temperature:
            return Self.temperatureColor(value)
        case .health:
            return Self.palette(Self.healthStops, value)
        }
    }

    /// The fixed temperature palette on its own, for single values such as a thermometer.
    static func temperatureColor(_ value: Double) -> Color {
        palette(temperatureStops, value)
    }

    private static func palette(_ stops: [(Double, Color)], _ value: Double) -> Color {
        guard let first = stops.first, let last = stops.last else { return Theme.neutral }
        if value <= first.0 { return first.1 }
        for (a, b) in zip(stops, stops.dropFirst()) where value <= b.0 {
            return a.1.mix(with: b.1, by: (value - a.0) / (b.0 - a.0))
        }
        return last.1
    }
}

extension CellAnomaly {
    /// Yellow while only worth watching, red when far and lasting.
    var tone: Color { strong ? Theme.hot : Theme.watch }
}

extension Array where Element == CellAnomaly {
    /// The tone of the strongest cell in the list.
    var tone: Color { contains(where: \.strong) ? Theme.hot : Theme.watch }
}
