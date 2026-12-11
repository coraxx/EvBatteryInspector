import ExternalAccessory
import Foundation
import MapKit
import Observation
import UIKit
import UserNotifications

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
    /// The charge of this session, running or just finished; nil once the car drives again.
    var charge: ChargeSession?
    /// The moments since the car last drove or drew power, so the list only ever holds one charge.
    @ObservationIgnored private var chargeInputs: [ChargeInput] = []
    /// Charge mode: the user said a charge starts. Everything from then on is one charge (see
    /// ChargeAnalysis.sessions(_:marks:)), the screen stays on and a silent car is asked again
    /// instead of the session ending.
    var chargeModeSince: Date?
    /// The charge mode stretches belonging to [chargeInputs].
    private(set) var chargeMarks: [ChargeMark] = []
    /// The mark of the running charge mode.
    var activeChargeMark: ChargeMark? { chargeModeSince == nil ? nil : chargeMarks.last }
    /// Charge mode: tell the user at this state of charge (%), and when the power falls below
    /// [chargeAlarmKW] (0 = off). Kept for the next charge.
    var chargeTarget: Double = UserDefaults.standard.object(forKey: "chargeTarget") as? Double ?? 80 {
        didSet { UserDefaults.standard.set(chargeTarget, forKey: "chargeTarget") }
    }
    var chargeAlarmKW: Double = UserDefaults.standard.double(forKey: "chargeAlarmKW") {
        didSet { UserDefaults.standard.set(chargeAlarmKW, forKey: "chargeAlarmKW") }
    }
    @ObservationIgnored private var targetNotified = false
    @ObservationIgnored private var alarmNotified = false
    @ObservationIgnored private var belowAlarmSince: Double?
    @ObservationIgnored private let notificationPresenter = NotificationPresenter()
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
    var reportRunning = false {
        didSet { updateIdleTimer() }
    }
    var reportStep = ""
    /// The last report collected in this session; its text is written when shown or sent.
    var report: ReportData?
    /// The guided test: the situation being read, and whether the thorough search should stop.
    private(set) var situationRunning: String?
    var situationStop = false
    /// "Other car": the identifiers that answered at the start of the guided test.
    private var situationTargets: [SituationReader.Target] = []
    /// Keeps the screen on while connected. Scans keep it on regardless.
    var keepAwake: Bool = UserDefaults.standard.object(forKey: "keepAwake") as? Bool ?? true {
        didSet {
            UserDefaults.standard.set(keepAwake, forKey: "keepAwake")
            updateIdleTimer()
        }
    }
    /// Opt-in: the phone's barometer records the height change during a session. No location.
    /// Turning it on asks iOS for Motion & Fitness access right away.
    var recordAltitude: Bool = UserDefaults.standard.bool(forKey: "recordAltitude") {
        didSet {
            UserDefaults.standard.set(recordAltitude, forKey: "recordAltitude")
            updateSensors()
        }
    }
    /// Opt-in: recordings keep the phone's position while connected to a real car, for a map of
    /// the drive. Shared without it unless the user picks otherwise. Asks for location access.
    var recordLocation: Bool = UserDefaults.standard.bool(forKey: "recordLocation") {
        didSet {
            UserDefaults.standard.set(recordLocation, forKey: "recordLocation")
            if recordLocation { trip.requestAccess() }
            updateSensors()
        }
    }
    /// Barometer access as iOS reports it; refreshed after the user answers and when the app comes back.
    private(set) var altitudeAccess = Altimeter.access
    @ObservationIgnored private let altimeter = Altimeter()
    @ObservationIgnored private var demoAltitudeStart = Date()
    /// The app tour has been seen or skipped once; it is not offered again at start.
    var tourSeen: Bool = UserDefaults.standard.bool(forKey: "tourSeen") {
        didSet { UserDefaults.standard.set(tourSeen, forKey: "tourSeen") }
    }
    /// The app tour is on screen: at the first start, or opened again from Connection.
    var showTour = false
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
    /// The arrival forecast (opt-in): destination, route and the charge on arrival.
    let trip = TripPlanner()
    @ObservationIgnored private var recorder: Recorder?
    @ObservationIgnored private var summary = SessionSummary()
    @ObservationIgnored private var sessionProfile = ProfileInfo.all[0]

    @ObservationIgnored private var client: ELMClient?
    @ObservationIgnored private var profile: VehicleProfile?
    @ObservationIgnored private var pollTask: Task<Void, Never>?
    @ObservationIgnored private var busy = false
    @ObservationIgnored private var scanCancelled = false
    @ObservationIgnored private var sessionActive = false
    /// A car (or the demo) is connected or connecting; its data is being written meanwhile.
    var carSessionRunning: Bool {
        switch phase {
        case .live, .connecting: true
        default: false
        }
    }

    private func updateIdleTimer() {
        UIApplication.shared.isIdleTimerDisabled = sessionActive
            && (keepAwake || chargeModeSince != nil || fullScanRunning || scanRunning || reportRunning)
    }
    @ObservationIgnored private var logHandle: FileHandle?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []

    init() {
        UNUserNotificationCenter.current().delegate = notificationPresenter
        EAAccessoryManager.shared().registerForLocalNotifications()
        for name in [NSNotification.Name.EAAccessoryDidConnect, .EAAccessoryDidDisconnect] {
            observers.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.refreshAccessories() }
            })
        }
        refreshAccessories()
        garage.importRecordings(from: recordings)
        // Someone who already used the app before the tour existed does not need it at start.
        if !tourSeen && !recordings.recordings.isEmpty { tourSeen = true }
        showTour = !tourSeen && !ProcessInfo.processInfo.arguments.contains("-demo")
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
            Task { @MainActor in
                self?.refreshAltitudeAccess()
                self?.trip.refreshAccess()
                if self?.sessionActive == true { self?.log("# App back in the foreground") }
            }
        })
    }

    /// Runs the barometer while a real car session records with "Record altitude" on, and once
    /// to let iOS ask for access when the user has just turned it on; and the location while it
    /// records with "Record position" on.
    private func updateSensors() {
        trip.keepPosition(recordLocation && sessionActive && !isDemo)
        let recording = recordAltitude && sessionActive && !isDemo
        if recording || (recordAltitude && altitudeAccess == .notAsked) {
            altimeter.onAccessChange = { [weak self] in self?.refreshAltitudeAccess() }
            altimeter.start()
        } else {
            altimeter.stop()
        }
    }

    func refreshAltitudeAccess() {
        let access = Altimeter.access
        guard access != altitudeAccess else { return }
        altitudeAccess = access
        updateSensors()
    }

    /// Metres above the start of the session, nil while "Record altitude" is off. The demo has
    /// no real drive, so it shows a made-up gentle hill instead.
    /// The pretend car's position: a made-up loop of about 6 km that follows the distance it
    /// drove, so that recordings in demo mode show a route. Not the phone's position.
    private func demoPosition() -> (lat: Double, lon: Double)? {
        guard let d = (client?.transport as? SimulatedTransport)?.metres else { return nil }
        let a = d / 900
        let x = 900 * sin(a) + 120 * sin(3 * a), y = 600 * (1 - cos(a)) + 90 * sin(5 * a)
        let lat = 46.5 + y / 110_540
        return (lat, 11.3 + x / (cos(lat * .pi / 180) * 111_320))
    }

    private func currentAltitude() -> Double? {
        guard recordAltitude else { return nil }
        if isDemo {
            // The pretend car's hills follow the distance it drove, so it stays level while charging.
            if let d = (client?.transport as? SimulatedTransport)?.metres {
                return 25 * sin(d / 300) + 5 * sin(d / 80)
            }
            let t = Date().timeIntervalSince(demoAltitudeStart)
            return 25 * sin(t / 40) + 5 * sin(t / 11)
        }
        return altimeter.metres
    }

    private func enteredBackground() {
        guard sessionActive else { return }
        log("# App in the background")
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
        chargeInputs = []
        chargeMarks = []
        chargeModeSince = nil
        charge = nil
        scanResults = []
        report = nil
        pollingPaused = false
        let info = profileInfo

        let transport: OBDTransport
        if demo, case .sample(let file) = info.demo {
            transport = SampleTransport(file: file)
        } else if demo {
            transport = SimulatedTransport(car: info.demo)
        } else if adapterKind == "ble" {
            guard let id = UUID(uuidString: bleID) else {
                phase = .failed(L.appNoBleAdapter)
                return
            }
            transport = BLETransport(id: id, name: bleName.isEmpty ? "Adapter" : bleName)
        } else if adapterKind == "wifi" {
            transport = WiFiTransport(host: wifiHost.trimmingCharacters(in: .whitespaces), port: wifiPort)
        } else if let (accessory, proto) = ExternalAccessoryTransport.findDongle() {
            transport = ExternalAccessoryTransport(accessory: accessory, protocolString: proto)
        } else {
            phase = .failed(L.appNoObdlink)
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
        demoAltitudeStart = Date()
        updateSensors()
        updateIdleTimer()

        pollTask = Task { [weak self] in
            await self?.run(client: client, profile: profile)
        }
    }

    func stop() {
        endChargeMode(reason: "ended with the session")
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
        trip.clear()
        updateSensors()
        updateIdleTimer()
        try? logHandle?.close()
        logHandle = nil
        if phase != .idle { phase = .idle }
    }

    private func run(client: ELMClient, profile: VehicleProfile) async {
        do {
            phase = .connecting(L.appOpening)
            try await client.transport.open()
            phase = .connecting(L.appQuerying)
            try await profile.setup(client)
            if profile is AdapterOnlyProfile {
                // "Other car": the adapter answered; ask the car nothing until a report is made.
                phase = .live
                log("# Other car: adapter connected, no vehicle file")
                while !Task.isCancelled { try await Task.sleep(nanoseconds: 500_000_000) }
                return
            }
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
                    let asked = Date()
                    var next = try await profile.poll(client, previous: snapshot ?? BatterySnapshot(), cycle: cycle)
                    next.altitudeM = currentAltitude()
                    if recordLocation, !isDemo, let fix = trip.lastFix, -fix.timestamp.timeIntervalSinceNow < 30 {
                        next.latitude = fix.coordinate.latitude
                        next.longitude = fix.coordinate.longitude
                    } else if recordLocation, isDemo, let position = demoPosition() {
                        next.latitude = position.lat
                        next.longitude = position.lon
                    }
                    snapshot = next
                    recorder?.append(next)
                    summary.add(next)
                    if summary.samples == 3 || summary.samples % 30 == 0 { saveLogPoint() }
                    history.append(Sample(next))
                    if history.count > 3000 { history.removeFirst(history.count - 3000) }
                    trackCharge(next, asked: asked)
                    trip.update(next, usableKWh: next.capacityKWh ?? nominalKWh)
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
                            throw OBDError.notConnected(L.appNoResponse)
                        }
                        notice = L.appNotResponding
                        // In the background the session only lives for the recording. Once the
                        // car has been silent for two minutes (ignition off, parked), end it, so
                        // that iOS can suspend the app instead of it asking the dongle forever.
                        // In charge mode keep asking, slower: some cars fall silent for a while
                        // during a charge.
                        let silent = Date().timeIntervalSince(lastData) > 120
                        if silent, chargeModeSince == nil, UIApplication.shared.applicationState == .background {
                            log("# Vehicle silent for 2 minutes, background recording stopped")
                            stop()
                            return
                        }
                        try await Task.sleep(nanoseconds: silent ? 15_000_000_000 : 1_500_000_000)
                    }
                }
                busy = false
                try await Task.sleep(nanoseconds: 400_000_000)
            }
        } catch is CancellationError {
            return
        } catch {
            busy = false
            endChargeMode(reason: "ended with the session")
            saveLogPoint()
            recorder?.finish()
            recorder = nil
            log("! \(error.localizedDescription)")
            guard !Task.isCancelled else { return }
            client.transport.close()
            sessionActive = false
            trip.clear()
            updateSensors()
            updateIdleTimer()
            phase = .failed(error.localizedDescription)
        }
    }

    /// The recording being written now, if any.
    var recordingID: String? { recorder?.id }

    /// Plans the route to a destination with this car's mass and its last drives.
    func planTrip(to item: MKMapItem, name: String) {
        let drives = (snapshot?.vin.map { garage.points($0) } ?? [])
            .filter { $0.kind == .drive }
            .sorted { $0.date < $1.date }
            .compactMap { p -> ArrivalForecast.PastDrive? in
                guard let km = p.kmDriven, let e = p.energyKWh else { return nil }
                return ArrivalForecast.PastDrive(km: km, kWh: e, hours: p.duration / 3600)
            }
        trip.go(to: item, name: name, history: drives, massKg: ProfileInfo.massKg(profileID) ?? ArrivalForecast.defaultMassKg)
    }

    /// Recordings of the same car with a charge in them, newest first, to compare a charge with.
    func comparableCharges(vin: String?, profileID: String, excluding: String?) -> [RecordingMeta] {
        recordings.recordings
            .filter { m in
                m.id != excluding && (m.chargedKWh ?? 0) >= 0.5 && (vin.map { m.vin == $0 } ?? (m.profileID == profileID))
            }
            .sorted { $0.start > $1.start }
    }

    /// The charge that took in the most energy in a recording, worked out off the main thread.
    func largestCharge(in meta: RecordingMeta) async -> ChargeSession? {
        let store = recordings
        return await Task.detached(priority: .userInitiated) {
            ChargeAnalysis.sessions(store.load(meta).map(ChargeInput.init), marks: meta.chargeMarks ?? [])
                .max { $0.energyKWh < $1.energyKWh }
        }.value
    }

    /// Cells of the connected car that stood out in several sessions, the farthest first. Worked
    /// out again only when the car, its cells or its points change, not with every reading.
    var cellAnomalies: [CellAnomaly] {
        guard let s = snapshot, let vin = s.vin, !s.cellVoltages.isEmpty else { return [] }
        let key = AnomalyKey(vin: vin, cells: s.cellVoltages.count, profileID: profileID, revision: garage.revision)
        if let cached = anomalyCache, cached.key == key { return cached.value }
        let found = CellAnomalies.find(garage.points(vin), cells: key.cells,
                                       limitMV: CellAnomalies.limitMV(chemistry: ProfileInfo.chemistry(profileID)))
        anomalyCache = (key, found)
        return found
    }

    private struct AnomalyKey: Equatable {
        let vin: String
        let cells: Int
        let profileID: String
        let revision: Int
    }
    @ObservationIgnored private var anomalyCache: (key: AnomalyKey, value: [CellAnomaly])?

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
        guard let client, pollingPaused else { return L.appTerminalNeedsPause }
        guard ELMClient.isReadOnly(command) else { return L.appTerminalBlocked }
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
                scanResults.append(L.scanNoAnswer(tx))
                log("# \(tx) no answer, skipped")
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
            scanResults.append(L.scanStopped(error.localizedDescription))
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
        log("# Control unit search 600–7FF")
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
            scanResults.append(L.scanStopped(error.localizedDescription))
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
        log(String(format: "# Extended scan 6A2/682 from %04X", did))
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
                    scanPhase = L.scanExtendedProgress(String(format: "%04X", did))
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
                        scanResults.append(L.scanUnitSilent)
                        log("# Extended scan interrupted: no answer")
                        break
                    }
                }
                did += 1
            }
        } catch {
            scanResults.append(L.scanStopped(error.localizedDescription))
        }
        extendedScanNext = max(0, did)
        log(String(format: did > 0xFFFF ? "# Extended scan done" : "# Extended scan paused at %04X", did))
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
        scanPhase = L.scanStep1
        await scanControlUnits(protocolNumber: "6")
        for (step, unit) in [(L.scanStep2, ("6B4", "694")), (L.scanStep3, ("6A2", "682"))] {
            guard !scanCancelled, client != nil else { break }
            scanPhase = step
            await scanIdentifiers(protocolNumber: "6", tx: unit.0, rx: unit.1, from: 0xD000, to: 0xDFFF)
        }
        log(scanCancelled ? "# Full scan cancelled" : "# Full scan done")
    }

    // MARK: - Report

    /// How the adapter is connected, in words for the report (never its name or address).
    private var connectionText: String {
        if isDemo { return "Demo (simulated adapter)" }
        switch adapterKind {
        case "ble": return "Bluetooth LE"
        case "wifi": return "Wi-Fi"
        default: return "OBDLink via Bluetooth (MFi)"
        }
    }

    /// Checks the adapter and reads the car once for a report. Live reading pauses meanwhile.
    func createReport(car: String, battery: String, note: String) async {
        guard let client, let profile, !scanRunning, !fullScanRunning, !reportRunning else { return }
        reportRunning = true
        report = nil
        situationTargets = []
        let wasPaused = pollingPaused
        pollingPaused = true
        await waitUntilIdle()
        busy = true
        defer {
            busy = false
            pollingPaused = wasPaused
            reportRunning = false
            reportStep = ""
        }
        log("# Report: start")
        var data = await ReportRunner.run(client: client, info: sessionProfile, profile: profile,
                                          connection: connectionText, demo: isDemo) { [weak self] step in
            self?.reportStep = step
        }
        data.car = car
        data.battery = battery
        data.note = note
        report = data
        log("# Report: done, adapter \(data.verdict.rawValue)")
    }

    /// The guided test: reads the car in one situation and adds it to the report. For "Other car"
    /// the first situation ("parked") finds the identifiers that answer, quickly or thoroughly.
    func readSituation(_ id: String, thorough: Bool) async {
        guard let client, let profile, var data = report, !scanRunning, !fullScanRunning, !reportRunning else { return }
        reportRunning = true
        situationRunning = id
        situationStop = false
        let wasPaused = pollingPaused
        pollingPaused = true
        await waitUntilIdle()
        busy = true
        defer {
            busy = false
            pollingPaused = wasPaused
            reportRunning = false
            situationRunning = nil
            reportStep = ""
        }
        log("# Report: situation \(id)")
        reportStep = L.situationReading
        var situation = ReportSituation(id: id)
        if sessionProfile.adapterOnly {
            if id == "parked" || situationTargets.isEmpty {
                reportStep = L.situationSearching
                var targets = await SituationReader.discover(client, SituationReader.quickTargets(
                    ProfileInfo.all, obdProtocol: data.obdProtocol, obdLines: data.obdLines))
                var search = "quick: the identifiers the vehicle files read, standard OBD-II values"
                if thorough {
                    let units = SituationReader.thoroughUnits(data.units)
                    let found = await SituationReader.search(client, units, stop: { [weak self] in self?.situationStop ?? true }) {
                        [weak self] unit, count, at in
                        self?.reportStep = L.situationSearchUnit(unit, count) + " · " + at
                    }
                    targets += found.filter { !targets.contains($0) }
                    search = "thorough: " + search.dropFirst("quick: ".count) + ", and " + SituationReader.thoroughText
                        + " on " + (units.isEmpty ? "no unit" : units.map(\.tx).joined(separator: ", "))
                    if situationStop { search += " (stopped early)" }
                }
                situationTargets = targets
                data.situationSearch = search
                reportStep = L.situationReading
            }
            situation.answers = await SituationReader.read(client, situationTargets)
        } else {
            do {
                try await profile.setup(client)
                situation.values = ReportValues(try await profile.poll(client, previous: BatterySnapshot(), cycle: 0))
            } catch {
                log("# Report: situation \(id) failed: \(ReportRunner.describe(error))")
            }
        }
        data.situations.removeAll { $0.id == id }
        data.situations.append(situation)
        data.situations.sort { (ReportSituation.order.firstIndex(of: $0.id) ?? 9) < (ReportSituation.order.firstIndex(of: $1.id) ?? 9) }
        report = data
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
        var text = "Time;SOC %;Power kW;Voltage V;Current A;Cell min V;Cell max V;Delta mV;Temp min °C;Temp max °C\n"
        func cell(_ v: Double?, _ digits: Int) -> String { v.map { String(format: "%.\(digits)f", $0) } ?? "" }
        for s in history {
            text += [s.time.formatted(.iso8601), cell(s.soc, 1), cell(s.powerKW, 2), cell(s.packVoltage, 1), cell(s.current, 1),
                     cell(s.cellMin, 3), cell(s.cellMax, 3), cell(s.deltaMV, 0), cell(s.tempMin, 1), cell(s.tempMax, 1)]
                .joined(separator: ";") + "\n"
        }
        if let snapshot {
            text += "\nCell;Voltage V\n"
            for (i, v) in snapshot.cellVoltages.enumerated() { text += "\(i + 1);\(cell(v, 3))\n" }
            text += "\nSensor;Temperature °C\n"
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

    /// Keeps the charge of this session up to date; driving or drawing power starts afresh.
    /// In charge mode drawing power (e.g. warming the battery before the plug goes in) does not,
    /// driving ends the charge mode.
    private func trackCharge(_ s: BatterySnapshot, asked: Date) {
        let input = ChargeInput(s)
        let moving = (input.speedKmh ?? 0) > ChargeAnalysis.movingKmh
        // A reading asked for before the charge mode began can still show the last metres of the
        // drive; it must not end the charge mode the user has just started. The next one counts.
        if moving, let since = chargeModeSince, asked < since { return }
        if moving {
            endChargeMode(reason: "ended: the car is moving")
            chargeInputs = []
            chargeMarks = []
        } else if chargeModeSince == nil, (input.powerKW ?? 0) >= ChargeAnalysis.drainKW {
            chargeInputs = []
            chargeMarks = []
        }
        chargeInputs.append(input)
        charge = ChargeAnalysis.sessions(chargeInputs, marks: chargeMarks).last
        checkChargeMode()
    }

    /// Suggests AC or DC once current flows and tells the user about the target and the power alert.
    private func checkChargeMode() {
        guard chargeModeSince != nil, let c = charge, c.marked, c.ongoing, let last = c.points.last else { return }
        if c.mark?.kind == nil, let kind = ChargeAnalysis.suggestedKind(c) {
            updateChargeMark { $0.kind = kind }
        }
        let status = "\(fmt(c.socEnd, 0, "%")) · \(fmt(c.nowKW, 1, "kW"))"
        if !targetNotified, let start = c.socStart, let soc = c.socEnd, start < chargeTarget, soc >= chargeTarget {
            targetNotified = true
            notify(L.chargeNotifyTarget("\(Int(chargeTarget)) %"), status)
        }
        // Once the power was above the alert, it must stay below it for half a minute.
        if chargeAlarmKW > 0, !alarmNotified, (c.maxKW ?? 0) > chargeAlarmKW {
            if (c.nowKW ?? 0) < chargeAlarmKW {
                let since = belowAlarmSince ?? last.time
                belowAlarmSince = since
                if last.time - since >= 30 {
                    alarmNotified = true
                    notify(L.chargeNotifyPower("\(Int(chargeAlarmKW)) kW"), status)
                }
            } else {
                belowAlarmSince = nil
            }
        }
    }

    private func notify(_ title: String, _ body: String) {
        log("# Notification: \(title)")
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
    }

    func setChargeKind(_ kind: String?) {
        updateChargeMark { $0.kind = kind }
    }

    func setChargePlace(_ place: String) {
        let name = String(place.trimmingCharacters(in: .whitespacesAndNewlines).prefix(60))
        updateChargeMark { $0.place = name.isEmpty ? nil : name }
    }

    private func updateChargeMark(_ change: (inout ChargeMark) -> Void) {
        guard chargeModeSince != nil, !chargeMarks.isEmpty else { return }
        change(&chargeMarks[chargeMarks.count - 1])
        recorder?.updateChargeMark(chargeMarks[chargeMarks.count - 1])
        charge = ChargeAnalysis.sessions(chargeInputs, marks: chargeMarks).last
    }

    // MARK: - Charge mode

    /// The user is about to charge: from now on everything is one charge, from plugging in to
    /// "End charge". A charge already running a moment ago belongs to it as well.
    func startChargeMode() {
        guard isConnected, chargeModeSince == nil, !profileInfo.adapterOnly else { return }
        let now = Date()
        chargeModeSince = now
        (client?.transport as? SimulatedTransport)?.plugged = true
        targetNotified = false
        alarmNotified = false
        belowAlarmSince = nil
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
        chargeMarks.append(ChargeMark(start: now.timeIntervalSince1970))
        recorder?.startChargeMark(now)
        log("# Charge mode started")
        updateIdleTimer()
        charge = ChargeAnalysis.sessions(chargeInputs, marks: chargeMarks).last
    }

    func endChargeMode(reason: String = "ended") {
        guard chargeModeSince != nil else { return }
        let now = Date()
        chargeModeSince = nil
        (client?.transport as? SimulatedTransport)?.plugged = false
        if !chargeMarks.isEmpty { chargeMarks[chargeMarks.count - 1].end = now.timeIntervalSince1970 }
        recorder?.endChargeMark(now)
        log("# Charge mode \(reason)")
        updateIdleTimer()
        charge = ChargeAnalysis.sessions(chargeInputs, marks: chargeMarks).last
    }

}

/// Shows the charge mode's notifications also while the app is open.
final class NotificationPresenter: NSObject, UNUserNotificationCenterDelegate {
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .sound])
    }
}
