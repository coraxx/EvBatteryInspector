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
    /// "Other car": there is nothing to test.
    case none

    var text: String {
        switch self {
        case .community: L.profileStatusCommunity
        case .experimental: L.profileStatusExperimental
        case .none: ""
        }
    }
}

/// "Other car" (engine `none`): there is no vehicle file for the car yet. The app only opens the
/// adapter and asks the car nothing until the user creates a car report.
@MainActor
final class AdapterOnlyProfile: VehicleProfile {
    func setup(_ client: ELMClient) async throws {
        _ = try await client.reset()
    }

    func poll(_ client: ELMClient, previous: BatterySnapshot, cycle: Int) async throws -> BatterySnapshot {
        previous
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
    /// `lfp`, `nmc` or `nca`, nil when the models differ.
    let chemistry: String?
    /// Typical mass ready to drive in kg, nil when the file gives none.
    let massKg: Double?
    /// Request and answer address of the battery control unit, used as scan defaults.
    let scanTx: String
    let scanRx: String
    let scanProtocol: String
    let demo: SimulatedCar
    /// Where the identifiers come from, shown under "About".
    let sources: [String]
    /// Only listens to the car's own traffic and must not send requests (Tesla).
    let listenOnly: Bool
    /// No vehicle file for the car yet ("Other car"): connect to the adapter only.
    let adapterOnly: Bool
    /// The first value the file reads on every cycle; the "Other car" report tries it to see
    /// whether the file fits the car.
    let probe: Probe?
    /// Every identifier the file reads, in its order; the guided "Other car" test tries them all.
    let reads: [Probe]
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
        // The cars confirmed on a real car first, then the rest by name, "Other car" last.
        let order = ["ec3", "meb", "ecmp", "tesla"]
        func rank(_ id: String) -> Int { id == "other" ? 99 : order.firstIndex(of: id) ?? 50 }
        return defs.sorted { (rank($0.id), $0.name) < (rank($1.id), $1.name) }
            .map(ProfileInfo.init)
    }()

    struct Probe {
        let unit: String
        let `protocol`: String
        let tx: String
        let rx: String
        let did: UInt16
    }

    init(_ def: VehicleDefinition) {
        id = def.id
        reads = def.engine != "uds" ? [] : (def.poll ?? []).compactMap { step -> Probe? in
            guard let hex = step.did, let did = UInt16(hex, radix: 16), let u = def.units?[step.unit] else { return nil }
            return Probe(unit: step.unit, protocol: u.protocol, tx: u.tx, rx: u.rx, did: did)
        }
        probe = reads.first
        adapterOnly = def.engine == "none"
        // The "Other car" entry is part of the app, so its name follows the app language.
        name = adapterOnly ? L.profileOtherName : def.name
        models = adapterOnly ? L.profileOtherModels : def.models
        status = def.status == "experimental" ? .experimental : def.status == "none" ? .none : .community
        note = def.note[LabelCatalog.language] ?? def.note["en"] ?? ""
        nominalOptions = def.nominalOptions
        chemistry = def.chemistry
        massKg = def.massKg
        scanTx = def.scan.tx
        scanRx = def.scan.rx
        scanProtocol = def.scan.protocol
        sources = def.sources ?? []
        listenOnly = def.engine == "tesla-monitor"
        switch def.demo.kind {
        case "meb": demo = .meb
        case "tesla": demo = .tesla
        case "sample": demo = .sample(file: "obd-log-\(def.id)-sample.txt")
        default: demo = .stellantis(cells: def.demo.cells ?? 100, temps: def.demo.temps ?? 16, lfp: def.demo.lfp ?? false)
        }
        if def.engine == "tesla-monitor" {
            make = { _ in TeslaProfile() }
        } else if def.engine == "none" {
            make = { _ in AdapterOnlyProfile() }
        } else {
            make = { DefinitionProfile(def, nominalKWh: $0) }
        }
    }

    static func find(_ id: String) -> ProfileInfo { all.first { $0.id == id } ?? all[0] }
    /// The cell type of a vehicle file, nil when unknown or when the file is gone.
    static func chemistry(_ id: String) -> String? { all.first { $0.id == id }?.chemistry }
    /// The typical mass of a vehicle file's cars, nil when unknown.
    static func massKg(_ id: String) -> Double? { all.first { $0.id == id }?.massKg }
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
