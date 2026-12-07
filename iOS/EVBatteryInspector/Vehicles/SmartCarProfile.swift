import Foundation

/// Stellantis "Smart Car" platform (Citroën ë-C3, 44 kWh LFP). Worked out from scans of a real
/// car, parked at 9 °C and about 71 % and again while AC charging at about 81 %.
/// "confirmed" below means the value was checked against the dashboard, the charger or a
/// plausible physical relation; "unconfirmed" means identifier and scaling look right but
/// have not been checked independently yet.
///
/// Battery unit 6B4/694:
///   D440  cell voltages, 2 bytes each in mV (100 cells)        confirmed
///   D442  temperature sensors, 1 byte each, minus 40 (16)      confirmed
///   D498  battery-side SOC in 0.1 %                            unconfirmed (71.0 and 70.7 %)
///   D511  energy left in steps of 32 Wh                        unconfirmed (24 992 Wh)
///   D4F0  total energy capacity in steps of 32 Wh              confirmed
///   D409  state of health in %                                 confirmed (95 %)
///   D483  resistive state of health in %                       unconfirmed (100 %)
///   DA81  full charge cycles                                   unconfirmed (7)
///   D40A  pack voltage in 0.1 V                                unconfirmed
///   D50D / D50C  highest / lowest cell SOC in 0.1 %            unconfirmed
///   D410  discharge current limit in 0.1 A                     unconfirmed (151.3 A); it was
///         taken for the 12 V voltage before because it sat near 1500
///   D4D8  charge voltage limit in 0.1 V                        unconfirmed (369.1 V)
///   D423  odometer in km, 3 bytes                              confirmed against the dashboard;
///         only updated when a drive ends (stayed at 1659 for a whole drive on 2026-11-22)
///   D422  vehicle speed in 0.01 km/h                           unconfirmed;
///         0 parked, 12.35 and 57.92 seen while driving; 7F2222 while charging
///   D403  battery current in 0.1 A, 15 bits signed; same counts as D552 on the vehicle unit
///   DA76  capacity loss; raw 247 at 4.7 %, formula unknown, logged raw
/// Vehicle control unit 6A2/682:
///   F190  VIN (the battery unit refuses it)
///   D44C  SOC as the car shows it, raw x 100 / 8192            confirmed while charging: 80.9 %
///         with 80 % on the dashboard, 81.1 % with 81 % (the dashboard cuts off the decimals)
///   D552  battery current in 0.1 A, 2 bytes signed,            seen both ways: +0.8 A parked,
///         positive = discharge                                 -26.8 A while charging
///   D457  the same current in 4 bytes                          fallback only
///
///   Current scaling is 0.1 A: while charging the raw value was -268; the charger delivered
///   9.4 kW at 343 V (27 A), and both the energy counter D511 and the SOC rose at about 9 kW.
///   That fits -26.8 A. A divisor of 32 (-8.4 A) does not.
///
///   D78A  12 V battery voltage in 0.01 V                       confirmed (15.14 V)
///   D48D  discharge power limit in 0.1 kW                      unconfirmed (111 kW)
///   D48C  discharge current limit (30 s) in 1/32 A             unconfirmed
///   D51B  charge current limit in 1/32 A                       confirmed (280.8 A)
///   D562 / D563 / D564  motor, inverter, inverter coolant      unconfirmed; raw / 10 - 274
///   D40B / D40C  charge socket pins DC+ / DC- in 0.01 °C       unconfirmed; sign below zero unknown
///
/// If D44C does not answer, the displayed SOC falls back to the fit 1.081 x battery - 7.8.
@MainActor
final class SmartCarProfile: UDSProfileBase, VehicleProfile {
    private enum Unit { case battery, vehicle }
    private var selected: Unit?
    private var vin: String?
    private var unitSoftware: String?
    private var unitDate: String?

    private func select(_ unit: Unit, _ client: ELMClient) async throws {
        guard selected != unit else { return }
        switch unit {
        case .battery: try await client.target(tx: "6B4", rx: "694")
        case .vehicle: try await client.target(tx: "6A2", rx: "682")
        }
        selected = unit
    }

    func setup(_ client: ELMClient) async throws {
        _ = try await client.reset()
        try await client.at("ATSP6")
        forgetUnsupported()
        selected = nil
        try await select(.vehicle, client)
        vin = await client.readVIN()
        // Identification of the vehicle control unit, found by the extended scan.
        if let d = try? await client.readDID(0xF180) {
            let text = String(decoding: d.filter { $0 > 0x20 && $0 < 0x7F }, as: UTF8.self)
            unitSoftware = text.isEmpty ? nil : text
        }
        // Three plain bytes read as day, month, year. The same unit also stores 22.07.26 in this
        // order, which only makes sense that way round for a car delivered in 2026.
        if let d = try? await client.readDID(0xF18B), d.count == 3, (1...31).contains(d[0]), (1...12).contains(d[1]), d[2] < 100 {
            unitDate = String(format: "%02d.%02d.20%02d", d[0], d[1], d[2])
        }
        try await select(.battery, client)
    }

    func poll(_ client: ELMClient, previous: BatterySnapshot, cycle: Int) async throws -> BatterySnapshot {
        var s = previous
        s.timestamp = Date()
        s.vin = vin
        if let unitSoftware { s.set("Fahrzeug", "Software Fahrzeugsteuerung", unitSoftware) }
        if let unitDate { s.set("Fahrzeug", "Datum Fahrzeugsteuerung", unitDate) }
        successes = 0
        let slow = cycle % 5 == 0

        try await select(.battery, client)
        if let d = try await read(client, 0xD440) {
            let cells = stride(from: 0, to: d.count - 1, by: 2).compactMap { d.u16($0) }
                .map { Double($0) / 1000 }.filter { $0 > 0.5 && $0 < 5 }
            if !cells.isEmpty {
                s.cellVoltages = cells
                s.packVoltage = cells.reduce(0, +)
            }
        }
        if let d = try await read(client, 0xD442) {
            let temps = d.filter { $0 != 0x00 && $0 != 0xFF }.map { Double($0) - 40 }
            if !temps.isEmpty { s.temperatures = temps }
        }
        if let raw = try await read(client, 0xD498)?.u16(0), raw <= 1000 { s.soc = Double(raw) / 10 }
        if let raw = try await read(client, 0xD40A)?.u16(0), raw > 0 { s.packVoltage = Double(raw) / 10 }
        if let raw = try await read(client, 0xD511)?.u16(0) { s.energyRemainingKWh = Double(raw) * 32 / 1000 }
        // Every cycle, because the distance of a recording is added up from it.
        if let raw = try await read(client, 0xD422)?.u16(0), raw < 25_000 { s.speedKmh = Double(raw) / 100 }
        if slow {
            if let raw = try await read(client, 0xD409)?.u8(0), raw > 0, raw <= 100 { s.soh = Double(raw) }
            if let raw = try await read(client, 0xD4F0)?.u16(0), raw > 0 { s.capacityKWh = Double(raw) * 32 / 1000 }
            if let d = try await read(client, 0xD423), d.count >= 3 {
                let km = Double(Int(d[0]) << 16 | Int(d[1]) << 8 | Int(d[2]))
                if km > 0, km < 2_000_000 { s.odometerKm = km }
            }
            if let raw = try await read(client, 0xD483)?.u8(0), raw <= 100 {
                s.set("Batterie", "SOH (Innenwiderstand)", fmt(Double(raw), 0, "%"))
            }
            if let raw = try await read(client, 0xDA81)?.u16(0) { s.set("Batterie", "Vollzyklen", "\(raw)") }
            if let hi = try await read(client, 0xD50D)?.u16(0), let lo = try await read(client, 0xD50C)?.u16(0) {
                s.set("Batterie", "Zell-SOC min. / max.", "\(fmt(Double(lo) / 10, 1)) / \(fmt(Double(hi) / 10, 1, "%"))")
            }
            if let raw = try await read(client, 0xD410)?.u16(0) {
                s.set("Grenzen", "Entladestrom max.", fmt(Double(raw) / 10, 0, "A"))
            }
            if let raw = try await read(client, 0xD4D8)?.u16(0) {
                s.set("Grenzen", "Ladespannung max.", fmt(Double(raw) / 10, 1, "V"))
            }
            if let raw = try await read(client, 0xDA76)?.u16(0) { s.set("Rohwerte (unbestätigt)", "6B4 DA76", "\(raw)") }
        }

        try await select(.vehicle, client)
        if let raw = try await read(client, 0xD552)?.s16(0) {
            s.current = Double(raw) / 10
        } else if let raw = try await read(client, 0xD457)?.s32(0) {
            s.current = Double(raw) / 10
        }
        if let raw = try await read(client, 0xD44C)?.u16(0), raw <= 8192 {
            s.socDisplay = Double(raw) * 100 / 8192
            s.socDisplayIsEstimate = false
        } else if let soc = s.soc {
            s.socDisplay = min(100, max(0, 1.0811 * soc - 7.8))
            s.socDisplayIsEstimate = true
        }
        if s.energyRemainingKWh == nil, let capacity = s.capacityKWh, let display = s.socDisplay {
            s.energyRemainingKWh = capacity * display / 100
        }
        if slow {
            if let raw = try await read(client, 0xD78A)?.u16(0) { s.aux12V = Double(raw) / 100 }
            if let raw = try await read(client, 0xD48D)?.u16(0) {
                s.set("Grenzen", "Entladeleistung max.", fmt(Double(raw) / 10, 1, "kW"))
            }
            if let raw = try await read(client, 0xD48C)?.u16(0) {
                s.set("Grenzen", "Entladestrom max. (30 s)", fmt(Double(raw) / 32, 0, "A"))
            }
            if let raw = try await read(client, 0xD51B)?.u16(0) {
                s.set("Grenzen", "Ladestrom max.", fmt(Double(raw) / 32, 0, "A"))
            }
            for (did, label) in [(0xD562, "Motor"), (0xD563, "Inverter"), (0xD564, "Inverter-Kühlmittel")] as [(UInt16, String)] {
                if let raw = try await read(client, did)?.u16(0), raw > 0 {
                    s.set("Temperaturen Antrieb", label, fmt(Double(raw) / 10 - 274, 1, "°C"))
                }
            }
            for (did, label) in [(0xD40B, "Ladebuchse DC+"), (0xD40C, "Ladebuchse DC−")] as [(UInt16, String)] {
                if let raw = try await read(client, did)?.s16(0) {
                    s.set("Temperaturen Antrieb", label, fmt(Double(raw) / 100, 1, "°C"))
                }
            }
        }

        if successes == 0 { throw OBDError.noData }
        return s
    }
}
