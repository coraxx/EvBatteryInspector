import ExternalAccessory
import Foundation
import Observation
import UIKit

@MainActor
@Observable
final class AppModel {
    /// One model for the phone and the car screen, so both show the same session.
    static let shared = AppModel()

    enum Phase: Equatable {
        case idle
        case connecting(String)
        case live
        case failed(String)
    }

    var phase: Phase = .idle
    var isDemo = false
    var snapshot: BatterySnapshot?
    var history: [Sample] = []
    var accessories: [AccessoryInfo] = []
    var adapterName = ""
    var logTail: [String] = []
    var pollingPaused = false
    /// Short hint shown while connected, e.g. when the car stops answering for a while.
    var notice: String?
    var scanRunning = false {
        didSet { updateIdleTimer() }
    }
    var scanProgress = 0.0
    var scanResults: [String] = []
    var scanPhase = ""
    var fullScanRunning = false {
        didSet { updateIdleTimer() }
    }
    /// Keeps the screen on while connected. Scans keep it on regardless.
    var keepAwake: Bool = UserDefaults.standard.object(forKey: "keepAwake") as? Bool ?? true {
        didSet {
            UserDefaults.standard.set(keepAwake, forKey: "keepAwake")
            updateIdleTimer()
        }
    }
    /// Where the long scan of the vehicle control unit continues; 0x10000 means finished.
    var extendedScanNext: Int = UserDefaults.standard.integer(forKey: "extendedScanNext") {
        didSet { UserDefaults.standard.set(extendedScanNext, forKey: "extendedScanNext") }
    }

    var profileID: String = UserDefaults.standard.string(forKey: "profileID") ?? "ec3" {
        didSet { UserDefaults.standard.set(profileID, forKey: "profileID") }
    }
    var nominalKWh: Double = UserDefaults.standard.object(forKey: "nominalKWh") as? Double ?? 79 {
        didSet { UserDefaults.standard.set(nominalKWh, forKey: "nominalKWh") }
    }

    /// "mfi" for the OBDLink MX+ over Bluetooth, "ble" for a Bluetooth LE adapter, "wifi" for a Wi-Fi adapter.
    var adapterKind: String = UserDefaults.standard.string(forKey: "adapterKind") ?? "mfi" {
        didSet { UserDefaults.standard.set(adapterKind, forKey: "adapterKind") }
    }
    /// The chosen Bluetooth LE adapter (iOS's identifier for it) and its name.
    var bleID: String = UserDefaults.standard.string(forKey: "bleID") ?? "" {
        didSet { UserDefaults.standard.set(bleID, forKey: "bleID") }
    }
    var bleName: String = UserDefaults.standard.string(forKey: "bleName") ?? "" {
        didSet { UserDefaults.standard.set(bleName, forKey: "bleName") }
    }
    var bleDevices: [BLEDevice] = []
    var bleScanning = false
    var bleProblem: String?
    @ObservationIgnored private lazy var bleScanner: BLEScanner = {
        let scanner = BLEScanner()
        scanner.onChange = { [weak self] devices, scanning, problem in
            self?.bleDevices = devices
            self?.bleScanning = scanning
            if let problem { self?.bleProblem = problem }
        }
        return scanner
    }()

    func scanBLE() {
        bleProblem = nil
        bleScanner.scan()
    }

    func chooseBLE(_ device: BLEDevice) {
        bleID = device.id.uuidString
        bleName = device.name
        bleScanner.stop()
    }

    var wifiHost: String = UserDefaults.standard.string(forKey: "wifiHost") ?? "192.168.0.10" {
        didSet { UserDefaults.standard.set(wifiHost, forKey: "wifiHost") }
    }
    var wifiPort: Int = UserDefaults.standard.object(forKey: "wifiPort") as? Int ?? 35000 {
        didSet { UserDefaults.standard.set(wifiPort, forKey: "wifiPort") }
    }

    var profileInfo: ProfileInfo { ProfileInfo.find(profileID) }
    var isConnected: Bool { phase == .live }
    private(set) var logURL: URL?
    let recordings = RecordingStore()
    let garage = GarageStore()
    @ObservationIgnored private var recorder: Recorder?
    @ObservationIgnored private var summary = SessionSummary()
    @ObservationIgnored private var sessionProfile = ProfileInfo.all[0]

    @ObservationIgnored private var client: ELMClient?
    @ObservationIgnored private var profile: VehicleProfile?
    @ObservationIgnored private var pollTask: Task<Void, Never>?
    @ObservationIgnored private var busy = false
    @ObservationIgnored private var scanCancelled = false
    @ObservationIgnored private var sessionActive = false

    private func updateIdleTimer() {
        UIApplication.shared.isIdleTimerDisabled = sessionActive && (keepAwake || fullScanRunning || scanRunning)
    }
    @ObservationIgnored private var logHandle: FileHandle?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []

    init() {
        EAAccessoryManager.shared().registerForLocalNotifications()
        for name in [NSNotification.Name.EAAccessoryDidConnect, .EAAccessoryDidDisconnect] {
            observers.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.refreshAccessories() }
            })
        }
        refreshAccessories()
        garage.importRecordings(from: recordings)
        // With the MX+ the app keeps running in the background (external-accessory mode) and
        // goes on recording. A Wi-Fi adapter has no such mode, so iOS freezes the app a few
        // seconds later; save what is there now, the data lines themselves are already on disk.
        observers.append(NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification,
                                                                object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.enteredBackground() }
        })
        // Marks the log, so a gap shows whether iOS froze the app in between.
        observers.append(NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification,
                                                                object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in if self?.sessionActive == true { self?.log("# App wieder im Vordergrund") } }
        })
    }

    private func enteredBackground() {
        guard sessionActive else { return }
        log("# App im Hintergrund")
        recorder?.checkpoint()
        saveLogPoint()
        try? logHandle?.synchronize()
    }

    func refreshAccessories() {
        accessories = ExternalAccessoryTransport.connectedAccessories()
    }

    // MARK: - Connection

    func start(demo: Bool) {
        stop()
        isDemo = demo
        notice = nil
        snapshot = nil
        history = []
        scanResults = []
        pollingPaused = false
        let info = profileInfo

        let transport: OBDTransport
        if demo {
            transport = SimulatedTransport(car: info.demo)
        } else if adapterKind == "ble" {
            guard let id = UUID(uuidString: bleID) else {
                phase = .failed("Kein Bluetooth-LE-Adapter gewählt. Unter „Verbindung“ suchen und antippen.")
                return
            }
            transport = BLETransport(id: id, name: bleName.isEmpty ? "Adapter" : bleName)
        } else if adapterKind == "wifi" {
            transport = WiFiTransport(host: wifiHost.trimmingCharacters(in: .whitespaces), port: wifiPort)
        } else if let (accessory, proto) = ExternalAccessoryTransport.findDongle() {
            transport = ExternalAccessoryTransport(accessory: accessory, protocolString: proto)
        } else {
            phase = .failed("Kein OBDLink gefunden. Dongle einstecken, Zündung an und in den Bluetooth-Einstellungen verbinden.")
            return
        }

        openLog(info: info, demo: demo)
        let client = ELMClient(transport: transport)
        client.log = { [weak self] line in self?.log(line) }
        self.client = client
        let profile = info.make(info.nominalOptions.isEmpty ? nil : nominalKWh)
        self.profile = profile
        recorder = Recorder(store: recordings, info: info, demo: demo)
        summary = SessionSummary()
        sessionProfile = info
        sessionActive = true
        updateIdleTimer()

        pollTask = Task { [weak self] in
            await self?.run(client: client, profile: profile)
        }
    }

    func stop() {
        saveLogPoint()
        recorder?.finish()
        recorder = nil
        pollTask?.cancel()
        pollTask = nil
        client?.transport.close()
        client = nil
        profile = nil
        busy = false
        scanRunning = false
        sessionActive = false
        updateIdleTimer()
        try? logHandle?.close()
        logHandle = nil
        if phase != .idle { phase = .idle }
    }

    private func run(client: ELMClient, profile: VehicleProfile) async {
        do {
            phase = .connecting("Dongle wird geöffnet …")
            try await client.transport.open()
            phase = .connecting("Fahrzeug wird abgefragt …")
            try await profile.setup(client)
            var cycle = 0
            var failures = 0
            var needsSetup = false
            var lastData = Date()
            while !Task.isCancelled {
                if pollingPaused || scanRunning {
                    needsSetup = true
                    try await Task.sleep(nanoseconds: 200_000_000)
                    continue
                }
                busy = true
                do {
                    if needsSetup {
                        try await profile.setup(client)
                        needsSetup = false
                    }
                    let next = try await profile.poll(client, previous: snapshot ?? BatterySnapshot(), cycle: cycle)
                    snapshot = next
                    recorder?.append(next)
                    summary.add(next)
                    if summary.samples == 3 || summary.samples % 30 == 0 { saveLogPoint() }
                    history.append(Sample(next))
                    if history.count > 3000 { history.removeFirst(history.count - 3000) }
                    phase = .live
                    notice = nil
                    failures = 0
                    lastData = Date()
                    cycle += 1
                } catch let error as OBDError where error == .noData || error == .timeout {
                    failures += 1
                    log("! \(error.localizedDescription)")
                    if failures >= 3 {
                        // Before any data arrived this is a setup problem; afterwards the car is
                        // probably just refusing for a while, so keep trying.
                        guard snapshot != nil else {
                            throw OBDError.notConnected("Das Fahrzeug antwortet nicht. Zündung an? Passt das gewählte Fahrzeugprofil?")
                        }
                        notice = "Fahrzeug antwortet gerade nicht"
                        // In the background the session only lives for the recording. Once the
                        // car has been silent for two minutes (ignition off, parked), end it, so
                        // that iOS can suspend the app instead of it asking the dongle forever.
                        if UIApplication.shared.applicationState == .background, Date().timeIntervalSince(lastData) > 120 {
                            log("# Fahrzeug antwortet seit 2 Minuten nicht, Aufnahme im Hintergrund beendet")
                            stop()
                            return
                        }
                        try await Task.sleep(nanoseconds: 1_500_000_000)
                    }
                }
                busy = false
                try await Task.sleep(nanoseconds: 400_000_000)
            }
        } catch is CancellationError {
            return
        } catch {
            busy = false
            saveLogPoint()
            recorder?.finish()
            recorder = nil
            log("! \(error.localizedDescription)")
            guard !Task.isCancelled else { return }
            client.transport.close()
            sessionActive = false
        updateIdleTimer()
            phase = .failed(error.localizedDescription)
        }
    }

    /// Keeps the long-term view up to date; called now and then so a killed app loses little.
    private func saveLogPoint() {
        guard let recorder, summary.samples >= 3, let vin = snapshot?.vin,
              let point = summary.point(id: recorder.id) else { return }
        garage.record(point, vin: vin, profile: sessionProfile, demo: isDemo)
    }

    // MARK: - Diagnostics

    private func waitUntilIdle() async {
        while busy { try? await Task.sleep(nanoseconds: 50_000_000) }
    }

    /// Runs one terminal command. Only works while live polling is paused.
    func terminal(_ command: String) async -> String {
        guard let client, pollingPaused else { return "Erst verbinden und die Live-Abfrage pausieren." }
        guard ELMClient.isReadOnly(command) else { return "Gesperrt: Die App sendet nur lesende Befehle." }
        await waitUntilIdle()
        busy = true
        defer { busy = false }
        do {
            let raw = try await client.send(command, timeout: 6)
            return raw.replacingOccurrences(of: "\r", with: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        } catch {
            return error.localizedDescription
        }
    }

    /// Reads every identifier in a range from one control unit and records the ones that answer.
    func scanIdentifiers(protocolNumber: String, tx: String, rx: String, from: UInt16, to: UInt16) async {
        guard let client, !scanRunning, from <= to else { return }
        scanRunning = true
        scanProgress = 0
        await waitUntilIdle()
        busy = true
        defer {
            busy = false
            scanRunning = false
        }
        log("# Scan \(tx)/\(rx) \(String(format: "%04X–%04X", from, to))")
        do {
            _ = try await client.reset()
            try await client.at("ATSP" + protocolNumber)
            try await client.target(tx: tx, rx: rx)
            // A control unit that is not there would cost a timeout per identifier, so check first.
            var alive = true
            do { _ = try await client.request("22F190") } catch OBDError.negative { } catch { alive = false }
            guard alive else {
                scanResults.append("\(tx)  keine Antwort, übersprungen")
                log("# \(tx) keine Antwort, übersprungen")
                scanProgress = 1
                return
            }
            let total = Double(to - from) + 1
            for did in from...to {
                guard scanRunning, !Task.isCancelled else { break }
                scanProgress = Double(did - from) / total
                if let data = try? await client.readDID(did) {
                    let line = tx + String(format: " %04X  %d B  ", did, data.count) + data.hex
                    scanResults.append(line)
                    log("# " + line)
                }
            }
        } catch {
            scanResults.append("Abbruch: \(error.localizedDescription)")
        }
        scanProgress = 1
    }

    /// Asks every 11-bit diagnostic address for its identification and lists who answers.
    func scanControlUnits(protocolNumber: String) async {
        guard let client, !scanRunning else { return }
        scanRunning = true
        scanProgress = 0
        await waitUntilIdle()
        busy = true
        defer {
            busy = false
            scanRunning = false
        }
        log("# Steuergeräte-Suche 600–7FF")
        do {
            _ = try await client.reset()
            try await client.at("ATSP" + protocolNumber)
            try await client.at("ATH1")
            try await client.at("ATAR")
            try await client.at("ATAT0")
            try await client.at("ATST19")
            for id in 0x600...0x7FF {
                guard scanRunning, !Task.isCancelled else { break }
                scanProgress = Double(id - 0x600) / 512
                try await client.at(String(format: "ATSH%03X", id))
                let raw = try await client.send("22F190", timeout: 3)
                let text = raw.replacingOccurrences(of: "\r", with: " ").trimmingCharacters(in: .whitespaces)
                if !text.isEmpty, !text.uppercased().contains("NO DATA"), !text.contains("?") {
                    let line = String(format: "%03X  → ", id) + text
                    scanResults.append(line)
                    log("# " + line)
                }
            }
        } catch {
            scanResults.append("Abbruch: \(error.localizedDescription)")
        }
        scanProgress = 1
    }

    /// Reads every identifier of the vehicle control unit outside the range the quick scan
    /// already covers. Takes over an hour, so it remembers its position and can continue.
    func extendedScan() async {
        guard let client, !scanRunning, !fullScanRunning else { return }
        fullScanRunning = true
        scanRunning = true
        scanCancelled = false
        scanResults = []
        let wasPaused = pollingPaused
        pollingPaused = true
        await waitUntilIdle()
        busy = true
        defer {
            busy = false
            scanRunning = false
            fullScanRunning = false
            pollingPaused = wasPaused
            scanPhase = ""
        }
        var did = extendedScanNext > 0xFFFF ? 0 : extendedScanNext
        log(String(format: "# Erweiterter Scan 6A2/682 ab %04X", did))
        do {
            _ = try await client.reset()
            try await client.at("ATSP6")
            try await client.target(tx: "6A2", rx: "682")
            var silent = 0
            while did <= 0xFFFF {
                if (0xD000...0xDFFF).contains(did) {
                    did = 0xE000
                    continue
                }
                guard scanRunning, !scanCancelled, !Task.isCancelled else { break }
                if did % 64 == 0 {
                    scanProgress = Double(did) / 65536
                    scanPhase = String(format: "Fahrzeugsteuerung · %04X von FFFF", did)
                    extendedScanNext = did
                }
                do {
                    let data = try await client.readDID(UInt16(did))
                    silent = 0
                    let line = String(format: "6A2 %04X  %d B  ", did, data.count) + data.hex
                    scanResults.append(line)
                    log("# " + line)
                } catch OBDError.negative {
                    silent = 0
                } catch OBDError.malformed {
                    silent = 0
                } catch {
                    // No answer at all: the unit has probably gone to sleep. Stop and keep the place.
                    silent += 1
                    if silent >= 15 {
                        did -= silent - 1
                        scanResults.append("Abbruch: Die Fahrzeugsteuerung antwortet nicht mehr.")
                        log("# Erweiterter Scan unterbrochen: keine Antwort")
                        break
                    }
                }
                did += 1
            }
        } catch {
            scanResults.append("Abbruch: \(error.localizedDescription)")
        }
        extendedScanNext = max(0, did)
        log(String(format: did > 0xFFFF ? "# Erweiterter Scan fertig" : "# Erweiterter Scan angehalten bei %04X", did))
    }

    func cancelScan() {
        scanCancelled = true
        scanRunning = false
    }

    /// One-tap survey of an unknown car: who is on the bus, then every D-range identifier of
    /// the battery and the vehicle control unit. Everything lands in the log.
    func fullScan() async {
        guard client != nil, !scanRunning, !fullScanRunning else { return }
        fullScanRunning = true
        scanCancelled = false
        scanResults = []
        let wasPaused = pollingPaused
        pollingPaused = true
        defer {
            pollingPaused = wasPaused
            fullScanRunning = false
            scanPhase = ""
        }
        scanPhase = "1/3 · Steuergeräte suchen"
        await scanControlUnits(protocolNumber: "6")
        for (step, unit) in [("2/3 · Batterie (6B4)", ("6B4", "694")), ("3/3 · Fahrzeugsteuerung (6A2)", ("6A2", "682"))] {
            guard !scanCancelled, client != nil else { break }
            scanPhase = step
            await scanIdentifiers(protocolNumber: "6", tx: unit.0, rx: unit.1, from: 0xD000, to: 0xDFFF)
        }
        log(scanCancelled ? "# Komplett-Scan abgebrochen" : "# Komplett-Scan fertig")
    }

    // MARK: - Log and export

    private func openLog(info: ProfileInfo, demo: Bool) {
        let stamp = Date().formatted(.iso8601.year().month().day().time(includingFractionalSeconds: false))
            .replacingOccurrences(of: ":", with: "-")
        let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let url = folder.appendingPathComponent("obd-log-\(info.id)-\(stamp).txt")
        FileManager.default.createFile(atPath: url.path, contents: nil)
        logHandle = try? FileHandle(forWritingTo: url)
        logURL = url
        logTail = []
        log("# EV Battery Inspector · \(info.name)\(demo ? " · DEMO" : "")")
    }

    func log(_ line: String) {
        let stamped = Date().formatted(date: .omitted, time: .standard) + " " + line
        logTail.append(stamped)
        if logTail.count > 400 { logTail.removeFirst(logTail.count - 400) }
        if let data = (stamped + "\n").data(using: .utf8) { try? logHandle?.write(contentsOf: data) }
    }

    /// Writes the session history and the latest cell values to a CSV file and returns it.
    func exportCSV() -> URL? {
        var text = "Zeit;SOC %;Leistung kW;Spannung V;Strom A;Zelle min V;Zelle max V;Delta mV;Temp min °C;Temp max °C\n"
        func cell(_ v: Double?, _ digits: Int) -> String { v.map { String(format: "%.\(digits)f", $0) } ?? "" }
        for s in history {
            text += [s.time.formatted(.iso8601), cell(s.soc, 1), cell(s.powerKW, 2), cell(s.packVoltage, 1), cell(s.current, 1),
                     cell(s.cellMin, 3), cell(s.cellMax, 3), cell(s.deltaMV, 0), cell(s.tempMin, 1), cell(s.tempMax, 1)]
                .joined(separator: ";") + "\n"
        }
        if let snapshot {
            text += "\nZelle;Spannung V\n"
            for (i, v) in snapshot.cellVoltages.enumerated() { text += "\(i + 1);\(cell(v, 3))\n" }
            text += "\nFühler;Temperatur °C\n"
            for (i, t) in snapshot.temperatures.enumerated() { text += "\(i + 1);\(cell(t, 1))\n" }
        }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("ev-battery-\(profileID).csv")
        do {
            try text.write(to: url, atomically: true, encoding: .utf8)
            return url
        } catch {
            return nil
        }
    }
}
