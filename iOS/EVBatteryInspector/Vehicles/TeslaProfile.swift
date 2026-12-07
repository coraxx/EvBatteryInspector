import Foundation

/// Reads little-endian signals out of a CAN frame, as laid out in a DBC file.
struct CANFrame {
    let id: Int
    let raw: UInt64

    /// Parses an adapter line of the form "401" + 16 hex digits (headers on, spaces off).
    init?(line: String) {
        guard line.count >= 5, line.count <= 19, line.allSatisfy(\.isHexDigit),
              let id = Int(line.prefix(3), radix: 16),
              let bytes = try? ELMClient.bytesFromHex(String(line.dropFirst(3))) else { return nil }
        self.id = id
        var value: UInt64 = 0
        for (i, byte) in bytes.prefix(8).enumerated() { value |= UInt64(byte) << UInt64(8 * i) }
        raw = value
    }

    func unsigned(_ start: Int, _ length: Int) -> Double {
        Double((raw >> UInt64(start)) & ((UInt64(1) << UInt64(length)) - 1))
    }

    func signed(_ start: Int, _ length: Int) -> Double {
        let value = (raw >> UInt64(start)) & ((UInt64(1) << UInt64(length)) - 1)
        let signBit = UInt64(1) << UInt64(length - 1)
        return value & signBit != 0 ? Double(Int64(value) - Int64(signBit << 1)) : Double(value)
    }
}

/// Tesla Model 3/Y: the battery broadcasts its data, so this profile only listens.
/// Signal layout from the community DBC file joshwardell/model3dbc (MIT).
@MainActor
final class TeslaProfile: VehicleProfile {
    private static let ids = ["401", "132", "292", "352", "332", "312", "3D2", "261", "212", "252"]
    private var cells: [Int: Double] = [:]

    func setup(_ client: ELMClient) async throws {
        _ = try await client.reset()
        try await client.at("ATSP6")
        try await client.at("ATCAF0")
        try await client.at("ATH1")
        try await client.at("STFAC")
        for id in Self.ids { try await client.at("STFAP\(id),7FF") }
        cells.removeAll()
    }

    func poll(_ client: ELMClient, previous: BatterySnapshot, cycle: Int) async throws -> BatterySnapshot {
        var s = previous
        s.timestamp = Date()
        let frames = try await client.monitor(seconds: 1.5).compactMap(CANFrame.init(line:))
        guard !frames.isEmpty else { throw OBDError.noData }

        var beginningOfLife: Double?
        for f in frames {
            switch f.id {
            case 0x401:
                let mux = Int(f.unsigned(0, 8))
                guard mux <= 36 else { continue }
                for k in 0..<3 {
                    let v = f.unsigned(16 + 16 * k, 16) * 0.0001
                    if v > 0.5, v < 5 { cells[mux * 3 + k] = v }
                }
            case 0x132:
                s.packVoltage = f.unsigned(0, 16) * 0.01
                s.current = f.signed(16, 16) * 0.1       // DBC sign flipped: positive = discharge here
            case 0x292:
                s.socDisplay = f.unsigned(10, 10) * 0.1
                s.soc = f.unsigned(30, 10) * 0.1
                beginningOfLife = f.unsigned(40, 10) * 0.1
            case 0x352:
                s.capacityKWh = f.unsigned(0, 11) * 0.1
                s.energyRemainingKWh = f.unsigned(11, 11) * 0.1
            case 0x332:
                if f.unsigned(0, 2) == 0 {
                    s.reportedTempMax = f.unsigned(16, 8) * 0.5 - 40
                    s.reportedTempMin = f.unsigned(24, 8) * 0.5 - 40
                }
            case 0x312:
                s.set(groupKey: "cooling", key: "packTempMin", fmt(f.unsigned(44, 9) * 0.25 - 25, 1, "°C"))
                s.set(groupKey: "cooling", key: "packTempMax", fmt(f.unsigned(53, 9) * 0.25 - 25, 1, "°C"))
            case 0x3D2:
                s.set(groupKey: "history", key: "energyDischarged", fmt(f.unsigned(0, 32) * 0.001, 0, "kWh"))
                s.set(groupKey: "history", key: "energyCharged", fmt(f.unsigned(32, 32) * 0.001, 0, "kWh"))
            case 0x261:
                if f.unsigned(0, 2) == 1 { s.aux12V = f.unsigned(32, 12) * 0.00544368 }
            case 0x212:
                s.set(groupKey: "safety", key: "insulation", fmt(f.unsigned(19, 10) * 10, 0, "kΩ"))
            case 0x252:
                s.set(groupKey: "limits", key: "regenPowerMax", fmt(f.unsigned(0, 16) * 0.01, 0, "kW"))
                s.set(groupKey: "limits", key: "dischargePowerMax", fmt(f.unsigned(16, 16) * 0.013, 0, "kW"))
            default:
                break
            }
        }

        if !cells.isEmpty { s.cellVoltages = cells.keys.sorted().compactMap { cells[$0] } }
        if let full = s.capacityKWh, let bol = beginningOfLife, bol > 0 { s.soh = full / bol * 100 }
        return s
    }
}
