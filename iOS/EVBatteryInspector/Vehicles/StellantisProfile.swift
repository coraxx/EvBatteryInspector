import Foundation

/// Stellantis battery control unit (request 6B4, answer 694) on 11-bit CAN.
/// Identifiers and scalings come from the EscoEvObdScanner car file (CC BY 4.0, Esa Pelttari).
@MainActor
final class StellantisProfile: UDSProfileBase, VehicleProfile {
    /// The newer "Smart Car" platform (ë-C3) answers only part of the e-CMP identifiers, and
    /// D410 is not the charge level there but most likely the 12 V system voltage.
    private let smartCar: Bool
    private var packVoltageFromCells = false
    private var vin: String?

    init(smartCar: Bool) {
        self.smartCar = smartCar
    }

    func setup(_ client: ELMClient) async throws {
        _ = try await client.reset()
        try await client.at("ATSP6")
        try await client.target(tx: "6B4", rx: "694")
        forgetUnsupported()
        vin = await client.readVIN()
    }

    func poll(_ client: ELMClient, previous: BatterySnapshot, cycle: Int) async throws -> BatterySnapshot {
        var s = previous
        s.timestamp = Date()
        s.vin = vin
        successes = 0

        if let d = try await read(client, 0xD815), let raw = d.u16(0) { s.packVoltage = Double(raw) / 16 }
        if let d = try await read(client, 0xD816), let raw = d.u32(0) { s.current = Double(raw) / 64 - 1200 }
        if let d = try await read(client, 0xD410), let raw = d.u16(0) {
            if smartCar {
                // Reads 15.0–15.1 V on this car, which fits the 12 V system while it is being charged.
                s.aux12V = Double(raw) / 100
            } else {
                s.socDisplay = Double(raw) / 512
            }
        }
        if let d = try await read(client, 0xD440) {
            // Two bytes per cell in millivolts; unused slots read zero.
            let cells = stride(from: 0, to: d.count - 1, by: 2).compactMap { d.u16($0) }
                .map { Double($0) / 1000 }.filter { $0 > 0.5 && $0 < 5 }
            if !cells.isEmpty {
                s.cellVoltages = cells
                // Without a reported pack voltage, the sum of the cells is the pack voltage.
                if s.packVoltage == nil || packVoltageFromCells {
                    s.packVoltage = cells.reduce(0, +)
                    packVoltageFromCells = true
                }
            }
        }
        if let d = try await read(client, 0xD442) {
            let temps = d.filter { $0 != 0x00 && $0 != 0xFF }.map { Double($0) - 40 }
            if !temps.isEmpty { s.temperatures = temps }
        }

        if cycle % 5 == 0 {
            if let d = try await read(client, 0xD810), let raw = d.u16(0) { s.soc = Double(raw) / 512 }
            if let d = try await read(client, 0xD860), let raw = d.u16(1) { s.soh = Double(raw) / 16 }
            if let d = try await read(client, 0xD4B5) {
                let health = stride(from: 0, to: d.count - 1, by: 2).compactMap { d.u16($0) }
                    .map { Double($0) / 16 }.filter { $0 > 0 && $0 <= 110 }
                if !health.isEmpty { s.cellHealth = health }
            }
            if let d = try await read(client, 0xD865), let raw = d.u16(0) { s.energyRemainingKWh = Double(raw) / 64 }
            if let d = try await read(client, 0xD822), let raw = d.u16(0) { s.aux12V = Double(raw) / 1000 }
            if s.temperatures.isEmpty {
                if let d = try await read(client, 0xD87D), let raw = d.u8(0) { s.reportedTempMin = Double(raw) - 40 }
                if let d = try await read(client, 0xD817), let raw = d.u8(0) { s.reportedTempMax = Double(raw) - 40 }
            }
            if let d = try await read(client, 0xD42E), let charged = d.u32(0), let discharged = d.u32(4) {
                s.set("Historie", "Energie geladen (gesamt)", fmt(Double(charged) / 16, 0, "kWh"))
                s.set("Historie", "Energie entladen (gesamt)", fmt(Double(discharged) / 16, 0, "kWh"))
            }
            if let d = try await read(client, 0xD871), let raw = d.u32(0) {
                s.set("Grenzen", "Ladeleistung max. (10 s)", fmt(abs(Double(raw) / 128 - 500), 1, "kW"))
            }
            if let d = try await read(client, 0xD873), let raw = d.u32(0) {
                s.set("Grenzen", "Entladeleistung max. (10 s)", fmt(abs(Double(raw) / 128 - 500), 1, "kW"))
            }
            if let d = try await read(client, 0xD87B), let raw = d.u32(0) {
                s.set("Sicherheit", "Isolationswiderstand +", fmt(Double(raw), 0, "kΩ"))
            }
            if let d = try await read(client, 0xD87C), let raw = d.u32(0) {
                s.set("Sicherheit", "Isolationswiderstand −", fmt(Double(raw), 0, "kΩ"))
            }
            if !smartCar, let d = try await read(client, 0xD49C), let raw = d.u32(0), raw > 0 {
                let km = Double(raw) / 1024
                if km < 2_000_000 { s.odometerKm = km }
            }
            if let d = try await read(client, 0xD416), let raw = d.count >= 4 ? d.u32(0) : d.u16(0) {
                s.set("Historie", "Schützschaltungen", "\(raw)")
            }
        }

        if successes == 0 { throw OBDError.noData }
        return s
    }
}
