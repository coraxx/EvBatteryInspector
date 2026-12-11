import Foundation
import Observation

/// One car, recognised by its VIN.
struct Vehicle: Codable, Identifiable, Hashable {
    var id: String              // VIN
    var name: String
    var profileID: String
    var isDemo: Bool
    var added: Date
}

/// What one connection left behind for the long-term view: the state of the battery at that
/// time and, if the car moved or charged meanwhile, what that cost or brought.
struct LogPoint: Codable, Identifiable, Hashable {
    enum Kind: String, Codable {
        case drive, charge, parked
    }

    var id: String              // same as the recording it came from
    var date: Date
    var duration: TimeInterval
    var kind: Kind

    var odometerKm: Double?
    var soh: Double?
    var sohResistance: Double?
    var capacityKWh: Double?
    var cycles: Double?
    var cellDeltaMV: Double?    // average over the session
    var tempC: Double?          // average of all battery sensors over the session
    var aux12V: Double?
    var software: String?

    var socStart: Double?
    var socEnd: Double?
    var kmDriven: Double?
    /// Energy taken out of the battery, negative when it gained energy.
    var energyKWh: Double?
    var maxChargeKW: Double?
    /// Each cell's average distance from the median cell in mV, at rest where there was rest.
    var cellOffsetsMV: [Double]? = nil

    /// Only for trips long enough that the whole-kilometre odometer does not spoil the figure.
    var consumption: Double? {
        guard kind == .drive, let km = kmDriven, km >= 5, let e = energyKWh, e > 0 else { return nil }
        return e / km * 100
    }

    var hasContent: Bool { soh != nil || capacityKWh != nil || odometerKm != nil }
}

/// A cell that sits apart from the others in reading after reading. One reading can be off for
/// many reasons (load, temperature, balancing); a cell that is low every time is worth watching.
struct CellAnomaly: Hashable {
    let cell: Int               // index, 0 = cell 1
    /// Average distance from the median over the readings looked at, mV.
    let offsetMV: Double
    /// Readings in which the cell was at least `limitMV` off, in the same direction.
    let count: Int
    let readings: Int
    /// The distance that counted as off for this car (`CellAnomalies.limitMV`).
    let limitMV: Double

    /// Far and lasting: twice the limit on average. Below that the cell is only worth watching.
    var strong: Bool { abs(offsetMV) >= limitMV * 2 }
}

enum CellAnomalies {
    /// A cell counts as off in a reading from this distance to the median. LFP cells sit very close
    /// together over most of the charge, so 10 mV already stands out; other cells drift more.
    static func limitMV(chemistry: String?) -> Double { chemistry == "lfp" ? 10 : 20 }
    /// Only readings between these charge levels count: near full or empty healthy cells part too.
    static let socRange = 15.0...90.0
    /// Only the latest readings count, so that a cell that has recovered drops out again.
    static let latest = 10
    static let minReadings = 3

    /// The cells that were off in at least 3 and at least 60 % of the latest readings of this car
    /// with the same number of cells, the farthest first.
    static func find(_ points: [LogPoint], cells: Int, limitMV: Double) -> [CellAnomaly] {
        let readings = points.sorted { $0.date < $1.date }.compactMap(\.cellOffsetsMV).filter { $0.count == cells }.suffix(latest)
        guard cells > 0, readings.count >= minReadings else { return [] }
        var found: [CellAnomaly] = []
        for cell in 0..<cells {
            let offsets = readings.map { $0[cell] }
            let low = offsets.filter { $0 <= -limitMV }.count
            let high = offsets.filter { $0 >= limitMV }.count
            let count = max(low, high)
            guard count >= minReadings, count * 10 >= readings.count * 6 else { continue }
            found.append(CellAnomaly(cell: cell, offsetMV: offsets.reduce(0, +) / Double(offsets.count),
                                     count: count, readings: readings.count, limitMV: limitMV))
        }
        return found.sorted { abs($0.offsetMV) > abs($1.offsetMV) }
    }

    /// How many of the latest readings with this number of cells `find` looks at, at most `latest`.
    static func readingCount(_ points: [LogPoint], cells: Int) -> Int {
        min(latest, points.compactMap(\.cellOffsetsMV).filter { $0.count == cells }.count)
    }

    /// The number of cells in the latest reading that kept the cells' distances, 0 without one.
    static func cellCount(_ points: [LogPoint]) -> Int {
        points.filter { $0.cellOffsetsMV != nil }.max { $0.date < $1.date }?.cellOffsetsMV?.count ?? 0
    }

    /// One cell's distance from the median in every reading with this number of cells, oldest first.
    static func history(_ points: [LogPoint], cell: Int, cells: Int) -> [(point: LogPoint, offsetMV: Double)] {
        points.sorted { $0.date < $1.date }.compactMap { p in
            guard let o = p.cellOffsetsMV, o.count == cells, cell < o.count else { return nil }
            return (p, o[cell])
        }
    }
}

/// Collects one session as it happens (or as a recording is read back) and turns it into a point.
struct SessionSummary {
    private(set) var samples = 0
    private var first: BatterySnapshot?
    private var last: BatterySnapshot?
    private var odoStart: Double?
    private var energyStart: Double?
    private var socStart: Double?
    private var integratedKWh = 0.0
    private var integrated = false
    private var deltaSum = 0.0, deltaCount = 0.0
    private var calmDeltaSum = 0.0, calmDeltaCount = 0.0
    private var tempSum = 0.0, tempCount = 0.0
    private var maxChargeKW: Double?
    private var previousPower: (Date, Double)?
    private var offsetSum: [Double] = [], offsetCount = 0.0
    private var calmOffsetSum: [Double] = [], calmOffsetCount = 0.0

    mutating func add(_ s: BatterySnapshot) {
        samples += 1
        if first == nil { first = s }
        last = s
        if odoStart == nil { odoStart = s.odometerKm }
        if energyStart == nil { energyStart = s.energyRemainingKWh }
        if socStart == nil { socStart = s.socDisplay ?? s.soc }
        if let median = s.cellMedian, (s.soc ?? s.socDisplay).map(CellAnomalies.socRange.contains) ?? true {
            let offsets = s.cellVoltages.map { ($0 - median) * 1000 }
            if offsets.count != offsetSum.count {
                // A different number of cells is a different reading; start again.
                offsetSum = Array(repeating: 0, count: offsets.count)
                calmOffsetSum = offsetSum
                offsetCount = 0
                calmOffsetCount = 0
            }
            for (i, o) in offsets.enumerated() { offsetSum[i] += o }
            offsetCount += 1
            if let a = s.current, abs(a) < 15 {
                for (i, o) in offsets.enumerated() { calmOffsetSum[i] += o }
                calmOffsetCount += 1
            }
        }
        if let d = s.cellDeltaMV {
            deltaSum += d
            deltaCount += 1
            // Load pulls the cells apart; only near rest is the spread comparable between days.
            if let a = s.current, abs(a) < 15 {
                calmDeltaSum += d
                calmDeltaCount += 1
            }
        }
        if !s.temperatures.isEmpty {
            tempSum += s.temperatures.reduce(0, +) / Double(s.temperatures.count)
            tempCount += 1
        } else if let lo = s.tempMin, let hi = s.tempMax {
            tempSum += (lo + hi) / 2
            tempCount += 1
        }
        if let p = s.powerKW {
            if p < 0 { maxChargeKW = max(maxChargeKW ?? 0, -p) }
            // Longer silences are not bridged; nobody knows what the car did meanwhile.
            if let (time, before) = previousPower {
                let dt = s.timestamp.timeIntervalSince(time)
                if dt > 0, dt < 30 {
                    integratedKWh += (p + before) / 2 * dt / 3600
                    integrated = true
                }
            }
            previousPower = (s.timestamp, p)
        }
    }

    func point(id: String) -> LogPoint? {
        guard let first, let last else { return nil }
        func number(_ key: String) -> Double? {
            guard let text = last.extra(key)?.value else { return nil }
            return Double(text.prefix { $0.isNumber })
        }
        let socEnd = last.socDisplay ?? last.soc
        let km = odoStart.flatMap { start in last.odometerKm.map { $0 - start } }
        // The battery's own energy counter beats adding up power from a poll every second or
        // slower, which misses most of what happens while driving.
        var energy: Double?
        if let start = energyStart, let end = last.energyRemainingKWh {
            energy = start - end
        } else if integrated {
            energy = integratedKWh
        }
        let gained = (energy ?? 0) < -0.1 || ((socEnd ?? 0) - (socStart ?? 0)) >= 0.5
        let kind: LogPoint.Kind = (km ?? 0) >= 1 ? .drive : gained ? .charge : .parked

        return LogPoint(
            id: id, date: first.timestamp, duration: last.timestamp.timeIntervalSince(first.timestamp), kind: kind,
            odometerKm: last.odometerKm, soh: last.sohIsEstimate ? nil : last.soh,
            sohResistance: number("sohResistance"),
            capacityKWh: last.capacityKWh, cycles: number("fullCycles"),
            cellDeltaMV: calmDeltaCount > 0 ? calmDeltaSum / calmDeltaCount : deltaCount > 0 ? deltaSum / deltaCount : nil,
            tempC: tempCount > 0 ? tempSum / tempCount : nil,
            aux12V: last.aux12V,
            software: last.extra("unitSoftware")?.value,
            socStart: socStart, socEnd: socEnd,
            kmDriven: km.flatMap { $0 >= 1 ? $0 : nil },
            energyKWh: energy, maxChargeKW: kind == .charge ? maxChargeKW : nil,
            cellOffsetsMV: cellOffsets)
    }

    /// Rounded to 0.1 mV; that is far below what one reading can tell.
    private var cellOffsets: [Double]? {
        let (sum, count) = calmOffsetCount > 0 ? (calmOffsetSum, calmOffsetCount) : (offsetSum, offsetCount)
        guard count > 0, !sum.isEmpty else { return nil }
        return sum.map { ($0 / count * 10).rounded() / 10 }
    }
}

/// Keeps one file per car with its points, independent of the recordings.
@MainActor
@Observable
final class GarageStore {
    private struct CarFile: Codable {
        var vehicle: Vehicle
        var points: [LogPoint]
        /// Points the user removed; they must not come back from their recording.
        var removed: [String]
    }

    private(set) var vehicles: [Vehicle] = []
    private var files: [String: CarFile] = [:]
    /// Counts every change of the points, so that results drawn from them can be kept until it moves.
    private(set) var revision = 0
    @ObservationIgnored let folder: URL

    init() {
        folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Fahrzeuge", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        for url in (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        where url.pathExtension == "json" {
            if let file = try? decoder.decode(CarFile.self, from: Data(contentsOf: url)) { files[file.vehicle.id] = file }
        }
        refresh()
    }

    private func refresh() {
        vehicles = files.values.map(\.vehicle).sorted { $0.added > $1.added }
    }

    private func write(_ vin: String) {
        revision += 1
        guard let file = files[vin] else { return }
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        if let data = try? encoder.encode(file) {
            try? data.write(to: folder.appendingPathComponent(vin + ".json"), options: .atomic)
        }
    }

    func points(_ vin: String) -> [LogPoint] { files[vin]?.points ?? [] }

    /// Adds the point or replaces the earlier state of the same session.
    func record(_ point: LogPoint, vin: String, profile: ProfileInfo, demo: Bool) {
        guard !vin.isEmpty, point.hasContent else { return }
        var file = files[vin] ?? CarFile(
            vehicle: Vehicle(id: vin, name: profile.name, profileID: profile.id, isDemo: demo, added: Date()),
            points: demo ? Self.demoHistory(leadingTo: point) : [], removed: [])
        guard !file.removed.contains(point.id) else { return }
        if let i = file.points.firstIndex(where: { $0.id == point.id }) {
            file.points[i] = point
        } else {
            file.points.append(point)
            file.points.sort { $0.date < $1.date }
        }
        let isNew = files[vin] == nil
        files[vin] = file
        if isNew { refresh() }
        write(vin)
    }

    func rename(_ vin: String, to name: String) {
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        guard !trimmed.isEmpty, files[vin] != nil else { return }
        files[vin]?.vehicle.name = trimmed
        refresh()
        write(vin)
    }

    func remove(_ point: LogPoint, vin: String) {
        files[vin]?.points.removeAll { $0.id == point.id }
        files[vin]?.removed.append(point.id)
        write(vin)
    }

    func delete(_ vehicle: Vehicle) {
        files[vehicle.id] = nil
        revision += 1
        try? FileManager.default.removeItem(at: folder.appendingPathComponent(vehicle.id + ".json"))
        refresh()
    }

    /// Takes in a car file from a backup. A car already here keeps its name and gets the points
    /// it lacks; points removed on either phone stay removed.
    func restore(_ data: Data) -> Bool {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let incoming = try? decoder.decode(CarFile.self, from: data), Backup.isSafeName(incoming.vehicle.id) else { return false }
        let vin = incoming.vehicle.id
        if var mine = files[vin] {
            let removed = mine.removed + incoming.removed.filter { !mine.removed.contains($0) }
            var points = mine.points.filter { !removed.contains($0.id) }
            for point in incoming.points where !removed.contains(point.id) && !points.contains(where: { $0.id == point.id }) {
                points.append(point)
            }
            mine.points = points.sorted { $0.date < $1.date }
            mine.removed = removed
            files[vin] = mine
        } else {
            files[vin] = incoming
        }
        refresh()
        write(vin)
        return true
    }

    /// Reads recordings made before this view existed. Each one is only looked at once.
    func importRecordings(from store: RecordingStore) {
        for meta in store.recordings {
            // Demo sessions are left out: their car gets an invented past when it first connects.
            guard !meta.isDemo, let vin = meta.vin, !vin.isEmpty else { continue }
            if let file = files[vin], file.removed.contains(meta.id) || file.points.contains(where: { $0.id == meta.id }) { continue }
            var summary = SessionSummary()
            for snapshot in store.load(meta) { summary.add(snapshot) }
            guard summary.samples >= 3, let point = summary.point(id: meta.id) else { continue }
            record(point, vin: vin, profile: ProfileInfo.find(meta.profileID), demo: meta.isDemo)
        }
    }

    func exportCSV(_ vehicle: Vehicle) -> URL? {
        func n(_ v: Double?, _ digits: Int) -> String { v.map { String(format: "%.\(digits)f", $0) } ?? "" }
        var text = "Date;Kind;Odometer km;SOH %;SOH resistance %;Capacity kWh;Full cycles;Cell delta mV;Battery temp °C;12 V;"
            + "SOC start %;SOC end %;Distance km;Energy kWh;Consumption kWh/100 km;Max. charge power kW;Software\n"
        for p in points(vehicle.id) {
            text += [p.date.formatted(.iso8601), p.kind.rawValue, n(p.odometerKm, 0), n(p.soh, 1), n(p.sohResistance, 0),
                     n(p.capacityKWh, 2), n(p.cycles, 0), n(p.cellDeltaMV, 1), n(p.tempC, 1), n(p.aux12V, 2),
                     n(p.socStart, 1), n(p.socEnd, 1), n(p.kmDriven, 0), n(p.energyKWh, 2), n(p.consumption, 1),
                     n(p.maxChargeKW, 1), p.software ?? ""].joined(separator: ";") + "\n"
        }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("history-\(vehicle.id).csv")
        return (try? text.write(to: url, atomically: true, encoding: .utf8)) == nil ? nil : url
    }

    /// An invented past for the demo car, so the charts have something to show.
    /// It ends where the demo car stands now, whatever its size.
    private static func demoHistory(leadingTo now: LogPoint) -> [LogPoint] {
        let count = 30
        let end = now.date
        let capacity = now.capacityKWh ?? 35.4
        let sohNow = now.soh ?? 95
        let kmNow = max(2000, now.odometerKm ?? 21_480)
        let delta = now.cellDeltaMV ?? 12
        return (0..<count).map { i in
            let progress = Double(i) / Double(count - 1)
            let date = end.addingTimeInterval(-(1 - progress) * 420 * 86400 - 3600)
            let season = cos((Double(Calendar.current.ordinality(of: .day, in: .year, for: date) ?? 1) - 200) / 365 * 2 * .pi)
            let temp = 13 + 11 * season + sin(Double(i) * 2.3) * 2.5
            let wobble = sin(Double(i) * 1.7) * 0.12
            let charging = i % 5 == 3
            let km = (18 + Double((i * 37) % 55)).rounded()
            let perKm = 14.2 + max(0, 20 - temp) * 0.34 + sin(Double(i) * 3.1) * 0.7
            return LogPoint(
                id: "demo-\(i)", date: date, duration: charging ? 5400 : km * 75, kind: charging ? .charge : .drive,
                odometerKm: (300 + progress * (kmNow - 450)).rounded(),
                soh: (sohNow + 2.2 - progress * 2.2).rounded(), sohResistance: 100,
                capacityKWh: capacity * (1.03 - progress * 0.03 + (temp - 13) * 0.001 + wobble / 36),
                cycles: (2 + progress * 93).rounded(),
                cellDeltaMV: delta * (0.55 + progress * 0.4 + abs(sin(Double(i) * 1.3)) * 0.12), tempC: temp, aux12V: 14.6,
                software: "CB_014_IFX3E2H_8.12.00",
                socStart: charging ? 32 : 78, socEnd: charging ? 80 : 78 - km * perKm / capacity,
                kmDriven: charging ? nil : km, energyKWh: charging ? -17.3 : km * perKm / 100,
                maxChargeKW: charging ? 9.4 : nil,
                // The demo's weak cells were less weak a year ago.
                cellOffsetsMV: now.cellOffsetsMV?.enumerated().map { c, o in
                    ((o * (0.5 + progress * 0.5) + sin(Double(i * 7 + c)) * 1.5) * 10).rounded() / 10
                })
        }
    }
}
