import Foundation

/// One vehicle file from vehicles/*.vehicle.json, shared with the Android app.
/// The format is described in vehicles/README.md.
struct VehicleDefinition: Decodable {
    struct Scan: Decodable { let tx: String; let rx: String; let `protocol`: String }
    struct Demo: Decodable { let kind: String; let cells: Int?; let temps: Int?; let lfp: Bool? }
    struct ControlUnit: Decodable { let `protocol`: String; let tx: String; let rx: String }

    struct Output: Decodable {
        let type: String
        let at: Int?
        let mul: Double?
        let div: Double?
        let add: Double?
        let abs: Bool?
        let times: String?
        let needs: String?
        let raw: [Double?]?
        let value: [Double?]?
        let skipRaw: [Double]?
        let clamp: [Double]?
        let target: String?
        let extra: [String]?
        let decimals: Int?
        let unit: String?
        let map: [String: String]?
        let mapOther: String?
        let format: String?
        /// Lists: at most this many values, starting at `at`.
        let count: Int?
        /// Lists: add to the list an earlier step set in the same cycle instead of replacing it.
        let append: Bool?
    }

    struct Step: Decodable {
        let unit: String
        let did: String?
        let vin: Bool?
        let every: Int?
        let unless: String?
        let retryAfter: String?
        let series: [[String]]?
        let remember: Bool?
        let item: Output?
        let outputs: [Output]?
    }

    struct Derived: Decodable {
        let target: String
        let op: String
        let from: [String]
        let mul: Double?
        let add: Double?
        let clamp: [Double]?
        let estimate: Bool?
        let when: String?

        private enum Keys: String, CodingKey { case target, op, from, mul, add, clamp, estimate, when }
        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: Keys.self)
            target = try c.decode(String.self, forKey: .target)
            op = try c.decode(String.self, forKey: .op)
            if let list = try? c.decode([String].self, forKey: .from) { from = list } else { from = [try c.decode(String.self, forKey: .from)] }
            mul = try c.decodeIfPresent(Double.self, forKey: .mul)
            add = try c.decodeIfPresent(Double.self, forKey: .add)
            clamp = try c.decodeIfPresent([Double].self, forKey: .clamp)
            estimate = try c.decodeIfPresent(Bool.self, forKey: .estimate)
            when = try c.decodeIfPresent(String.self, forKey: .when)
        }
    }

    let format: Int
    let id: String
    let engine: String
    let name: String
    let models: String
    let status: String
    let note: [String: String]
    let nominalOptions: [Double]
    /// `lfp`, `nmc` or `nca` when every battery the file covers has that cell type.
    let chemistry: String?
    /// Typical mass of the car ready to drive in kg, for the arrival forecast.
    let massKg: Double?
    let sources: [String]?
    let scan: Scan
    let demo: Demo
    let units: [String: ControlUnit]?
    let setup: [Step]?
    let poll: [Step]?
    let derived: [Derived]?

    static func load(from data: Data) throws -> VehicleDefinition {
        try JSONDecoder().decode(VehicleDefinition.self, from: data)
    }
}

/// Group and label names for extra values, from vehicles/labels.json.
struct LabelCatalog: Decodable {
    let groups: [String: [String: String]]
    let labels: [String: [String: String]]

    nonisolated(unsafe) static var shared = LabelCatalog(groups: [:], labels: [:])

    /// The language the extras are shown in: the one the app itself runs in, so labels match the
    /// rest of the screen. A name missing in that language falls back to English.
    nonisolated(unsafe) static var languageOverride: String?
    static var language: String {
        if let languageOverride { return languageOverride }
        let code = Bundle.main.preferredLocalizations.first ?? "en"
        return String(code.prefix { $0 != "-" && $0 != "_" })
    }

    func group(_ key: String) -> String { Self.pick(groups[key]) ?? key }
    func label(_ key: String) -> String { Self.pick(labels[key]) ?? key }
    /// The English name, for the car report.
    func englishLabel(_ key: String) -> String { labels[key]?["en"] ?? key }

    private static func pick(_ names: [String: String]?) -> String? {
        guard let names else { return nil }
        return names[language] ?? names["en"] ?? names.values.first
    }
}

/// Reads a vehicle as its file describes it.
@MainActor
final class DefinitionProfile: UDSProfileBase, VehicleProfile {
    private let def: VehicleDefinition
    private let nominalKWh: Double?
    private let labels: LabelCatalog
    private var currentUnit: String?
    private var currentProtocol: String?
    /// Values read during setup, applied to every snapshot.
    private var constants = BatterySnapshot()
    private var constantFields: [String] = []
    /// Identifiers that answered, per series step, once the first pass is done.
    private var present: [Int: [UInt16]] = [:]
    /// Fields set during the current cycle, for "unless" and derived "missing".
    private var setNow: Set<String> = []

    init(_ def: VehicleDefinition, nominalKWh: Double?, labels: LabelCatalog = LabelCatalog.shared) {
        self.def = def
        self.nominalKWh = nominalKWh
        self.labels = labels
    }

    func setup(_ client: ELMClient) async throws {
        _ = try await client.reset()
        forgetUnsupported()
        currentUnit = nil
        currentProtocol = nil
        present = [:]
        constants = BatterySnapshot()
        constantFields = []

        for step in def.setup ?? [] {
            try await select(step.unit, client)
            if step.vin == true {
                constants.vin = await client.readVIN()
                continue
            }
            guard let didText = step.did, let did = UInt16(didText, radix: 16) else { continue }
            var data = try? await client.readDID(did)
            if data == nil, let retry = step.retryAfter {
                _ = try? await client.request(retry)
                data = try? await client.readDID(did)
            }
            guard let data else { continue }
            setNow = []
            for output in step.outputs ?? [] { apply(output, data, to: &constants) }
            constantFields += setNow
        }
    }

    func poll(_ client: ELMClient, previous: BatterySnapshot, cycle: Int) async throws -> BatterySnapshot {
        var s = previous
        s.timestamp = Date()
        successes = 0
        setNow = []
        s.vin = constants.vin ?? s.vin
        for field in constantFields { copy(field, from: constants, to: &s) }
        for m in constants.extras { s.set(m.group, m.label, m.value, groupKey: m.groupKey, key: m.key) }
        setNow = Set(constantFields)

        for (index, step) in (def.poll ?? []).enumerated() {
            if cycle % max(1, step.every ?? 1) != 0 { continue }
            if let unless = step.unless, setNow.contains(unless) { continue }
            try await select(step.unit, client)

            if let ranges = step.series, let item = step.item {
                try await readSeries(index, ranges, item, remember: step.remember == true, client, &s)
            } else if let didText = step.did, let did = UInt16(didText, radix: 16) {
                guard let data = try await read(client, did) else { continue }
                for output in step.outputs ?? [] { apply(output, data, to: &s) }
            }
        }

        for d in def.derived ?? [] { derive(d, &s) }
        if successes == 0 { throw OBDError.noData }
        return s
    }

    // MARK: Units

    private func select(_ name: String, _ client: ELMClient) async throws {
        guard name != currentUnit, let unit = def.units?[name] else { return }
        if unit.protocol != currentProtocol {
            try await client.at("ATSP" + unit.protocol)
            currentProtocol = unit.protocol
        }
        try await client.target(tx: unit.tx, rx: unit.rx)
        currentUnit = name
    }

    // MARK: Series

    private func readSeries(_ index: Int, _ ranges: [[String]], _ item: VehicleDefinition.Output,
                            remember: Bool, _ client: ELMClient, _ s: inout BatterySnapshot) async throws {
        let all: [UInt16] = ranges.flatMap { r -> [UInt16] in
            guard r.count == 2, let a = UInt16(r[0], radix: 16), let b = UInt16(r[1], radix: 16), a <= b else { return [] }
            return Array(a...b)
        }
        var values: [Double] = []
        var answered: [UInt16] = []
        for did in present[index] ?? all {
            guard let data = try await read(client, did), let raw = number(item, data) else { continue }
            if item.skipRaw?.contains(raw) == true { continue }
            let v = scale(item, raw)
            guard inRange(v, item.value) else { continue }
            values.append(v)
            answered.append(did)
        }
        guard !values.isEmpty, let target = item.target else { return }
        setList(target, values, &s)
        if remember { present[index] = answered }
    }

    // MARK: Decoding

    private func apply(_ o: VehicleDefinition.Output, _ data: [UInt8], to s: inout BatterySnapshot) {
        if let needs = o.needs, field(needs, s) == nil { return }
        switch o.type {
        case "u8[]", "s8[]", "u16[]":
            let width = o.type == "u16[]" ? 2 : 1
            var raws: [Double] = []
            var i = o.at ?? 0
            while i >= 0, i + width <= data.count, raws.count < (o.count ?? Int.max) {
                switch o.type {
                case "u8[]": raws.append(Double(data[i]))
                case "s8[]": raws.append(Double(Int8(bitPattern: data[i])))
                default: raws.append(Double(Int(data[i]) << 8 | Int(data[i + 1])))
                }
                i += width
            }
            let values = raws.filter { !(o.skipRaw?.contains($0) ?? false) }.map { scale(o, $0) }.filter { inRange($0, o.value) }
            guard !values.isEmpty, let target = o.target else { return }
            if o.append == true, setNow.contains(target) {
                setList(target, list(target, s) + values, &s)
            } else {
                setList(target, values, &s)
            }
        case "ascii":
            let text = String(decoding: data.filter { $0 > 0x20 && $0 < 0x7F }, as: UTF8.self)
            if !text.isEmpty, let e = o.extra, e.count == 2 { s.set(groupKey: e[0], key: e[1], text, labels: labels) }
        case "dmy":
            guard data.count == 3, (1...31).contains(data[0]), (1...12).contains(data[1]), data[2] < 100,
                  let e = o.extra, e.count == 2 else { return }
            s.set(groupKey: e[0], key: e[1], String(format: "%02d.%02d.20%02d", data[0], data[1], data[2]), labels: labels)
        default:
            guard let raw = number(o, data), inRange(raw, o.raw) else { return }
            if o.skipRaw?.contains(raw) == true { return }
            var v = scale(o, raw)
            if let times = o.times {
                guard let factor = field(times, s) else { return }
                v *= factor
            }
            if let c = o.clamp, c.count == 2 { v = min(c[1], max(c[0], v)) }
            guard inRange(v, o.value) else { return }
            if let target = o.target {
                setField(target, v, &s)
            } else if let e = o.extra, e.count == 2 {
                let text: String
                var report: String?
                if let map = o.map {
                    let key = map[String(Int(raw))] ?? o.mapOther ?? String(Int(raw))
                    text = labels.label(key).replacingOccurrences(of: "{raw}", with: String(Int(raw)))
                    report = labels.englishLabel(key).replacingOccurrences(of: "{raw}", with: String(Int(raw)))
                } else if o.format == "integer" {
                    text = String(Int(v.rounded())) + (o.unit.map { " " + $0 } ?? "")
                } else {
                    text = fmt(v, o.decimals ?? 1, o.unit ?? "")
                    report = ReportText.number(v, o.decimals ?? 1) + (o.unit.map { $0.isEmpty ? "" : " " + $0 } ?? "")
                }
                s.set(groupKey: e[0], key: e[1], text, labels: labels, report: report)
            }
        }
    }

    private func number(_ o: VehicleDefinition.Output, _ d: [UInt8]) -> Double? {
        let at = o.at ?? 0
        let n: Int?
        switch o.type {
        case "u8": n = d.u8(at)
        case "s8": n = d.count > at ? Int(Int8(bitPattern: d[at])) : nil
        case "u16le": n = d.count >= at + 2 ? Int(d[at]) | Int(d[at + 1]) << 8 : nil
        case "u16": n = d.u16(at)
        case "u24": n = d.count >= at + 3 ? Int(d[at]) << 16 | Int(d[at + 1]) << 8 | Int(d[at + 2]) : nil
        case "u32": n = d.u32(at)
        case "s16": n = d.s16(at)
        case "s32": n = d.s32(at)
        case "uint": n = d.count >= 4 ? d.u32(0) : d.count >= 2 ? d.u16(0) : d.u8(0)
        default: n = nil
        }
        return n.map(Double.init)
    }

    private func scale(_ o: VehicleDefinition.Output, _ raw: Double) -> Double {
        let v = raw * (o.mul ?? 1) / (o.div ?? 1) + (o.add ?? 0)
        return o.abs == true ? Swift.abs(v) : v
    }

    private func inRange(_ v: Double, _ range: [Double?]?) -> Bool {
        guard let range, range.count == 2 else { return true }
        if let lo = range[0], v < lo { return false }
        if let hi = range[1], v > hi { return false }
        return true
    }

    // MARK: Derived

    private func derive(_ d: VehicleDefinition.Derived, _ s: inout BatterySnapshot) {
        switch d.when ?? "missing" {
        case "always": break
        case "empty": if field(d.target, s) != nil { return }
        default: if setNow.contains(d.target) { return }
        }
        var v: Double?
        switch d.op {
        case "sum":
            // Only fresh values add up to something meaningful.
            guard setNow.contains(d.from.first ?? "") else { return }
            let list = list(d.from.first ?? "", s)
            v = list.isEmpty ? nil : list.reduce(0, +)
        case "linear":
            v = field(d.from.first ?? "", s).map { $0 * (d.mul ?? 1) + (d.add ?? 0) }
        case "percentOf":
            if d.from.count == 2, let a = field(d.from[0], s), let b = field(d.from[1], s) { v = a * b / 100 }
        case "ratioToNominal":
            if let nominalKWh, nominalKWh > 0, let a = field(d.from.first ?? "", s) { v = a / nominalKWh * 100 }
        default:
            v = nil
        }
        guard var value = v else { return }
        if let c = d.clamp, c.count == 2 { value = min(c[1], max(c[0], value)) }
        setField(d.target, value, &s)
        if d.estimate == true {
            if d.target == "socDisplay" { s.socDisplayIsEstimate = true }
            if d.target == "soh" { s.sohIsEstimate = true }
        }
    }

    // MARK: Snapshot fields

    private func setField(_ name: String, _ v: Double, _ s: inout BatterySnapshot) {
        switch name {
        case "soc": s.soc = v
        case "socDisplay": s.socDisplay = v; s.socDisplayIsEstimate = false
        case "soh": s.soh = v; s.sohIsEstimate = false
        case "packVoltage": s.packVoltage = v
        case "current": s.current = v
        case "energyRemainingKWh": s.energyRemainingKWh = v
        case "capacityKWh": s.capacityKWh = v
        case "aux12V": s.aux12V = v
        case "reportedTempMin": s.reportedTempMin = v
        case "reportedTempMax": s.reportedTempMax = v
        case "odometerKm": s.odometerKm = v
        case "speedKmh": s.speedKmh = v
        default: return
        }
        setNow.insert(name)
    }

    private func setList(_ name: String, _ v: [Double], _ s: inout BatterySnapshot) {
        switch name {
        case "cellVoltages": s.cellVoltages = v
        case "cellHealth": s.cellHealth = v
        case "temperatures": s.temperatures = v
        default: return
        }
        setNow.insert(name)
    }

    private func field(_ name: String, _ s: BatterySnapshot) -> Double? {
        switch name {
        case "soc": s.soc
        case "socDisplay": s.socDisplay
        case "soh": s.soh
        case "packVoltage": s.packVoltage
        case "current": s.current
        case "energyRemainingKWh": s.energyRemainingKWh
        case "capacityKWh": s.capacityKWh
        case "aux12V": s.aux12V
        case "reportedTempMin": s.reportedTempMin
        case "reportedTempMax": s.reportedTempMax
        case "odometerKm": s.odometerKm
        case "speedKmh": s.speedKmh
        default: nil
        }
    }

    private func list(_ name: String, _ s: BatterySnapshot) -> [Double] {
        switch name {
        case "cellVoltages": s.cellVoltages
        case "cellHealth": s.cellHealth
        case "temperatures": s.temperatures
        default: []
        }
    }

    private func copy(_ name: String, from c: BatterySnapshot, to s: inout BatterySnapshot) {
        if let v = field(name, c) {
            switch name {
            case "socDisplay": s.socDisplay = v
            case "soh": s.soh = v
            default: setField(name, v, &s)
            }
        } else if !list(name, c).isEmpty {
            setList(name, list(name, c), &s)
        }
    }
}
