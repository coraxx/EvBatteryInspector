import Foundation

/// VW group MEB battery control unit (request 17FC007B, answer 17FE007B) on 29-bit CAN.
/// Identifiers and scalings follow evDash (CarVWID3.cpp) and the OBDb ID.4 signal set.
@MainActor
final class MEBProfile: UDSProfileBase, VehicleProfile {
    private let nominalKWh: Double?
    private var capacityKWh: Double?
    private var aux12V: Double?
    private var presentCells: [Int]?        // 1-based cell numbers the pack actually has
    private var presentTemps: [UInt16]?
    private var vin: String?
    private var odometerKm: Double?
    private static let tempDIDs: [UInt16] = Array(0x1EAE...0x1EBD) + Array(0x7425...0x742C)

    init(nominalKWh: Double?) {
        self.nominalKWh = nominalKWh
    }

    func setup(_ client: ELMClient) async throws {
        _ = try await client.reset()
        forgetUnsupported()

        // Capacity and 12 V live in another control unit on 11-bit addressing; read them once.
        try await client.at("ATSP6")
        try await client.target(tx: "710", rx: "77A")
        var capacity = try? await client.readDID(0x2AB2)
        if capacity == nil {
            _ = try? await client.request("1003")
            capacity = try? await client.readDID(0x2AB2)
        }
        if let raw = capacity?.u16(0), raw > 0 { capacityKWh = Double(raw) * 50 / 1000 }
        if let raw = (try? await client.readDID(0x2AF7))?.u16(0) { aux12V = Double(raw) / 1000 + 4 }

        try await client.at("ATSP7")
        // The gateway knows the odometer (three bytes, whole kilometres).
        try await client.target(tx: "17FC0076", rx: "17FE0076")
        if let d = try? await client.readDID(0x295A), d.count >= 3 {
            odometerKm = Double(Int(d[0]) << 16 | Int(d[1]) << 8 | Int(d[2]))
        }
        try await client.target(tx: "17FC007B", rx: "17FE007B")
        vin = await client.readVIN()
    }

    func poll(_ client: ELMClient, previous: BatterySnapshot, cycle: Int) async throws -> BatterySnapshot {
        var s = previous
        s.timestamp = Date()
        successes = 0
        s.aux12V = aux12V
        s.vin = vin
        s.odometerKm = odometerKm

        if let raw = try await read(client, 0x028C)?.u8(0) {
            s.soc = Double(raw) / 2.5
            s.socDisplay = min(100, max(0, Double(raw) * 20.4 / 46 - 6.4))
        }
        if let raw = try await read(client, 0x1E3B)?.u16(0) { s.packVoltage = Double(raw) / 4 }
        if let raw = try await read(client, 0x1E3D)?.u32(0) { s.current = (Double(raw) - 150_000) / 100 }

        if let capacityKWh {
            s.capacityKWh = capacityKWh
            if let nominalKWh, nominalKWh > 0 {
                s.soh = capacityKWh / nominalKWh * 100
                s.sohIsEstimate = true
            }
            if let soc = s.soc { s.energyRemainingKWh = capacityKWh * soc / 100 }
        }

        // Every cell and sensor is its own request, so the slow part runs every third round.
        if cycle % 3 == 0 {
            var cells: [Double] = []
            var found: [Int] = []
            for n in presentCells ?? Array(1...108) {
                guard let raw = try await read(client, UInt16(0x1E3F + n))?.u16(0), raw != 0x0FFE else { continue }
                cells.append(Double(raw) / 1000 + 1)
                found.append(n)
            }
            if !cells.isEmpty {
                s.cellVoltages = cells
                presentCells = found
            }

            var temps: [Double] = []
            var foundTemps: [UInt16] = []
            for did in presentTemps ?? Self.tempDIDs {
                guard let raw = try await read(client, did)?.u16(0) else { continue }
                let t = Double(raw) / 8 - 40
                guard t > -39, t < 87 else { continue }
                temps.append(t)
                foundTemps.append(did)
            }
            if !temps.isEmpty {
                s.temperatures = temps
                presentTemps = foundTemps
            }

            if let d = try await read(client, 0x189D), let outlet = d.s16(0), let inlet = d.s16(2) {
                s.set("Kühlung", "Kühlmittel Zulauf", fmt(Double(inlet) / 64, 1, "°C"))
                s.set("Kühlung", "Kühlmittel Rücklauf", fmt(Double(outlet) / 64, 1, "°C"))
            }
            if let raw = try await read(client, 0x1E1B)?.u16(0), let v = s.packVoltage {
                s.set("Grenzen", "Ladestrom max.", fmt(Double(raw) / 5, 0, "A"))
                s.set("Grenzen", "Ladeleistung max.", fmt(Double(raw) / 5 * v / 1000, 0, "kW"))
            }
            if let raw = try await read(client, 0x1E1C)?.u16(0) {
                s.set("Grenzen", "Entladestrom max.", fmt(Double(raw) / 5, 0, "A"))
            }
            if let d = try await read(client, 0x1E32), let charged = d.u32(8), let discharged = d.s32(12) {
                s.set("Historie", "Energie geladen (gesamt)", fmt(Double(charged) / 8583.07, 0, "kWh"))
                s.set("Historie", "Energie entladen (gesamt)", fmt(abs(Double(discharged)) / 8583.07, 0, "kWh"))
            }
            if let mode = try await read(client, 0x7448)?.u8(0) {
                let text = [1: "Bereit / Fahren", 4: "AC-Laden", 6: "DC-Laden"][mode] ?? "Modus \(mode)"
                s.set("Status", "Betriebsart", text)
            }
        }

        if successes == 0 { throw OBDError.noData }
        return s
    }
}
