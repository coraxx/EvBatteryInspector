import Foundation

enum SimulatedCar {
    case stellantis(cells: Int, temps: Int, lfp: Bool)
    case meb
    case tesla
    /// Answers from the vehicle file's sample log instead (`SampleTransport`).
    case sample(file: String)
}

/// A pretend dongle plugged into a pretend car. It answers the same text protocol as the
/// real adapter, so demo mode runs through the real parsing and decoding code.
@MainActor
final class SimulatedTransport: OBDTransport {
    var onData: ((String) -> Void)?
    private(set) var isOpen = false
    private let car: SimulatedCar
    private let started = Date()
    private let offsets: [Double]
    private var stream: Task<Void, Never>?
    /// Request address (ATSH) and whether answers carry their address (ATH1), for the
    /// control unit search of the car report.
    private var header = "7DF"
    private var headersOn = false
    /// The pretend car's control units: request address → answer address, name, part number, supplier.
    private static let units: [String: (rx: String, name: String, part: String, supplier: String)] = [
        "7E0": ("7E8", "VCU", "DEMO000001", "DEMO"),
        "6A2": ("682", "BMS", "DEMO000002", "DEMO"),
        "18DA44F1": ("18DAF144", "OBC", "DEMO000003", "DEMO"),
    ]

    init(car: SimulatedCar) {
        self.car = car
        var generator = SystemRandomNumberGenerator()
        var values = (0..<120).map { _ in Double.random(in: -0.003...0.003, using: &generator) }
        values[36] = -0.019     // one weak cell so the heatmap has something to show
        values[71] = 0.008
        offsets = values
    }

    func open() async throws { isOpen = true }

    func close() {
        isOpen = false
        stream?.cancel()
    }

    func write(_ text: String) {
        let command = text.replacingOccurrences(of: " ", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if stream != nil {
            stream?.cancel()
            stream = nil
            respond("STOPPED\r\r>")
            return
        }
        guard !command.isEmpty else { return }
        if command == "STM" {
            startStream()
        } else {
            respond(answer(command))
        }
    }

    private func respond(_ text: String) {
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 6_000_000)
            guard let self, self.isOpen else { return }
            self.onData?(text)
        }
    }

    private func answer(_ command: String) -> String {
        if command == "ATZ" {
            header = "7DF"
            headersOn = false
            return "\r\rELM327 v1.4b (Demo)\r\r>"
        }
        if command == "ATH1" || command == "ATH0" { headersOn = command == "ATH1" }
        if command.hasPrefix("ATSH") { header = String(command.dropFirst(4)) }
        if command == "ATRV" { return "13.9V\r\r>" }
        if command == "ATDPN" { return "A6\r\r>" }
        if command == "AT@1" { return "Demo adapter\r\r>" }
        if command == "STI" || command == "STDI" { return "?\r\r>" }
        if command.hasPrefix("AT") || command.hasPrefix("ST") { return "OK\r\r>" }
        // Standard OBD-II, for the car report: supported PIDs and the VIN.
        if command == "0100" { return "7E8064100983B8013\r\r>" }
        if command == "0902" {
            let vin = data(for: 0xF190) ?? Array("VR7DEMO0000000001".utf8)
            return frame([0x49, 0x02, 0x01] + vin)
        }
        if command == "3E00" {
            guard let unit = Self.units[header] else { return "NO DATA\r\r>" }
            return (headersOn ? unit.rx + "02" : "") + "7E00\r\r>"
        }
        if let unit = Self.units[header], ["22F197", "22F187", "22F18A"].contains(command) {
            let text = command == "22F197" ? unit.name : command == "22F187" ? unit.part : unit.supplier
            return frame([0x62, 0xF1, command == "22F197" ? 0x97 : command == "22F187" ? 0x87 : 0x8A] + Array(text.utf8))
        }
        if command.hasPrefix("22"), command.count == 6, let did = UInt16(command.dropFirst(2), radix: 16) {
            if let data = data(for: did) {
                return frame([0x62, UInt8(did >> 8), UInt8(did & 0xFF)] + data)
            }
            return "7F2231\r\r>"
        }
        return "NO DATA\r\r>"
    }

    /// Formats a payload the way the adapter prints single and multi-frame answers.
    private func frame(_ payload: [UInt8]) -> String {
        if payload.count <= 7 { return payload.hex + "\r\r>" }
        var out = String(format: "%03X\r", payload.count)
        var index = 0
        var line = 0
        while index < payload.count {
            let size = line == 0 ? 6 : 7
            let chunk = Array(payload[index..<min(index + size, payload.count)])
            out += String(format: "%X:", line % 16) + chunk.hex + "\r"
            index += size
            line += 1
        }
        return out + "\r>"
    }

    // MARK: - Pretend battery

    private var elapsed: Double { Date().timeIntervalSince(started) }
    private var soc: Double { socNow }
    /// Battery current in A, negative = charging.
    private var amps: Double { powerKW * 1000 / Self.packVolts }

    // MARK: - Pretend drive and charge

    /// The pretend car drives for 3 minutes, then charges for 4, and so on, so that recordings
    /// show both. While the app is in charge mode it stays plugged in. Charging runs six times
    /// faster than real, so that the charge target and the power alert can be tried in minutes.
    static let driveSeconds = 180.0
    static let chargeSeconds = 240.0
    static let chargeSpeedup = 6.0
    static let capacityKWh = 35.4
    static let packVolts = 340.0

    /// Set by the app while it is in charge mode; unplugging starts a drive.
    var plugged = false {
        didSet { if oldValue, !plugged { cycleStart = Date() } }
    }
    /// Metres driven so far; the demo's altitude profile follows it.
    private(set) var metres = 0.0
    private var cycleStart = Date()
    private var lastStep = Date()
    private var socNow = 61.5
    /// Each demo session gets a slightly different charger, so that compared charges differ.
    private let chargerScale = Double.random(in: 0.75...1.0)
    /// When the plug went in; nil while driving.
    private var chargeSince: Date?
    /// Warmth the charge has added to the pack, °C; it builds up with the power and fades after.
    private var heat = 0.0

    /// A typical DC charge, as a share of the charger's peak against the state of charge: the
    /// power climbs with the voltage, holds, then falls in steps towards full. No particular car.
    private static let curve: [(soc: Double, share: Double)] = [
        (0, 0.78), (10, 0.9), (20, 1.0), (35, 1.0), (45, 0.94), (55, 0.82), (62, 0.73), (63, 0.65),
        (72, 0.57), (73, 0.49), (80, 0.41), (85, 0.3), (90, 0.2), (95, 0.12), (100, 0),
    ]
    static let peakKW = 55.0

    static func share(soc: Double) -> Double {
        guard let first = curve.first, soc > first.soc else { return curve.first?.share ?? 0 }
        for (a, b) in zip(curve, curve.dropFirst()) where soc <= b.soc {
            return a.share + (b.share - a.share) * (soc - a.soc) / (b.soc - a.soc)
        }
        return 0
    }

    private var phase: Double {
        Date().timeIntervalSince(cycleStart).truncatingRemainder(dividingBy: Self.driveSeconds + Self.chargeSeconds)
    }
    private var charging: Bool { plugged || phase >= Self.driveSeconds }

    /// Speed in km/h: town driving, a stop every minute.
    private var speed: Double {
        guard !charging else { return 0 }
        let s = sin(.pi * phase.truncatingRemainder(dividingBy: 60) / 60)
        return 50 * s * s
    }

    /// Acceleration in m/s², the change of `speed`.
    private var acceleration: Double {
        guard !charging else { return 0 }
        return 50 * sin(2 * .pi * phase.truncatingRemainder(dividingBy: 60) / 60) * .pi / 60 / 3.6
    }

    /// Power in kW, positive = drawn from the battery. Charging follows `curve`: a few seconds
    /// of handshake without current, a ramp up over half a minute, then the curve with a little
    /// unrest, until it stops at 100 %.
    private var powerKW: Double {
        if charging {
            let since = chargeSince.map { Date().timeIntervalSince($0) } ?? 0
            let ramp = min(1, max(0, (since - 8) / 30))
            let kw = Self.peakKW * chargerScale * Self.share(soc: socNow) * ramp
            return kw > 0.3 ? -(kw + (sin(elapsed / 4) * 0.4 + sin(elapsed / 1.7) * 0.25) * ramp) : 0
        }
        return 1.0 + speed * 0.08 + 1.5 * acceleration * speed / 3.6
    }

    /// Moves the pretend car on to now: charge level and distance.
    private func step() {
        let now = Date()
        let dt = min(10, now.timeIntervalSince(lastStep))
        lastStep = now
        if charging, chargeSince == nil { chargeSince = now }
        if !charging { chargeSince = nil }
        // The pack warms with the charging power (about 7 °C at the peak) and cools slowly.
        let warmth = charging ? 7 * max(0, -powerKW) / Self.peakKW : 0
        heat += (warmth - heat) * min(1, dt / 100)
        let kwh = powerKW * dt / 3600 * (charging ? Self.chargeSpeedup : 1)
        socNow = min(100, max(5, socNow - kwh / Self.capacityKWh * 100))
        metres += speed / 3.6 * dt
    }

    private func cellVolts(_ index: Int, lfp: Bool) -> Double {
        let base = lfp ? 3.325 + (soc - 50) * 0.0006 : 3.47 + soc * 0.0068
        return base + offsets[index % offsets.count] + sin(elapsed / 3 + Double(index)) * 0.0006
    }

    private func temp(_ index: Int, of count: Int) -> Double {
        26.5 + heat + 4.5 * sin(Double(index) / Double(max(count, 1)) * .pi) + sin(elapsed / 9 + Double(index)) * 0.3
    }

    private func be16(_ v: Double) -> [UInt8] {
        let n = UInt16(max(0, min(65535, v.rounded())))
        return [UInt8(n >> 8), UInt8(n & 0xFF)]
    }

    private func be32(_ v: Double) -> [UInt8] {
        let n = UInt32(max(0, v.rounded()))
        return [UInt8(n >> 24), UInt8(n >> 16 & 0xFF), UInt8(n >> 8 & 0xFF), UInt8(n & 0xFF)]
    }

    private func data(for did: UInt16) -> [UInt8]? {
        step()
        switch car {
        case .stellantis(let cells, let temps, let lfp):
            let volts = (0..<cells).map { cellVolts($0, lfp: lfp) }
            if lfp {
                // The ë-C3: identifiers and scalings as in vehicles/ec3.vehicle.json, values near the real car's.
                let display = 1.0811 * soc - 7.8
                switch did {
                case 0xF190: return Array("VR7DEMO0000000001".utf8)
                case 0xF180: return [0x01] + Array("CB_014_IFX3E2H_8.12.00   ".utf8)
                case 0xF18B: return [0x19, 0x04, 0x1A]
                case 0xD440: return volts.flatMap { be16($0 * 1000) }
                case 0xD442: return (0..<temps).map { UInt8(temp($0, of: temps) + 40) }
                case 0xD498: return be16(soc * 10)
                case 0xD50C: return be16(soc * 10 - 2)
                case 0xD50D: return be16(soc * 10 + 1)
                case 0xD40A: return be16(volts.reduce(0, +) * 10)
                case 0xD511: return be16(display / 100 * 1107)
                case 0xD409: return [95]
                case 0xD483: return [100]
                case 0xDA81: return be16(96)
                case 0xDA76: return be16(247)
                case 0xD4F0: return be16(1107)
                case 0xD423:
                    let km = 21_480 + Int(metres / 1000)
                    return [UInt8(km >> 16 & 0xFF), UInt8(km >> 8 & 0xFF), UInt8(km & 0xFF)]
                case 0xD422: return be16(speed * 100)
                case 0xD410: return be16(1513)
                case 0xD4D8: return be16(3691)
                case 0xD44C: return be16(display * 81.92)
                case 0xD552: return be16(amps < 0 ? 65536 + amps * 10 : amps * 10)   // signed, negative = charging
                case 0xD78A: return be16(1513)
                case 0xD48D: return be16(1110)
                case 0xD48C: return be16(10765)
                case 0xD51B: return be16(8986)
                case 0xD562: return be16(2901)
                case 0xD563, 0xD564: return be16(2891)
                case 0xD40B: return be16(731)
                case 0xD40C: return be16(742)
                default: return nil
                }
            }
            switch did {
            case 0xF190: return Array("VR3DEMO0000000002".utf8)
            case 0xD49C: return be32(23_480 * 1024)
            case 0xD815: return be16(volts.reduce(0, +) * 16)
            case 0xD816: return be32((amps + 1200) * 64)
            case 0xD410: return be16(soc * 512)
            case 0xD810: return be16((soc * 0.94 + 4) * 512)
            case 0xD440: return volts.flatMap { be16($0 * 1000) } + [UInt8](repeating: 0, count: 24)
            case 0xD442: return (0..<temps).map { UInt8(temp($0, of: temps) + 40) }
            case 0xD4B5: return (0..<cells).map { 97.5 + offsets[$0] * 300 }.flatMap { be16($0 * 16) }
            case 0xD860: return [0x00] + be16(91.8 * 16)
            case 0xD865: return be16(soc / 100 * 41.2 * 64)
            case 0xD822: return be16(14_380)
            case 0xD42E: return be32(6_412 * 16) + be32(5_987 * 16) + be32(0)
            case 0xD871: return be32((-48.0 + 500) * 128)
            case 0xD873: return be32((83.0 + 500) * 128)
            case 0xD87B, 0xD87C: return be32(60_000)
            case 0xD416: return be32(1_284)
            default: return nil
            }
        case .meb:
            let cells = 96
            switch did {
            case 0xF190: return Array("TMBDEMO0000000003".utf8)
            case 0x295A: return [0x00, 0x2E, 0xE0]
            case 0x028C: return [UInt8(soc * 2.5)]
            case 0x1E3B: return be16((0..<cells).map { cellVolts($0, lfp: false) }.reduce(0, +) * 4)
            case 0x1E3D: return be32(amps * 100 + 150_000)
            case 0x1E40...0x1EAB:
                let n = Int(did - 0x1E40)
                return n < cells ? be16((cellVolts(n, lfp: false) - 1) * 1000) : [0x0F, 0xFE]
            case 0x1EAE...0x1EBD: return be16((temp(Int(did - 0x1EAE), of: 24) + 40) * 8)
            case 0x7425...0x742C: return be16((temp(Int(did - 0x7425) + 16, of: 24) + 40) * 8)
            case 0x189D: return be16(23.5 * 64) + be16(21.0 * 64)
            case 0x1E1B: return be16(310 * 5)
            case 0x1E1C: return be16(640 * 5)
            case 0x1E32: return [UInt8](repeating: 0, count: 8) + be32(9_840 * 8583.07) + be32(9_310 * 8583.07)
            case 0x7448: return [6]
            case 0x2AB2: return be16(76.4 * 1000 / 50) + [0x04, 0x00]
            case 0x2AF7: return be16((14.2 - 4) * 1000)
            default: return nil
            }
        case .tesla, .sample:
            return nil
        }
    }

    // MARK: - Pretend Tesla broadcast

    private func canLine(_ id: Int, _ fields: [(start: Int, length: Int, value: Double)]) -> String {
        var raw: UInt64 = 0
        for field in fields {
            let mask = (UInt64(1) << UInt64(field.length)) - 1
            let value = UInt64(bitPattern: Int64(field.value.rounded())) & mask
            raw |= value << UInt64(field.start)
        }
        let bytes = (0..<8).map { UInt8(raw >> UInt64(8 * $0) & 0xFF) }
        return String(format: "%03X", id) + bytes.hex + "\r"
    }

    private func startStream() {
        stream = Task { @MainActor [weak self] in
            var tick = 0
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 8_000_000)
                guard let self, !Task.isCancelled, self.isOpen else { return }
                self.onData?(self.teslaLine(tick))
                tick += 1
            }
        }
    }

    private func teslaLine(_ tick: Int) -> String {
        let cells = 96
        let slot = tick % 42
        if slot < 32 {
            return canLine(0x401, [(0, 8, Double(slot))] + (0..<3).map {
                (16 + 16 * $0, 16, cellVolts(slot * 3 + $0, lfp: false) / 0.0001)
            })
        }
        let pack = (0..<cells).map { cellVolts($0, lfp: false) }.reduce(0, +)
        switch slot {
        case 32: return canLine(0x132, [(0, 16, pack / 0.01), (16, 16, amps / 0.1)])
        case 33: return canLine(0x292, [(0, 10, (soc - 1) * 10), (10, 10, soc * 10), (20, 10, (soc + 1) * 10),
                                        (30, 10, (soc + 0.4) * 10), (40, 10, 787)])
        case 34: return canLine(0x352, [(0, 11, 731), (11, 11, soc / 100 * 731)])
        case 35: return canLine(0x332, [(0, 2, 0), (16, 8, (31.5 + 40) / 0.5), (24, 8, (27.0 + 40) / 0.5)])
        case 36: return canLine(0x312, [(44, 9, (27.0 + 25) / 0.25), (53, 9, (31.5 + 25) / 0.25)])
        case 37: return canLine(0x3D2, [(0, 32, 18_420_000), (32, 32, 19_105_000)])
        case 38: return canLine(0x261, [(0, 2, 1), (32, 12, 14.1 / 0.00544368)])
        case 39: return canLine(0x212, [(19, 10, 420)])
        case 40: return canLine(0x252, [(0, 16, 85 / 0.01), (16, 16, 320 / 0.013)])
        default: return canLine(0x332, [(0, 2, 1), (2, 12, 4.05 / 0.002), (16, 12, 4.03 / 0.002)])
        }
    }
}
