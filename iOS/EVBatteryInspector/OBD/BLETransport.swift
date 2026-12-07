import CoreBluetooth
import Foundation

/// Where BLE OBD adapters put their serial port. Most use one of these layouts; anything else
/// falls back to the first service that has a notify and a write characteristic.
enum BLELayout {
    struct Known {
        let service: CBUUID
        let notify: CBUUID
        let write: CBUUID
    }

    static let known: [Known] = [
        // Veepeak, vLinker, many ELM327 clones
        Known(service: CBUUID(string: "FFF0"), notify: CBUUID(string: "FFF1"), write: CBUUID(string: "FFF2")),
        // HM-10 style modules: one characteristic for both directions
        Known(service: CBUUID(string: "FFE0"), notify: CBUUID(string: "FFE1"), write: CBUUID(string: "FFE1")),
        // Vgate iCar / vLinker "iOS" variants
        Known(service: CBUUID(string: "E7810A71-73AE-499D-8C15-FAA9AEF0C3F2"),
              notify: CBUUID(string: "BEF8D6C9-9C21-4C9E-B632-BD58C1009F9F"),
              write: CBUUID(string: "BEF8D6C9-9C21-4C9E-B632-BD58C1009F9F")),
        Known(service: CBUUID(string: "18F0"), notify: CBUUID(string: "2AF0"), write: CBUUID(string: "2AF1")),
    ]

    /// Standard services that never carry the adapter's data.
    static let ignored: Set<CBUUID> = [CBUUID(string: "1800"), CBUUID(string: "1801"), CBUUID(string: "180A"), CBUUID(string: "180F")]

    static func pick(_ services: [CBService]) -> (notify: CBCharacteristic, write: CBCharacteristic)? {
        for k in known {
            guard let service = services.first(where: { $0.uuid == k.service }),
                  let chars = service.characteristics,
                  let n = chars.first(where: { $0.uuid == k.notify }),
                  let w = chars.first(where: { $0.uuid == k.write }) else { continue }
            return (n, w)
        }
        for service in services where !ignored.contains(service.uuid) {
            let chars = service.characteristics ?? []
            let n = chars.first { $0.properties.contains(.notify) || $0.properties.contains(.indicate) }
            let w = chars.first { $0.properties.contains(.write) || $0.properties.contains(.writeWithoutResponse) }
            if let n, let w { return (n, w) }
        }
        return nil
    }

    /// Names that look like an OBD adapter, to list those first.
    static func looksLikeDongle(_ name: String) -> Bool {
        let n = name.lowercased()
        return ["obd", "elm", "vlink", "vgate", "veepeak", "icar", "obdlink", "ios-vlink", "konnwei", "carista"].contains { n.contains($0) }
    }
}

struct BLEDevice: Identifiable, Hashable {
    let id: UUID
    let name: String
    let rssi: Int
}

/// Looks for BLE adapters nearby. Unlike classic Bluetooth they are not paired in the iOS
/// settings, so the app has to find them itself.
@MainActor
final class BLEScanner: NSObject, CBCentralManagerDelegate {
    var onChange: (([BLEDevice], Bool, String?) -> Void)?
    private var central: CBCentralManager?
    private var found: [UUID: BLEDevice] = [:]
    private var stopTask: Task<Void, Never>?
    private var wantScan = false

    func scan(seconds: Double = 8) {
        found.removeAll()
        wantScan = true
        if central == nil {
            central = CBCentralManager(delegate: self, queue: .main)   // asks for permission the first time
        } else {
            startIfReady()
        }
        stopTask?.cancel()
        stopTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            guard !Task.isCancelled else { return }
            self?.stop()
        }
        report(nil)
    }

    func stop() {
        wantScan = false
        central?.stopScan()
        report(nil)
    }

    private func startIfReady() {
        guard wantScan, let central, central.state == .poweredOn else { return }
        central.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
    }

    private func report(_ problem: String?) {
        let list = found.values.sorted {
            let a = BLELayout.looksLikeDongle($0.name), b = BLELayout.looksLikeDongle($1.name)
            return a != b ? a : $0.rssi > $1.rssi
        }
        onChange?(list, wantScan, problem)
    }

    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated {
            switch central.state {
            case .poweredOn: startIfReady()
            case .unauthorized:
                wantScan = false
                report("Die App darf Bluetooth nicht nutzen. In den iOS-Einstellungen › EV Battery erlauben.")
            case .poweredOff:
                wantScan = false
                report("Bluetooth ist ausgeschaltet.")
            case .unsupported:
                wantScan = false
                report("Dieses Gerät kann kein Bluetooth LE.")
            default: break
            }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let name = peripheral.name ?? advertisementData[CBAdvertisementDataLocalNameKey] as? String
        let id = peripheral.identifier
        let rssi = RSSI.intValue
        MainActor.assumeIsolated {
            // Nameless devices are mostly headphones, watches and beacons; an adapter has a name.
            guard let name, !name.isEmpty else { return }
            found[id] = BLEDevice(id: id, name: name, rssi: rssi)
            report(nil)
        }
    }
}

/// Talks to a Bluetooth Low Energy OBD adapter (OBDLink CX, Veepeak BLE, vLinker, …).
@MainActor
final class BLETransport: NSObject, OBDTransport, CBCentralManagerDelegate, CBPeripheralDelegate {
    var onData: ((String) -> Void)?
    private(set) var isOpen = false
    private let id: UUID
    private let name: String
    private var central: CBCentralManager?
    private var peripheral: CBPeripheral?
    private var notifyChar: CBCharacteristic?
    private var writeChar: CBCharacteristic?
    private var connected = false
    private var failure: String?
    private var pendingServices = 0
    private var servicesDone = false
    private var notifying = false

    init(id: UUID, name: String) {
        self.id = id
        self.name = name
    }

    func open() async throws {
        let central = CBCentralManager(delegate: self, queue: .main)
        self.central = central
        try await wait(5, "Bluetooth ist nicht bereit. Ist es eingeschaltet und für die App erlaubt?") { central.state == .poweredOn }
        guard let peripheral = central.retrievePeripherals(withIdentifiers: [id]).first else {
            throw OBDError.notConnected("\(name) nicht gefunden. Unter „Verbindung“ neu suchen.")
        }
        self.peripheral = peripheral
        peripheral.delegate = self
        central.connect(peripheral)
        try await wait(12, "\(name) antwortet nicht. Dongle eingesteckt, Zündung an?") { self.connected }
        peripheral.discoverServices(nil)
        try await wait(8, "\(name): Dienste nicht lesbar.") { self.servicesDone }
        guard let pick = BLELayout.pick(peripheral.services ?? []) else {
            close()
            throw OBDError.notConnected("\(name) ist kein bekannter OBD-Adapter (keine serielle Schnittstelle gefunden).")
        }
        notifyChar = pick.notify
        writeChar = pick.write
        peripheral.setNotifyValue(true, for: pick.notify)
        try await wait(5, "\(name): Benachrichtigungen lassen sich nicht einschalten.") { self.notifying }
        isOpen = true
    }

    /// Waits for a condition, or fails with the message (or whatever error came meanwhile).
    private func wait(_ seconds: Double, _ message: String, until done: () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(seconds)
        while !done() {
            if let failure {
                close()
                throw OBDError.notConnected(failure)
            }
            if Date() > deadline {
                close()
                throw OBDError.notConnected(message)
            }
            try await Task.sleep(nanoseconds: 30_000_000)
        }
    }

    func close() {
        isOpen = false
        if let peripheral { central?.cancelPeripheralConnection(peripheral) }
        peripheral?.delegate = nil
        peripheral = nil
        central?.delegate = nil
        central = nil
    }

    func write(_ text: String) {
        guard let peripheral, let writeChar else { return }
        let type: CBCharacteristicWriteType = writeChar.properties.contains(.writeWithoutResponse) ? .withoutResponse : .withResponse
        let chunk = max(20, peripheral.maximumWriteValueLength(for: type))
        let bytes = Array(text.utf8)
        var i = 0
        while i < bytes.count {
            let part = Data(bytes[i..<min(i + chunk, bytes.count)])
            peripheral.writeValue(part, for: writeChar, type: type)
            i += chunk
        }
    }

    // MARK: Delegates (all on the main queue)

    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated {
            if central.state == .unauthorized { failure = "Die App darf Bluetooth nicht nutzen. In den iOS-Einstellungen › EV Battery erlauben." }
            if central.state == .poweredOff { failure = "Bluetooth ist ausgeschaltet."; isOpen = false }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        MainActor.assumeIsolated { connected = true }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let text = error?.localizedDescription ?? "unbekannt"
        MainActor.assumeIsolated { failure = "Verbindung mit \(name) fehlgeschlagen (\(text))." }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated {
            connected = false
            isOpen = false
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        MainActor.assumeIsolated {
            let services = peripheral.services ?? []
            pendingServices = services.count
            if services.isEmpty { servicesDone = true }
            for service in services { peripheral.discoverCharacteristics(nil, for: service) }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        MainActor.assumeIsolated {
            pendingServices -= 1
            if pendingServices <= 0 { servicesDone = true }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        let ok = error == nil && characteristic.isNotifying
        let text = error?.localizedDescription
        MainActor.assumeIsolated {
            if ok { notifying = true } else { failure = "\(name): Benachrichtigungen abgelehnt (\(text ?? "unbekannt"))." }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard let data = characteristic.value, !data.isEmpty else { return }
        let text = String(decoding: data, as: UTF8.self)
        MainActor.assumeIsolated { onData?(text) }
    }
}
