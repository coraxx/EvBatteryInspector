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
        extras = s.extras.map { [$0.key ?? $0.label, $0.value] }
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
