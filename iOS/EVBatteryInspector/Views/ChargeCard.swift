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
    /// Ends the charge mode; shown while a charge-mode charge runs.
    var onEnd: (() -> Void)?
    @State private var curve = Curve.power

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
                    let to80 = session.minutesTo(80, capacityKWh: fallbackCapacity)
                    let to100 = session.minutesTo(100, capacityKWh: fallbackCapacity)
                    if to80 != nil || to100 != nil {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack(spacing: 18) {
                                if let to80 { stat(L.chargeTo("80 %"), "≈ " + minutesText(to80)) }
                                if let to100 { stat(L.chargeTo("100 %"), "≈ " + minutesText(to100)) }
                            }
                            Text(L.chargeEstimate).font(.caption).foregroundStyle(.tertiary)
                        }
                    }
                }

                HStack {
                    Text(L.chargeCurve).font(.subheadline.weight(.semibold))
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

                if let onExport {
                    Button(L.chargeExport, systemImage: "tablecells", action: onExport)
                        .font(.subheadline)
                }
                if let onEnd, live, session.marked, session.ongoing {
                    Button(L.chargeModeEnd, systemImage: "stop.circle", action: onEnd)
                        .font(.subheadline.weight(.semibold))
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
        if session.marked { range += " · " + L.chargeModeTag }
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

    /// Charging power, warmest sensor or cell spread against the state of charge.
    private var chart: some View {
        let points = session.points
        let step = max(1, points.count / 400)
        let values: [(Double, Double)] = stride(from: 0, to: points.count, by: step).compactMap { i in
            let p = points[i]
            guard let soc = p.soc else { return nil }
            let y: Double? = switch curve {
            case .power: p.powerKW.map { max(0, -$0) }
            case .temperature: p.tempMax
            case .delta: p.deltaMV
            }
            return y.map { (soc, $0) }
        }
        let color: Color = switch curve {
        case .power: Theme.accent
        case .temperature: Theme.high
        case .delta: Theme.low
        }
        let unit = switch curve {
        case .power: "kW"
        case .temperature: "°C"
        case .delta: "mV"
        }
        return Group {
            if values.count < 2 {
                Text(L.commonNoValues).font(.subheadline).foregroundStyle(.secondary)
            } else {
                Chart {
                    ForEach(Array(values.enumerated()), id: \.offset) { _, point in
                        LineMark(x: .value("%", point.0), y: .value(unit, point.1))
                            .foregroundStyle(color)
                    }
                }
                .chartXScale(domain: .automatic(includesZero: false))
                .chartYScale(domain: .automatic(includesZero: curve == .power))
                .chartXAxisLabel(L.valueSoc + " %")
                .chartYAxisLabel(unit)
                .frame(height: 150)
            }
        }
    }
}
