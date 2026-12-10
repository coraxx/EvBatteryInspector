import Charts
import SwiftUI

struct DetailsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        NavigationStack {
            Group {
                if let s = model.snapshot {
                    List {
                        section(LabelCatalog.shared.group("vehicle"), [
                            ("VIN", s.vin ?? "–"),
                            (L.valueOdometer, fmt(s.odometerKm, 0, "km")),
                        ] + (s.speedKmh.map { [(L.detailsSpeed, fmt($0, 0, "km/h"))] } ?? [])
                          + s.extras.filter { $0.groupKey == "vehicle" }.map { ($0.label, $0.value) })
                        section(L.detailsCharge, [
                            (s.socDisplayIsEstimate ? L.detailsSocDisplayEstimate : L.detailsSocDisplay, fmt(s.socDisplay, 1, "%")),
                            ("SOC BMS", fmt(s.soc, 1, "%")),
                            (L.valueEnergyRemaining, fmt(s.energyRemainingKWh, 1, "kWh")),
                            (L.detailsCapacityNow, fmt(s.capacityKWh, 1, "kWh")),
                            (s.sohIsEstimate ? L.valueSohEstimate : "SOH", fmt(s.soh, 1, "%")),
                        ])
                        section(L.detailsPack, [
                            (L.valueVoltage, fmt(s.packVoltage, 1, "V")),
                            (L.valueCurrent, s.current.map { $0 < 0 ? L.detailsWhileCharging(fmt(abs($0), 1, "A")) : fmt(abs($0), 1, "A") } ?? "–"),
                            (L.valuePower, fmt(s.powerKW.map(abs), 2, "kW")),
                            (L.detailsAux, fmt(s.aux12V, 2, "V")),
                        ])
                        section(L.detailsCells, [
                            (L.detailsCount, s.cellVoltages.isEmpty ? "–" : "\(s.cellVoltages.count)"),
                            (L.detailsMinimum, cellText(s, s.cellMin)),
                            (L.detailsMaximum, cellText(s, s.cellMax)),
                            (L.detailsMedian, fmt(s.cellMedian, 3, "V")),
                            (L.detailsAverage, fmt(s.cellAverage, 3, "V")),
                            (L.detailsDelta, fmt(s.cellDeltaMV, 0, "mV")),
                        ])
                        section(L.valueTemperature, [
                            (L.detailsSensors, s.temperatures.isEmpty ? "–" : "\(s.temperatures.count)"),
                            (L.detailsMinimum, fmt(s.tempMin, 1, "°C")),
                            (L.detailsMaximum, fmt(s.tempMax, 1, "°C")),
                        ])
                        ForEach(groups(s.extras), id: \.self) { group in
                            section(group, s.extras.filter { $0.group == group }.map { ($0.label, $0.value) })
                        }
                    }
                    .scrollContentBackground(.hidden)
                } else {
                    ContentUnavailableView(L.commonNoData, systemImage: "list.bullet.rectangle",
                                           description: Text(L.detailsEmptyHint))
                }
            }
            .background(Theme.background)
            .readableWidth()
            .navigationTitle(L.detailsTitle)
        }
    }

    private func groups(_ extras: [Metric]) -> [String] {
        var seen: [String] = []
        for m in extras where m.groupKey != "vehicle" && !seen.contains(m.group) { seen.append(m.group) }
        return seen
    }

    private func cellText(_ s: BatterySnapshot, _ value: Double?) -> String {
        guard let value, let index = s.cellVoltages.firstIndex(of: value) else { return "–" }
        return L.detailsCellAt(fmt(value, 3, "V"), index + 1)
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
                    ContentUnavailableView(L.historyEmpty, systemImage: "chart.xyaxis.line",
                                           description: Text(L.historyEmptyHint))
                } else {
                    ScrollView {
                        VStack(spacing: 14) {
                            chart(L.valuePower, "kW", Theme.accent) { $0.powerKW.map(abs) }
                            chart(L.valueSoc, "%", Theme.low) { $0.soc }
                            chart(L.valueCellDelta, "mV", Theme.high) { $0.deltaMV }
                            chart(L.valueTempMax, "°C", Theme.hot) { $0.tempMax }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 24)
                    }
                }
            }
            .background(Theme.background)
            .navigationTitle(L.historyTitle)
            .toolbar {
                Button(L.historyExportCsv, systemImage: "square.and.arrow.up") { share = model.exportCSV() }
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
                    Text(L.commonNoValues).font(.subheadline).foregroundStyle(.secondary)
                } else {
                    Chart(points, id: \.0) { point in
                        LineMark(x: .value(L.commonTime, point.0), y: .value(unit, point.1))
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
