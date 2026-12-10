import Foundation

/// Everything a car report contains. `ReportRunner` collects it, `ReportText` writes it.
/// The Android app writes the same text from the same data; Tools/replay checks both against
/// Tools/replay/report-fixture.json and report-expected.md.
struct ReportData: Codable, Equatable {
    var car = ""
    var battery = ""
    var note = ""
    /// The full VIN as read. It never appears in the text: `ReportText` keeps the first 11 characters.
    var vin: String?
    var profileID = ""
    var profileName = ""
    /// The cell type the vehicle file gives, if any.
    var chemistry: String?
    var demo = false
    var connection = ""
    var ati = ""
    var at1 = ""
    var sti = ""
    var stdi = ""
    var voltage = ""
    var flowControl = false
    var requests = 0
    var answers = 0
    var completed = 0
    var milliseconds = 0
    var longest = 0
    var problems: [String] = []
    var obdProtocol = ""
    var obdLines: [String] = []
    var profileError: String?
    var values: ReportValues?
    var raw: [String] = []
    /// "Other car": the control units that answered the search.
    var units: [ReportUnit] = []
    /// "Other car": [vehicle file id, result] of one read with each vehicle file's battery unit.
    var fileChecks: [[String]] = []
    /// The guided test: the same values read in several situations, in `ReportSituation.order`.
    var situations: [ReportSituation] = []
    /// "Other car": how the identifiers for the guided test were found, in English.
    var situationSearch = ""
    var app = ""

    /// Errors that show the adapter itself struggles; "?", NO DATA or STOPPED do not count.
    static let seriousProblems = ["BUFFERFULL", "CANERROR", "BUSERROR", "DATAERROR", "RXERROR", "FBERROR", "LVRESET"]

    var averageMs: Int? { completed > 0 ? milliseconds / completed : nil }

    var voltageValue: Double? {
        Double(voltage.uppercased().replacingOccurrences(of: "V", with: "").trimmingCharacters(in: .whitespaces))
    }

    var reasons: [ReportReason] {
        var out: [ReportReason] = []
        if answers == 0 { out.append(.noAnswer) }
        if !flowControl { out.append(.noFlowControl) }
        if problems.contains(where: { p in Self.seriousProblems.contains { p.contains($0) } }) { out.append(.adapterErrors) }
        if answers > 0, let ms = averageMs, ms > 250 { out.append(.slow) }
        if let v = voltageValue, v < 11.8 { out.append(.lowVoltage) }
        return out
    }

    var verdict: ReportVerdict {
        let r = reasons
        if r.contains(.noFlowControl) { return .unsuitable }
        if r.contains(.noAnswer) { return .unknown }
        if r.contains(.adapterErrors) || r.contains(.slow) { return .limited }
        return .good
    }
}

/// A control unit that answered the search, with what it says about itself.
struct ReportUnit: Codable, Equatable {
    var tx = ""
    var rx = ""
    var name = ""
    var part = ""
    var supplier = ""
}

/// One situation of the guided test (parked, heater on, charging, rolling) and what was read in it.
struct ReportSituation: Codable, Equatable {
    var id = ""
    /// Read with the vehicle file.
    var values: ReportValues?
    /// "Other car": [request, answer in hex] of every identifier that answered at the start.
    var answers: [[String]] = []

    static let order = ["parked", "heater", "charging", "rolling"]
}

/// The battery values one reading produced, as far as the vehicle file found them.
struct ReportValues: Codable, Equatable {
    var soc: Double?
    var socDisplay: Double?
    var soh: Double?
    var sohEstimate = false
    var packVoltage: Double?
    var current: Double?
    var cells = 0
    var cellMin: Double?
    var cellMax: Double?
    var temps = 0
    var tempMin: Double?
    var tempMax: Double?
    var capacityKWh: Double?
    var energyKWh: Double?
    var aux12V: Double?
    var odometerKm: Double?
    var speedKmh: Double?
    /// Extra values as [key, value].
    var extras: [[String]] = []
}

enum ReportVerdict: String { case good, limited, unsuitable, unknown }
enum ReportReason: String { case noAnswer, noFlowControl, adapterErrors, slow, lowVoltage }

/// Writes a report as Markdown, always in English so that maintainers can read every report.
enum ReportText {
    static let format = 1
    /// Stands for removed characters; the preview highlights it.
    static let mask = "******"
    /// Requests whose answers identify the car or a control unit; they never go into a report.
    static let rawLimit = 40_000
    /// The "Other car" entry: no vehicle file for the car yet.
    static let otherID = "other"
    static let hiddenRequests = ["22F190", "22F18C", "22F198", "22F199", "22F19D", "0902"]

    static func maskedVIN(_ vin: String) -> String { String(vin.prefix(11)) + mask }

    static func title(_ d: ReportData) -> String {
        let car = clean(d.car, 80)
        if !car.isEmpty { return "Car report: " + car }
        return "Car report: " + (d.profileID == otherID ? "unknown car" : d.profileName)
    }

    static func markdown(_ d: ReportData) -> String {
        var o: [String] = []
        o.append("## Vehicle")
        o.append("- Car: " + orNotGiven(clean(d.car, 80)))
        o.append("- Battery: " + orNotGiven(clean(d.battery, 40)))
        if let vin = d.vin, vin.count == 17 {
            o.append("- VIN: " + maskedVIN(vin) + " (last 6 characters removed)")
        } else {
            o.append("- VIN: not read")
        }
        o.append(d.profileID == otherID ? "- Vehicle file: none, car not in the list yet"
                                        : "- Vehicle file: \(d.profileID) (\(d.profileName))")
        if let c = d.chemistry, !c.isEmpty { o.append("- Cell type (vehicle file): " + clean(c, 10).uppercased()) }
        if d.demo { o.append("- Demo: simulated car, not a real vehicle") }
        let note = clean(d.note, 1000, multiline: true)
        if !note.isEmpty { o += ["", "### Note", "", note] }

        o += ["", "## Adapter"]
        o.append("- Connection: " + d.connection)
        o.append("- ATI: " + code(d.ati))
        o.append("- AT@1: " + code(d.at1))
        o.append("- STI: " + code(d.sti))
        o.append("- STDI: " + code(d.stdi))
        o.append("- 12 V at the OBD port: " + orNotGiven(d.voltage))
        o.append("- Flow control commands: " + (d.flowControl ? "supported" : "not supported"))
        o.append("- Requests: \(d.requests), answered: \(d.answers)" + (d.averageMs.map { ", average \($0) ms" } ?? ""))
        o.append("- Longest answer: \(d.longest) bytes")
        o.append("- Adapter errors: " + problems(d.problems))
        let reasons = d.reasons.map(\.rawValue).joined(separator: ", ")
        o.append("- Verdict: **\(d.verdict.rawValue)**" + (reasons.isEmpty ? "" : " (\(reasons))"))

        o += ["", "## Standard OBD-II (7DF 0100)"]
        o.append("- Protocol: " + orNotGiven(d.obdProtocol))
        let obd = publicLines(d.obdLines, vin: d.vin)
        if !obd.isEmpty { o += ["", "```"] + obd + ["```"] }

        if d.profileID == otherID {
            o += ["", "## Control units"]
            o.append("- Search: 11-bit 600–7FF and 29-bit 18DAxxF1, tester present (3E00)")
            if d.units.isEmpty {
                o.append("- No control unit answered")
            } else {
                o += ["", "| Request | Answer | Name (F197) | Part number (F187) | Supplier (F18A) |", "|---|---|---|---|---|"]
                for u in d.units {
                    o.append("| " + [u.tx, u.rx, u.name, u.part, u.supplier].map(cell).joined(separator: " | ") + " |")
                }
            }
            if !d.fileChecks.isEmpty {
                o += ["", "## Known vehicle files on this car"]
                for c in d.fileChecks where c.count == 2 { o.append("- \(clean(c[0], 40)): \(clean(c[1], 120))") }
            }
        }

        o += ["", "## Vehicle file test"]
        if d.profileID == otherID {
            o.append("- Result: skipped, no vehicle file for this car yet")
        } else {
            o.append("- Result: " + (d.profileError.map { "failed: " + clean($0, 200) } ?? "OK"))
        }
        if let v = d.values { o += values(v) }
        let all = publicLines(d.raw, vin: d.vin)
        let raw = fitting(all)
        if !raw.isEmpty {
            o += ["", "<details><summary>Requests and answers (\(raw.count))</summary>", "", "```"]
            o += raw
            o += ["```"]
            if raw.count < all.count { o += ["", "\(all.count - raw.count) more lines left out to keep the report small."] }
            o += ["", "</details>"]
        }

        o += situations(d)

        o += ["", "---", "EV Battery Inspector \(d.app) · report format \(format)"]
        return scrub(o.joined(separator: "\n") + "\n", vin: d.vin)
    }

    private static func values(_ v: ReportValues) -> [String] {
        valueRows(v).map { "- \($0.0): \($0.1)" }
    }

    /// The values as [name, value], in the order the report lists them.
    private static func valueRows(_ v: ReportValues) -> [(String, String)] {
        var o: [(String, String)] = []
        func add(_ name: String, _ value: Double?, _ digits: Int, _ unit: String, _ suffix: String = "") {
            if let value { o.append((name, "\(number(value, digits)) \(unit)\(suffix)")) }
        }
        add("SOC (BMS)", v.soc, 1, "%")
        add("SOC (display)", v.socDisplay, 1, "%")
        add("SOH", v.soh, 1, "%", v.sohEstimate ? " (estimate)" : "")
        add("Pack voltage", v.packVoltage, 1, "V")
        add("Current", v.current, 1, "A")
        if v.cells > 0, let lo = v.cellMin, let hi = v.cellMax {
            o.append(("Cells", "\(v.cells), \(number(lo, 3))–\(number(hi, 3)) V"))
        }
        if let lo = v.tempMin, let hi = v.tempMax {
            o.append(v.temps > 0 ? ("Temperature sensors", "\(v.temps), \(number(lo, 1))–\(number(hi, 1)) °C")
                                 : ("Temperature", "\(number(lo, 1))–\(number(hi, 1)) °C"))
        }
        add("Capacity", v.capacityKWh, 1, "kWh")
        add("Energy left", v.energyKWh, 1, "kWh")
        add("12 V battery", v.aux12V, 2, "V")
        add("Odometer", v.odometerKm, 0, "km")
        add("Speed", v.speedKmh, 1, "km/h")
        for pair in v.extras where pair.count == 2 {
            o.append((clean(pair[0], 60), clean(pair[1], 80)))
        }
        return o
    }

    static let situationTitles = ["parked": "Parked, ignition on", "heater": "Heater or A/C on",
                                  "charging": "Charging", "rolling": "Rolling"]
    static let situationColumns = ["parked": "Parked", "heater": "Heater", "charging": "Charging", "rolling": "Rolling"]
    /// At most this many rows of changed bytes, at most 4 ranges per identifier, at most 8 bytes shown per range.
    static let maxChangeRows = 150
    /// At most this many identifiers in the list of answers, each with at most 32 bytes.
    static let maxAnswerLines = 200

    /// The guided test: which values changed between the situations.
    private static func situations(_ d: ReportData) -> [String] {
        let list = d.situations
        guard !list.isEmpty else { return [] }
        var o = ["", "## Situations"]
        o.append("- Read: " + list.map { situationTitles[$0.id] ?? clean($0.id, 20) }.joined(separator: "; "))
        if !d.situationSearch.isEmpty { o.append("- Search: " + clean(d.situationSearch, 300)) }

        // Every identifier that answered, in the order they were first read, without the ones
        // that identify the car.
        let tail = vinTailHex(d.vin)
        var keys: [String] = []
        for s in list {
            for a in s.answers where a.count == 2 && !keys.contains(a[0]) { keys.append(a[0]) }
        }
        keys = keys.filter { key in
            let request = key.split(separator: " ").last.map(String.init) ?? key
            if hiddenRequests.contains(where: { request.uppercased().hasPrefix($0) }) { return false }
            guard let tail else { return true }
            return !list.contains { s in s.answers.contains { $0.count == 2 && $0[0] == key && $0[1].uppercased().contains(tail) } }
        }
        func answer(_ s: ReportSituation, _ key: String) -> [UInt8]? {
            s.answers.first { $0.count == 2 && $0[0] == key }.map { bytes($0[1]) }
        }
        if !keys.isEmpty { o.append("- Identifiers that answered: \(keys.count)") }

        let header = "| " + list.map { situationColumns[$0.id] ?? clean($0.id, 20) }.joined(separator: " | ") + " |"
        let rule = String(repeating: "|---", count: list.count)
        if list.count < 2 {
            o.append("- Only one situation read, nothing to compare")
        } else {
            if list.contains(where: { $0.values != nil }) {
                let rows = list.map { $0.values.map(valueRows) ?? [] }
                var names: [String] = []
                for r in rows { for (name, _) in r where !names.contains(name) { names.append(name) } }
                var table: [String] = []
                for name in names {
                    let cells = rows.map { r in r.first { $0.0 == name }?.1 ?? "–" }
                    if Set(cells).count > 1 { table.append("| " + ([name] + cells).map(cell).joined(separator: " | ") + " |") }
                }
                if table.isEmpty {
                    o.append("- No value changed between the situations")
                } else {
                    o += ["", "Values that changed:", "", "| Value " + header, "|---" + rule + "|"] + table
                }
            }
            if !keys.isEmpty {
                var table: [String] = []
                var left = 0
                for key in keys {
                    let answers = list.map { answer($0, key) }
                    let present = answers.compactMap { $0 }
                    guard present.count >= 2, let length = present.map(\.count).max() else { continue }
                    let changed = (0..<length).filter { i in Set(present.map { i < $0.count ? Int($0[i]) : -1 }).count > 1 }
                    var ranges: [ClosedRange<Int>] = []
                    for i in changed {
                        if let last = ranges.last, last.upperBound == i - 1 { ranges[ranges.count - 1] = last.lowerBound...i }
                        else { ranges.append(i...i) }
                    }
                    for (n, r) in ranges.enumerated() {
                        if n >= 4 || table.count >= maxChangeRows { left += 1; continue }
                        let end = min(r.upperBound, r.lowerBound + 7)
                        let label = r.count == 1 ? "\(r.lowerBound)" : "\(r.lowerBound)–\(r.upperBound)"
                        let cells = answers.map { a -> String in
                            guard let a, a.count > r.lowerBound else { return "–" }
                            return hex(a[r.lowerBound...min(end, a.count - 1)]) + (r.upperBound > end ? "…" : "")
                        }
                        table.append("| " + ([key, label] + cells).map(cell).joined(separator: " | ") + " |")
                    }
                }
                if table.isEmpty {
                    o.append("- No answer changed between the situations")
                } else {
                    o += ["", "Bytes that changed, counted from 0 after the echoed request:", "",
                          "| Request | Bytes " + header, "|---|---" + rule + "|"] + table
                    if left > 0 { o += ["", "\(left) more changed byte ranges left out to keep the report small."] }
                }
            }
        }

        if !keys.isEmpty {
            var lines: [String] = []
            for key in keys.prefix(maxAnswerLines) {
                guard let a = list.lazy.compactMap({ answer($0, key) }).first else { continue }
                lines.append(key + ": " + hex(a.prefix(32)) + (a.count > 32 ? "…" : ""))
            }
            o += ["", "<details><summary>Answers in the first situation they were read (\(keys.count))</summary>", "", "```"]
            o += lines
            o += ["```"]
            if keys.count > maxAnswerLines { o += ["", "\(keys.count - maxAnswerLines) more identifiers left out to keep the report small."] }
            o += ["", "</details>"]
        }
        return o
    }

    /// The last 6 characters of the VIN as the hex of their ASCII codes, as they appear in answers.
    static func vinTailHex(_ vin: String?) -> String? {
        guard let vin, vin.count == 17 else { return nil }
        return Array(vin.suffix(6).utf8).map { String(format: "%02X", $0) }.joined()
    }

    static func bytes(_ hex: String) -> [UInt8] {
        let chars = Array(hex.filter(\.isHexDigit))
        return stride(from: 0, to: chars.count - 1, by: 2).compactMap { UInt8(String(chars[$0...$0 + 1]), radix: 16) }
    }

    static func hex<S: Sequence>(_ bytes: S) -> String where S.Element == UInt8 {
        bytes.map { String(format: "%02X", $0) }.joined()
    }

    /// Raw lines ("> request  < answer") without the ones that could identify the car.
    static func publicLines(_ lines: [String], vin: String?) -> [String] {
        let tailHex = vinTailHex(vin)
        return lines.filter { line in
            if line.hasPrefix("> ") {
                let command = line.dropFirst(2).prefix { $0 != "<" }.replacingOccurrences(of: " ", with: "").uppercased()
                if hiddenRequests.contains(where: { command.hasPrefix($0) }) { return false }
            }
            if let tailHex {
                let squeezed = line.uppercased()
                    .replacingOccurrences(of: #"\b[0-9A-F]:"#, with: "", options: .regularExpression)
                    .filter { $0.isASCII && $0.isHexDigit }
                if squeezed.contains(tailHex) { return false }
            }
            return true
        }
        .map { String($0.prefix(2000)).replacingOccurrences(of: "```", with: "'''") }
    }

    /// The first raw lines that fit into `rawLimit` bytes. GitHub takes at most 65536 characters
    /// per issue, and the rest of the report stays well below 20000.
    static func fitting(_ lines: [String]) -> [String] {
        var used = 0
        var out: [String] = []
        for line in lines {
            used += line.utf8.count + 1
            if used > rawLimit { break }
            out.append(line)
        }
        return out
    }

    /// Last safety net: the full VIN must never be in the text, wherever it came from.
    static func scrub(_ text: String, vin: String?) -> String {
        guard let vin, vin.count == 17 else { return text }
        return text.replacingOccurrences(of: vin, with: maskedVIN(vin), options: .caseInsensitive)
    }

    private static func problems(_ list: [String]) -> String {
        guard !list.isEmpty else { return "none" }
        var order: [String] = []
        var counts: [String: Int] = [:]
        for p in list {
            if counts[p] == nil { order.append(p) }
            counts[p, default: 0] += 1
        }
        return order.map { "\(clean($0, 40)) (\(counts[$0]!))" }.joined(separator: ", ")
    }

    static func clean(_ text: String, _ limit: Int, multiline: Bool = false) -> String {
        var s = text.replacingOccurrences(of: "\r", with: "")
        if !multiline { s = s.replacingOccurrences(of: "\n", with: " ") }
        s = s.replacingOccurrences(of: "```", with: "'''").trimmingCharacters(in: .whitespacesAndNewlines)
        return String(s.prefix(limit))
    }

    private static func code(_ text: String) -> String {
        let s = clean(text, 120)
        return s.isEmpty ? "–" : "`" + s.replacingOccurrences(of: "`", with: "'") + "`"
    }

    private static func cell(_ text: String) -> String {
        let s = clean(text, 40).replacingOccurrences(of: "|", with: "/")
        return s.isEmpty ? "–" : s
    }

    private static func orNotGiven(_ text: String) -> String { text.isEmpty ? "not given" : text }

    /// Rounds half away from zero and writes the digits itself, so that iOS and Android print
    /// exactly the same (their format functions round exact halves differently).
    static func number(_ value: Double, _ digits: Int) -> String {
        var scale = 1.0
        for _ in 0..<digits { scale *= 10 }
        let n = Int64((abs(value) * scale + 0.5).rounded(.down))
        var s = String(n)
        if digits > 0 {
            while s.count <= digits { s = "0" + s }
            s.insert(".", at: s.index(s.endIndex, offsetBy: -digits))
        }
        return value < 0 && n != 0 ? "-" + s : s
    }
}
