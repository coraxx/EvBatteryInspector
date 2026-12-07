import Foundation

/// A pretend car that answers from a vehicle file's sample log (vehicles/obd-log-<id>-sample.txt),
/// for the demo of cars the simulated car does not know. Every request gets the answer the log
/// holds for it; anything else answers NO DATA.
@MainActor
final class SampleTransport: OBDTransport {
    var onData: ((String) -> Void)?
    private(set) var isOpen = false
    private var answers: [String: [String]] = [:]
    private var next: [String: Int] = [:]
    private var header = ""

    /// A log line looks like "00:00:00 > 220101  < 03E 0:620101FFF7E7 1:...": every
    /// whitespace-separated token after "<" was one line of the adapter's answer.
    init(file: String) {
        let url = Bundle.main.url(forResource: file, withExtension: nil)
        let log = url.flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""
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

    func open() async throws { isOpen = true }
    func close() { isOpen = false }

    func write(_ text: String) {
        let command = text.replacingOccurrences(of: " ", with: "").trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard !command.isEmpty else { return }
        let answer: String
        if command == "ATZ" {
            header = ""
            answer = "\r\rELM327 v1.4b (Demo)"
        } else if command == "ATRV" {
            answer = "13.9V"
        } else if command == "ATDPN" {
            answer = "A6"
        } else if command == "AT@1" {
            answer = "Demo adapter"
        } else if command == "STI" || command == "STDI" {
            answer = "?"
        } else if command.hasPrefix("AT") || command.hasPrefix("ST") {
            if command.hasPrefix("ATSH") { header = String(command.dropFirst(4)) }
            answer = "OK"
        } else if let list = answers[header + "|" + command], !list.isEmpty {
            // Repeats the recorded answers in turn, so a log with several readings moves a little.
            let i = next[header + "|" + command, default: 0]
            answer = list[i % list.count]
            next[header + "|" + command] = i + 1
        } else {
            answer = "NO DATA"
        }
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 6_000_000)
            guard let self, self.isOpen else { return }
            self.onData?(answer + "\r\r>")
        }
    }
}
