import Foundation
import UIKit

/// Collects a car report: adapter check, the standard OBD-II question and one reading with the
/// chosen vehicle file. Sends only reading requests; the adapter answers the AT and ST commands.
@MainActor
enum ReportRunner {
    private final class Lines { var items: [String] = [] }

    static func run(client: ELMClient, info: ProfileInfo, profile: VehicleProfile, connection: String,
                    demo: Bool, step: (String) -> Void) async -> ReportData {
        var d = ReportData()
        d.profileID = info.id
        d.profileName = info.name
        d.chemistry = info.chemistry
        d.demo = demo
        d.connection = connection
        d.app = appVersion + " · iOS " + UIDevice.current.systemVersion
        client.stats = ELMClient.Stats()

        // 1. What the adapter is and whether it can set up long answers.
        step(L.reportStep1)
        do {
            d.ati = try await client.reset()
            d.at1 = try await answer(client, "AT@1")
            d.sti = try await answer(client, "STI")
            d.stdi = try await answer(client, "STDI")
            d.voltage = try await answer(client, "ATRV")
            var flow = true
            for command in ["ATFCSH7E0", "ATFCSD300000", "ATFCSM1"] {
                do { try await client.at(command) } catch { flow = false }
            }
            d.flowControl = flow
        } catch {
            // The adapter stopped answering; the next steps fail too and say why.
        }

        // 2. Which control units answer the standard OBD-II question. A listen-only vehicle
        // file promises to send nothing to the car, so it skips this.
        step(L.reportStep2)
        if !info.listenOnly {
            do {
                _ = try await client.reset()
                try await client.at("ATSP0")
                try await client.at("ATH1")
                let raw = try await client.send("0100", timeout: 15)
                d.obdLines = raw.components(separatedBy: CharacterSet(charactersIn: "\r\n"))
                    .map { $0.trimmingCharacters(in: .whitespaces) }
                    .filter { !$0.isEmpty && !$0.uppercased().hasPrefix("SEARCHING") }
                // Sent raw to see every control unit; count it like the other requests, since for
                // a car without a vehicle file it may be the only one the car answers.
                client.stats.requests += 1
                if d.obdLines.contains(where: { $0.replacingOccurrences(of: " ", with: "").uppercased().contains("4100") }) {
                    client.stats.answers += 1
                }
                d.obdProtocol = try await answer(client, "ATDPN")
                try await client.at("ATH0")
            } catch {
                d.obdLines.append("! " + describe(error))
            }
        }

        // 3. One complete reading with the vehicle file, with every request and answer.
        // "Other car" has no vehicle file, so there is nothing to test.
        if !info.adapterOnly {
            step(L.reportStep3)
            let captured = Lines()
            let previousLog = client.log
            client.log = { line in
                previousLog(line)
                captured.items.append(line)
            }
            do {
                try await profile.setup(client)
                let s = try await profile.poll(client, previous: BatterySnapshot(), cycle: 0)
                d.values = ReportValues(s)
                d.vin = s.vin
                d.profileError = nil
            } catch {
                d.profileError = describe(error)
            }
            client.log = previousLog
            d.raw = Array(captured.items.prefix(300))
        }

        // 3. "Other car": which control units answer, what they are, and whether one of the
        // vehicle files already fits.
        if info.adapterOnly {
            step(L.reportStepUnits)
            d.units = await UnitSearch.units(client)
            d.fileChecks = await UnitSearch.fileChecks(client, ProfileInfo.all)
        }

        if d.vin == nil, !info.listenOnly {
            d.vin = await obdVIN(client)
        }

        let stats = client.stats
        d.requests = stats.requests
        d.answers = stats.answers
        d.completed = stats.completed
        d.milliseconds = Int((stats.seconds * 1000).rounded())
        d.longest = stats.longest
        d.problems = stats.problems
        return d
    }

    /// The VIN through standard OBD-II (service 09), for cars the vehicle file does not know.
    private static func obdVIN(_ client: ELMClient) async -> String? {
        do {
            _ = try await client.reset()
            try await client.at("ATSP0")
            let bytes = try await client.request("0902", timeout: 8)
            guard bytes.count >= 20, bytes[0] == 0x49, bytes[1] == 0x02 else { return nil }
            let text = String(decoding: bytes.dropFirst(3).filter { ($0 >= 0x30 && $0 <= 0x39) || ($0 >= 0x41 && $0 <= 0x5A) },
                              as: UTF8.self)
            return text.count == 17 ? text : nil
        } catch {
            return nil
        }
    }

    private static func answer(_ client: ELMClient, _ command: String) async throws -> String {
        let raw = try await client.send(command)
        return raw.components(separatedBy: CharacterSet(charactersIn: "\r\n"))
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
            .joined(separator: " ")
    }

    /// English error text for the report, whatever language the app shows.
    static func describe(_ error: Error) -> String {
        switch error {
        case OBDError.timeout: "timeout"
        case OBDError.notConnected: "not connected"
        case OBDError.adapter(let text): "adapter: " + text
        case OBDError.negative(let code): String(format: "refused (NRC %02X)", code)
        case OBDError.noData: "no data"
        case OBDError.malformed(let text): "unexpected answer: " + text
        default: String(describing: error)
        }
    }

    nonisolated static var appVersion: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        return "\(version) (\(build))"
    }
}

/// Finds the control units of a car nobody has described yet. It only sends "tester present"
/// (3E00) and reads identification (service 22), both reading services.
@MainActor
enum UnitSearch {
    private struct Found {
        let tx: String
        let rx: String
        let protocolNumber: String
    }

    static let maxUnits = 24

    static func units(_ client: ELMClient) async -> [ReportUnit] {
        var found: [Found] = []
        do {
            _ = try await client.reset()
            try await client.at("ATH1")
            try await client.at("ATAT0")
            try await client.at("ATST19")       // 100 ms: an absent unit costs little
            // 11-bit: every request address 600–7FF, answers from anywhere in 600–7FF.
            try await client.at("ATSP6")
            try await client.at("ATCF600")
            try await client.at("ATCM600")
            for id in 0x600...0x7FF where id != 0x7DF {
                guard !Task.isCancelled, found.count < maxUnits else { break }
                let tx = String(format: "%03X", id)
                try await client.at("ATSH" + tx)
                if let rx = await answerer(client, idLength: 3) { found.append(Found(tx: tx, rx: rx, protocolNumber: "6")) }
            }
            // 29-bit normal addressing: 18DA<unit>F1, answers 18DAF1<unit>.
            try await client.at("ATSP7")
            try await client.at("ATCF18DAF100")
            try await client.at("ATCM1FFFFF00")
            for unit in 0...0xFF where unit != 0xF1 {
                guard !Task.isCancelled, found.count < maxUnits else { break }
                let tx = String(format: "18DA%02XF1", unit)
                try await client.at("ATSH" + tx)
                if let rx = await answerer(client, idLength: 8) { found.append(Found(tx: tx, rx: rx, protocolNumber: "7")) }
            }
        } catch {
            // The adapter stopped answering: report what was found so far.
        }

        var out: [ReportUnit] = []
        guard !found.isEmpty, (try? await client.reset()) != nil else {
            return found.map { ReportUnit(tx: $0.tx, rx: $0.rx) }
        }
        var current = ""
        for f in found {
            var u = ReportUnit(tx: f.tx, rx: f.rx)
            if !Task.isCancelled {
                do {
                    if f.protocolNumber != current {
                        try await client.at("ATSP" + f.protocolNumber)
                        current = f.protocolNumber
                    }
                    try await client.target(tx: f.tx, rx: f.rx)
                    u.name = await text(client, 0xF197)
                    u.part = await text(client, 0xF187)
                    u.supplier = await text(client, 0xF18A)
                } catch {}
            }
            out.append(u)
        }
        return out
    }

    /// Reads the first value of every vehicle file from its control unit: an answer means the
    /// file may fit this car.
    static func fileChecks(_ client: ELMClient, _ infos: [ProfileInfo]) async -> [[String]] {
        var out: [[String]] = []
        guard (try? await client.reset()) != nil else { return out }
        var current = ""
        for info in infos {
            guard let p = info.probe, !Task.isCancelled else { continue }
            let what = "\(p.unit) \(p.tx) " + String(format: "%04X", p.did)
            do {
                if p.protocol != current {
                    try await client.at("ATSP" + p.protocol)
                    current = p.protocol
                }
                try await client.target(tx: p.tx, rx: p.rx)
                let data = try await client.readDID(p.did)
                out.append([info.id, what + ": answers (\(data.count) bytes)"])
            } catch {
                out.append([info.id, what + ": " + ReportRunner.describe(error)])
            }
        }
        return out
    }

    /// The address of the unit that answered "tester present", positively or with a refusal.
    private static func answerer(_ client: ELMClient, idLength: Int) async -> String? {
        guard let raw = try? await client.send("3E00", timeout: 2) else { return nil }
        for line in raw.components(separatedBy: CharacterSet(charactersIn: "\r\n")) {
            let s = line.replacingOccurrences(of: " ", with: "").uppercased()
            guard s.count >= idLength + 6, s.allSatisfy(\.isHexDigit) else { continue }
            let data = s.dropFirst(idLength + 2)    // the address, then the length byte
            if data.hasPrefix("7E") || data.hasPrefix("7F3E") { return String(s.prefix(idLength)) }
        }
        return nil
    }

    private static func text(_ client: ELMClient, _ did: UInt16) async -> String {
        guard let data = try? await client.readDID(did) else { return "" }
        let printable = data.filter { $0 >= 0x20 && $0 < 0x7F }
        return String(String(decoding: printable, as: UTF8.self).trimmingCharacters(in: .whitespaces).prefix(40))
    }
}

/// The guided part of a report: reads the same things in several situations (parked, heater on,
/// charging, rolling), so that the report shows what changes. Uses only reading services (01, 22).
@MainActor
enum SituationReader {
    /// One identifier of one control unit.
    struct Target: Equatable {
        let protocolNumber: String
        let tx: String
        let rx: String
        let request: String
        var key: String { tx + " " + request }
    }

    /// Standard OBD-II values: speed, control module voltage, outside temperature, hybrid/EV
    /// battery left, odometer.
    static let standardPIDs = ["010D", "0142", "0146", "015B", "01A6"]
    /// Where the thorough search looks; the identification range F1xx is left out on purpose.
    static let thoroughRanges: [ClosedRange<UInt16>] = [0x0100...0x02FF, 0x1E00...0x1EFF, 0x2000...0x21FF,
                                                         0x4800...0x49FF, 0xD000...0xDFFF]
    static let thoroughText = "0100–02FF, 1E00–1EFF, 2000–21FF, 4800–49FF, D000–DFFF"
    /// Words in a control unit's name (F197) that point to the battery or the drive.
    static let driveWords = ["BMS", "BATT", "BECM", "HVB", "BMU", "LBC", "EVC", "VCU", "OBC", "CHARG", "INVERT",
                             "MOTOR", "MCU", "DCDC", "DC/DC", "HV"]
    static let maxThoroughUnits = 6
    static let maxTargets = 300

    /// The quick search: every identifier a vehicle file reads, and the standard values from the
    /// control unit that answered 0100 first.
    static func quickTargets(_ infos: [ProfileInfo], obdProtocol: String, obdLines: [String]) -> [Target] {
        var out: [Target] = []
        let p = obdProtocol.uppercased().replacingOccurrences(of: "A", with: "")
        if let header = obdLines.first?.split(separator: " ").first.map(String.init), let unit = standardUnit(header),
           ["6", "7", "8", "9"].contains(p) {
            out += standardPIDs.map { Target(protocolNumber: p, tx: unit.tx, rx: unit.rx, request: $0) }
        }
        for info in infos {
            for r in info.reads {
                let t = Target(protocolNumber: r.protocol, tx: r.tx, rx: r.rx, request: String(format: "22%04X", r.did))
                if !out.contains(t) { out.append(t) }
            }
        }
        return out
    }

    /// Request and answer address of the unit whose answer starts with this header.
    static func standardUnit(_ header: String) -> (tx: String, rx: String)? {
        let h = header.uppercased()
        if h.count == 3, let id = Int(h, radix: 16), id >= 0x7E8, id <= 0x7EF {
            return (String(format: "%03X", id - 8), h)
        }
        if h.count == 8, h.hasPrefix("18DAF1") {
            return ("18DA" + h.suffix(2) + "F1", h)
        }
        return nil
    }

    /// The units the thorough search looks at: the ones named like battery or drive units, or
    /// the first ones found when none has a telling name.
    static func thoroughUnits(_ units: [ReportUnit]) -> [ReportUnit] {
        let named = units.filter { u in driveWords.contains { u.name.uppercased().contains($0) } }
        return Array((named.isEmpty ? units : named).prefix(maxThoroughUnits))
    }

    /// The targets that answer positively.
    static func discover(_ client: ELMClient, _ targets: [Target]) async -> [Target] {
        let answered = Set(await read(client, targets, fast: true).map { $0[0] })
        return targets.filter { answered.contains($0.key) }
    }

    /// The thorough search: every identifier in `thoroughRanges` of the given units. `stop` ends
    /// it early with what was found so far.
    static func search(_ client: ELMClient, _ units: [ReportUnit], stop: () -> Bool,
                       progress: (Int, Int, String) -> Void) async -> [Target] {
        var out: [Target] = []
        for (i, u) in units.enumerated() {
            let p = u.tx.count == 3 ? "6" : "7"
            do {
                _ = try await client.reset()
                try await client.at("ATSP" + p)
                try await client.at("ATAT0")
                try await client.at("ATST32")
                try await client.target(tx: u.tx, rx: u.rx)
            } catch { continue }
            // A unit that stays silent for 64 requests in a row is skipped.
            var silent = 0
            search: for range in thoroughRanges {
                for did in range {
                    if stop() || out.count >= maxTargets { return out }
                    if did % 32 == 0 { progress(i + 1, units.count, u.tx + " " + String(format: "%04X", did)) }
                    do {
                        _ = try await client.readDID(did)
                        out.append(Target(protocolNumber: p, tx: u.tx, rx: u.rx, request: String(format: "22%04X", did)))
                        silent = 0
                    } catch OBDError.negative {
                        silent = 0
                    } catch {
                        silent += 1
                        if silent >= 64 { break search }
                    }
                }
            }
        }
        return out
    }

    /// Reads every target once and returns [request, answer in hex] for each positive answer.
    /// `fast` waits only 200 ms for units that do not answer.
    static func read(_ client: ELMClient, _ targets: [Target], fast: Bool = false) async -> [[String]] {
        var out: [[String]] = []
        guard (try? await client.reset()) != nil else { return out }
        if fast {
            try? await client.at("ATAT0")
            try? await client.at("ATST32")
        }
        var protocolNumber = ""
        var unit = ""
        for t in targets {
            do {
                if t.protocolNumber != protocolNumber {
                    try await client.at("ATSP" + t.protocolNumber)
                    protocolNumber = t.protocolNumber
                    unit = ""
                }
                if t.tx + t.rx != unit {
                    try await client.target(tx: t.tx, rx: t.rx)
                    unit = t.tx + t.rx
                }
                let bytes = try await client.request(t.request)
                let sent = ReportText.bytes(t.request)
                guard let first = sent.first, bytes.count >= sent.count, bytes[0] == first + 0x40,
                      Array(bytes[1..<sent.count]) == Array(sent.dropFirst()) else { continue }
                out.append([t.key, ReportText.hex(bytes.dropFirst(sent.count))])
            } catch {
                continue
            }
        }
        return out
    }
}

extension ReportValues {
    init(_ s: BatterySnapshot) {
        self.init()
        soc = s.soc
        socDisplay = s.socDisplay
        soh = s.soh
        sohEstimate = s.sohIsEstimate
        packVoltage = s.packVoltage
        current = s.current
        cells = s.cellVoltages.count
        cellMin = s.cellMin
        cellMax = s.cellMax
        temps = s.temperatures.count
        tempMin = s.tempMin
        tempMax = s.tempMax
        capacityKWh = s.capacityKWh
        energyKWh = s.energyRemainingKWh
        aux12V = s.aux12V
        odometerKm = s.odometerKm
        speedKmh = s.speedKmh
        extras = s.extras.map { [$0.key ?? $0.label, $0.report ?? $0.value] }
    }
}

/// Sends a report to the report server, which turns it into a public GitHub issue.
/// This is the only thing the app ever sends to the internet, and only when the user taps Send.
enum ReportSender {
    static let endpoint = URL(string: "https://report.evbi.coraxx.net/v1/reports")!

    struct Failure: LocalizedError {
        let errorDescription: String?
    }

    /// Returns the address of the new issue, if the server tells it.
    static func send(_ data: ReportData) async throws -> URL? {
        var request = URLRequest(url: endpoint, timeoutInterval: 30)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        // A fixed user agent: the default one would add the device model and system build.
        request.setValue("EVBatteryInspector/\(ReportRunner.appVersion) (iOS)", forHTTPHeaderField: "User-Agent")
        let body: [String: Any] = ["format": ReportText.format, "title": ReportText.title(data), "body": ReportText.markdown(data)]
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        // No cookies, no cache, nothing kept between reports.
        let session = URLSession(configuration: .ephemeral)
        defer { session.finishTasksAndInvalidate() }
        let (answer, response) = try await session.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        let json = try? JSONSerialization.jsonObject(with: answer) as? [String: Any]
        guard (200..<300).contains(status) else {
            throw Failure(errorDescription: (json?["error"] as? String) ?? "HTTP \(status)")
        }
        return (json?["url"] as? String).flatMap(URL.init(string:))
    }
}
