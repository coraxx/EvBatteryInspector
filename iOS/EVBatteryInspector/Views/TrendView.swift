import Charts
import SwiftUI

/// The "Verlauf" tab: how one car's battery develops over months and kilometres.
struct TrendView: View {
    @Environment(AppModel.self) private var model
    @AppStorage("trendVehicle") private var selectedVIN = ""
    @AppStorage("trendAxis") private var byTime = false
    @State private var share: URL?
    @State private var renaming = false
    @State private var newName = ""
    @State private var confirmDelete = false
    @State private var width: CGFloat = 0

    private var vehicle: Vehicle? {
        let cars = model.garage.vehicles
        // Without a choice of your own, the car that is connected right now comes first.
        return cars.first { $0.id == selectedVIN } ?? cars.first { $0.id == model.snapshot?.vin } ?? cars.first
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    if let vehicle {
                        content(vehicle, points: model.garage.points(vehicle.id))
                    } else {
                        Card {
                            VStack(spacing: 10) {
                                Image(systemName: "chart.line.uptrend.xyaxis")
                                    .font(.system(size: 40, weight: .light)).foregroundStyle(Theme.accent)
                                Text(L.trendNoVehicle).font(.headline)
                                Text(L.trendNoVehicleHint)
                                    .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                            }
                            .frame(maxWidth: .infinity).padding(.vertical, 12)
                        }
                        .frame(maxWidth: 560)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 24)
            }
            .readWidth($width)
            .background(Theme.background)
            .navigationTitle(L.trendTitle)
            .toolbar {
                if let vehicle {
                    Menu(L.trendVehicle, systemImage: "ellipsis.circle") {
                        if model.garage.vehicles.count > 1 {
                            Picker(L.trendVehicle, selection: Binding(get: { vehicle.id }, set: { selectedVIN = $0 })) {
                                ForEach(model.garage.vehicles) { Text($0.name).tag($0.id) }
                            }
                        }
                        Button(L.trendRenameShort, systemImage: "pencil") {
                            newName = vehicle.name
                            renaming = true
                        }
                        Button(L.trendShareCsv, systemImage: "square.and.arrow.up") { share = model.garage.exportCSV(vehicle) }
                        Button(L.trendDeleteVehicle, systemImage: "trash", role: .destructive) { confirmDelete = true }
                    }
                }
            }
            .sheet(item: $share) { ShareSheet(url: $0) }
            .alert(L.trendRename, isPresented: $renaming) {
                TextField(L.commonName, text: $newName)
                Button(L.commonSave) { if let vehicle { model.garage.rename(vehicle.id, to: newName) } }
                Button(L.commonCancel, role: .cancel) {}
            }
            .confirmationDialog(L.trendDeleteConfirm,
                                isPresented: $confirmDelete, titleVisibility: .visible) {
                Button(L.commonDelete, role: .destructive) { if let vehicle { model.garage.delete(vehicle) } }
            }
        }
    }

    @ViewBuilder
    private func content(_ vehicle: Vehicle, points: [LogPoint]) -> some View {
        let hasKm = points.contains { $0.odometerKm != nil }
        let overTime = byTime || !hasKm
        Card {
            HStack(spacing: 12) {
                Image(systemName: "car.side").font(.title2).foregroundStyle(Theme.accent)
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 8) {
                        Text(vehicle.name).font(.headline)
                        if vehicle.isDemo {
                            Text(verbatim: "DEMO").font(.caption2.weight(.bold)).foregroundStyle(.black)
                                .padding(.horizontal, 6).padding(.vertical, 2)
                                .background(.yellow, in: Capsule())
                        }
                    }
                    Text(L.trendReadings(vehicle.id, points.count))
                        .font(.caption.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
                }
                Spacer(minLength: 0)
                InfoButton(text: L.trendInfo)
            }
        }
        BatteryCheckCard(rows: BatteryCheck.rows(points, chemistry: ProfileInfo.chemistry(vehicle.profileID)),
                         limitMV: CellAnomalies.limitMV(chemistry: ProfileInfo.chemistry(vehicle.profileID)))
        tiles(points)
        CellAnomalyCard(points: points, chemistry: ProfileInfo.chemistry(vehicle.profileID))
        if hasKm {
            Picker(L.trendAxis, selection: $byTime) {
                Text(L.trendByKm).tag(false)
                Text(L.trendByTime).tag(true)
            }
            .pickerStyle(.segmented)
        }
        // One column on the phone, two on a wide window (iPad).
        let column = GridItem(.flexible(), spacing: 14, alignment: .top)
        LazyVGrid(columns: width >= Layout.wide ? [column, column] : [column], spacing: 14) {
            TrendChart(title: L.valueCapacity, unit: "kWh", digits: 1, color: Theme.accent, points: points, overTime: overTime) { $0.capacityKWh }
            TrendChart(title: "SOH", unit: "%", digits: 0, color: Theme.low, points: points, overTime: overTime, stepped: true) { $0.soh }
            ConsumptionChart(points: points)
            TrendChart(title: L.valueCellDelta, unit: "mV", digits: 0, color: Theme.high, points: points, overTime: overTime) { $0.cellDeltaMV }
            TrendChart(title: L.valueFullCycles, unit: "", digits: 0, color: Theme.cool, points: points, overTime: overTime, stepped: true) { $0.cycles }
        }
        NavigationLink {
            PointListView(vehicle: vehicle)
        } label: {
            Card {
                HStack {
                    Label(L.trendAllPoints, systemImage: "list.bullet")
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                }
            }
        }
        .buttonStyle(.plain)
    }

    private func tiles(_ points: [LogPoint]) -> some View {
        func change(_ value: (LogPoint) -> Double?, _ digits: Int) -> String {
            let values = points.compactMap(value)
            guard values.count > 1, let a = values.first, let b = values.last else { return L.trendFirstValue }
            let d = b - a
            return L.trendSinceStart((d > 0 ? "+" : d < 0 ? "−" : "±") + fmt(abs(d), digits))
        }
        let drives = points.filter { $0.consumption != nil }
        let km = drives.compactMap(\.kmDriven).reduce(0, +)
        let energy = drives.compactMap(\.energyKWh).reduce(0, +)
        return HStack(spacing: 10) {
            Tile(label: "SOH", value: fmt(points.compactMap(\.soh).last, 0, "%"), note: change(\.soh, 0))
            Tile(label: L.valueCapacity, value: fmt(points.compactMap(\.capacityKWh).last, 1, "kWh"), note: change(\.capacityKWh, 1))
            Tile(label: L.valueConsumption, value: km > 0 ? fmt(energy / km * 100, 1) : "–",
                 note: km > 0 ? "kWh/100 km" : L.trendNoTrip)
        }
        .fixedSize(horizontal: false, vertical: true)
    }
}

private struct Tile: View {
    let label: String
    let value: String
    let note: String

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            Text(value).font(.title3.weight(.semibold)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.6)
            Text(note).font(.caption2).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.6)
        }
        .padding(12)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .background(Theme.card, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }
}

/// "Is my battery fine?" at a glance: one row per check, with a mark for fine, worth watching or
/// not enough data yet. An estimate from the stored sessions, never a diagnosis.
private struct BatteryCheckCard: View {
    let rows: [BatteryCheck.Row]
    let limitMV: Double

    var body: some View {
        if !rows.isEmpty {
            Card {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L.checkTitle).font(.subheadline.weight(.semibold))
                            Text(L.checkSubtitle).font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                        InfoButton(text: L.checkInfo(BatteryCheck.window, fmt(BatteryCheck.sohScatter, 0),
                                                     fmt(BatteryCheck.capacityScatter, 0), fmt(BatteryCheck.warrantyRate, 2),
                                                     fmt(limitMV, 0), fmt(BatteryCheck.auxLow, 1),
                                                     BatteryCheck.minReadings, fmt(BatteryCheck.minDays, 0)))
                    }
                    ForEach(rows, id: \.self) { row in
                        let (title, text, value) = Self.texts(row)
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            Image(systemName: Self.icon(row.state)).foregroundStyle(Self.tone(row.state))
                                .frame(width: 20)
                            VStack(alignment: .leading, spacing: 1) {
                                Text(title).font(.subheadline)
                                Text(text).font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer(minLength: 0)
                            if let value {
                                Text(verbatim: value).font(.subheadline.weight(.semibold)).monospacedDigit()
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
        }
    }

    static func icon(_ state: BatteryCheck.State) -> String {
        switch state {
        case .ok: "checkmark.circle.fill"
        case .watch: "exclamationmark.circle.fill"
        case .strong: "exclamationmark.triangle.fill"
        case .wait: "hourglass"
        }
    }

    static func tone(_ state: BatteryCheck.State) -> Color {
        switch state {
        case .ok: Theme.accent
        case .watch: Theme.watch
        case .strong: Theme.hot
        case .wait: .secondary
        }
    }

    /// Title, state text and value (if any) of one row.
    static func texts(_ row: BatteryCheck.Row) -> (String, String, String?) {
        func few(_ readings: Int, _ needed: Int) -> String { L.heatmapAnomalyFewDetail(readings, needed) }
        switch row {
        case let .cells(state, cells, readings):
            let list = cells.prefix(3).map(String.init).joined(separator: ", ") + (cells.count > 3 ? ", …" : "")
            let text: String = switch state {
            case .ok: L.checkCellsOk
            case .watch: L.checkCellsWatch(list)
            case .strong: L.checkCellsStrong(list)
            case .wait: few(readings, CellAnomalies.minReadings)
            }
            return (L.checkCells, text, nil)
        case let .capacity(state, soh, falling, readings, days):
            let text: String = switch state {
            case .wait: readings < BatteryCheck.minReadings ? few(readings, BatteryCheck.minReadings)
                : L.checkWaitDays(days, fmt(BatteryCheck.minDays, 0))
            case .ok: falling ? L.checkCapacityUsual : L.checkCapacityStable
            case .watch, .strong: L.checkCapacityFast
            }
            return (soh ? L.checkCapacity : L.valueCapacity, text, nil)
        case let .delta(state, latestMV, readings):
            let text: String = switch state {
            case .wait: few(readings, BatteryCheck.minReadings)
            case .ok: L.checkDeltaOk
            case .watch, .strong: L.checkDeltaRising
            }
            return (L.valueCellDelta, text, fmt(latestMV, 0, "mV"))
        case let .aux(state, volts):
            return (L.checkAux, state == .ok ? L.checkAuxOk : L.checkAuxLow, fmt(volts, 1, "V"))
        }
    }
}

/// Cells that stood out in several sessions of this car, and one cell's distance from the median
/// session by session: was it always a little off, or is it getting worse? When none stands out, a
/// short line says so, or that there are not enough readings yet. Hidden for cars without cell values.
private struct CellAnomalyCard: View {
    let points: [LogPoint]
    let chemistry: String?
    @State private var selected: Int?

    var body: some View {
        let cells = CellAnomalies.cellCount(points)
        let limit = CellAnomalies.limitMV(chemistry: chemistry)
        let anomalies = CellAnomalies.find(points, cells: cells, limitMV: limit)
        if let first = anomalies.first {
            let cell = anomalies.contains { $0.cell == selected } ? selected ?? first.cell : first.cell
            let history = CellAnomalies.history(points, cell: cell, cells: cells)
            let values = history.map(\.offsetMV)
            let low = min(values.min() ?? 0, -limit) - 3
            let high = max(values.max() ?? 0, limit) + 3
            Card {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 6) {
                        Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(anomalies.tone)
                        Text(L.heatmapAnomalyTitle).font(.subheadline.weight(.semibold))
                        InfoButton(text: L.heatmapAnomalyInfo(fmt(limit, 0)))
                    }
                    ForEach(anomalies.prefix(5), id: \.cell) { a in
                        Button {
                            selected = a.cell
                        } label: {
                            HStack {
                                Image(systemName: a.cell == cell ? "largecircle.fill.circle" : "circle")
                                    .font(.caption).foregroundStyle(a.cell == cell ? Theme.accent : .secondary)
                                Text(L.heatmapCell(a.cell + 1)).font(.subheadline)
                                Spacer()
                                Text(verbatim: (a.offsetMV > 0 ? "+" : "−") + fmt(abs(a.offsetMV), 0, "mV"))
                                    .font(.subheadline.weight(.semibold)).monospacedDigit()
                                    .foregroundStyle(a.offsetMV < 0 ? Theme.low : Theme.high)
                                Text(L.heatmapAnomalyCount(a.count, a.readings)).font(.caption).foregroundStyle(.secondary)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                    Text(anomalies.contains(where: \.strong) ? L.heatmapAnomalyStrong : L.heatmapAnomalyWatch)
                        .font(.caption).foregroundStyle(.secondary)
                    Text(verbatim: "\(L.heatmapCell(cell + 1)) · \(L.trendCellOffset)")
                        .font(.caption).foregroundStyle(.secondary).padding(.top, 4)
                    Chart {
                        RuleMark(y: .value("mV", limit)).foregroundStyle(Theme.watch.opacity(0.6))
                            .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3]))
                        RuleMark(y: .value("mV", -limit)).foregroundStyle(Theme.watch.opacity(0.6))
                            .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3]))
                        RuleMark(y: .value("mV", 0)).foregroundStyle(.white.opacity(0.25))
                        ForEach(history, id: \.point.id) { h in
                            LineMark(x: .value(L.commonDate, h.point.date), y: .value("mV", h.offsetMV))
                                .interpolationMethod(.monotone)
                                .lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                                .foregroundStyle(Theme.accent)
                            PointMark(x: .value(L.commonDate, h.point.date), y: .value("mV", h.offsetMV))
                                .symbolSize(28)
                                .foregroundStyle(abs(h.offsetMV) >= limit * 2 ? Theme.hot : abs(h.offsetMV) >= limit ? Theme.watch : Theme.accent)
                        }
                    }
                    .chartYScale(domain: low...high)
                    .chartYAxis {
                        AxisMarks(position: .leading, values: .automatic(desiredCount: 4)) {
                            AxisGridLine().foregroundStyle(.white.opacity(0.08))
                            AxisValueLabel()
                        }
                    }
                    .frame(height: 150)
                }
            }
        } else if cells > 0 {
            let readings = CellAnomalies.readingCount(points, cells: cells)
            let enough = readings >= CellAnomalies.minReadings
            Card {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Image(systemName: enough ? "checkmark.circle.fill" : "hourglass")
                        .foregroundStyle(enough ? Theme.accent : .secondary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(enough ? L.heatmapAnomalyOk : L.heatmapAnomalyFew).font(.subheadline.weight(.semibold))
                        Text(enough ? L.heatmapAnomalyOkDetail(readings)
                             : L.heatmapAnomalyFewDetail(readings, CellAnomalies.minReadings))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    InfoButton(text: L.heatmapAnomalyInfo(fmt(limit, 0)))
                }
            }
        }
    }
}

/// One value over the odometer or over time. Touching the chart shows the nearest point.
private struct TrendChart: View {
    let title: String
    let unit: String
    let digits: Int
    let color: Color
    let points: [LogPoint]
    let overTime: Bool
    var stepped = false
    let value: (LogPoint) -> Double?

    @State private var pickedKm: Double?
    @State private var pickedDate: Date?

    private struct Entry: Identifiable {
        let id: String
        let date: Date
        let km: Double
        let y: Double
    }

    private var entries: [Entry] {
        let all: [Entry] = points.compactMap { p in
            guard let y = value(p) else { return nil }
            if !overTime, p.odometerKm == nil { return nil }
            return Entry(id: p.id, date: p.date, km: p.odometerKm ?? 0, y: y)
        }
        return overTime ? all : all.sorted { $0.km < $1.km }
    }

    private func picked(_ entries: [Entry]) -> Entry? {
        if overTime {
            guard let pickedDate else { return nil }
            return entries.min { abs($0.date.timeIntervalSince(pickedDate)) < abs($1.date.timeIntervalSince(pickedDate)) }
        }
        guard let pickedKm else { return nil }
        return entries.min { abs($0.km - pickedKm) < abs($1.km - pickedKm) }
    }

    var body: some View {
        let entries = entries
        let hit = picked(entries)
        Card {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .firstTextBaseline) {
                    Text(unit.isEmpty ? title : "\(title) (\(unit))").font(.subheadline.weight(.semibold))
                    Spacer()
                    if let hit {
                        Text(verbatim: "\(fmt(hit.y, digits, unit)) · \(overTime ? hit.date.formatted(date: .abbreviated, time: .omitted) : fmt(hit.km, 0, "km"))")
                            .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    } else if let last = entries.last {
                        Text(fmt(last.y, digits, unit)).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    }
                }
                if entries.count < 2 {
                    Text(entries.isEmpty ? L.trendNotReported : L.trendNeedTwo)
                        .font(.caption).foregroundStyle(.secondary).padding(.vertical, 6)
                } else if overTime {
                    Chart {
                        ForEach(entries) { e in marks(x: .value(L.commonDate, e.date), y: e.y) }
                        if let hit { RuleMark(x: .value(L.commonDate, hit.date)).foregroundStyle(.white.opacity(0.5)) }
                    }
                    .chartXSelection(value: $pickedDate)
                    .modifier(TrendStyle())
                } else {
                    Chart {
                        ForEach(entries) { e in marks(x: .value("km", e.km), y: e.y) }
                        if let hit { RuleMark(x: .value("km", hit.km)).foregroundStyle(.white.opacity(0.5)) }
                    }
                    .chartXSelection(value: $pickedKm)
                    .chartXAxis {
                        AxisMarks(values: .automatic(desiredCount: 4)) { v in
                            AxisGridLine().foregroundStyle(.clear)
                            AxisValueLabel { if let km = v.as(Double.self) { Text(L.trendThousandKm(fmt(km / 1000, km < 5000 ? 1 : 0))) } }
                        }
                    }
                    .modifier(TrendStyle())
                }
            }
        }
    }

    @ChartContentBuilder
    private func marks<X: Plottable>(x: PlottableValue<X>, y: Double) -> some ChartContent {
        LineMark(x: x, y: .value(title, y))
            .interpolationMethod(stepped ? .stepEnd : .monotone)
            .lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
            .foregroundStyle(color)
        PointMark(x: x, y: .value(title, y))
            .symbolSize(stepped ? 12 : 28)
            .foregroundStyle(color)
    }
}

private struct TrendStyle: ViewModifier {
    func body(content: Content) -> some View {
        content
            .chartYScale(domain: .automatic(includesZero: false))
            .chartYAxis {
                AxisMarks(position: .leading, values: .automatic(desiredCount: 4)) {
                    AxisGridLine().foregroundStyle(.white.opacity(0.08))
                    AxisValueLabel()
                }
            }
            .frame(height: 150)
    }
}

/// Every trip as a dot: colder battery, higher consumption.
private struct ConsumptionChart: View {
    let points: [LogPoint]

    var body: some View {
        let trips = points.compactMap { p in
            p.consumption.flatMap { c in p.tempC.map { (id: p.id, temp: $0, value: c) } }
        }
        Card {
            VStack(alignment: .leading, spacing: 8) {
                Text(L.trendByTemp).font(.subheadline.weight(.semibold))
                if trips.count < 2 {
                    Text(L.trendByTempEmpty)
                        .font(.caption).foregroundStyle(.secondary).padding(.vertical, 6)
                } else {
                    Chart(trips, id: \.id) { trip in
                        PointMark(x: .value("°C", trip.temp), y: .value("kWh/100 km", trip.value))
                            .symbolSize(40)
                            .foregroundStyle(Theme.low)
                    }
                    .chartXScale(domain: .automatic(includesZero: false))
                    .chartXAxis {
                        AxisMarks(values: .automatic(desiredCount: 5)) { v in
                            AxisGridLine().foregroundStyle(.clear)
                            AxisValueLabel { if let t = v.as(Double.self) { Text(fmt(t, 0, "°C")) } }
                        }
                    }
                    .modifier(TrendStyle())
                    Text(L.trendByTempNote).font(.caption2).foregroundStyle(.secondary)
                }
            }
        }
    }
}

/// Every stored point, newest first, with a way into its recording.
private struct PointListView: View {
    let vehicle: Vehicle
    @Environment(AppModel.self) private var model

    var body: some View {
        let points = model.garage.points(vehicle.id).reversed()
        List {
            ForEach(Array(points)) { point in
                let meta = model.recordings.recordings.first { $0.id == point.id }
                Group {
                    if let meta {
                        NavigationLink { PlaybackView(meta: meta) } label: { PointRow(point: point) }
                    } else {
                        PointRow(point: point)
                    }
                }
                .swipeActions(edge: .trailing) {
                    Button(L.commonDelete, systemImage: "trash", role: .destructive) { model.garage.remove(point, vin: vehicle.id) }
                }
            }
            .listRowBackground(Theme.card)
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .readableWidth()
        .navigationTitle(L.trendPoints)
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct PointRow: View {
    let point: LogPoint

    private var session: String {
        let soc = point.socStart.flatMap { a in point.socEnd.map { "\(fmt(a, 0)) → \(fmt($0, 0)) %" } }
        switch point.kind {
        case .drive:
            return ([L.trendDrive] + [point.kmDriven.map { fmt($0, 0, "km") }, point.energyKWh.map { fmt($0, 1, "kWh") },
                                 point.consumption.map { fmt($0, 1, "kWh/100 km") }].compactMap { $0 }).joined(separator: " · ")
        case .charge:
            return ([L.trendCharge] + [point.energyKWh.map { "+" + fmt(-$0, 1, "kWh") }, point.maxChargeKW.map { L.trendMax(fmt($0, 1, "kW")) },
                                 soc].compactMap { $0 }).joined(separator: " · ")
        case .parked:
            return ([L.trendParked] + [soc].compactMap { $0 }).joined(separator: " · ")
        }
    }

    private var state: String {
        [point.odometerKm.map { fmt($0, 0, "km") }, point.soh.map { "SOH " + fmt($0, 0, "%") },
         point.capacityKWh.map { fmt($0, 1, "kWh") }, point.tempC.map { fmt($0, 0, "°C") }]
            .compactMap { $0 }.joined(separator: " · ")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(point.date.formatted(date: .abbreviated, time: .shortened)).font(.headline)
            Text(session).font(.subheadline)
            Text(state).font(.caption.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
        }
        .padding(.vertical, 4)
    }
}
