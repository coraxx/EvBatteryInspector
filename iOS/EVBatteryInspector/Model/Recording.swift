import Foundation
import Observation

/// What the list of recordings shows without opening the data file.
struct RecordingMeta: Codable, Identifiable, Hashable {
    var id: String
    var profileID: String
    var profileName: String
    var isDemo: Bool
    var vin: String?
    var odometerKm: Double?
    var start: Date
    var end: Date
    var samples: Int
    var socStart: Double?
    var socEnd: Double?
    var cellCount: Int
    var maxDeltaMV: Double?
    var distanceKm: Double?     // driven during the recording; nil in old files until worked out
    var chargedKWh: Double?     // taken in by all charges found in it (0 = none); nil until worked out
    var chargeMarks: [ChargeMark]?  // stretches the user marked as a charge (charge mode)
    var hasLocation: Bool?          // holds positions ("Record position"); asked about before sharing

    var duration: TimeInterval { end.timeIntervalSince(start) }
}

/// One stored moment. Cells and temperatures are whole numbers to keep the file small.
struct RecordedSample: Codable {
    var t: Double           // seconds since the recording started
    var v: [Int]            // cell voltages in 0.1 mV
    var c: [Int]            // temperatures in 0.1 °C
    var h: [Int]?           // cell health in 0.1 %
    var soc: Double?
    var socD: Double?
    var soh: Double?
    var sohEst: Bool?
    var pv: Double?
    var cur: Double?
    var en: Double?
    var cap: Double?
    var a12: Double?
    var tmin: Double?
    var tmax: Double?
    var odo: Double?        // odometer in km, only written when it changes
    var spd: Double?        // speed in km/h
    var alt: Double?        // altitude in m above the start, from the phone's barometer (opt-in)
    var lat: Double?        // the phone's position, 5 decimals (about 1 m), "Record position" (opt-in)
    var lon: Double?
    var x: [[String]]?      // extra values as [group, label, value, groupKey, key], only written when they change

    init(_ s: BatterySnapshot, start: Date, extras: [Metric]?, odometer: Double?) {
        func r(_ value: Double?) -> Double? { value.map { ($0 * 1000).rounded() / 1000 } }
        t = (s.timestamp.timeIntervalSince(start) * 10).rounded() / 10
        v = s.cellVoltages.map { Int(($0 * 10_000).rounded()) }
        c = s.temperatures.map { Int(($0 * 10).rounded()) }
        h = s.cellHealth.isEmpty ? nil : s.cellHealth.map { Int(($0 * 10).rounded()) }
        soc = r(s.soc)
        socD = r(s.socDisplay)
        soh = r(s.soh)
        sohEst = s.sohIsEstimate ? true : nil
        pv = r(s.packVoltage)
        cur = r(s.current)
        en = r(s.energyRemainingKWh)
        cap = r(s.capacityKWh)
        a12 = r(s.aux12V)
        tmin = r(s.reportedTempMin)
        tmax = r(s.reportedTempMax)
        odo = odometer
        spd = s.speedKmh.map { ($0 * 10).rounded() / 10 }
        alt = s.altitudeM.map { ($0 * 10).rounded() / 10 }
        lat = s.latitude.map { ($0 * 100_000).rounded() / 100_000 }
        lon = s.longitude.map { ($0 * 100_000).rounded() / 100_000 }
        x = extras.map { $0.map { m in [m.group, m.label, m.value] + (m.key.map { [m.groupKey ?? "", $0] } ?? []) } }
    }

    /// Rebuilds the full picture; extras carry over from the moment before.
    func snapshot(after previous: BatterySnapshot, start: Date, meta: RecordingMeta) -> BatterySnapshot {
        var s = BatterySnapshot()
        s.timestamp = start.addingTimeInterval(t)
        s.cellVoltages = v.map { Double($0) / 10_000 }
        s.temperatures = c.map { Double($0) / 10 }
        s.cellHealth = (h ?? []).map { Double($0) / 10 }
        s.soc = soc
        s.socDisplay = socD
        s.soh = soh
        s.sohIsEstimate = sohEst ?? false
        s.packVoltage = pv
        s.current = cur
        s.energyRemainingKWh = en
        s.capacityKWh = cap
        s.aux12V = a12
        s.reportedTempMin = tmin
        s.reportedTempMax = tmax
        s.vin = meta.vin
        // Older recordings only kept the last reading for the whole session.
        s.odometerKm = odo ?? previous.odometerKm ?? meta.odometerKm
        s.speedKmh = spd
        s.altitudeM = alt
        s.latitude = lat
        s.longitude = lon
        s.extras = x.map { $0.compactMap { e in
            guard e.count >= 3 else { return nil }
            return Metric(group: e[0], label: e[1], value: e[2], groupKey: e.count >= 5 ? e[3] : nil, key: e.count >= 5 ? e[4] : nil)
        } } ?? previous.extras
        return s
    }
}

/// Keeps the recordings folder: one small description file and one data file per session.
@MainActor
@Observable
final class RecordingStore {
    private(set) var recordings: [RecordingMeta] = []
    @ObservationIgnored let folder: URL

    init() {
        folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Aufnahmen", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        reload()
    }

    nonisolated func metaURL(_ id: String) -> URL { folder.appendingPathComponent(id + ".meta.json") }
    nonisolated func liveURL(_ id: String) -> URL { folder.appendingPathComponent(id + ".jsonl") }
    nonisolated func packedURL(_ id: String) -> URL { folder.appendingPathComponent(id + ".jsonl.zlib") }

    func reload() {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        recordings = files.filter { $0.lastPathComponent.hasSuffix(".meta.json") }
            .compactMap { try? decoder.decode(RecordingMeta.self, from: Data(contentsOf: $0)) }
            .sorted { $0.start > $1.start }
        fillInSummaries()
    }

    /// Recordings from before the distance or the charged energy was stored get them worked out
    /// once from their data. Runs only when the store is created, before anything records, so a
    /// plain file found here was left by an app that was stopped mid-recording: it gets packed.
    /// Long recordings take seconds to read, so this runs in the background.
    private func fillInSummaries() {
        let todo = recordings
        Task.detached(priority: .utility) { [self] in
            let files = FileManager.default
            for meta in todo {
                let orphan = files.fileExists(atPath: liveURL(meta.id).path)
                if meta.distanceKm == nil || meta.chargedKWh == nil,
                   orphan || files.fileExists(atPath: packedURL(meta.id).path) {
                    var updated = meta
                    let snapshots = load(meta)
                    updated.distanceKm = updated.distanceKm ?? drivenDistances(snapshots).last ?? 0
                    updated.chargedKWh = chargedEnergy(snapshots, marks: meta.chargeMarks ?? [])
                    let done = updated
                    await MainActor.run {
                        // Deleted in the meantime: leave it gone.
                        if recordings.contains(where: { $0.id == done.id }) { save(done) }
                    }
                }
                if orphan { pack(meta.id) }
            }
        }
    }

    func save(_ meta: RecordingMeta) {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        if let data = try? encoder.encode(meta) { try? data.write(to: metaURL(meta.id), options: .atomic) }
        if let i = recordings.firstIndex(where: { $0.id == meta.id }) {
            recordings[i] = meta
        } else {
            recordings.insert(meta, at: 0)
        }
    }

    func delete(_ meta: RecordingMeta) {
        for url in [metaURL(meta.id), liveURL(meta.id), packedURL(meta.id)] {
            try? FileManager.default.removeItem(at: url)
        }
        recordings.removeAll { $0.id == meta.id }
    }

    /// Takes in a recording from a backup unless it is already here. Returns whether it was new.
    /// `id` comes from the archive and was checked by the caller; the description must match it.
    func restore(id: String, meta metaData: Data, packed: Data) -> Bool {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let meta = try? decoder.decode(RecordingMeta.self, from: metaData), meta.id == id,
              !recordings.contains(where: { $0.id == meta.id }),
              (try? packed.write(to: packedURL(meta.id), options: .atomic)) != nil else { return false }
        save(meta)
        recordings.sort { $0.start > $1.start }
        return true
    }

    /// Shrinks a finished recording; the plain file is kept only while it is being written.
    nonisolated func pack(_ id: String) {
        guard let plain = try? Data(contentsOf: liveURL(id)),
              let packed = try? (plain as NSData).compressed(using: .zlib) else { return }
        do {
            try (packed as Data).write(to: packedURL(id), options: .atomic)
            try FileManager.default.removeItem(at: liveURL(id))
        } catch {}
    }

    private nonisolated func rawData(_ id: String) -> Data? {
        if let plain = try? Data(contentsOf: liveURL(id)) { return plain }
        guard let packed = try? Data(contentsOf: packedURL(id)) else { return nil }
        return try? (packed as NSData).decompressed(using: .zlib) as Data
    }

    nonisolated func load(_ meta: RecordingMeta) -> [BatterySnapshot] {
        guard let data = rawData(meta.id) else { return [] }
        let decoder = JSONDecoder()
        var result: [BatterySnapshot] = []
        var previous = BatterySnapshot()
        for line in data.split(separator: UInt8(ascii: "\n")) {
            guard let sample = try? decoder.decode(RecordedSample.self, from: line) else { continue }
            previous = sample.snapshot(after: previous, start: meta.start, meta: meta)
            result.append(previous)
        }
        return result
    }

    /// A plain-text copy for sharing: the description on the first line, then one line per moment.
    /// Without `location` the positions are left out (the default when sharing).
    func exportURL(_ meta: RecordingMeta, location: Bool = false) -> URL? {
        guard var data = rawData(meta.id) else { return nil }
        var meta = meta
        if !location, meta.hasLocation == true {
            data = Self.withoutLocation(data)
            meta.hasLocation = nil
        }
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        var out = (try? encoder.encode(meta)) ?? Data()
        out.append(UInt8(ascii: "\n"))
        out.append(data)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(meta.id + ".jsonl")
        return (try? out.write(to: url, options: .atomic)) == nil ? nil : url
    }
}

extension RecordingStore {
    /// The recording's lines without `lat` and `lon`; everything else stays as written.
    nonisolated static func withoutLocation(_ data: Data) -> Data {
        let decoder = JSONDecoder()
        let encoder = JSONEncoder()
        var out = Data()
        for line in data.split(separator: UInt8(ascii: "\n")) {
            guard var sample = try? decoder.decode(RecordedSample.self, from: line) else { continue }
            if sample.lat == nil, sample.lon == nil {
                out.append(line)
            } else {
                sample.lat = nil
                sample.lon = nil
                guard let plain = try? encoder.encode(sample) else { continue }
                out.append(plain)
            }
            out.append(UInt8(ascii: "\n"))
        }
        return out
    }
}

/// Energy taken in by all charges in the snapshots, 0 when there was none.
func chargedEnergy(_ snapshots: [BatterySnapshot], marks: [ChargeMark]) -> Double {
    let kWh = ChargeAnalysis.sessions(snapshots.map(ChargeInput.init), marks: marks).reduce(0) { $0 + $1.energyKWh }
    return (kWh * 100).rounded() / 100
}

/// Kilometres since the start for each moment, added up from the speed. Recordings without speed
/// fall back to the odometer, which on the ë-C3 only moves when a drive ends.
func drivenDistances(_ snapshots: [BatterySnapshot]) -> [Double] {
    guard let first = snapshots.first else { return [] }
    if snapshots.contains(where: { ($0.speedKmh ?? 0) > 0 }) {
        var km = 0.0
        var result = [0.0]
        for (a, b) in zip(snapshots, snapshots.dropFirst()) {
            let dt = b.timestamp.timeIntervalSince(a.timestamp)
            // A long gap means the car stopped answering; nothing is guessed across it.
            if dt > 0, dt < 30, let va = a.speedKmh, let vb = b.speedKmh { km += (va + vb) / 2 * dt / 3600 }
            result.append(km)
        }
        return result
    }
    let start = first.odometerKm
    return snapshots.map { s in
        guard let start, let now = s.odometerKm else { return 0 }
        return max(0, now - start)
    }
}

/// Acceleration in m/s² for each moment, from the speed of the moments before and after it
/// (positive = speeding up). Nil where the speed or a neighbour is missing, or across a gap.
func accelerations(_ snapshots: [BatterySnapshot]) -> [Double?] {
    snapshots.indices.map { i in
        let a = snapshots[max(i - 1, 0)], b = snapshots[min(i + 1, snapshots.count - 1)]
        let dt = b.timestamp.timeIntervalSince(a.timestamp)
        guard dt > 0, dt < 30, let va = a.speedKmh, let vb = b.speedKmh else { return nil }
        return ((vb - va) / 3.6 / dt * 100).rounded() / 100
    }
}

/// Metres climbed and descended. A change only counts once it reaches 3 m, so the barometer's
/// small jitter does not add up over a long drive.
func climb(_ snapshots: [BatterySnapshot]) -> (up: Double, down: Double)? {
    let heights = snapshots.compactMap(\.altitudeM)
    guard var anchor = heights.first else { return nil }
    var up = 0.0, down = 0.0
    for h in heights.dropFirst() {
        if h - anchor >= 3 { up += h - anchor; anchor = h }
        else if anchor - h >= 3 { down += anchor - h; anchor = h }
    }
    return ((up * 10).rounded() / 10, (down * 10).rounded() / 10)
}

/// Writes the running session to disk, one line per poll.
@MainActor
final class Recorder {
    private let store: RecordingStore
    private var meta: RecordingMeta
    private var handle: FileHandle?
    private var lastExtras: [Metric] = []
    private var lastOdometer: Double?
    private var lastMoment: (time: Date, speed: Double)?
    private let encoder = JSONEncoder()

    init(store: RecordingStore, info: ProfileInfo, demo: Bool) {
        self.store = store
        let now = Date()
        let stamp = now.formatted(.iso8601.year().month().day().time(includingFractionalSeconds: false))
            .replacingOccurrences(of: ":", with: "-")
        meta = RecordingMeta(id: "rec-\(info.id)-\(stamp)", profileID: info.id, profileName: info.name, isDemo: demo,
                             vin: nil, odometerKm: nil, start: now, end: now, samples: 0,
                             socStart: nil, socEnd: nil, cellCount: 0, maxDeltaMV: nil, distanceKm: 0)
    }

    var id: String { meta.id }

    func append(_ s: BatterySnapshot) {
        if handle == nil {
            // The file only appears once the car has actually delivered something.
            meta.start = s.timestamp
            let url = store.liveURL(meta.id)
            FileManager.default.createFile(atPath: url.path, contents: nil)
            handle = try? FileHandle(forWritingTo: url)
        }
        let extras = s.extras == lastExtras && meta.samples > 0 ? nil : s.extras
        lastExtras = s.extras
        let odometer = s.odometerKm == lastOdometer ? nil : s.odometerKm
        lastOdometer = s.odometerKm
        guard var line = try? encoder.encode(RecordedSample(s, start: meta.start, extras: extras, odometer: odometer)) else { return }
        line.append(UInt8(ascii: "\n"))
        try? handle?.write(contentsOf: line)

        let soc = s.socDisplay ?? s.soc
        meta.samples += 1
        meta.end = s.timestamp
        meta.vin = s.vin ?? meta.vin
        meta.odometerKm = s.odometerKm ?? meta.odometerKm
        meta.socStart = meta.socStart ?? soc
        meta.socEnd = soc ?? meta.socEnd
        meta.cellCount = max(meta.cellCount, s.cellVoltages.count)
        if let delta = s.cellDeltaMV { meta.maxDeltaMV = max(meta.maxDeltaMV ?? 0, delta) }
        if s.latitude != nil, meta.hasLocation != true {
            meta.hasLocation = true
            store.save(meta)
        }
        // Same rule as drivenDistances(), so the list and the playback agree.
        if let v = s.speedKmh {
            if let last = lastMoment {
                let dt = s.timestamp.timeIntervalSince(last.time)
                if dt > 0, dt < 30 { meta.distanceKm = (meta.distanceKm ?? 0) + (last.speed + v) / 2 * dt / 3600 }
            }
            lastMoment = (s.timestamp, v)
        } else {
            lastMoment = nil
        }
        if meta.samples == 1 || meta.samples % 20 == 0 { store.save(meta) }
    }

    /// The charge mode began: the stretch from now on is one charge.
    func startChargeMark(_ date: Date) {
        meta.chargeMarks = (meta.chargeMarks ?? []) + [ChargeMark(start: date.timeIntervalSince1970)]
        checkpoint()
    }

    /// The charge mode ended (or the session did): closes the open mark.
    func endChargeMark(_ date: Date) {
        guard var marks = meta.chargeMarks, let i = marks.lastIndex(where: { $0.end == nil }) else { return }
        marks[i].end = date.timeIntervalSince1970
        meta.chargeMarks = marks
        checkpoint()
    }

    /// The user changed the charge type or the charger name of a mark.
    func updateChargeMark(_ mark: ChargeMark) {
        guard var marks = meta.chargeMarks, let i = marks.lastIndex(where: { $0.start == mark.start }) else { return }
        marks[i].kind = mark.kind
        marks[i].place = mark.place
        meta.chargeMarks = marks
        checkpoint()
    }

    /// Writes the description so far, for when iOS may stop the app without warning.
    func checkpoint() {
        if meta.samples > 0 { store.save(meta) }
    }

    func finish() {
        try? handle?.close()
        handle = nil
        guard meta.samples > 0 else { return }
        if meta.samples < 3 {
            store.delete(meta)
        } else {
            meta.chargedKWh = chargedEnergy(store.load(meta), marks: meta.chargeMarks ?? [])
            store.save(meta)
            store.pack(meta.id)
        }
    }
}
