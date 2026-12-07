import Charts
import SwiftUI

struct DetailsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        NavigationStack {
            Group {
                if let s = model.snapshot {
                    List {
                        section("Fahrzeug", [
                            ("VIN", s.vin ?? "–"),
                            ("Kilometerstand", fmt(s.odometerKm, 0, "km")),
                        ] + (s.speedKmh.map { [("Geschwindigkeit", fmt($0, 0, "km/h"))] } ?? [])
                          + s.extras.filter { $0.group == "Fahrzeug" }.map { ($0.label, $0.value) })
                        section("Ladung", [
                            (s.socDisplayIsEstimate ? "SOC Anzeige (geschätzt)" : "SOC Anzeige", fmt(s.socDisplay, 1, "%")),
                            ("SOC BMS", fmt(s.soc, 1, "%")),
                            ("Restenergie", fmt(s.energyRemainingKWh, 1, "kWh")),
                            ("Kapazität aktuell", fmt(s.capacityKWh, 1, "kWh")),
                            (s.sohIsEstimate ? "SOH (geschätzt)" : "SOH", fmt(s.soh, 1, "%")),
                        ])
                        section("Pack", [
                            ("Spannung", fmt(s.packVoltage, 1, "V")),
                            ("Strom", s.current.map { fmt(abs($0), 1, "A") + ($0 < 0 ? " (Laden)" : "") } ?? "–"),
                            ("Leistung", fmt(s.powerKW.map(abs), 2, "kW")),
                            ("12-V-Batterie", fmt(s.aux12V, 2, "V")),
                        ])
                        section("Zellen", [
                            ("Anzahl", s.cellVoltages.isEmpty ? "–" : "\(s.cellVoltages.count)"),
                            ("Minimum", cellText(s, s.cellMin)),
                            ("Maximum", cellText(s, s.cellMax)),
                            ("Median", fmt(s.cellMedian, 3, "V")),
                            ("Mittelwert", fmt(s.cellAverage, 3, "V")),
                            ("Delta", fmt(s.cellDeltaMV, 0, "mV")),
                        ])
                        section("Temperatur", [
                            ("Fühler", s.temperatures.isEmpty ? "–" : "\(s.temperatures.count)"),
                            ("Minimum", fmt(s.tempMin, 1, "°C")),
                            ("Maximum", fmt(s.tempMax, 1, "°C")),
                        ])
                        ForEach(groups(s.extras), id: \.self) { group in
                            section(group, s.extras.filter { $0.group == group }.map { ($0.label, $0.value) })
                        }
                    }
                    .scrollContentBackground(.hidden)
                } else {
                    ContentUnavailableView("Noch keine Daten", systemImage: "list.bullet.rectangle",
                                           description: Text("Verbinde den Dongle oder starte den Demo-Modus."))
                }
            }
            .background(Theme.background)
            .navigationTitle("Details")
        }
    }

    private func groups(_ extras: [Metric]) -> [String] {
        var seen: [String] = []
        for m in extras where m.group != "Fahrzeug" && !seen.contains(m.group) { seen.append(m.group) }
        return seen
    }

    private func cellText(_ s: BatterySnapshot, _ value: Double?) -> String {
        guard let value, let index = s.cellVoltages.firstIndex(of: value) else { return "–" }
        return "\(fmt(value, 3, "V")) · Zelle \(index + 1)"
    }

    private func section(_ title: String, _ rows: [(String, String)]) -> some View {
        Section(title) {
            ForEach(rows.filter { $0.1 != "–" }, id: \.0) { row in
                LabeledContent(row.0) { Text(row.1).monospacedDigit().foregroundStyle(.primary) }
            }
            .listRowBackground(Theme.card)
        }
    }
}

struct HistoryView: View {
    @Environment(AppModel.self) private var model
    @State private var share: URL?

    var body: some View {
        VStack(spacing: 0) {
            Group {
                if model.history.count < 2 {
                    ContentUnavailableView("Noch kein Verlauf", systemImage: "chart.xyaxis.line",
                                           description: Text("Der Verlauf füllt sich, sobald Daten ankommen."))
                } else {
                    ScrollView {
                        VStack(spacing: 14) {
                            chart("Leistung", "kW", Theme.accent) { $0.powerKW.map(abs) }
                            chart("Ladestand", "%", Theme.low) { $0.soc }
                            chart("Zell-Delta", "mV", Theme.high) { $0.deltaMV }
                            chart("Höchste Temperatur", "°C", Theme.hot) { $0.tempMax }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 24)
                    }
                }
            }
            .background(Theme.background)
            .navigationTitle("Verlauf")
            .toolbar {
                Button("CSV exportieren", systemImage: "square.and.arrow.up") { share = model.exportCSV() }
                    .disabled(model.history.isEmpty)
            }
            .sheet(item: $share) { ShareSheet(url: $0) }
        }
    }

    private func chart(_ title: String, _ unit: String, _ color: Color, _ value: @escaping (Sample) -> Double?) -> some View {
        let points = model.history.compactMap { s in value(s).map { (s.time, $0) } }
        return Card {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .firstTextBaseline) {
                    Text(title).font(.headline)
                    Spacer()
                    Text(fmt(points.last?.1, 1, unit)).font(.subheadline.weight(.semibold)).monospacedDigit()
                }
                if points.count < 2 {
                    Text("Keine Werte").font(.subheadline).foregroundStyle(.secondary)
                } else {
                    Chart(points, id: \.0) { point in
                        LineMark(x: .value("Zeit", point.0), y: .value(unit, point.1))
                            .foregroundStyle(color)
                            .interpolationMethod(.monotone)
                    }
                    .chartYScale(domain: .automatic(includesZero: false))
                    .frame(height: 130)
                }
            }
        }
    }
}
