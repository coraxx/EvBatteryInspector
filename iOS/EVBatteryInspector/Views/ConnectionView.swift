import SwiftUI

struct ConnectionView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        NavigationStack {
            List {
                Section(L.connectionVehicle) {
                    Picker(L.connectionProfile, selection: calm($model.profileID)) {
                        ForEach(ProfileInfo.all) { Text($0.name).tag($0.id) }
                    }
                    .disabled(model.phase != .idle && !isFailed)
                    HStack(alignment: .firstTextBaseline) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(model.profileInfo.models).font(.subheadline)
                            if !model.profileInfo.status.text.isEmpty {
                                Text(model.profileInfo.status.text).font(.caption).foregroundStyle(.yellow)
                            }
                        }
                        Spacer(minLength: 0)
                        if !model.profileInfo.note.isEmpty { InfoButton(text: model.profileInfo.note) }
                    }
                    if !model.profileInfo.nominalOptions.isEmpty {
                        HStack {
                            Picker(L.connectionNominalCapacity, selection: $model.nominalKWh) {
                                ForEach(model.profileInfo.nominalOptions, id: \.self) { Text(verbatim: "\(Int($0)) kWh").tag($0) }
                            }
                            InfoButton(text: L.connectionNominalCapacityInfo)
                        }
                    }
                }
                .listRowBackground(Theme.card)

                Section {
                    Picker(L.connectionAdapter, selection: calm($model.adapterKind)) {
                        Text(L.adapterMfi).tag("mfi")
                        Text(L.adapterBle).tag("ble")
                        Text(L.adapterWifi).tag("wifi")
                    }
                    .disabled(model.phase != .idle && !isFailed)
                    if model.adapterKind == "wifi" {
                        LabeledContent(L.connectionAddress) {
                            TextField(text: $model.wifiHost) { Text(verbatim: "192.168.0.10") }
                                .multilineTextAlignment(.trailing)
                                .keyboardType(.numbersAndPunctuation)
                                .autocorrectionDisabled()
                                .textInputAutocapitalization(.never)
                        }
                        LabeledContent(L.connectionPort) {
                            TextField(value: $model.wifiPort, format: .number.grouping(.never)) { Text(verbatim: "35000") }
                                .multilineTextAlignment(.trailing)
                                .keyboardType(.numberPad)
                        }
                    }
                } header: {
                    Text(L.connectionAdapter)
                } footer: {
                    // iOS lets apps use classic Bluetooth only with MFi accessories.
                    switch model.adapterKind {
                    case "wifi": HintFooter(hint: L.adapterWifiHint, info: L.adapterWifiInfo + "\n\n" + L.adapterClassicInfo)
                    case "ble": HintFooter(hint: L.adapterBleHint, info: L.adapterBleInfo + "\n\n" + L.adapterClassicInfo)
                    default: HintFooter(hint: L.adapterMfiHint, info: L.adapterMfiInfo + "\n\n" + L.adapterClassicInfo)
                    }
                }
                .listRowBackground(Theme.card)

                Section {
                    // The info button sits right after the text, well away from the switch.
                    Toggle(isOn: $model.keepAwake) {
                        HStack(spacing: 6) {
                            Text(L.connectionKeepAwake)
                            InfoButton(text: L.connectionKeepAwakeInfo)
                        }
                    }
                    Toggle(isOn: $model.recordAltitude) {
                        HStack(spacing: 6) {
                            Text(L.connectionAltitude)
                            InfoButton(text: L.connectionAltitudeInfo)
                        }
                    }
                    .disabled(model.altitudeAccess == .unavailable)
                    .onAppear { model.refreshAltitudeAccess() }
                    switch model.altitudeAccess {
                    case .unavailable:
                        Text(L.connectionAltitudeNone).font(.footnote).foregroundStyle(.secondary)
                    case .denied where model.recordAltitude:
                        // A "no" is not final: iOS only lets the user change it in Settings.
                        VStack(alignment: .leading, spacing: 6) {
                            Text(L.connectionAltitudeDenied).font(.footnote).foregroundStyle(.orange)
                            Button(L.connectionAltitudeOpenSettings) {
                                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                            }
                            .font(.footnote)
                        }
                    default:
                        EmptyView()
                    }
                    Toggle(isOn: Binding(get: { model.trip.enabled }, set: { model.trip.enabled = $0 })) {
                        HStack(spacing: 6) {
                            Text(L.tripTitle)
                            InfoButton(text: L.tripInfo)
                        }
                    }
                    .onAppear { model.trip.refreshAccess() }
                    Toggle(isOn: $model.recordLocation) {
                        HStack(spacing: 6) {
                            Text(L.connectionLocation)
                            InfoButton(text: L.connectionLocationInfo)
                        }
                    }
                    if model.trip.enabled || model.recordLocation, model.trip.access == .denied {
                        VStack(alignment: .leading, spacing: 6) {
                            Text(L.tripLocationDenied).font(.footnote).foregroundStyle(.orange)
                            Button(L.connectionAltitudeOpenSettings) {
                                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                            }
                            .font(.footnote)
                        }
                    }
                    switch model.phase {
                    case .idle, .failed:
                        if case .failed(let why) = model.phase {
                            Text(why).font(.subheadline).foregroundStyle(.red)
                        }
                        Button(L.connectionConnect, systemImage: "dot.radiowaves.left.and.right") { model.start(demo: false) }
                        Button(L.connectionDemo, systemImage: "play.circle") { model.start(demo: true) }
                    case .connecting(let step):
                        HStack {
                            ProgressView()
                            Text(step).padding(.leading, 6)
                        }
                        Button(L.commonCancel, role: .destructive) { model.stop() }
                    case .live:
                        Label(model.isDemo ? L.connectionDemoRunning : L.connectionConnected, systemImage: "checkmark.circle.fill")
                            .foregroundStyle(Theme.accent)
                        Button(L.connectionDisconnect, role: .destructive) { model.stop() }
                    }
                } header: {
                    Text(L.connectionTitle)
                } footer: {
                    Text(L.connectionReadOnly)
                }
                .listRowBackground(Theme.card)

                if model.adapterKind == "ble" {
                Section {
                    if let problem = model.bleProblem {
                        Text(problem).font(.subheadline).foregroundStyle(.red)
                    }
                    if model.bleDevices.isEmpty, !model.bleID.isEmpty {
                        Label(model.bleName.isEmpty ? L.bleChosen : model.bleName, systemImage: "checkmark.circle.fill")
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
                                    Text(L.bleSignal(device.rssi)).font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                        .disabled(model.phase != .idle && !isFailed)
                    }
                    if model.bleScanning {
                        HStack {
                            ProgressView()
                            Text(L.bleSearching).padding(.leading, 6).foregroundStyle(.secondary)
                        }
                    } else {
                        Button(L.bleSearch, systemImage: "magnifyingglass") { model.scanBLE() }
                            .disabled(model.phase != .idle && !isFailed)
                    }
                } header: {
                    Text(L.bleTitle)
                } footer: {
                    Text(L.bleHint)
                }
                .listRowBackground(Theme.card)
                }

                if model.adapterKind == "mfi" {
                Section {
                    if model.accessories.isEmpty {
                        Text(L.mfiNone).foregroundStyle(.secondary)
                    }
                    ForEach(model.accessories) { accessory in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(accessory.name)
                            Text(accessory.detail).font(.caption).foregroundStyle(.secondary)
                            Text(accessory.protocols.joined(separator: ", ")).font(.caption.monospaced()).foregroundStyle(.secondary)
                        }
                    }
                    Button(L.commonRefresh, systemImage: "arrow.clockwise") { model.refreshAccessories() }
                } header: {
                    Text(L.mfiTitle)
                } footer: {
                    HintFooter(hint: L.adapterMfiHint,
                               info: L.mfiInfo(ExternalAccessoryTransport.declaredProtocols.joined(separator: " / ")))
                }
                .listRowBackground(Theme.card)
                }

                Section {
                    NavigationLink { ReportView() } label: {
                        Label(L.connectionReport, systemImage: "car.badge.gearshape")
                    }
                    NavigationLink { DiagnosticsView() } label: {
                        Label(L.connectionDiagnostics, systemImage: "stethoscope")
                    }
                    NavigationLink { BackupView() } label: {
                        Label(L.backupTitle, systemImage: "externaldrive")
                    }
                    // Looks like the rows around it: white text, green icon.
                    Button { model.showTour = true } label: {
                        Label { Text(L.tourOpen) } icon: { Image(systemName: "hand.point.up.left").foregroundStyle(Theme.accent) }
                    }
                    .tint(.primary)
                    NavigationLink { AboutView() } label: {
                        Label(L.connectionAbout, systemImage: "info.circle")
                    }
                }
                .listRowBackground(Theme.card)
            }
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .readableWidth()
            .navigationTitle(L.connectionTitle)
        }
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
                    Text(L.diagHitsSoFar(model.scanResults.count)).font(.caption).foregroundStyle(.secondary)
                    Button(L.commonCancel, role: .destructive) { model.cancelScan() }
                } else {
                    Button(L.diagFullScan, systemImage: "magnifyingglass") {
                        Task { await model.fullScan() }
                    }
                    .disabled(!model.isConnected || model.scanRunning)
                    Button(extendedScanLabel, systemImage: "scope") {
                        Task { await model.extendedScan() }
                    }
                    .disabled(!model.isConnected || model.scanRunning || model.extendedScanNext > 0xFFFF)
                    if model.extendedScanNext > 0 {
                        Button(L.diagExtendedRestart, role: .destructive) { model.extendedScanNext = 0 }
                    }
                }
            } header: {
                Text(L.diagExplore)
            } footer: {
                HintFooter(hint: L.diagExploreHint, info: L.diagExploreInfo)
            }
            .listRowBackground(Theme.card)

            Section {
                Toggle(L.diagPause, isOn: $model.pollingPaused)
                    .disabled(model.fullScanRunning)
            } footer: {
                Text(model.isConnected || model.pollingPaused ? L.diagPauseHint : L.diagConnectFirst)
            }
            .listRowBackground(Theme.card)

            Section(L.diagTerminal) {
                HStack {
                    TextField(L.diagTerminalPlaceholder, text: $command)
                        .font(.body.monospaced())
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .onSubmit(run)
                    Button(L.diagSend, action: run).disabled(command.isEmpty || !model.pollingPaused)
                }
                if !output.isEmpty {
                    Text(output).font(.footnote.monospaced()).textSelection(.enabled)
                }
            }
            .listRowBackground(Theme.card)

            Section {
                LabeledContent(L.diagProtocol) { field($protocolNumber) }
                LabeledContent(L.diagTx) { field($tx) }
                LabeledContent(L.diagRx) { field($rx) }
                LabeledContent(L.diagFrom) { field($from) }
                LabeledContent(L.diagTo) { field($to) }
                HStack {
                    ForEach(["D400", "D800", "F100"], id: \.self) { start in
                        Button {
                            from = start
                            to = String(start.prefix(2)) + "FF"
                        } label: { Text(verbatim: start) }
                        .buttonStyle(.bordered)
                    }
                    Button(L.diagAllD) {
                        from = "D000"
                        to = "DFFF"
                    }
                    .buttonStyle(.bordered)
                }
                if model.fullScanRunning {
                    Text(L.diagFullScanRunning).foregroundStyle(.secondary)
                } else if model.scanRunning {
                    ProgressView(value: model.scanProgress)
                    Button(L.diagCancelScan, role: .destructive) { model.cancelScan() }
                } else {
                    Button(L.diagScanIds) {
                        guard let a = UInt16(from, radix: 16), let b = UInt16(to, radix: 16) else { return }
                        Task { await model.scanIdentifiers(protocolNumber: protocolNumber, tx: tx, rx: rx, from: a, to: b) }
                    }
                    .disabled(!model.pollingPaused)
                    Button(L.diagScanUnits) {
                        Task { await model.scanControlUnits(protocolNumber: protocolNumber) }
                    }
                    .disabled(!model.pollingPaused)
                }
            } header: {
                Text(L.diagScanner)
            } footer: {
                Text(L.diagScannerHint)
            }
            .listRowBackground(Theme.card)

            if !model.scanResults.isEmpty {
                Section(L.diagHits(model.scanResults.count)) {
                    ForEach(Array(model.scanResults.enumerated()), id: \.offset) { _, line in
                        Text(line).font(.caption.monospaced()).textSelection(.enabled)
                    }
                }
                .listRowBackground(Theme.card)
            }

            Section {
                if let url = model.logURL {
                    Button(L.diagShareLog, systemImage: "square.and.arrow.up") { share = url }
                }
                ForEach(Array(model.logTail.suffix(40).enumerated()), id: \.offset) { _, line in
                    Text(line).font(.caption2.monospaced()).lineLimit(3)
                }
            } header: {
                Text(L.diagLog)
            } footer: {
                Text(L.diagLogHintIos)
            }
            .listRowBackground(Theme.card)
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .readableWidth()
        .navigationTitle(L.diagTitle)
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
        case 0: L.diagExtended
        case 1...0xFFFF: L.diagExtendedContinue(String(format: "%04X", model.extendedScanNext))
        default: L.diagExtendedDone
        }
    }

    private func field(_ text: Binding<String>) -> some View {
        TextField(text: text) { EmptyView() }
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
