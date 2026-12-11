import Foundation

// Plays recorded OBD logs back through the vehicle files without a car. See Tools/replay/run.sh.
// Each log runs one setup and 15 reading cycles; a request the log does not contain answers NO DATA.
//
//   replay expect <vehicles dir> <log>...         prints the readings as JSON lines
//   replay forecast <vehicles dir> <fixture.json> prints the arrival forecast for a made-up route
//
// A log line looks like "18:24:41 > 22D440  < 0CB 0:62D4400C920C 1:930C...": every
// whitespace-separated token after "<" was one line of the adapter's answer.

@MainActor
final class ReplayTransport: OBDTransport {
    var onData: ((String) -> Void)?
    var isOpen = true
    private var answers: [String: [String]] = [:]
    private var next: [String: Int] = [:]
    private var header = ""

    init(log: String) {
        var header = ""
        for line in log.split(separator: "\n") {
            guard let gt = line.range(of: " > "), let lt = line.range(of: "  < ", range: gt.upperBound..<line.endIndex) else { continue }
            let command = line[gt.upperBound..<lt.lowerBound].replacingOccurrences(of: " ", with: "").uppercased()
            let answer = line[lt.upperBound...].split(whereSeparator: \.isWhitespace).joined(separator: "\r")
            if command.hasPrefix("ATSH") { header = String(command.dropFirst(4)) }
            if command.hasPrefix("AT") || command.hasPrefix("ST") { continue }
            answers[header + "|" + command, default: []].append(answer)
        }
    }

    func open() async throws {}
    func close() { isOpen = false }

    func write(_ text: String) {
        let command = text.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: " ", with: "").uppercased()
        let answer: String
        if command == "ATZ" {
            answer = "ELM327 v1.4b"
        } else if command.hasPrefix("ATSH") {
            header = String(command.dropFirst(4))
            answer = "OK"
        } else if command.hasPrefix("AT") || command.hasPrefix("ST") {
            answer = "OK"
        } else if let list = answers[header + "|" + command], !list.isEmpty {
            let i = next[header + "|" + command, default: 0]
            answer = list[min(i, list.count - 1)]
            next[header + "|" + command] = i + 1
        } else {
            answer = "NO DATA"
        }
        let reply = answer + "\r\r>"
        DispatchQueue.main.async { self.onData?(reply) }
    }
}

struct Reading: Encodable, Equatable {
    var cycle: Int
    var error: String?
    var cells: [Double]?
    var health: [Double]?
    var temps: [Double]?
    var soc, socDisplay, soh, packVoltage, current, energy, capacity, aux12V, tMin, tMax, odometer, speed: Double?
    var socDisplayEstimate: Bool?
    var sohEstimate: Bool?
    var vin: String?
    var extras: [String: String]?

    init(cycle: Int, _ s: BatterySnapshot?, error: String? = nil) {
        self.cycle = cycle
        self.error = error
        guard let s else { return }
        func r(_ v: Double?) -> Double? { v.map { ($0 * 10000).rounded() / 10000 } }
        cells = s.cellVoltages.isEmpty ? nil : s.cellVoltages.map { r($0)! }
        health = s.cellHealth.isEmpty ? nil : s.cellHealth.map { r($0)! }
        temps = s.temperatures.isEmpty ? nil : s.temperatures.map { r($0)! }
        soc = r(s.soc); socDisplay = r(s.socDisplay); soh = r(s.soh); packVoltage = r(s.packVoltage)
        current = r(s.current); energy = r(s.energyRemainingKWh); capacity = r(s.capacityKWh)
        aux12V = r(s.aux12V); tMin = r(s.reportedTempMin); tMax = r(s.reportedTempMax)
        odometer = r(s.odometerKm); speed = r(s.speedKmh)
        socDisplayEstimate = s.socDisplayIsEstimate ? true : nil
        sohEstimate = s.sohIsEstimate ? true : nil
        vin = s.vin
        extras = s.extras.isEmpty ? nil : Dictionary(s.extras.map { ($0.group + " / " + $0.label, $0.value) }, uniquingKeysWith: { $1 })
    }
}

@MainActor
func play(_ profile: VehicleProfile, log: String, cycles: Int) async -> [Reading] {
    let client = ELMClient(transport: ReplayTransport(log: log))
    var out: [Reading] = []
    do {
        try await profile.setup(client)
    } catch {
        return [Reading(cycle: -1, nil, error: "\(error)")]
    }
    var snapshot = BatterySnapshot()
    for cycle in 0..<cycles {
        do {
            snapshot = try await profile.poll(client, previous: snapshot, cycle: cycle)
            out.append(Reading(cycle: cycle, snapshot))
        } catch {
            out.append(Reading(cycle: cycle, nil, error: "\(error)"))
        }
    }
    return out
}

/// The profile id is the part after "obd-log-" in the file name.
func profileID(_ path: String) -> String? {
    let name = (path as NSString).lastPathComponent
    guard name.hasPrefix("obd-log-") else { return nil }
    return name.dropFirst(8).split(separator: "-").first.map(String.init)
}

@MainActor
func loadDefinitions(_ dir: String) throws -> [String: VehicleDefinition] {
    let files = try FileManager.default.contentsOfDirectory(atPath: dir)
    LabelCatalog.languageOverride = "de"
    LabelCatalog.shared = try JSONDecoder().decode(LabelCatalog.self,
        from: Data(contentsOf: URL(fileURLWithPath: dir + "/labels.json")))
    var defs: [String: VehicleDefinition] = [:]
    for f in files where f.hasSuffix(".vehicle.json") {
        let def = try VehicleDefinition.load(from: Data(contentsOf: URL(fileURLWithPath: dir + "/" + f)))
        defs[def.id] = def
    }
    return defs
}

/// Reads one recording (plain or packed); nil (after printing "unreadable") when its description is broken.
func loadRecording(_ metaPath: String) -> (RecordingMeta, [BatterySnapshot])? {
    let decoder = JSONDecoder()
    decoder.dateDecodingStrategy = .iso8601
    guard let meta = try? decoder.decode(RecordingMeta.self, from: Data(contentsOf: URL(fileURLWithPath: metaPath))) else {
        print("\((metaPath as NSString).lastPathComponent)\tunreadable")
        return nil
    }
    let base = String(metaPath.dropLast(".meta.json".count))
    var data = try? Data(contentsOf: URL(fileURLWithPath: base + ".jsonl"))
    if data == nil, let packed = try? Data(contentsOf: URL(fileURLWithPath: base + ".jsonl.zlib")) {
        data = try? (packed as NSData).decompressed(using: .zlib) as Data
    }
    var snapshots: [BatterySnapshot] = []
    var previous = BatterySnapshot()
    for line in (data ?? Data()).split(separator: UInt8(ascii: "\n")) {
        guard let sample = try? JSONDecoder().decode(RecordedSample.self, from: line) else { continue }
        previous = sample.snapshot(after: previous, start: meta.start, meta: meta)
        snapshots.append(previous)
    }
    return (meta, snapshots)
}

/// Prints a line per charge found in one recording, or "none".
func printCharges(_ metaPath: String) {
    guard let (meta, snapshots) = loadRecording(metaPath) else { return }
    let inputs = snapshots.map(ChargeInput.init)
    let sessions = ChargeAnalysis.sessions(inputs, marks: meta.chargeMarks ?? [])
    if sessions.isEmpty { print("\(meta.id)\tnone") }
    for s in sessions { print("\(meta.id)\t" + ChargeAnalysis.summary(s, since: meta.start.timeIntervalSince1970)) }
}

/// The made-up route of a forecast fixture, as read by both apps.
struct ForecastFixture: Decodable {
    struct Checkpoint: Decodable { var km: Double; var usedKWh: Double? }
    var socStart: Double
    var usableKWh: Double
    var history: [ArrivalForecast.PastDrive]
    var route: [ArrivalForecast.Segment]
    var checkpoints: [Checkpoint]
}

/// One line per vehicle file (its mass) and one for a car without history: the plan and the
/// forecast at each checkpoint of the fixture.
func printForecasts(_ defs: [String: VehicleDefinition], fixture: ForecastFixture) {
    func f(_ v: Double, _ digits: Int) -> String { String(format: "%.\(digits)f", v) }
    func line(_ name: String, mass: Double, history: [ArrivalForecast.PastDrive]) -> String {
        let extra = ArrivalForecast.calibration(history, massKg: mass)
        let plan = ArrivalForecast.plan(fixture.route, massKg: mass, extra: extra)
        var out = "\(name)\tmass \(f(mass, 0))\textra \(f(extra, 4))\tplan \(f(plan.totalKWh, 2)) kWh / \(f(plan.totalKm, 1)) km"
        for c in fixture.checkpoints {
            let soc = fixture.socStart - (c.usedKWh ?? 0) / fixture.usableKWh * 100
            let r = ArrivalForecast.forecast(plan, drivenKm: c.km, usedKWh: c.usedKWh, socNow: soc, usableKWh: fixture.usableKWh)
            out += "\t\(f(c.km, 0)) km\(c.usedKWh == nil ? "?" : "") \(f(r.soc, 1)) (\(f(r.socLow, 1))..\(f(r.socHigh, 1)))"
        }
        return out
    }
    for id in defs.keys.sorted() {
        print(line(id, mass: defs[id]!.massKg ?? ArrivalForecast.defaultMassKg, history: fixture.history))
    }
    print(line("no-history", mass: ArrivalForecast.defaultMassKg, history: []))
}

/// A made-up route line for RouteProfile, as read by both apps.
struct GeometryFixture: Decodable {
    var massKg: Double
    var line: [RoutePoint]
    var speeds: [Double]
    var positions: [RoutePoint]
    var alternative: [RoutePoint]
}

/// Heights of the geometry fixture's points for the height request.
func fixturePointHeight(_ p: RoutePoint) -> Double { 300 + 5000 * (p.lat - 46.5) + 2000 * abs(p.lon - 11.38) }

/// Heights of the geometry fixture: 40 m per km up to km 10, then 25 m per km down.
func fixtureHeight(_ km: Double) -> Double { km < 10 ? 300 + 40 * km : 700 - 25 * (km - 10) }

/// One line: the evenly spaced points, climbs, the plan and where each position lies on the route.
func printRoute(_ g: GeometryFixture) {
    func f(_ v: Double, _ digits: Int) -> String { String(format: "%.\(digits)f", v) }
    var total = 0.0
    for (a, b) in zip(g.line, g.line.dropFirst()) { total += RouteProfile.distanceM(a, b) }
    let r = RouteProfile.resample(g.line, speeds: g.speeds, defaultSpeedKmh: 60, spacingM: RouteProfile.spacingM(totalM: total))
    let heights = RouteProfile.smooth(r.km.map(fixtureHeight))
    let c = RouteProfile.climb(heights)
    let plan = ArrivalForecast.plan(RouteProfile.segments(km: r.km, heights: heights, speeds: r.speeds), massKg: g.massKg, extra: 0)
    var out = "route\tpoints \(r.points.count)\tkm \(f(r.km.last ?? 0, 2))\tup \(f(c.up, 1)) down \(f(c.down, 1))\tplan \(f(plan.totalKWh, 2)) kWh"
    for p in g.positions {
        let at = RouteProfile.progress(p, points: r.points, km: r.km)
        out += "\tat \(f(at.km, 2)) km off \(f(at.offM, 0)) m"
    }
    print(out)
    // The line and its alternative in one height request, with plenty of points and with few.
    let lines = [g.line, g.alternative].map { line -> (points: [RoutePoint], km: [Double], speeds: [Double]) in
        var total = 0.0
        for (a, b) in zip(line, line.dropFirst()) { total += RouteProfile.distanceM(a, b) }
        return RouteProfile.resample(line, speeds: nil, defaultSpeedKmh: 60, spacingM: RouteProfile.spacingM(totalM: total))
    }
    for limit in [500, 40] {
        let request = RouteProfile.heightRequest(points: lines.map(\.points), km: lines.map(\.km), limit: limit)
        let all = RouteProfile.heights(request, km: lines.map(\.km), answers: request.asked.map(fixturePointHeight))
        var out = "heights\tlimit \(limit)\tasked \(request.asked.count)"
        for (i, l) in lines.enumerated() {
            let shared = request.onFirst[i].compactMap { $0 }.count
            let c = RouteProfile.climb(RouteProfile.smooth(all[i]))
            out += "\troute \(i) points \(l.points.count) on first \(shared) up \(f(c.up, 1)) down \(f(c.down, 1))"
        }
        print(out)
    }
}

/// Each sample's position, then the same after leaving them out for sharing.
func printPositions(_ data: Data) {
    let decoder = JSONDecoder()
    let encoder = JSONEncoder()
    encoder.outputFormatting = .sortedKeys
    func samples(_ d: Data) -> [RecordedSample] {
        d.split(separator: UInt8(ascii: "\n")).compactMap { try? decoder.decode(RecordedSample.self, from: $0) }
    }
    let before = samples(data)
    let after = samples(RecordingStore.withoutLocation(data))
    for (i, s) in before.enumerated() {
        print("sample \(i)\t" + (s.lat.map { lat in String(format: "%.5f %.5f", lat, s.lon ?? 0) } ?? "no position"))
    }
    let unchanged = before.count == after.count && zip(before, after).allSatisfy { a, b in
        var plain = a
        plain.lat = nil
        plain.lon = nil
        return (try? encoder.encode(plain)) == (try? encoder.encode(b))
    }
    print("shared without position\tsamples \(after.count)\tpositions \(after.filter { $0.lat != nil || $0.lon != nil }.count)\tother values \(unchanged ? "unchanged" : "CHANGED")")
}

/// Garage.swift checks a restored car file's name with the app's Backup, which the replay leaves out.
enum Backup {
    static func isSafeName(_ name: String) -> Bool { !name.isEmpty && !name.contains("/") }
}

/// One made-up car for the battery check (Tools/replay/check/cases.json).
struct CheckCase: Decodable {
    struct Point: Decodable {
        var day: Double
        var soh: Double?
        var capacityKWh: Double?
        var cellDeltaMV: Double?
        var aux12V: Double?
        var socStart: Double?
        var socEnd: Double?
        var cellOffsetsMV: [Double]?
    }
    var name: String
    var chemistry: String?
    var points: [Point]
}

/// The battery check's rows for each made-up car, one line per car.
func printChecks(_ cases: [CheckCase]) {
    func n(_ v: Double, _ digits: Int) -> String { String(format: "%.\(digits)f", v) }
    for c in cases {
        let points = c.points.enumerated().map { i, p in
            LogPoint(id: "\(c.name)-\(i)", date: Date(timeIntervalSince1970: p.day * 86400), duration: 600, kind: .parked,
                     soh: p.soh, capacityKWh: p.capacityKWh, cellDeltaMV: p.cellDeltaMV, aux12V: p.aux12V,
                     socStart: p.socStart, socEnd: p.socEnd, cellOffsetsMV: p.cellOffsetsMV)
        }
        var line = c.name
        for row in BatteryCheck.rows(points, chemistry: c.chemistry) {
            switch row {
            case let .cells(state, cells, readings):
                line += "\tcells \(state.rawValue) \(cells) readings \(readings)"
            case let .capacity(state, soh, falling, readings, days):
                line += "\tcapacity \(state.rawValue) \(soh ? "soh" : "kWh") \(falling ? "falling" : "steady") readings \(readings) days \(days)"
            case let .delta(state, latestMV, readings):
                line += "\tdelta \(state.rawValue) \(n(latestMV, 1)) mV readings \(readings)"
            case let .aux(state, volts):
                line += "\taux \(state.rawValue) \(n(volts, 2)) V"
            }
        }
        print(line)
    }
}

@MainActor
func main() async {
    let args = CommandLine.arguments
    // "report <fixture.json> [n]": writes the report text, which Android must write identically.
    // With n, the raw lines are repeated n times to check the size limit.
    if args.count == 3 || args.count == 4, args[1] == "report" {
        do {
            var data = try JSONDecoder().decode(ReportData.self, from: Data(contentsOf: URL(fileURLWithPath: args[2])))
            if args.count == 4, let n = Int(args[3]) { data.raw = Array(repeating: data.raw, count: n).flatMap { $0 } }
            print(ReportText.markdown(data), terminator: "")
            exit(0)
        } catch {
            print("report fixture: \(error)")
            exit(1)
        }
    }
    // "charge <recording.meta.json>...": the charges found in recordings, which Android must find identically.
    if args.count >= 3, args[1] == "charge" {
        for path in args[2...] { printCharges(path) }
        exit(0)
    }
    // "drive <recording.meta.json>...": distance, acceleration and climb of each recording, which
    // Android must work out identically (the playback's drive chart).
    if args.count >= 3, args[1] == "drive" {
        for path in args[2...] {
            guard let (meta, snapshots) = loadRecording(path) else { continue }
            let km = drivenDistances(snapshots).last ?? 0
            let a = accelerations(snapshots).compactMap { $0 }
            var line = "\(meta.id)\tkm \(String(format: "%.2f", km))"
            if let lo = a.min(), let hi = a.max() { line += "\taccel \(String(format: "%.2f", lo))..\(String(format: "%.2f", hi))" }
            if let c = climb(snapshots) { line += "\tclimb +\(String(format: "%.1f", c.up)) -\(String(format: "%.1f", c.down))" }
            print(line)
        }
        exit(0)
    }
    // "route <geometry.json>": route line to evenly spaced points and segments, which Android
    // must work out identically.
    if args.count == 3, args[1] == "route" {
        do {
            printRoute(try JSONDecoder().decode(GeometryFixture.self, from: Data(contentsOf: URL(fileURLWithPath: args[2]))))
            exit(0)
        } catch {
            print("route: \(error)")
            exit(1)
        }
    }
    // "positions <recording.jsonl>": the positions in a made-up recording, and that sharing it
    // without them drops only those, which Android must do identically.
    if args.count == 3, args[1] == "positions" {
        guard let data = try? Data(contentsOf: URL(fileURLWithPath: args[2])) else { print("positions: no file"); exit(1) }
        printPositions(data)
        exit(0)
    }
    // "check <cases.json>": the battery check for made-up cars, which Android must work out identically.
    if args.count == 3, args[1] == "check" {
        do {
            printChecks(try JSONDecoder().decode([CheckCase].self, from: Data(contentsOf: URL(fileURLWithPath: args[2]))))
            exit(0)
        } catch {
            print("check: \(error)")
            exit(1)
        }
    }
    // "forecast <vehicles dir> <fixture.json>": the arrival forecast for a made-up route, which
    // Android must work out identically.
    if args.count == 4, args[1] == "forecast" {
        do {
            let fixture = try JSONDecoder().decode(ForecastFixture.self, from: Data(contentsOf: URL(fileURLWithPath: args[3])))
            printForecasts(try loadDefinitions(args[2]), fixture: fixture)
            exit(0)
        } catch {
            print("forecast: \(error)")
            exit(1)
        }
    }
    guard args.count >= 4, args[1] == "expect" else {
        print("usage: replay expect <vehicles dir> <log>... | replay report <fixture.json> [n] | replay charge <meta.json>... | replay drive <meta.json>... | replay forecast <vehicles dir> <fixture.json> | replay route <geometry.json> | replay positions <recording.jsonl> | replay check <cases.json>")
        exit(2)
    }
    let defs: [String: VehicleDefinition]
    do { defs = try loadDefinitions(args[2]) } catch { print("vehicles: \(error)"); exit(1) }
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys]

    for path in args[3...] {
        guard let id = profileID(path), let def = defs[id], def.engine == "uds",
              let log = try? String(contentsOfFile: path, encoding: .utf8) else { continue }
        let readings = await play(DefinitionProfile(def, nominalKWh: def.nominalOptions.last), log: log, cycles: 15)
        let name = (path as NSString).lastPathComponent
        for r in readings {
            print("\(name)\t" + String(decoding: try! encoder.encode(r), as: UTF8.self))
        }
    }
}

await main()
