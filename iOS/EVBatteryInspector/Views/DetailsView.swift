import Charts
import SwiftUI

struct DetailsView: View {
    @Environment(AppModel.self) private var model
    @State private var width: CGFloat = 0

    var body: some View {
        NavigationStack {
            Group {
                if let s = model.snapshot {
                    if width >= Layout.wide {
                        columns(sections(s))
                    } else {
                        List {
                            ForEach(Array(sections(s).enumerated()), id: \.offset) { _, section in
                                Section(section.title) {
                                    ForEach(section.rows, id: \.0) { row in
                                        LabeledContent(row.0) { Text(row.1).monospacedDigit().foregroundStyle(.primary) }
                                    }
                                    .listRowBackground(Theme.card)
                                }
                            }
                        }
                        .scrollContentBackground(.hidden)
                    }
                } else {
                    ContentUnavailableView(L.commonNoData, systemImage: "list.bullet.rectangle",
                                           description: Text(L.detailsEmptyHint))
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .readWidth($width)
            .background(Theme.background)
            .navigationTitle(L.detailsTitle)
        }
    }

    private struct DetailSection {
        let title: String
        let rows: [(String, String)]
    }

    private func sections(_ s: BatterySnapshot) -> [DetailSection] {
        var list = [
            DetailSection(title: LabelCatalog.shared.group("vehicle"), rows: [
                ("VIN", s.vin ?? "–"),
                (L.valueOdometer, fmt(s.odometerKm, 0, "km")),
            ] + (s.speedKmh.map { [(L.detailsSpeed, fmt($0, 0, "km/h"))] } ?? [])
              + s.extras.filter { $0.groupKey == "vehicle" }.map { ($0.label, $0.value) }),
            DetailSection(title: L.detailsCharge, rows: [
                (s.socDisplayIsEstimate ? L.detailsSocDisplayEstimate : L.detailsSocDisplay, fmt(s.socDisplay, 1, "%")),
                ("SOC BMS", fmt(s.soc, 1, "%")),
                (L.valueEnergyRemaining, fmt(s.energyRemainingKWh, 1, "kWh")),
                (L.detailsCapacityNow, fmt(s.capacityKWh, 1, "kWh")),
                (s.sohIsEstimate ? L.valueSohEstimate : "SOH", fmt(s.soh, 1, "%")),
            ]),
            DetailSection(title: L.detailsPack, rows: [
                (L.valueVoltage, fmt(s.packVoltage, 1, "V")),
                (L.valueCurrent, s.current.map { $0 < 0 ? L.detailsWhileCharging(fmt(abs($0), 1, "A")) : fmt(abs($0), 1, "A") } ?? "–"),
                (L.valuePower, fmt(s.powerKW.map(abs), 2, "kW")),
                (L.detailsAux, fmt(s.aux12V, 2, "V")),
            ]),
            DetailSection(title: L.detailsCells, rows: [
                (L.detailsCount, s.cellVoltages.isEmpty ? "–" : "\(s.cellVoltages.count)"),
                (L.detailsMinimum, cellText(s, s.cellMin)),
                (L.detailsMaximum, cellText(s, s.cellMax)),
                (L.detailsMedian, fmt(s.cellMedian, 3, "V")),
                (L.detailsAverage, fmt(s.cellAverage, 3, "V")),
                (L.detailsDelta, fmt(s.cellDeltaMV, 0, "mV")),
            ]),
            DetailSection(title: L.valueTemperature, rows: [
                (L.detailsSensors, s.temperatures.isEmpty ? "–" : "\(s.temperatures.count)"),
                (L.detailsMinimum, fmt(s.tempMin, 1, "°C")),
                (L.detailsMaximum, fmt(s.tempMax, 1, "°C")),
            ]),
        ]
        for group in groups(s.extras) {
            list.append(DetailSection(title: group, rows: s.extras.filter { $0.group == group }.map { ($0.label, $0.value) }))
        }
        return list.map { DetailSection(title: $0.title, rows: $0.rows.filter { $0.1 != "–" }) }
    }

    /// iPad: the sections as cards in two columns, each card going to the shorter column.
    private func columns(_ sections: [DetailSection]) -> some View {
        var left: [DetailSection] = [], right: [DetailSection] = []
        var leftRows = 0, rightRows = 0
        for section in sections where !section.rows.isEmpty {
            let size = section.rows.count + 2   // the title counts like two rows
            if leftRows <= rightRows { left.append(section); leftRows += size } else { right.append(section); rightRows += size }
        }
        return ScrollView {
            HStack(alignment: .top, spacing: 14) {
                VStack(spacing: 14) { ForEach(left.indices, id: \.self) { card(left[$0]) } }
                VStack(spacing: 14) { ForEach(right.indices, id: \.self) { card(right[$0]) } }
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 24)
        }
    }

    private func card(_ section: DetailSection) -> some View {
        Card {
            VStack(alignment: .leading, spacing: 10) {
                Text(section.title).font(.headline)
                ForEach(Array(section.rows.enumerated()), id: \.offset) { i, row in
                    if i > 0 { Divider() }
                    LabeledContent(row.0) { Text(row.1).monospacedDigit().foregroundStyle(.primary) }
                }
            }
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
                            // Only when heights are recorded (Settings: record altitude).
                            if model.history.contains(where: { $0.altitudeM != nil }) {
                                chart(L.recAltitude, "m", Theme.cool) { $0.altitudeM }
                            }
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
