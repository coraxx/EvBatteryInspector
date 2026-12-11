import Foundation

/// One extra value a vehicle reports beyond the common set.
struct Metric: Identifiable, Hashable {
    var id: String { group + "/" + label }
    let group: String
    let label: String
    let value: String
    /// Keys from vehicles/labels.json, so code can find a value whatever language it is shown in.
    var groupKey: String? = nil
    var key: String? = nil
    /// The value for the car report: English, with a decimal point. Nil when `value` is already that.
    var report: String? = nil
}

/// Everything known about the pack at one moment. Missing values stay nil.
struct BatterySnapshot {
    var timestamp = Date()
    var cellVoltages: [Double] = []     // V, index 0 = cell 1
    var cellHealth: [Double] = []       // %, per cell (only some vehicles)
    var temperatures: [Double] = []     // °C, one per sensor

    var soc: Double?                    // % as the BMS sees it
    var socDisplay: Double?             // % as shown in the car
    var socDisplayIsEstimate = false
    var soh: Double?                    // %
    var sohIsEstimate = false
    var packVoltage: Double?            // V
    var current: Double?                // A, positive = discharge
    var energyRemainingKWh: Double?
    var capacityKWh: Double?
    var aux12V: Double?
    var reportedTempMin: Double?
    var reportedTempMax: Double?
    var extras: [Metric] = []
    var vin: String?
    var odometerKm: Double?
    var speedKmh: Double?
    var altitudeM: Double?              // m above the start of the session, from the phone's barometer (opt-in)
    var latitude: Double?               // the phone's position ("Record position", opt-in)
    var longitude: Double?

    var powerKW: Double? {
        guard let v = packVoltage, let a = current else { return nil }
        return v * a / 1000
    }
    var cellMin: Double? { cellVoltages.min() }
    var cellMax: Double? { cellVoltages.max() }
    var cellAverage: Double? {
        cellVoltages.isEmpty ? nil : cellVoltages.reduce(0, +) / Double(cellVoltages.count)
    }
    /// The middle cell voltage: the typical cell, which a single outlier does not pull along.
    var cellMedian: Double? { cellVoltages.median }
    var cellDeltaMV: Double? {
        guard let lo = cellMin, let hi = cellMax else { return nil }
        return (hi - lo) * 1000
    }
    var tempMin: Double? { temperatures.min() ?? reportedTempMin }
    var tempMax: Double? { temperatures.max() ?? reportedTempMax }

    mutating func set(_ group: String, _ label: String, _ value: String, groupKey: String? = nil, key: String? = nil,
                      report: String? = nil) {
        let m = Metric(group: group, label: label, value: value, groupKey: groupKey, key: key, report: report)
        if let i = extras.firstIndex(where: { $0.id == m.id }) { extras[i] = m } else { extras.append(m) }
    }

    /// Sets an extra value by its keys in vehicles/labels.json, named in the user's language.
    mutating func set(groupKey: String, key: String, _ value: String, labels: LabelCatalog = .shared,
                      report: String? = nil) {
        set(labels.group(groupKey), labels.label(key), value, groupKey: groupKey, key: key, report: report)
    }

    /// The extra value with this label key, e.g. "fullCycles".
    func extra(_ key: String) -> Metric? { extras.first { $0.key == key } }
}

/// One point of the session history used for charts and CSV export.
struct Sample: Identifiable {
    let id = UUID()
    let time: Date
    let soc: Double?
    let powerKW: Double?
    let packVoltage: Double?
    let current: Double?
    let cellMin: Double?
    let cellMax: Double?
    let deltaMV: Double?
    let tempMin: Double?
    let tempMax: Double?
    let altitudeM: Double?

    init(_ s: BatterySnapshot) {
        time = s.timestamp
        soc = s.soc ?? s.socDisplay
        powerKW = s.powerKW
        packVoltage = s.packVoltage
        current = s.current
        cellMin = s.cellMin
        cellMax = s.cellMax
        deltaMV = s.cellDeltaMV
        tempMin = s.tempMin
        tempMax = s.tempMax
        altitudeM = s.altitudeM
    }
}

func fmt(_ value: Double?, _ digits: Int = 1, _ unit: String = "") -> String {
    guard let value else { return "–" }
    let n = value.formatted(.number.precision(.fractionLength(digits)))
    return unit.isEmpty ? n : "\(n) \(unit)"
}

extension Array where Element == UInt8 {
    func u8(_ i: Int) -> Int? { i < count ? Int(self[i]) : nil }
    func u16(_ i: Int) -> Int? { i + 1 < count ? Int(self[i]) << 8 | Int(self[i + 1]) : nil }
    func u32(_ i: Int) -> Int? {
        guard i + 3 < count else { return nil }
        return Int(self[i]) << 24 | Int(self[i + 1]) << 16 | Int(self[i + 2]) << 8 | Int(self[i + 3])
    }
    func s16(_ i: Int) -> Int? { u16(i).map { Int(Int16(truncatingIfNeeded: $0)) } }
    func s32(_ i: Int) -> Int? { u32(i).map { Int(Int32(truncatingIfNeeded: $0)) } }
    var hex: String { map { String(format: "%02X", $0) }.joined() }
}

extension Array where Element == Double {
    /// The middle value (mean of the two middle ones for an even count); nil when empty.
    var median: Double? {
        guard !isEmpty else { return nil }
        let sorted = self.sorted()
        let mid = sorted.count / 2
        return sorted.count.isMultiple(of: 2) ? (sorted[mid - 1] + sorted[mid]) / 2 : sorted[mid]
    }
}
