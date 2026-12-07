import Foundation

/// Knows how to set up the adapter for one vehicle platform and read its battery.
@MainActor
protocol VehicleProfile: AnyObject {
    func setup(_ client: ELMClient) async throws
    func poll(_ client: ELMClient, previous: BatterySnapshot, cycle: Int) async throws -> BatterySnapshot
}

enum ProfileStatus: String {
    case community = "Community-Daten, ungetestet"
    case experimental = "Experimentell"
}

/// What the app shows about a platform, plus how to build its profile and its demo car.
struct ProfileInfo: Identifiable {
    let id: String
    let name: String
    let models: String
    let status: ProfileStatus
    let note: String
    /// Usable capacities to choose from when the car reports no state of health itself.
    let nominalOptions: [Double]
    /// Request and answer address of the battery control unit, used as scan defaults.
    let scanTx: String
    let scanRx: String
    let scanProtocol: String
    let demo: SimulatedCar
    let make: @MainActor (_ nominalKWh: Double?) -> VehicleProfile

    static let all: [ProfileInfo] = [
        ProfileInfo(
            id: "ec3", name: "Citroën ë-C3", models: "ë-C3, ë-C3 Aircross, Opel Frontera, Fiat Grande Panda (Smart Car)",
            status: .experimental,
            note: "Am Auto bestätigt: Zellen, Temperaturen, SOH, Kapazität, Strom und die SOC-Anzeige. SOC der Batterie, Restenergie und Grenzwerte sind noch nicht unabhängig geprüft.",
            nominalOptions: [], scanTx: "6B4", scanRx: "694", scanProtocol: "6",
            demo: .stellantis(cells: 100, temps: 16, lfp: true),
            make: { _ in SmartCarProfile() }),
        ProfileInfo(
            id: "meb", name: "VW-Konzern MEB", models: "Škoda Elroq/Enyaq, VW ID.3/4/5/7/Buzz, Cupra Born/Tavascan, Audi Q4 e-tron",
            status: .community,
            note: "SOH wird aus der gemeldeten Kapazität und der gewählten Nennkapazität geschätzt.",
            nominalOptions: [52, 58, 59, 77, 79], scanTx: "17FC007B", scanRx: "17FE007B", scanProtocol: "7",
            demo: .meb,
            make: { MEBProfile(nominalKWh: $0) }),
        ProfileInfo(
            id: "ecmp", name: "Stellantis e-CMP", models: "Peugeot e-208/e-2008, Opel Corsa-e/Mokka-e, DS 3 E-Tense, Citroën ë-C4",
            status: .community, note: "",
            nominalOptions: [], scanTx: "6B4", scanRx: "694", scanProtocol: "6",
            demo: .stellantis(cells: 108, temps: 54, lfp: false),
            make: { _ in StellantisProfile(smartCar: false) }),
        ProfileInfo(
            id: "tesla", name: "Tesla Model 3 / Y", models: "Braucht ein Adapterkabel für die Mittelkonsole",
            status: .community,
            note: "Liest nur mit, sendet nichts ins Fahrzeug. Einzelne Temperaturfühler liefert Tesla nicht, nur Minimum und Maximum.",
            nominalOptions: [], scanTx: "", scanRx: "", scanProtocol: "6",
            demo: .tesla,
            make: { _ in TeslaProfile() }),
    ]

    static func find(_ id: String) -> ProfileInfo { all.first { $0.id == id } ?? all[0] }
}

/// Shared helper: reads identifiers, remembers the ones a car rejects and counts successes.
@MainActor
class UDSProfileBase {
    private var unsupported: Set<UInt16> = []
    var successes = 0

    func read(_ client: ELMClient, _ did: UInt16) async throws -> [UInt8]? {
        if unsupported.contains(did) { return nil }
        do {
            let data = try await client.readDID(did)
            successes += 1
            return data
        } catch OBDError.negative(let code) {
            // Only "unknown identifier" style refusals are permanent; "conditions not correct" may pass.
            if [0x11, 0x12, 0x31, 0x33].contains(code) { unsupported.insert(did) }
            return nil
        } catch OBDError.noData {
            unsupported.insert(did)
            return nil
        } catch OBDError.malformed {
            return nil
        }
    }

    func forgetUnsupported() { unsupported.removeAll() }
}
