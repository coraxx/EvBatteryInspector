import Foundation

/// The "is my battery fine" checklist at the top of the history: a rough look at the stored
/// sessions of one car, row by row. An estimate from the car's own values, never a diagnosis.
/// Android has the same rules in BatteryCheck.kt.
enum BatteryCheck {
    enum State: String {
        /// Nothing stands out.
        case ok
        /// Worth watching.
        case watch
        /// Clearly off (only the cells).
        case strong
        /// Not enough data yet.
        case wait
    }

    enum Row: Hashable {
        /// Cells that stand out (`CellAnomalies`, numbers from 1, the farthest first), `readings` looked at.
        case cells(State, cells: [Int], readings: Int)
        /// SOH or, without it, the capacity estimate. `falling` is set when it fell beyond the
        /// day-to-day scatter, at a pace below the warranty line (`ok`) or above it (`watch`).
        case capacity(State, soh: Bool, falling: Bool, readings: Int, days: Int)
        /// The cells' spread at rest, median of the latest readings in mV.
        case delta(State, latestMV: Double, readings: Int)
        /// The latest 12 V reading.
        case aux(State, volts: Double)
    }

    /// Below this many readings (sessions) a trend is not told.
    static let minReadings = 5
    /// …nor over a shorter time.
    static let minDays = 30.0
    /// The first and the latest this many readings are compared, by their median.
    static let window = 5
    /// Smaller SOH drops count as stable: the car reports whole percent and rounds.
    static let sohScatter = 2.0
    /// The BMS capacity estimate moved between 34.8 and 37.0 kWh with temperature on the ë-C3
    /// within days (Logs/Aufnahmen, 2026-11), about 6 %; smaller drops count as stable.
    static let capacityScatter = 6.0
    /// Percent a year. At this pace a battery is at 70 % after 8 years, the usual limit of the
    /// makers' battery warranty; faster is worth watching.
    static let warrantyRate = 30.0 / 8
    /// Volts. A resting 12 V lead-acid battery below this is less than about three quarters
    /// charged; with the car switched on, the ë-C3 showed 14.6–15.3 V.
    static let auxLow = 12.4

    /// The rows for this car, in display order. Rows without any data are left out.
    static func rows(_ points: [LogPoint], chemistry: String?) -> [Row] {
        let sorted = points.sorted { $0.date < $1.date }
        return [cells(sorted, chemistry: chemistry), capacity(sorted), delta(sorted, chemistry: chemistry), aux(sorted)]
            .compactMap { $0 }
    }

    static func cells(_ points: [LogPoint], chemistry: String?) -> Row? {
        let cells = CellAnomalies.cellCount(points)
        guard cells > 0 else { return nil }
        let readings = CellAnomalies.readingCount(points, cells: cells)
        let found = CellAnomalies.find(points, cells: cells, limitMV: CellAnomalies.limitMV(chemistry: chemistry))
        let state: State = found.contains(where: \.strong) ? .strong : !found.isEmpty ? .watch
            : readings < CellAnomalies.minReadings ? .wait : .ok
        return .cells(state, cells: found.map { $0.cell + 1 }, readings: readings)
    }

    static func capacity(_ points: [LogPoint]) -> Row? {
        let soh = points.compactMap { p in p.soh.map { (p.date, $0) } }
        let useSOH = !soh.isEmpty
        let series = useSOH ? soh : points.compactMap { p in p.capacityKWh.map { (p.date, $0) } }
        guard let first = series.first, let last = series.last else { return nil }
        let days = Int(last.0.timeIntervalSince(first.0) / 86400)
        guard series.count >= minReadings, Double(days) >= minDays else {
            return .capacity(.wait, soh: useSOH, falling: false, readings: series.count, days: days)
        }
        let n = min(window, series.count / 2)
        let start = median(series.prefix(n).map(\.1))
        let end = median(series.suffix(n).map(\.1))
        guard start > 0 else { return nil }
        let drop = (start - end) / start * 100
        guard drop >= (useSOH ? sohScatter : capacityScatter) else {
            return .capacity(.ok, soh: useSOH, falling: false, readings: series.count, days: days)
        }
        let years = meanDate(series.suffix(n).map(\.0)).timeIntervalSince(meanDate(series.prefix(n).map(\.0))) / (365.25 * 86400)
        let fast = years <= 0 || drop / years > warrantyRate
        return .capacity(fast ? .watch : .ok, soh: useSOH, falling: true, readings: series.count, days: days)
    }

    static func delta(_ points: [LogPoint], chemistry: String?) -> Row? {
        // Near full or empty healthy cells part too, so sessions there are left out.
        let values = points.filter { p in
            [p.socStart, p.socEnd].allSatisfy { $0.map(CellAnomalies.socRange.contains) ?? true }
        }.compactMap(\.cellDeltaMV)
        guard !values.isEmpty else { return nil }
        let n = min(window, values.count / 2)
        guard values.count >= minReadings else {
            return .delta(.wait, latestMV: median(Array(values.suffix(window))), readings: values.count)
        }
        let start = median(Array(values.prefix(n)))
        let end = median(Array(values.suffix(n)))
        let rising = end - start >= CellAnomalies.limitMV(chemistry: chemistry)
        return .delta(rising ? .watch : .ok, latestMV: median(Array(values.suffix(window))), readings: values.count)
    }

    static func aux(_ points: [LogPoint]) -> Row? {
        guard let volts = points.last(where: { $0.aux12V != nil })?.aux12V else { return nil }
        return .aux(volts < auxLow ? .watch : .ok, volts: volts)
    }

    static func median(_ values: [Double]) -> Double {
        let s = values.sorted()
        guard !s.isEmpty else { return 0 }
        return s.count % 2 == 1 ? s[s.count / 2] : (s[s.count / 2 - 1] + s[s.count / 2]) / 2
    }

    private static func meanDate(_ dates: [Date]) -> Date {
        Date(timeIntervalSince1970: dates.map(\.timeIntervalSince1970).reduce(0, +) / Double(max(1, dates.count)))
    }
}

extension BatteryCheck.Row {
    var state: BatteryCheck.State {
        switch self {
        case .cells(let s, _, _), .capacity(let s, _, _, _, _), .delta(let s, _, _), .aux(let s, _): s
        }
    }
}
