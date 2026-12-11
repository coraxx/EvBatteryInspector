import Charts
import SwiftUI

/// One charge: key numbers, the charging curve over the state of charge and, while it runs, the
/// estimated time to 80 and 100 %. Shown live on the overview and for every charge found in a
/// recording. Android has the same card in ChargeCard.kt.
struct ChargeCard: View {
    let session: ChargeSession
    var live = false
    /// Usable capacity to estimate times with when the car does not report one.
    var fallbackCapacity: Double?
    var onExport: (() -> Void)?
    /// The charge mode's target: its time is estimated instead of 80 %.
    var target: Double?
    /// The car and the recording this charge belongs to, to find others to compare it with.
    var vin: String?
    var profileID = ""
    var recordingID: String?
    @Environment(AppModel.self) private var model
    @State private var curve = Curve.power
    @State private var other: (meta: RecordingMeta, session: ChargeSession)?

    enum Curve: Hashable { case power, temperature, delta }

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Image(systemName: "bolt.fill").foregroundStyle(Theme.accent)
                    Text(title).font(.headline)
                    Spacer()
                    InfoButton(text: L.chargeInfo)
                }
                Text(subtitle).font(.subheadline).foregroundStyle(.secondary)

                Grid(alignment: .leading, horizontalSpacing: 18, verticalSpacing: 8) {
                    GridRow {
                        stat(L.chargeDuration, durationText(session.duration))
                        stat(L.chargeEnergy, fmt(session.energyKWh, 2, "kWh"))
                    }
                    GridRow {
                        stat(L.chargeAverage, fmt(session.averageKW, 1, "kW"))
                        stat(L.chargePeak, fmt(session.maxKW, 1, "kW"))
                    }
                    GridRow {
                        stat(L.valueSoc, "\(fmt(session.socStart, 0)) → \(fmt(session.socEnd, 0, "%"))")
                        stat(L.valueTemperature, "\(fmt(session.tempStart, 0)) → \(fmt(session.tempEnd, 0, "°C"))")
                    }
                }

                if live, session.ongoing {
                    let first = target.map { $0 < 100 ? $0 : 80 } ?? 80
                    let to80 = session.minutesTo(first, capacityKWh: fallbackCapacity)
                    let to100 = session.minutesTo(100, capacityKWh: fallbackCapacity)
                    if to80 != nil || to100 != nil {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack(spacing: 18) {
                                if let to80 { stat(L.chargeTo("\(Int(first)) %"), "≈ " + minutesText(to80)) }
                                if let to100 { stat(L.chargeTo("100 %"), "≈ " + minutesText(to100)) }
                            }
                            Text(L.chargeEstimate).font(.caption).foregroundStyle(.tertiary)
                        }
                    }
                }

                HStack {
                    Text(L.chargeCurve).font(.subheadline.weight(.semibold))
                    compareMenu
                    Spacer()
                    Picker(L.chargeCurve, selection: $curve) {
                        Text(verbatim: "kW").tag(Curve.power)
                        Text(verbatim: "°C").tag(Curve.temperature)
                        Text(verbatim: "Δ mV").tag(Curve.delta)
                    }
                    .pickerStyle(.segmented)
                    .frame(width: 170)
                }
                chart
                if let other { legend(other.meta, other.session) }

                if let onExport {
                    Button(L.chargeExport, systemImage: "tablecells", action: onExport)
                        .font(.subheadline)
                }
            }
        }
    }

    private var title: String {
        guard live else { return L.chargeTitle }
        if session.waiting { return L.chargeWaiting }
        return session.ongoing ? L.chargeNow : L.chargeFinished
    }

    private var subtitle: String {
        var range = "\(session.start.formatted(date: .omitted, time: .shortened)) – \(session.end.formatted(date: .omitted, time: .shortened))"
        if let mark = session.mark {
            range += [mark.kind?.uppercased(), mark.place, L.chargeModeTag].compactMap { $0.map { " · " + $0 } }.joined()
        }
        return !live && session.ongoing ? range + " · " + L.chargeCutOff : range
    }

    private func stat(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            Text(value).font(.subheadline.weight(.semibold)).monospacedDigit()
        }
    }

    private func minutesText(_ minutes: Double) -> String {
        let m = Int(minutes.rounded())
        return m >= 60 ? "\(m / 60) h \(m % 60) min" : "\(m) min"
    }

    // MARK: - Comparing

    private var compareMenu: some View {
        let options = model.comparableCharges(vin: vin, profileID: profileID, excluding: recordingID)
        return Menu {
            if options.isEmpty { Text(L.chargeCompareNone) }
            ForEach(options.prefix(20)) { meta in
                Button(optionTitle(meta)) {
                    Task { if let s = await model.largestCharge(in: meta) { other = (meta, s) } }
                }
            }
            if other != nil {
                Button(L.chargeCompareEnd, systemImage: "xmark", role: .destructive) { other = nil }
            }
        } label: {
            Label(L.chargeCompare, systemImage: "square.on.square").labelStyle(.iconOnly)
        }
        .accessibilityLabel(L.chargeCompare)
    }

    private func optionTitle(_ meta: RecordingMeta) -> String {
        meta.start.formatted(date: .abbreviated, time: .shortened) + " · "
            + "\(fmt(meta.socStart, 0)) → \(fmt(meta.socEnd, 0, "%"))"
    }

    private func legend(_ meta: RecordingMeta, _ s: ChargeSession) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            legendRow(color: color, dashed: false, name: L.chargeCompareThis, peak: session.maxKW, average: session.averageKW)
            legendRow(color: .secondary, dashed: true, name: meta.start.formatted(date: .abbreviated, time: .shortened),
                      peak: s.maxKW, average: s.averageKW)
        }
        .font(.caption)
    }

    private func legendRow(color: Color, dashed: Bool, name: String, peak: Double?, average: Double?) -> some View {
        HStack(spacing: 6) {
            Capsule().fill(color).frame(width: dashed ? 6 : 14, height: 3)
                .overlay(alignment: .trailing) { if dashed { Capsule().fill(color).frame(width: 4, height: 3).offset(x: 8) } }
                .frame(width: 14, alignment: .leading)
            Text(name)
            Spacer()
            Text(verbatim: "\(L.chargePeak) \(fmt(peak, 0, "kW")) · Ø \(fmt(average, 1, "kW"))")
                .foregroundStyle(.secondary).monospacedDigit()
        }
    }

    // MARK: - Chart

    /// One value per point against the state of charge, at most about 400 of them. While the
    /// charge runs, the newest few points wait until there are [liveBatch] of them, so the curve
    /// is drawn again every few readings instead of with each one.
    private func series(_ s: ChargeSession, live: Bool = false) -> [CurvePoint] {
        var points = s.points[...]
        if live, points.count >= 2 * Self.liveBatch { points = points.prefix(points.count - points.count % Self.liveBatch) }
        let step = max(1, points.count / 400)
        return stride(from: points.startIndex, to: points.endIndex, by: step).compactMap { i in
            let p = points[i]
            guard let soc = p.soc else { return nil }
            let y: Double? = switch curve {
            case .power: p.powerKW.map { max(0, -$0) }
            case .temperature: p.tempMax
            case .delta: p.deltaMV
            }
            return y.map { CurvePoint(soc: soc, value: $0) }
        }
    }

    private static let liveBatch = 6

    private var color: Color {
        switch curve {
        case .power: Theme.accent
        case .temperature: Theme.high
        case .delta: Theme.low
        }
    }

    /// Charging power, warmest sensor or cell spread against the state of charge; with a charge
    /// to compare, that one as a dashed grey line behind it.
    private var chart: some View {
        let unit = switch curve {
        case .power: "kW"
        case .temperature: "°C"
        case .delta: "mV"
        }
        return CurveChart(values: series(session, live: live && session.ongoing), others: other.map { series($0.session) } ?? [],
                          unit: unit, color: color, includesZero: curve == .power)
            .equatable()
    }
}

struct CurvePoint: Equatable {
    let soc: Double
    let value: Double
}

/// The curve of a charge. Equatable on its points, so that it is only drawn again when they change.
private struct CurveChart: View, Equatable {
    let values: [CurvePoint]
    let others: [CurvePoint]
    let unit: String
    let color: Color
    let includesZero: Bool

    var body: some View {
        if values.count < 2 {
            Text(L.commonNoValues).font(.subheadline).foregroundStyle(.secondary)
        } else {
            Chart {
                ForEach(Array(others.enumerated()), id: \.offset) { _, point in
                    LineMark(x: .value("%", point.soc), y: .value(unit, point.value), series: .value("charge", "other"))
                        .foregroundStyle(Color.secondary)
                        .lineStyle(StrokeStyle(lineWidth: 1.5, dash: [4, 3]))
                }
                ForEach(Array(values.enumerated()), id: \.offset) { _, point in
                    LineMark(x: .value("%", point.soc), y: .value(unit, point.value), series: .value("charge", "this"))
                        .foregroundStyle(color)
                }
            }
            .chartXScale(domain: .automatic(includesZero: false))
            .chartYScale(domain: .automatic(includesZero: includesZero))
            .chartXAxisLabel(L.valueSoc + " %")
            .chartYAxisLabel(unit)
            .frame(height: 150)
        }
    }
}
