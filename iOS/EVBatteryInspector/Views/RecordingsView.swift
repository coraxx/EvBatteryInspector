import Charts
import SwiftUI
import UniformTypeIdentifiers

/// The "Aufnahmen" tab: the running session on top, saved recordings below. "Select" marks
/// several recordings to delete or share at once.
struct RecordingsView: View {
    @Environment(AppModel.self) private var model
    @State private var share: SharedFiles?
    @State private var askLocation: [RecordingMeta] = []
    @State private var selecting = false
    @State private var selection = Set<String>()
    @State private var confirmDelete = false
    @State private var importing = false
    @State private var importMessage: String?
    @State private var width: CGFloat = 0
    /// iPad: what the right-hand pane shows.
    @State private var pane = Pane.history

    private enum Pane: Hashable {
        case history
        case recording(String)
    }

    private var wide: Bool { width >= Layout.wide }

    var body: some View {
        Group {
            if wide {
                // iPad: the list on the left, the chosen recording (at first the running session) on the right.
                // Two panes of its own rather than a NavigationSplitView, which loses its list column
                // when the app's sidebar is shown.
                HStack(spacing: 0) {
                    NavigationStack { list }
                        .frame(width: min(380, width * 0.36))
                    Divider()
                    NavigationStack { detail }
                        .id(pane)
                }
            } else {
                NavigationStack { list }
            }
        }
        .readWidth($width)
    }

    @ViewBuilder
    private var detail: some View {
        if case .recording(let id) = pane, let meta = model.recordings.recordings.first(where: { $0.id == id }) {
            PlaybackView(meta: meta)
        } else {
            HistoryView()
        }
    }

    /// A row that opens `target`: on the phone it pushes, on the iPad it fills the right-hand pane.
    @ViewBuilder
    private func opener<Label: View, Destination: View>(_ target: Pane, @ViewBuilder label: () -> Label,
                                                          @ViewBuilder destination: @escaping () -> Destination) -> some View {
        if !wide {
            NavigationLink(destination: destination, label: label)
        } else if selecting {
            label()
        } else {
            Button { pane = target } label: {
                label().frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .listRowBackground(pane == target ? Theme.neutral : Theme.card)
        }
    }

    private var list: some View {
        // Bound only while selecting: on the iPad a bound selection takes the tap that should open a recording.
        List(selection: selecting ? $selection : nil) {
            if !selecting {
                Section(L.recCurrent) {
                    opener(.history) {
                        Label(model.history.isEmpty ? L.commonNoData : L.recSinceStart,
                              systemImage: "chart.xyaxis.line")
                    } destination: {
                        HistoryView()
                    }
                }
                .listRowBackground(Theme.card)
            }

            Section {
                if model.recordings.recordings.isEmpty {
                    Text(L.recEmpty)
                        .font(.subheadline).foregroundStyle(.secondary)
                }
                ForEach(model.recordings.recordings) { meta in
                    opener(.recording(meta.id)) {
                        RecordingRow(meta: meta)
                    } destination: {
                        PlaybackView(meta: meta)
                    }
                    .tag(meta.id)
                    .swipeActions(edge: .trailing) {
                        Button(L.commonDelete, systemImage: "trash", role: .destructive) { model.recordings.delete(meta) }
                            .tint(.red)
                    }
                    .swipeActions(edge: .leading) {
                        Button(L.commonShare, systemImage: "square.and.arrow.up") {
                            offerShare([meta])
                        }
                        .tint(Theme.low)
                    }
                }
            } header: {
                HStack {
                    Text(L.recSaved)
                    Spacer()
                    InfoButton(text: L.recSavedInfo).textCase(nil)
                }
            }
            .listRowBackground(Theme.card)
        }
        .environment(\.editMode, .constant(selecting ? .active : .inactive))
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .readableWidth()
        .navigationTitle(selecting ? L.recSelected(selection.count) : L.recTitle)
        .toolbar {
            // In the iPad's list pane the right end of the bar lies under the floating tab bar,
            // so there the buttons go to the left and "Select all" to the bottom bar.
            if !model.recordings.recordings.isEmpty {
                ToolbarItem(placement: wide ? .topBarLeading : .topBarTrailing) {
                    Button(selecting ? L.commonDone : L.commonSelect) {
                        selecting.toggle()
                        selection = []
                    }
                }
            }
            if !selecting {
                ToolbarItem(placement: wide ? .topBarLeading : .topBarTrailing) {
                    Button(L.recImport, systemImage: "square.and.arrow.down") { importing = true }
                }
            }
            if selecting {
                if !wide {
                    ToolbarItem(placement: .topBarLeading) {
                        Button(L.commonSelectAll) { selection = Set(model.recordings.recordings.map(\.id)) }
                    }
                }
                ToolbarItemGroup(placement: .bottomBar) {
                    if wide {
                        Button(L.commonSelectAll) { selection = Set(model.recordings.recordings.map(\.id)) }
                        Spacer()
                    }
                    Button(L.commonShare, systemImage: "square.and.arrow.up") {
                        offerShare(selected)
                    }
                    .disabled(selection.isEmpty)
                    Spacer()
                    Button(L.commonDelete, systemImage: "trash", role: .destructive) { confirmDelete = true }
                        .tint(.red)
                        .disabled(selection.isEmpty)
                }
            }
        }
        .toolbar(selecting ? .hidden : .automatic, for: .tabBar)
        .confirmationDialog(L.recDeleteMany(selection.count), isPresented: $confirmDelete, titleVisibility: .visible) {
            Button(L.commonDelete, role: .destructive) {
                for meta in selected { model.recordings.delete(meta) }
                selection = []
                selecting = false
            }
            Button(L.commonCancel, role: .cancel) {}
        }
        .sheet(item: $share) { ShareSheet(urls: $0.urls) }
        .askingAboutLocation($askLocation) { metas, location in send(metas, location: location) }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            guard case .success(let urls) = result, !urls.isEmpty else { return }
            let imported = Backup.importRecordings(urls, model: model)
            importMessage = L.recImported(imported, urls.count) + (imported < urls.count ? "\n\n" + L.recImportSkipped : "")
        }
        .alert(importMessage ?? "", isPresented: Binding(get: { importMessage != nil }, set: { if !$0 { importMessage = nil } })) {
            Button(L.commonOk) {}
        }
    }

    private var selected: [RecordingMeta] {
        model.recordings.recordings.filter { selection.contains($0.id) }
    }
}

func durationText(_ seconds: TimeInterval) -> String {
    let s = Int(seconds.rounded())
    if s >= 3600 { return "\(s / 3600) h \(s % 3600 / 60) min" }
    if s >= 60 { return "\(s / 60) min \(s % 60) s" }
    return "\(s) s"
}

extension RecordingsView {
    /// Shares at once, or first asks whether the positions go along when one of them has some.
    fileprivate func offerShare(_ metas: [RecordingMeta]) {
        if metas.contains(where: { $0.hasLocation == true }) { askLocation = metas } else { send(metas, location: false) }
    }

    fileprivate func send(_ metas: [RecordingMeta], location: Bool) {
        let urls = metas.compactMap { model.recordings.exportURL($0, location: location) }
        if !urls.isEmpty { share = SharedFiles(urls: urls) }
    }
}

extension View {
    /// "Share with position?" for recordings that hold positions; without them comes first.
    func askingAboutLocation(_ metas: Binding<[RecordingMeta]>, send: @escaping ([RecordingMeta], Bool) -> Void) -> some View {
        confirmationDialog(L.recShareLocationTitle,
                           isPresented: Binding(get: { !metas.wrappedValue.isEmpty }, set: { if !$0 { metas.wrappedValue = [] } }),
                           titleVisibility: .visible, presenting: metas.wrappedValue) { chosen in
            Button(L.recShareWithout) { send(chosen, false) }
            Button(L.recShareWith) { send(chosen, true) }
            Button(L.commonCancel, role: .cancel) {}
        } message: { _ in
            Text(L.recShareLocationInfo)
        }
    }
}

private struct RecordingRow: View {
    let meta: RecordingMeta

    private var summary: String {
        var parts: [String] = []
        if let a = meta.socStart, let b = meta.socEnd { parts.append("\(fmt(a, 0)) → \(fmt(b, 0)) %") }
        if let kWh = meta.chargedKWh, kWh > 0 { parts.append("⚡︎ " + fmt(kWh, 1, "kWh")) }
        if let km = meta.distanceKm, km >= 0.1 { parts.append(fmt(km, 1, "km")) }
        if let delta = meta.maxDeltaMV { parts.append("max. Δ \(fmt(delta, 0)) mV") }
        return parts.joined(separator: " · ")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(spacing: 8) {
                Text(meta.start.formatted(date: .abbreviated, time: .shortened)).font(.headline)
                if meta.isDemo {
                    Text(verbatim: "DEMO").font(.caption2.weight(.bold)).foregroundStyle(.black)
                        .padding(.horizontal, 6).padding(.vertical, 2)
                        .background(.yellow, in: Capsule())
                }
                Spacer()
                Text(durationText(meta.duration)).font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
            }
            Text(meta.profileName).font(.subheadline)
            Text(([meta.vin ?? L.recVinUnknown] + (meta.odometerKm.map { [fmt($0, 0, "km")] } ?? [])).joined(separator: " · "))
                .font(.caption.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
            Text(summary).font(.caption.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
        }
        .padding(.vertical, 4)
    }
}

/// Replays one recording: the same cards as the live view, driven by a slider.
struct PlaybackView: View {
    let meta: RecordingMeta
    @Environment(AppModel.self) private var model
    @Environment(\.horizontalSizeClass) private var sizeClass
    @State private var snapshots: [BatterySnapshot] = []
    @State private var loaded = false
    @State private var position = 0.0
    @State private var playing = false
    @State private var speed = 10.0
    @State private var share: URL?
    @State private var askLocation: [RecordingMeta] = []
    @State private var distances: [Double] = []     // km driven up to each sample
    @State private var kmFromSpeed = false
    @State private var energyKWh: Double?             // taken from the pack over the recording
    @State private var pins: HeatmapPins?
    @State private var trendShowsSOC = true
    @State private var charges: [ChargeSession] = []
    @State private var accel: [Double?] = []
    @State private var heights: (up: Double, down: Double)?
    @State private var driveValue = DriveValue.speed
    @State private var route = RecordedRoute()

    private enum DriveValue: Hashable { case speed, accel, altitude }

    private var index: Int { min(max(Int(position.rounded()), 0), max(snapshots.count - 1, 0)) }
    private var current: BatterySnapshot? { snapshots.isEmpty ? nil : snapshots[index] }

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                infoCard
                ForEach(Array(charges.enumerated()), id: \.offset) { i, charge in
                    ChargeCard(session: charge, onExport: { share = exportCSV(charge, number: i + 1) },
                               vin: meta.vin, profileID: meta.profileID, recordingID: meta.id)
                }
                if let s = current {
                    HeroCard(snapshot: s)
                    StatRow(snapshot: s)
                    trendCard
                    driveCard
                    if route.shown {
                        Card {
                            VStack(alignment: .leading, spacing: 8) {
                                Text(L.recRoute).font(.subheadline.weight(.semibold))
                                RouteSketch(points: route.points, km: route.km, drivenKm: route.kmAt(index))
                                    .frame(height: 180)
                            }
                        }
                    }
                    HeatmapCard(snapshot: s, pins: pins)
                } else if loaded {
                    Card { Text(L.recNoData).foregroundStyle(.secondary) }
                } else {
                    ProgressView().padding(.top, 40)
                }
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 24)
        }
        .background(Theme.background)
        .navigationTitle(meta.start.formatted(date: .abbreviated, time: .shortened))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(sizeClass == .compact ? .hidden : .automatic, for: .tabBar)
        .toolbar {
            Button(L.commonShare, systemImage: "square.and.arrow.up") {
                if meta.hasLocation == true { askLocation = [meta] } else { share = model.recordings.exportURL(meta) }
            }
        }
        .sheet(item: $share) { ShareSheet(url: $0) }
        .askingAboutLocation($askLocation) { metas, location in
            share = metas.first.flatMap { model.recordings.exportURL($0, location: location) }
        }
        .safeAreaInset(edge: .bottom) { if snapshots.count > 1 { transport } }
        .task {
            snapshots = model.recordings.load(meta)
            distances = drivenDistances(snapshots)
            kmFromSpeed = snapshots.contains { ($0.speedKmh ?? 0) > 0 }
            energyKWh = Self.energy(snapshots)
            pins = HeatmapPins(snapshots)
            charges = ChargeAnalysis.sessions(snapshots.map(ChargeInput.init), marks: meta.chargeMarks ?? [])
            accel = accelerations(snapshots)
            heights = climb(snapshots)
            route = RecordedRoute(snapshots)
            if !kmFromSpeed { driveValue = .altitude }
            loaded = true
        }
        .task(id: playing) {
            guard playing else { return }
            if index >= snapshots.count - 1 { position = 0 }
            while playing, !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 50_000_000)
                // Samples arrive about once per second, so "speed" is roughly samples per second.
                position = min(position + speed * 0.05, Double(snapshots.count - 1))
                if index >= snapshots.count - 1 { playing = false }
            }
        }
    }

    private var infoCard: some View {
        Card {
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(meta.profileName).font(.headline)
                    if meta.isDemo { Text(verbatim: "Demo").font(.caption).foregroundStyle(.yellow) }
                }
                Group {
                    Text(L.recVin(meta.vin ?? L.commonUnknown))
                    if let km = meta.odometerKm { Text(L.recOdometer(fmt(km, 0, "km"))) }
                    Text(L.recDuration(durationText(meta.duration), meta.samples))
                    if totalKm >= 0.1 {
                        Text(kmFromSpeed ? L.recDistance(fmt(totalKm, 1, "km")) : L.recDistanceOdo(fmt(totalKm, 0, "km")))
                    }
                    if let energyKWh, energyKWh > 0.05 {
                        Text(L.recEnergy(fmt(energyKWh, 2, "kWh")) + (consumption.map { " · \(fmt($0, 1, "kWh/100 km"))" } ?? ""))
                    }
                }
                .font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
            }
        }
    }

    private var totalKm: Double { distances.last ?? 0 }

    /// The charge as a CSV file for sharing.
    private func exportCSV(_ charge: ChargeSession, number: Int) -> URL? {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(meta.id)-charge-\(number).csv")
        return (try? ChargeAnalysis.csv(charge).write(to: url, atomically: true, encoding: .utf8)) == nil ? nil : url
    }
    /// The odometer of older recordings only moves when a drive ends, which would draw the whole
    /// drive as one vertical step; those stay on a time axis.
    private var useKm: Bool { kmFromSpeed && totalKm >= 0.5 }

    /// Energy the pack gave off per 100 km, heating and everything else included.
    private var consumption: Double? {
        guard totalKm >= 2, let e = energyKWh, e > 0 else { return nil }
        return e / totalKm * 100
    }

    /// Net energy out of the pack (charging and recuperation count negative), from voltage times
    /// current. The "energy left" value is no use here: on the ë-C3 the BMS raises its capacity
    /// estimate as the pack warms up, so it barely fell over a 14 km winter drive.
    static func energy(_ snapshots: [BatterySnapshot]) -> Double? {
        var kWh = 0.0, any = false
        for (a, b) in zip(snapshots, snapshots.dropFirst()) {
            let dt = b.timestamp.timeIntervalSince(a.timestamp)
            guard dt > 0, dt < 30, let pa = a.powerKW, let pb = b.powerKW else { continue }
            kWh += (pa + pb) / 2 * dt / 3600
            any = true
        }
        return any ? kWh : nil
    }

    /// SOC or cell spread over the recording, against kilometres when the car moved, with a
    /// marker at the current moment.
    private var trendCard: some View {
        let step = max(1, snapshots.count / 300)
        let start = snapshots.first?.timestamp ?? meta.start
        func x(_ i: Int) -> Double {
            useKm ? (i < distances.count ? distances[i] : 0) : snapshots[i].timestamp.timeIntervalSince(start) / 60
        }
        let points: [(Double, Double)] = stride(from: 0, to: snapshots.count, by: step).compactMap { i in
            let y = trendShowsSOC ? (snapshots[i].socDisplay ?? snapshots[i].soc) : snapshots[i].cellDeltaMV
            return y.map { (x(i), $0) }
        }
        return Card {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(trendShowsSOC ? (useKm ? L.recSocOverDistance : L.recSocOverTime) : (useKm ? L.recDeltaOverDistance : L.recDeltaOverTime))
                        .font(.subheadline.weight(.semibold))
                    Spacer()
                    Picker(L.recValue, selection: $trendShowsSOC) {
                        Text(verbatim: "SoC").tag(true)
                        Text(verbatim: "Δ mV").tag(false)
                    }
                    .pickerStyle(.segmented)
                    .frame(width: 120)
                }
                Chart {
                    // While standing the km value repeats, so it cannot be the identity.
                    ForEach(Array(points.enumerated()), id: \.offset) { _, point in
                        LineMark(x: .value(useKm ? "km" : "min", point.0), y: .value(trendShowsSOC ? "%" : "mV", point.1))
                            .foregroundStyle(trendShowsSOC ? Theme.accent : Theme.high)
                    }
                    if !snapshots.isEmpty {
                        RuleMark(x: .value(L.recNow, x(index))).foregroundStyle(.white.opacity(0.8))
                    }
                }
                .chartYScale(domain: .automatic(includesZero: false))
                .chartXAxisLabel(useKm ? "km" : "min")
                .frame(height: 110)
            }
        }
    }

    /// Speed, acceleration or altitude over the recording, on the same axis as the chart above,
    /// to see what the battery was doing at the time (a climb, hard acceleration, braking).
    @ViewBuilder
    private var driveCard: some View {
        let options: [DriveValue] = (kmFromSpeed ? [.speed, .accel] : []) + (heights != nil ? [.altitude] : [])
        if let first = options.first {
            let value = options.contains(driveValue) ? driveValue : first
            let step = max(1, snapshots.count / 300)
            let start = snapshots.first?.timestamp ?? meta.start
            let x: (Int) -> Double = { i in
                useKm ? (i < distances.count ? distances[i] : 0) : snapshots[i].timestamp.timeIntervalSince(start) / 60
            }
            let points: [(Double, Double)] = stride(from: 0, to: snapshots.count, by: step).compactMap { i in
                let y: Double? = switch value {
                case .speed: snapshots[i].speedKmh
                case .accel: i < accel.count ? accel[i] : nil
                case .altitude: snapshots[i].altitudeM
                }
                return y.map { (x(i), $0) }
            }
            let color = switch value {
            case .speed: Theme.low
            case .accel: Theme.high
            case .altitude: Theme.cool
            }
            Card {
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 6) {
                        Text(value == .speed ? L.detailsSpeed : value == .accel ? L.recAccel : L.recAltitude)
                            .font(.subheadline.weight(.semibold))
                        InfoButton(text: L.recDriveInfo)
                        Spacer()
                        if value == .altitude, let heights {
                            Text(verbatim: "↑ \(fmt(heights.up, 0, "m"))  ↓ \(fmt(heights.down, 0, "m"))")
                                .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                        }
                    }
                    if options.count > 1 {
                        Picker(L.recValue, selection: $driveValue) {
                            ForEach(options, id: \.self) { option in
                                switch option {
                                case .speed: Text(verbatim: "km/h").tag(option)
                                case .accel: Text(verbatim: "m/s²").tag(option)
                                case .altitude: Text(verbatim: "m").tag(option)
                                }
                            }
                        }
                        .pickerStyle(.segmented)
                    }
                    Chart {
                        ForEach(Array(points.enumerated()), id: \.offset) { _, point in
                            LineMark(x: .value(useKm ? "km" : "min", point.0), y: .value("y", point.1))
                                .foregroundStyle(color)
                        }
                        if value == .accel {
                            RuleMark(y: .value("0", 0)).foregroundStyle(.secondary.opacity(0.5))
                        }
                        if !snapshots.isEmpty {
                            RuleMark(x: .value(L.recNow, x(index))).foregroundStyle(.white.opacity(0.8))
                        }
                    }
                    .chartYScale(domain: .automatic(includesZero: value != .altitude))
                    .chartXAxisLabel(useKm ? "km" : "min")
                    .frame(height: 110)
                }
            }
        }
    }

    private var transport: some View {
        VStack(spacing: 6) {
            Slider(value: $position, in: 0...Double(snapshots.count - 1), step: 1) { editing in
                if editing { playing = false }
            }
            HStack {
                Button {
                    playing.toggle()
                } label: {
                    Image(systemName: playing ? "pause.fill" : "play.fill").font(.title3).frame(width: 44, height: 32)
                }
                .accessibilityLabel(playing ? L.recPause : L.recPlay)
                VStack(alignment: .leading, spacing: 0) {
                    Text(current?.timestamp.formatted(date: .omitted, time: .standard) ?? "")
                        .font(.subheadline.monospacedDigit())
                    if useKm, index < distances.count {
                        Text(fmt(distances[index], 1, "km")).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Text(verbatim: "\(index + 1) / \(snapshots.count)").font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                Picker(L.recPlaybackSpeed, selection: $speed) {
                    Text(verbatim: "1×").tag(1.0)
                    Text(verbatim: "10×").tag(10.0)
                    Text(verbatim: "60×").tag(60.0)
                    Text(verbatim: "300×").tag(300.0)
                }
                .pickerStyle(.menu)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.ultraThinMaterial)
    }
}

/// The positions of a recording, for the same route sketch as the arrival forecast (`RouteSketch`).
/// Android has the same in RecordingsScreen.kt.
struct RecordedRoute {
    private(set) var points: [RoutePoint] = []
    /// Kilometres along the recorded positions up to each of them.
    private(set) var km: [Double] = []
    /// For every sample, the last position at or before it; nil before the first.
    private(set) var latest: [Int?] = []

    /// Only worth drawing when the car moved more than a few metres.
    var shown: Bool { points.count >= 2 && (km.last ?? 0) >= 0.05 }

    init() {}

    init(_ snapshots: [BatterySnapshot]) {
        var last: Int?
        for s in snapshots {
            if let lat = s.latitude, let lon = s.longitude {
                let p = RoutePoint(lat: lat, lon: lon)
                if let q = points.last {
                    // Near enough flat between two readings a second or two apart.
                    let dx = (p.lon - q.lon) * cos(p.lat * .pi / 180) * 111.32, dy = (p.lat - q.lat) * 110.54
                    km.append(km[km.count - 1] + (dx * dx + dy * dy).squareRoot())
                } else {
                    km.append(0)
                }
                points.append(p)
                last = points.count - 1
            }
            latest.append(last)
        }
    }

    /// Kilometres along the route at sample [index].
    func kmAt(_ index: Int) -> Double {
        guard index < latest.count, let i = latest[index] else { return -1 }
        return km[i]
    }
}
