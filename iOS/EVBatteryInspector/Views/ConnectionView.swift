import SwiftUI

struct ConnectionView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        NavigationStack {
            List {
                Section("Fahrzeug") {
                    Picker("Profil", selection: calm($model.profileID)) {
                        ForEach(ProfileInfo.all) { Text($0.name).tag($0.id) }
                    }
                    .disabled(model.phase != .idle && !isFailed)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(model.profileInfo.models).font(.subheadline)
                        Text(model.profileInfo.status.rawValue).font(.caption).foregroundStyle(.yellow)
                        if !model.profileInfo.note.isEmpty {
                            Text(model.profileInfo.note).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    if !model.profileInfo.nominalOptions.isEmpty {
                        Picker("Nennkapazität (netto)", selection: $model.nominalKWh) {
                            ForEach(model.profileInfo.nominalOptions, id: \.self) { Text("\(Int($0)) kWh").tag($0) }
                        }
                    }
                }
                .listRowBackground(Theme.card)

                Section {
                    Picker("Adapter", selection: calm($model.adapterKind)) {
                        Text("OBDLink (MFi-Bluetooth)").tag("mfi")
                        Text("Bluetooth LE").tag("ble")
                        Text("WLAN").tag("wifi")
                    }
                    .disabled(model.phase != .idle && !isFailed)
                    if model.adapterKind == "wifi" {
                        LabeledContent("Adresse") {
                            TextField("192.168.0.10", text: $model.wifiHost)
                                .multilineTextAlignment(.trailing)
                                .keyboardType(.numbersAndPunctuation)
                                .autocorrectionDisabled()
                                .textInputAutocapitalization(.never)
                        }
                        LabeledContent("Port") {
                            TextField("35000", value: $model.wifiPort, format: .number.grouping(.never))
                                .multilineTextAlignment(.trailing)
                                .keyboardType(.numberPad)
                        }
                    }
                } header: {
                    Text("Adapter")
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        switch model.adapterKind {
                        case "wifi":
                            Text("Für WLAN-Adapter, z. B. Vgate iCar Pro WiFi. Das iPhone muss mit dem WLAN des Adapters verbunden sein. Die meisten Adapter nutzen 192.168.0.10 und Port 35000.")
                        case "ble":
                            Text("Für Adapter mit Bluetooth Low Energy, z. B. Vgate iCar Pro BLE, OBDLink CX, Veepeak BLE oder vLinker. Sie werden nicht in den iOS-Einstellungen gekoppelt, sondern hier gesucht.")
                        default:
                            Text("Für den OBDLink MX+ und andere OBDLink-Adapter mit iPhone-Zulassung (MFi).")
                        }
                        // iOS lets apps use classic Bluetooth only with MFi accessories.
                        Text("Klassische Bluetooth-Adapter ohne iPhone-Zulassung funktionieren auf dem iPhone nicht, nimm dafür einen BLE- oder WLAN-Adapter.")
                    }
                }
                .listRowBackground(Theme.card)

                Section {
                    Toggle("Bildschirm anlassen", isOn: $model.keepAwake)
                    switch model.phase {
                    case .idle, .failed:
                        if case .failed(let why) = model.phase {
                            Text(why).font(.subheadline).foregroundStyle(.red)
                        }
                        Button("Mit Adapter verbinden", systemImage: "dot.radiowaves.left.and.right") { model.start(demo: false) }
                        Button("Demo starten", systemImage: "play.circle") { model.start(demo: true) }
                    case .connecting(let step):
                        HStack {
                            ProgressView()
                            Text(step).padding(.leading, 6)
                        }
                        Button("Abbrechen", role: .destructive) { model.stop() }
                    case .live:
                        Label(model.isDemo ? "Demo läuft" : "Verbunden", systemImage: "checkmark.circle.fill")
                            .foregroundStyle(Theme.accent)
                        Button("Trennen", role: .destructive) { model.stop() }
                    }
                } header: {
                    Text("Verbindung")
                } footer: {
                    Text("„Bildschirm anlassen“ verhindert die automatische Sperre, solange die App verbunden ist. Bei einem Scan bleibt der Bildschirm immer an. Mit einem OBDLink über MFi-Bluetooth nimmt die App auch bei gesperrtem iPhone oder in einer anderen App weiter auf; mit einem WLAN-Adapter muss sie im Vordergrund bleiben. Die App liest nur; sie löscht keine Fehler und schreibt nichts ins Fahrzeug.")
                }
                .listRowBackground(Theme.card)

                if model.adapterKind == "ble" {
                Section {
                    if let problem = model.bleProblem {
                        Text(problem).font(.subheadline).foregroundStyle(.red)
                    }
                    if model.bleDevices.isEmpty, !model.bleID.isEmpty {
                        Label(model.bleName.isEmpty ? "Gewählter Adapter" : model.bleName, systemImage: "checkmark.circle.fill")
                            .foregroundStyle(Theme.accent)
                    }
                    ForEach(model.bleDevices) { device in
                        Button {
                            model.chooseBLE(device)
                        } label: {
                            HStack {
                                Image(systemName: device.id.uuidString == model.bleID ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(device.id.uuidString == model.bleID ? Theme.accent : .secondary)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(device.name).foregroundStyle(.primary)
                                    Text("Signal \(device.rssi) dBm").font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                        .disabled(model.phase != .idle && !isFailed)
                    }
                    if model.bleScanning {
                        HStack {
                            ProgressView()
                            Text("Suche läuft …").padding(.leading, 6).foregroundStyle(.secondary)
                        }
                    } else {
                        Button("Nach Adaptern suchen", systemImage: "magnifyingglass") { model.scanBLE() }
                            .disabled(model.phase != .idle && !isFailed)
                    }
                } header: {
                    Text("Bluetooth-LE-Adapter")
                } footer: {
                    Text("Dongle einstecken, Zündung an, dann suchen und den Adapter antippen. Mit Bluetooth LE nimmt die App nur zuverlässig auf, solange sie im Vordergrund ist.")
                }
                .listRowBackground(Theme.card)
                }

                if model.adapterKind == "mfi" {
                Section {
                    if model.accessories.isEmpty {
                        Text("Kein Zubehör verbunden").foregroundStyle(.secondary)
                    }
                    ForEach(model.accessories) { accessory in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(accessory.name)
                            Text(accessory.detail).font(.caption).foregroundStyle(.secondary)
                            Text(accessory.protocols.joined(separator: ", ")).font(.caption.monospaced()).foregroundStyle(.secondary)
                        }
                    }
                    Button("Aktualisieren", systemImage: "arrow.clockwise") { model.refreshAccessories() }
                } header: {
                    Text("Erkanntes Zubehör")
                } footer: {
                    Text("Der OBDLink muss in den iOS-Bluetooth-Einstellungen verbunden sein. Erwartete Kennung: \(ExternalAccessoryTransport.declaredProtocols.joined(separator: " / "))")
                }
                .listRowBackground(Theme.card)
                }

                Section("Werkzeuge") {
                    NavigationLink("Diagnose und Scanner") { DiagnosticsView() }
                }
                .listRowBackground(Theme.card)

                Section("App") {
                    LabeledContent("Version", value: appVersion)
                }
                .listRowBackground(Theme.card)
            }
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .navigationTitle("Verbindung")
        }
    }

    /// Marketing version and build number from the bundle, e.g. "1.8 (29)".
    private var appVersion: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        return "\(version) (\(build))"
    }

    /// Applies a picker choice without animating the list. The rows below change height with
    /// the choice, and animating that while the menu is still closing made the screen stutter.
    private func calm<Value>(_ binding: Binding<Value>) -> Binding<Value> {
        Binding(get: { binding.wrappedValue }, set: { newValue in
            var transaction = Transaction()
            transaction.disablesAnimations = true
            withTransaction(transaction) { binding.wrappedValue = newValue }
        })
    }

    private var isFailed: Bool {
        if case .failed = model.phase { return true }
        return false
    }
}

/// Raw access for finding out what an unknown car answers: terminal, scans and the log.
struct DiagnosticsView: View {
    @Environment(AppModel.self) private var model
    @State private var command = ""
    @State private var output = ""
    @State private var protocolNumber = "6"
    @State private var tx = "6B4"
    @State private var rx = "694"
    @State private var from = "D400"
    @State private var to = "D4FF"
    @State private var share: URL?

    var body: some View {
        @Bindable var model = model
        List {
            Section {
                if model.fullScanRunning {
                    Text(model.scanPhase).font(.subheadline.weight(.semibold))
                    ProgressView(value: model.scanProgress)
                    Text("\(model.scanResults.count) Treffer bisher").font(.caption).foregroundStyle(.secondary)
                    Button("Abbrechen", role: .destructive) { model.cancelScan() }
                } else {
                    Button("Komplett-Scan starten", systemImage: "magnifyingglass") {
                        Task { await model.fullScan() }
                    }
                    .disabled(!model.isConnected || model.scanRunning)
                    Button(extendedScanLabel, systemImage: "scope") {
                        Task { await model.extendedScan() }
                    }
                    .disabled(!model.isConnected || model.scanRunning || model.extendedScanNext > 0xFFFF)
                    if model.extendedScanNext > 0 {
                        Button("Erweiterten Scan von vorn beginnen", role: .destructive) { model.extendedScanNext = 0 }
                    }
                }
            } header: {
                Text("Unbekanntes Fahrzeug erkunden")
            } footer: {
                Text("Der Komplett-Scan sucht alle Steuergeräte und fragt Batterie und Fahrzeugsteuerung im üblichen Bereich ab (etwa 15 Minuten). Der erweiterte Scan fragt die Fahrzeugsteuerung vollständig ab (etwa 70 Minuten); er merkt sich seine Position und lässt sich fortsetzen. Zündung an und App geöffnet lassen. Nur lesend.")
            }
            .listRowBackground(Theme.card)

            Section {
                Toggle("Live-Abfrage pausieren", isOn: $model.pollingPaused)
                    .disabled(model.fullScanRunning)
            } footer: {
                Text(model.isConnected || model.pollingPaused
                     ? "Terminal und Scanner brauchen eine pausierte Live-Abfrage."
                     : "Erst unter „Verbindung“ verbinden.")
            }
            .listRowBackground(Theme.card)

            Section("Terminal") {
                HStack {
                    TextField("z. B. ATRV oder 22D410", text: $command)
                        .font(.body.monospaced())
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .onSubmit(run)
                    Button("Senden", action: run).disabled(command.isEmpty || !model.pollingPaused)
                }
                if !output.isEmpty {
                    Text(output).font(.footnote.monospaced()).textSelection(.enabled)
                }
            }
            .listRowBackground(Theme.card)

            Section {
                LabeledContent("Protokoll (ATSP)") { field($protocolNumber) }
                LabeledContent("Anfrage-Adresse") { field($tx) }
                LabeledContent("Antwort-Adresse") { field($rx) }
                LabeledContent("Bereich von") { field($from) }
                LabeledContent("Bereich bis") { field($to) }
                HStack {
                    ForEach(["D400", "D800", "F100"], id: \.self) { start in
                        Button(start) {
                            from = start
                            to = String(start.prefix(2)) + "FF"
                        }
                        .buttonStyle(.bordered)
                    }
                    Button("Alles D…") {
                        from = "D000"
                        to = "DFFF"
                    }
                    .buttonStyle(.bordered)
                }
                if model.fullScanRunning {
                    Text("Komplett-Scan läuft …").foregroundStyle(.secondary)
                } else if model.scanRunning {
                    ProgressView(value: model.scanProgress)
                    Button("Scan abbrechen", role: .destructive) { model.cancelScan() }
                } else {
                    Button("Datenpunkte scannen") {
                        guard let a = UInt16(from, radix: 16), let b = UInt16(to, radix: 16) else { return }
                        Task { await model.scanIdentifiers(protocolNumber: protocolNumber, tx: tx, rx: rx, from: a, to: b) }
                    }
                    .disabled(!model.pollingPaused)
                    Button("Steuergeräte suchen (ca. 1 min)") {
                        Task { await model.scanControlUnits(protocolNumber: protocolNumber) }
                    }
                    .disabled(!model.pollingPaused)
                }
            } header: {
                Text("Scanner")
            } footer: {
                Text("Der Scan fragt nur lesend ab, welche Datenpunkte das Steuergerät kennt. Die Treffer landen auch im Protokoll.")
            }
            .listRowBackground(Theme.card)

            if !model.scanResults.isEmpty {
                Section("Treffer (\(model.scanResults.count))") {
                    ForEach(Array(model.scanResults.enumerated()), id: \.offset) { _, line in
                        Text(line).font(.caption.monospaced()).textSelection(.enabled)
                    }
                }
                .listRowBackground(Theme.card)
            }

            Section {
                if let url = model.logURL {
                    Button("Protokoll teilen", systemImage: "square.and.arrow.up") { share = url }
                }
                ForEach(Array(model.logTail.suffix(40).enumerated()), id: \.offset) { _, line in
                    Text(line).font(.caption2.monospaced()).lineLimit(3)
                }
            } header: {
                Text("Protokoll")
            } footer: {
                Text("Alle Protokolle liegen auch in der Dateien-App unter „Auf meinem iPhone“ › EV Battery.")
            }
            .listRowBackground(Theme.card)
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationTitle("Diagnose")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $share) { ShareSheet(url: $0) }
        .onAppear {
            let info = model.profileInfo
            protocolNumber = info.scanProtocol
            if !info.scanTx.isEmpty {
                tx = info.scanTx
                rx = info.scanRx
            }
        }
    }

    private var extendedScanLabel: String {
        switch model.extendedScanNext {
        case 0: "Erweiterter Scan Fahrzeugsteuerung"
        case 1...0xFFFF: String(format: "Erweiterten Scan fortsetzen (ab %04X)", model.extendedScanNext)
        default: "Erweiterter Scan abgeschlossen"
        }
    }

    private func field(_ text: Binding<String>) -> some View {
        TextField("", text: text)
            .font(.body.monospaced())
            .multilineTextAlignment(.trailing)
            .textInputAutocapitalization(.characters)
            .autocorrectionDisabled()
    }

    private func run() {
        let text = command
        Task { output = await model.terminal(text) }
    }
}
