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
                                Text("Noch kein Fahrzeug").font(.headline)
                                Text("Bei jeder Verbindung merkt sich die App den Zustand der Batterie. Nach einigen Wochen entsteht hier der Verlauf.")
                                    .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                            }
                            .frame(maxWidth: .infinity).padding(.vertical, 12)
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 24)
            }
            .background(Theme.background)
            .navigationTitle("Verlauf")
            .toolbar {
                if let vehicle {
                    Menu("Fahrzeug", systemImage: "ellipsis.circle") {
                        if model.garage.vehicles.count > 1 {
                            Picker("Fahrzeug", selection: Binding(get: { vehicle.id }, set: { selectedVIN = $0 })) {
                                ForEach(model.garage.vehicles) { Text($0.name).tag($0.id) }
                            }
                        }
                        Button("Umbenennen", systemImage: "pencil") {
                            newName = vehicle.name
                            renaming = true
                        }
                        Button("Als CSV teilen", systemImage: "square.and.arrow.up") { share = model.garage.exportCSV(vehicle) }
                        Button("Fahrzeug löschen", systemImage: "trash", role: .destructive) { confirmDelete = true }
                    }
                }
            }
            .sheet(item: $share) { ShareSheet(url: $0) }
            .alert("Fahrzeug umbenennen", isPresented: $renaming) {
                TextField("Name", text: $newName)
                Button("Sichern") { if let vehicle { model.garage.rename(vehicle.id, to: newName) } }
                Button("Abbrechen", role: .cancel) {}
            }
            .confirmationDialog("Verlauf dieses Fahrzeugs löschen? Die Aufnahmen bleiben erhalten.",
                                isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("Löschen", role: .destructive) { if let vehicle { model.garage.delete(vehicle) } }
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
                            Text("DEMO").font(.caption2.weight(.bold)).foregroundStyle(.black)
                                .padding(.horizontal, 6).padding(.vertical, 2)
                                .background(.yellow, in: Capsule())
                        }
                    }
                    Text("\(vehicle.id) · \(points.count) Messpunkte")
                        .font(.caption.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
                }
            }
        }
        tiles(points)
        if hasKm {
            Picker("Achse", selection: $byTime) {
                Text("Über Kilometer").tag(false)
                Text("Über Zeit").tag(true)
            }
            .pickerStyle(.segmented)
        }
        TrendChart(title: "Kapazität", unit: "kWh", digits: 1, color: Theme.accent, points: points, overTime: overTime) { $0.capacityKWh }
        TrendChart(title: "SOH", unit: "%", digits: 0, color: Theme.low, points: points, overTime: overTime, stepped: true) { $0.soh }
        ConsumptionChart(points: points)
        TrendChart(title: "Zell-Delta", unit: "mV", digits: 0, color: Theme.high, points: points, overTime: overTime) { $0.cellDeltaMV }
        TrendChart(title: "Vollzyklen", unit: "", digits: 0, color: Theme.cool, points: points, overTime: overTime, stepped: true) { $0.cycles }
        NavigationLink {
            PointListView(vehicle: vehicle)
        } label: {
            Card {
                HStack {
                    Label("Alle Messpunkte", systemImage: "list.bullet")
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
            guard values.count > 1, let a = values.first, let b = values.last else { return "erster Wert" }
            let d = b - a
            return (d > 0 ? "+" : d < 0 ? "−" : "±") + fmt(abs(d), digits) + " seit Start"
        }
        let drives = points.filter { $0.consumption != nil }
        let km = drives.compactMap(\.kmDriven).reduce(0, +)
        let energy = drives.compactMap(\.energyKWh).reduce(0, +)
        return HStack(spacing: 10) {
            Tile(label: "SOH", value: fmt(points.compactMap(\.soh).last, 0, "%"), note: change(\.soh, 0))
            Tile(label: "Kapazität", value: fmt(points.compactMap(\.capacityKWh).last, 1, "kWh"), note: change(\.capacityKWh, 1))
            Tile(label: "Verbrauch", value: km > 0 ? fmt(energy / km * 100, 1) : "–",
                 note: km > 0 ? "kWh/100 km" : "noch keine Fahrt")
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
                        Text("\(fmt(hit.y, digits, unit)) · \(overTime ? hit.date.formatted(date: .abbreviated, time: .omitted) : fmt(hit.km, 0, "km"))")
                            .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    } else if let last = entries.last {
                        Text(fmt(last.y, digits, unit)).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    }
                }
                if entries.count < 2 {
                    Text(entries.isEmpty ? "Dieses Fahrzeug liefert den Wert nicht." : "Ab dem zweiten Messpunkt entsteht hier eine Kurve.")
                        .font(.caption).foregroundStyle(.secondary).padding(.vertical, 6)
                } else if overTime {
                    Chart {
                        ForEach(entries) { e in marks(x: .value("Datum", e.date), y: e.y) }
                        if let hit { RuleMark(x: .value("Datum", hit.date)).foregroundStyle(.white.opacity(0.5)) }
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
                            AxisValueLabel { if let km = v.as(Double.self) { Text(fmt(km / 1000, km < 5000 ? 1 : 0) + " Tkm") } }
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
                Text("Verbrauch je Fahrt nach Akkutemperatur").font(.subheadline.weight(.semibold))
                if trips.count < 2 {
                    Text("Erscheint nach zwei aufgezeichneten Fahrten ab 5 km.")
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
                    Text("kWh/100 km, nur aufgezeichnete Fahrten").font(.caption2).foregroundStyle(.secondary)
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
                    Button("Löschen", systemImage: "trash", role: .destructive) { model.garage.remove(point, vin: vehicle.id) }
                }
            }
            .listRowBackground(Theme.card)
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationTitle("Messpunkte")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct PointRow: View {
    let point: LogPoint

    private var session: String {
        let soc = point.socStart.flatMap { a in point.socEnd.map { "\(fmt(a, 0)) → \(fmt($0, 0)) %" } }
        switch point.kind {
        case .drive:
            return (["Fahrt"] + [point.kmDriven.map { fmt($0, 0, "km") }, point.energyKWh.map { fmt($0, 1, "kWh") },
                                 point.consumption.map { fmt($0, 1, "kWh/100 km") }].compactMap { $0 }).joined(separator: " · ")
        case .charge:
            return (["Laden"] + [point.energyKWh.map { "+" + fmt(-$0, 1, "kWh") }, point.maxChargeKW.map { "max. " + fmt($0, 1, "kW") },
                                 soc].compactMap { $0 }).joined(separator: " · ")
        case .parked:
            return (["Stand"] + [soc].compactMap { $0 }).joined(separator: " · ")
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
