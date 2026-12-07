import Foundation

/// Knows how to set up the adapter for one vehicle platform and read its battery.
@MainActor
protocol VehicleProfile: AnyObject {
    func setup(_ client: ELMClient) async throws
    func poll(_ client: ELMClient, previous: BatterySnapshot, cycle: Int) async throws -> BatterySnapshot
}

enum ProfileStatus {
    case community
    case experimental

    var text: String {
        switch self {
        case .community: L.profileStatusCommunity
        case .experimental: L.profileStatusExperimental
        }
    }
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
    /// Where the identifiers come from, shown under "About".
    let sources: [String]
    /// Only listens to the car's own traffic and must not send requests (Tesla).
    let listenOnly: Bool
    let make: @MainActor (_ nominalKWh: Double?) -> VehicleProfile

    /// Every vehicle file bundled with the app (vehicles/*.vehicle.json), Smart Car first.
    static let all: [ProfileInfo] = {
        if let url = Bundle.main.url(forResource: "labels", withExtension: "json"),
           let data = try? Data(contentsOf: url),
           let catalog = try? JSONDecoder().decode(LabelCatalog.self, from: data) {
            LabelCatalog.shared = catalog
        }
        let urls = (Bundle.main.urls(forResourcesWithExtension: "json", subdirectory: nil) ?? [])
            .filter { $0.lastPathComponent.hasSuffix(".vehicle.json") }
        let defs = urls.compactMap { url -> VehicleDefinition? in
            guard let data = try? Data(contentsOf: url) else { return nil }
            do { return try VehicleDefinition.load(from: data) } catch {
                print("Vehicle file \(url.lastPathComponent) not readable: \(error)")
                return nil
            }
        }
        let order = ["ec3", "meb", "ecmp", "tesla"]
        return defs.sorted { (order.firstIndex(of: $0.id) ?? 99, $0.name) < (order.firstIndex(of: $1.id) ?? 99, $1.name) }
            .map(ProfileInfo.init)
    }()

    init(_ def: VehicleDefinition) {
        id = def.id
        name = def.name
        models = def.models
        status = def.status == "experimental" ? .experimental : .community
        note = def.note[LabelCatalog.language] ?? def.note["en"] ?? ""
        nominalOptions = def.nominalOptions
        scanTx = def.scan.tx
        scanRx = def.scan.rx
        scanProtocol = def.scan.protocol
        sources = def.sources ?? []
        listenOnly = def.engine == "tesla-monitor"
        switch def.demo.kind {
        case "meb": demo = .meb
        case "tesla": demo = .tesla
        default: demo = .stellantis(cells: def.demo.cells ?? 100, temps: def.demo.temps ?? 16, lfp: def.demo.lfp ?? false)
        }
        if def.engine == "tesla-monitor" {
            make = { _ in TeslaProfile() }
        } else {
            make = { DefinitionProfile(def, nominalKWh: $0) }
        }
    }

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
