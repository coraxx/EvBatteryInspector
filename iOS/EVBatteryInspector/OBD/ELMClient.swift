import Foundation

/// A byte pipe to an ELM327/STN adapter. All calls happen on the main actor.
@MainActor
protocol OBDTransport: AnyObject {
    var onData: ((String) -> Void)? { get set }
    var isOpen: Bool { get }
    func open() async throws
    func close()
    func write(_ text: String)
}

enum OBDError: LocalizedError, Equatable {
    case timeout
    case notConnected(String)
    case adapter(String)
    case negative(UInt8)
    case noData
    case malformed(String)

    var errorDescription: String? {
        switch self {
        case .timeout: L.obdTimeout
        case .notConnected(let why): why
        case .adapter(let text): L.obdAdapter(text)
        case .negative(let code): L.obdNegative(String(format: "%02X", code))
        case .noData: L.obdNoData
        case .malformed(let text): L.obdMalformed(text)
        }
    }
}

/// Speaks the ELM327 command set and UDS "read data by identifier" on top of a transport.
@MainActor
final class ELMClient {
    let transport: OBDTransport
    var log: (String) -> Void = { _ in }
    private var buffer = ""

    /// What the adapter delivered on diagnostic requests, for the adapter check of a report.
    struct Stats {
        var requests = 0
        /// Requests the car answered, positively or with a refusal.
        var answers = 0
        /// Requests that came back before the timeout, and the time they took together.
        var completed = 0
        var seconds = 0.0
        /// The longest answer in bytes.
        var longest = 0
        /// Adapter error words such as BUFFERFULL or CANERROR.
        var problems: [String] = []
    }
    var stats = Stats()

    init(transport: OBDTransport) {
        self.transport = transport
        transport.onData = { [weak self] text in self?.buffer += text }
    }

    /// Sends one command and returns everything up to the adapter's prompt.
    @discardableResult
    func send(_ command: String, timeout: Double = 4) async throws -> String {
        guard transport.isOpen else { throw OBDError.notConnected(L.obdDisconnected) }
        buffer = ""
        transport.write(command + "\r")
        let raw = try await waitForPrompt(timeout: timeout)
        log("> \(command)  < \(raw.replacingOccurrences(of: "\r", with: " ").trimmingCharacters(in: .whitespaces))")
        return raw
    }

    private func waitForPrompt(timeout: Double) async throws -> String {
        let deadline = Date().addingTimeInterval(timeout)
        while !buffer.contains(">") {
            if Date() > deadline { throw OBDError.timeout }
            guard transport.isOpen else { throw OBDError.notConnected(L.obdDisconnected) }
            try await Task.sleep(nanoseconds: 4_000_000)
        }
        let raw = buffer.replacingOccurrences(of: ">", with: "")
        buffer = ""
        return raw
    }

    /// Sends a configuration command that must answer OK.
    func at(_ command: String) async throws {
        let raw = try await send(command)
        guard raw.uppercased().contains("OK") else {
            throw OBDError.adapter("\(command) → \(raw.trimmingCharacters(in: .whitespacesAndNewlines))")
        }
    }

    /// Resets the adapter and applies the base settings every profile relies on.
    func reset() async throws -> String {
        let id = try await send("ATZ", timeout: 8)
        try await Task.sleep(nanoseconds: 300_000_000)
        _ = try await send("ATE0")
        _ = try await send("ATE0")
        try await at("ATL0")
        try await at("ATS0")
        try await at("ATH0")
        try await at("ATCAF1")
        try await at("ATAT1")
        return id.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Points requests at one control unit and sets up flow control for long answers.
    func target(tx: String, rx: String) async throws {
        try await at("ATSH" + tx)
        try await at("ATCRA" + rx)
        try await at("ATFCSH" + tx)
        try await at("ATFCSD300000")
        try await at("ATFCSM1")
    }

    /// Sends a diagnostic request and returns the reassembled answer bytes.
    func request(_ hex: String, timeout: Double = 4) async throws -> [UInt8] {
        stats.requests += 1
        let started = Date()
        let raw = try await send(hex, timeout: timeout)
        stats.completed += 1
        stats.seconds += Date().timeIntervalSince(started)
        do {
            let bytes = try Self.parsePayload(raw)
            stats.answers += 1
            stats.longest = max(stats.longest, bytes.count)
            return bytes
        } catch OBDError.negative(let code) {
            stats.answers += 1
            throw OBDError.negative(code)
        } catch OBDError.adapter(let text) {
            stats.problems.append(text)
            throw OBDError.adapter(text)
        }
    }

    /// Reads one data identifier and returns the bytes after the echoed identifier.
    func readDID(_ did: UInt16) async throws -> [UInt8] {
        let bytes = try await request(String(format: "22%04X", did))
        guard bytes.count >= 3, bytes[0] == 0x62, bytes[1] == UInt8(did >> 8), bytes[2] == UInt8(did & 0xFF) else {
            throw OBDError.malformed(bytes.hex)
        }
        return Array(bytes.dropFirst(3))
    }

    /// Reads the vehicle identification number from the currently targeted control unit.
    func readVIN() async -> String? {
        guard let data = try? await readDID(0xF190) else { return nil }
        let text = String(decoding: data.filter { ($0 >= 0x30 && $0 <= 0x39) || ($0 >= 0x41 && $0 <= 0x5A) }, as: UTF8.self)
        return text.count == 17 ? text : nil
    }

    /// Listens to broadcast traffic for a while (STN adapters) and returns the raw frame lines.
    func monitor(seconds: Double) async throws -> [String] {
        guard transport.isOpen else { throw OBDError.notConnected(L.obdDisconnected) }
        buffer = ""
        transport.write("STM\r")
        try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
        transport.write(" ")
        let raw = try await waitForPrompt(timeout: 3)
        let lines = raw.components(separatedBy: CharacterSet(charactersIn: "\r\n"))
            .map { $0.replacingOccurrences(of: " ", with: "").uppercased() }
            .filter { !$0.isEmpty }
        log("> STM  < \(lines.count) lines")
        stats.requests += 1
        if !lines.isEmpty { stats.answers += 1 }
        if lines.count <= 2, let first = lines.first, first.contains("?") { throw OBDError.adapter("STM not supported") }
        return lines
    }

    /// Turns the adapter's text answer (single or multi-frame) into payload bytes.
    nonisolated static func parsePayload(_ raw: String) throws -> [UInt8] {
        let lines = raw.components(separatedBy: CharacterSet(charactersIn: "\r\n"))
            .map { $0.replacingOccurrences(of: " ", with: "").uppercased() }
            .filter { !$0.isEmpty && !$0.hasPrefix("SEARCHING") }
        guard !lines.isEmpty else { throw OBDError.noData }
        if lines.contains(where: { $0.contains("NODATA") }) { throw OBDError.noData }
        for marker in ["ERROR", "UNABLE", "STOPPED", "BUSBUSY", "BUFFERFULL", "?"] {
            if let hit = lines.first(where: { $0.contains(marker) }) { throw OBDError.adapter(hit) }
        }

        var multi = ""
        var declared: Int?
        var singles: [String] = []
        for line in lines {
            if let colon = line.firstIndex(of: ":") {
                multi += line[line.index(after: colon)...]
            } else if line.count <= 3, lines.count > 1, let n = Int(line, radix: 16) {
                declared = n
            } else if line.count == 6, line.hasPrefix("7F"), line.hasSuffix("78") {
                continue    // "response pending", the real answer follows
            } else {
                singles.append(line)
            }
        }
        let hex = multi.isEmpty ? (singles.last ?? "") : multi
        var bytes = try bytesFromHex(hex)
        if let declared, bytes.count > declared { bytes = Array(bytes.prefix(declared)) }
        guard !bytes.isEmpty else { throw OBDError.noData }
        if bytes[0] == 0x7F { throw OBDError.negative(bytes.count > 2 ? bytes[2] : 0) }
        return bytes
    }

    nonisolated static func bytesFromHex(_ hex: String) throws -> [UInt8] {
        guard hex.count % 2 == 0, hex.allSatisfy(\.isHexDigit) else { throw OBDError.malformed(hex) }
        var out: [UInt8] = []
        out.reserveCapacity(hex.count / 2)
        var i = hex.startIndex
        while i < hex.endIndex {
            let j = hex.index(i, offsetBy: 2)
            out.append(UInt8(hex[i..<j], radix: 16)!)
            i = j
        }
        return out
    }

    /// The terminal only lets through adapter commands and read-only diagnostic services.
    nonisolated static func isReadOnly(_ command: String) -> Bool {
        let c = command.replacingOccurrences(of: " ", with: "").uppercased()
        if c.hasPrefix("STPX") { return false }
        if c.hasPrefix("AT") || c.hasPrefix("ST") { return true }
        return ["01", "02", "03", "06", "07", "09", "0A", "19", "22", "3E", "1001", "1003"].contains { c.hasPrefix($0) }
    }
}
