import Foundation

/// One moment as the charge analysis sees it. Built from a live snapshot or a recorded one.
struct ChargeInput {
    var time: Double            // seconds since 1970
    var powerKW: Double?        // positive = discharge
    var speedKmh: Double?
    var odometerKm: Double?
    var soc: Double?
    var voltage: Double?
    var current: Double?
    var tempMin: Double?
    var tempMax: Double?
    var cellMin: Double?
    var cellMax: Double?
    var capacityKWh: Double?

    init(_ s: BatterySnapshot) {
        time = s.timestamp.timeIntervalSince1970
        powerKW = s.powerKW
        speedKmh = s.speedKmh
        odometerKm = s.odometerKm
        soc = s.socDisplay ?? s.soc
        voltage = s.packVoltage
        current = s.current
        tempMin = s.tempMin
        tempMax = s.tempMax
        cellMin = s.cellMin
        cellMax = s.cellMax
        capacityKWh = s.capacityKWh
    }

    var deltaMV: Double? {
        guard let lo = cellMin, let hi = cellMax else { return nil }
        return (hi - lo) * 1000
    }
}

/// A stretch the user marked as one charge with "Start charge" (charge mode). Seconds since 1970;
/// no end while the charge mode runs, or when the app was stopped before it ended.
struct ChargeMark: Codable, Hashable {
    var start: Double
    var end: Double?
    /// "ac" or "dc": suggested from the power once current flows, changeable by the user.
    var kind: String?
    /// The user's name for the charger. Stays on the phone like the rest of the recording.
    var place: String?
}

/// A stretch of a recording or of the live session in which the car was charged.
struct ChargeSession {
    let points: [ChargeInput]
    /// Still going on: the last moment of the data belongs to it.
    let ongoing: Bool
    /// The user's mark (charge mode), when the charge was marked rather than found in the data.
    var mark: ChargeMark?
    var marked: Bool { mark != nil }

    var start: Date { Date(timeIntervalSince1970: points.first?.time ?? 0) }
    var end: Date { Date(timeIntervalSince1970: points.last?.time ?? 0) }
    var duration: TimeInterval { (points.last?.time ?? 0) - (points.first?.time ?? 0) }

    /// Energy into the pack, from voltage times current (charger losses are not included).
    var energyKWh: Double { ChargeAnalysis.energy(points) }
    var averageKW: Double? { duration > 0 ? energyKWh / (duration / 3600) : nil }
    var maxKW: Double? { points.compactMap { $0.powerKW.map { -$0 } }.max() }
    var nowKW: Double? { points.last?.powerKW.map { -$0 } }
    /// In charge mode, but no current flows yet (or the charger paused).
    var waiting: Bool { marked && ongoing && (nowKW ?? 0) < -ChargeAnalysis.chargeKW }
    var socStart: Double? { points.first { $0.soc != nil }?.soc }
    var socEnd: Double? { points.last { $0.soc != nil }?.soc }
    var tempStart: Double? { points.first { $0.tempMax != nil }?.tempMax }
    var tempEnd: Double? { points.last { $0.tempMax != nil }?.tempMax }
    var tempPeak: Double? { points.compactMap(\.tempMax).max() }
    var maxDeltaMV: Double? { points.compactMap(\.deltaMV).max() }

    /// Minutes until [target] % at the present power, or nil when there is no sensible answer.
    /// Only an estimate: most cars charge slower towards the top.
    func minutesTo(_ target: Double, capacityKWh fallback: Double?) -> Double? {
        guard let soc = socEnd, soc < target, let kW = nowKW, kW > 0.5,
              let capacity = points.last?.capacityKWh ?? fallback, capacity > 0 else { return nil }
        return (target - soc) / 100 * capacity / kW * 60
    }
}

/// Finds charging in a series of moments. Negative power alone is not enough: recuperation on a
/// long descent looks the same. A stretch counts as charging when the car stands still (speed
/// 0, odometer unchanged), nothing is drawn from the pack in between, and it lasts a few minutes.
/// Without speed and odometer the power must also be steady, which recuperation never is.
///
/// Android has the same code in ChargeAnalysis.kt; Tools/replay/charge-expected.txt keeps both equal.
enum ChargeAnalysis {
    /// At or below this the pack takes energy in (charging or recuperating).
    static let chargeKW = -0.5
    /// At or above this the pack gives energy off, which ends a charge.
    static let drainKW = 0.5
    /// Moving faster than this is driving.
    static let movingKmh = 1.0
    /// A longer silence (car asleep, app stopped) ends a charge.
    static let maxGap: TimeInterval = 300
    /// A pause without charge (e.g. the charger restarting) may last this long inside one charge.
    static let maxPause: TimeInterval = 120
    /// A finished charge must last this long; a running one is shown after [minOngoing].
    static let minDuration: TimeInterval = 180
    static let minOngoing: TimeInterval = 60
    /// Typical step from one reading to the next, relative to the power. Recuperation jumps
    /// around with every touch of the pedal, a charger holds its power.
    static let maxJitter = 0.15
    /// Above this the charge is suggested as DC; AC chargers give at most 22 kW.
    static let dcKW = 23.0

    /// AC or DC from the power, once current has flowed for a minute; nil before.
    static func suggestedKind(_ s: ChargeSession) -> String? {
        let charging = s.points.filter { ($0.powerKW ?? 0) <= chargeKW }
        guard let a = charging.first, let b = charging.last, b.time - a.time >= 60, let peak = s.maxKW else { return nil }
        return peak > dcKW ? "dc" : "ac"
    }

    /// The charges in [inputs]. A stretch inside one of the [marks] is one charge however it looks:
    /// pauses of any length, the minutes before the current flows and short charges all belong to
    /// it. Only moving ends it early. The rest is searched as described above.
    static func sessions(_ inputs: [ChargeInput], marks: [ChargeMark] = []) -> [ChargeSession] {
        var result: [ChargeSession] = []
        var from = 0    // first moment not yet handed out
        for mark in marks.sorted(by: { $0.start < $1.start }) {
            let endTime = mark.end ?? .infinity
            guard let first = inputs[from...].firstIndex(where: { $0.time >= mark.start }) else { break }
            guard inputs[first].time <= endTime, !isMoving(inputs[first]) else { continue }
            var last = first
            var cut = false
            while last + 1 < inputs.count, inputs[last + 1].time <= endTime {
                if isMoving(inputs[last + 1]) { cut = true; break }
                last += 1
            }
            let start = chargeStart(inputs, at: first, floor: from)
            result += automatic(Array(inputs[from..<start]))
            result.append(ChargeSession(points: Array(inputs[start...last]), ongoing: mark.end == nil && !cut, mark: mark))
            from = last + 1
        }
        result += automatic(Array(inputs[from...]))
        return result
    }

    private static func isMoving(_ p: ChargeInput) -> Bool { (p.speedKmh ?? 0) > movingKmh }

    /// A charge already running when the mark began belongs to it: walks back over charging
    /// moments and short pauses, but not over driving or drawing power.
    private static func chargeStart(_ inputs: [ChargeInput], at index: Int, floor: Int) -> Int {
        var start = index
        var lastCharge = inputs[index].time
        var i = index - 1
        while i >= floor {
            let p = inputs[i]
            if lastCharge - p.time > maxPause || isMoving(p) || (p.powerKW ?? 0) >= drainKW { break }
            if let kW = p.powerKW, kW <= chargeKW {
                start = i
                lastCharge = p.time
            }
            i -= 1
        }
        return start
    }

    private static func automatic(_ inputs: [ChargeInput]) -> [ChargeSession] {
        var result: [ChargeSession] = []
        var first: Int?
        var lastCharge = 0

        func close(ongoing: Bool) {
            guard let f = first else { return }
            first = nil
            let run = Array(inputs[f...lastCharge])
            if accept(run, ongoing: ongoing) { result.append(ChargeSession(points: run, ongoing: ongoing)) }
        }

        for (i, p) in inputs.enumerated() {
            if first != nil, i > 0, p.time - inputs[i - 1].time > maxGap { close(ongoing: false) }
            let moving = (p.speedKmh ?? 0) > movingKmh
            if let kW = p.powerKW, kW <= chargeKW, !moving {
                if first == nil { first = i }
                lastCharge = i
            } else if first != nil {
                let draining = (p.powerKW ?? 0) >= drainKW
                if moving || draining || p.time - inputs[lastCharge].time > maxPause { close(ongoing: false) }
            }
        }
        if first != nil {
            // Still charging when the data ends, unless the charge stopped a while ago.
            close(ongoing: inputs[inputs.count - 1].time - inputs[lastCharge].time <= maxPause)
        }
        return result
    }

    /// The charge going on at the end of [inputs], if any.
    static func ongoing(_ inputs: [ChargeInput], marks: [ChargeMark] = []) -> ChargeSession? {
        guard let last = sessions(inputs, marks: marks).last, last.ongoing else { return nil }
        return last
    }

    private static func accept(_ run: [ChargeInput], ongoing: Bool) -> Bool {
        guard let a = run.first, let b = run.last else { return false }
        if b.time - a.time < (ongoing ? minOngoing : minDuration) { return false }
        let odometers = run.compactMap(\.odometerKm)
        if let lo = odometers.min(), let hi = odometers.max(), hi - lo >= 1 { return false }
        if energy(run) < 0.05 { return false }
        let knowsMotion = run.contains { $0.speedKmh != nil } || !odometers.isEmpty
        if !knowsMotion, jitter(run) > maxJitter { return false }
        return true
    }

    /// Median step between consecutive charging readings, relative to the power.
    static func jitter(_ run: [ChargeInput]) -> Double {
        let kW = run.compactMap(\.powerKW).filter { $0 <= chargeKW }
        let steps = zip(kW, kW.dropFirst()).map { abs($1 - $0) / max(abs($0), 1) }.sorted()
        guard !steps.isEmpty else { return 0 }
        return steps[steps.count / 2]
    }

    /// kWh taken in over the points, trapezoids between readings; gaps longer than [maxGap] are skipped.
    static func energy(_ points: [ChargeInput]) -> Double {
        var kWh = 0.0
        for (a, b) in zip(points, points.dropFirst()) {
            let dt = b.time - a.time
            guard dt > 0, dt <= maxGap, let pa = a.powerKW, let pb = b.powerKW else { continue }
            kWh -= (pa + pb) / 2 * dt / 3600
        }
        return kWh
    }

    /// One line per charge for the shared test (Tools/replay/charge-expected.txt), in a fixed format.
    static func summary(_ s: ChargeSession, since origin: Double) -> String {
        func f(_ v: Double?, _ digits: Int) -> String { v.map { String(format: "%.\(digits)f", $0) } ?? "-" }
        return [f((s.points.first?.time ?? 0) - origin, 1), f(s.duration, 1), f(s.energyKWh, 2), f(s.averageKW, 1),
                f(s.maxKW, 1), f(s.socStart, 1), f(s.socEnd, 1), f(s.tempStart, 1), f(s.tempEnd, 1),
                f(s.maxDeltaMV, 0), "\(s.points.count)", s.ongoing ? "ongoing" : "done"].joined(separator: "\t")
            + (s.mark.map { "\tmarked\t\($0.kind ?? "-")\t\($0.place ?? "-")" } ?? "")
    }

    /// The charge as a table for spreadsheets. Column names stay English.
    static func csv(_ s: ChargeSession) -> String {
        func f(_ v: Double?, _ digits: Int) -> String { v.map { String(format: "%.\(digits)f", $0) } ?? "" }
        let t0 = s.points.first?.time ?? 0
        /// Quoted when it holds a comma, quote or line break.
        func text(_ v: String?) -> String {
            guard let v else { return "" }
            return v.contains(where: { ",\"\n\r".contains($0) }) ? "\"" + v.replacingOccurrences(of: "\"", with: "\"\"") + "\"" : v
        }
        let kind = text(s.mark?.kind), place = text(s.mark?.place)
        var lines = ["time_s,soc_pct,charge_power_kw,voltage_v,charge_current_a,temp_min_c,temp_max_c,cell_min_v,cell_max_v,cell_delta_mv,kind,place"]
        for p in s.points {
            lines.append([f(p.time - t0, 1), f(p.soc, 1), f(p.powerKW.map { -$0 }, 2), f(p.voltage, 1), f(p.current.map { -$0 }, 1),
                          f(p.tempMin, 1), f(p.tempMax, 1), f(p.cellMin, 4), f(p.cellMax, 4), f(p.deltaMV, 0), kind, place].joined(separator: ","))
        }
        return lines.joined(separator: "\n") + "\n"
    }
}
