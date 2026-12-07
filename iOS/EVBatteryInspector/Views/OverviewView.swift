import SwiftUI

struct OverviewView: View {
    @Environment(AppModel.self) private var model
    var showConnection: () -> Void

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    StatusBar(showConnection: showConnection)
                    if let s = model.snapshot {
                        HeroCard(snapshot: s)
                        StatRow(snapshot: s)
                        HeatmapCard(snapshot: s)
                    } else {
                        EmptyState(showConnection: showConnection)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 24)
            }
            .background(Theme.background)
            .navigationTitle("Batterie")
        }
    }
}

private struct StatusBar: View {
    @Environment(AppModel.self) private var model
    var showConnection: () -> Void

    var body: some View {
        Button(action: showConnection) {
            HStack(spacing: 8) {
                Circle().fill(color).frame(width: 8, height: 8)
                Text(text).font(.subheadline.weight(.medium)).lineLimit(1)
                Spacer()
                Text(model.profileInfo.name).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(Theme.card, in: Capsule())
        }
        .buttonStyle(.plain)
    }

    private var color: Color {
        switch model.phase {
        case .live: model.isDemo || model.notice != nil ? .yellow : Theme.accent
        case .connecting: .yellow
        case .failed: .red
        case .idle: .gray
        }
    }

    private var text: String {
        switch model.phase {
        case .live: model.notice ?? (model.isDemo ? "Demo-Daten" : "Live")
        case .connecting(let step): step
        case .failed: "Fehler"
        case .idle: "Nicht verbunden"
        }
    }
}

private struct EmptyState: View {
    @Environment(AppModel.self) private var model
    var showConnection: () -> Void

    var body: some View {
        Card {
            VStack(spacing: 14) {
                Image(systemName: "bolt.car")
                    .font(.system(size: 44, weight: .light))
                    .foregroundStyle(Theme.accent)
                    .padding(.top, 8)
                if case .connecting(let step) = model.phase {
                    ProgressView()
                    Text(step).foregroundStyle(.secondary)
                } else {
                    Text("Noch keine Daten").font(.title3.weight(.semibold))
                    if case .failed(let why) = model.phase {
                        Text(why).font(.subheadline).foregroundStyle(.red).multilineTextAlignment(.center)
                    } else {
                        Text("Dongle einstecken, Zündung einschalten und verbinden. Ohne Auto zeigt der Demo-Modus, wie es aussieht.")
                            .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    }
                    Button("Mit Adapter verbinden") { model.start(demo: false) }
                        .buttonStyle(.borderedProminent).foregroundStyle(.black)
                    Button("Demo starten") { model.start(demo: true) }
                    Button("Fahrzeug wählen", action: showConnection).font(.subheadline).foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
        }
    }
}

struct HeroCard: View {
    let snapshot: BatterySnapshot

    var body: some View {
        Card {
            HStack(spacing: 18) {
                ZStack {
                    Circle().stroke(Theme.neutral.opacity(0.6), lineWidth: 10)
                    Circle()
                        .trim(from: 0, to: (soc ?? 0) / 100)
                        .stroke(Theme.accent, style: StrokeStyle(lineWidth: 10, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                    VStack(spacing: 0) {
                        Text(fmt(soc, 1)).font(.system(size: 30, weight: .semibold, design: .rounded)).monospacedDigit()
                        Text(snapshot.socDisplayIsEstimate ? "% SOC ≈" : "% SOC").font(.caption).foregroundStyle(.secondary)
                    }
                }
                .frame(width: 118, height: 118)

                VStack(alignment: .leading, spacing: 10) {
                    VStack(alignment: .leading, spacing: 0) {
                        HStack(alignment: .firstTextBaseline, spacing: 6) {
                            if let flow {
                                Image(systemName: flow.symbol).font(.system(size: 18, weight: .bold))
                            }
                            Text(powerText).font(.system(size: 28, weight: .semibold, design: .rounded)).monospacedDigit()
                        }
                        .foregroundStyle(flow?.charging == true ? Theme.accent : .primary)
                        Text(flow?.label ?? "Leistung").font(.caption).foregroundStyle(.secondary)
                    }
                    HStack(spacing: 16) {
                        Small(label: "Spannung", value: fmt(snapshot.packVoltage, 1, "V"))
                        Small(label: "Strom", value: fmt(snapshot.current.map(abs), 1, "A"))
                    }
                    HStack(spacing: 16) {
                        Small(label: snapshot.sohIsEstimate ? "SOH (geschätzt)" : "SOH", value: fmt(snapshot.soh, 1, "%"))
                        if let bms = snapshot.soc, snapshot.socDisplay != nil {
                            Small(label: "SOC BMS", value: fmt(bms, 1, "%"))
                        }
                    }
                }
                Spacer(minLength: 0)
            }
        }
    }

    private var soc: Double? { snapshot.socDisplay ?? snapshot.soc }
    private var powerText: String { fmt(snapshot.powerKW.map(abs), 1, "kW") }
    /// Which way energy flows, so it shows at a glance: a green bolt while energy goes into the
    /// pack (charging, or recuperating while the car moves), a white arrow while it comes out.
    private var flow: (symbol: String, label: String, charging: Bool)? {
        guard let p = snapshot.powerKW, abs(p) >= 0.05 else { return nil }
        if p > 0 { return ("arrow.down", "Entladen", false) }
        return ("bolt.fill", (snapshot.speedKmh ?? 0) > 1 ? "Rekuperation" : "Laden", true)
    }
}

private struct Small: View {
    let label: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(value).font(.subheadline.weight(.semibold)).monospacedDigit()
            Text(label).font(.caption2).foregroundStyle(.secondary)
        }
    }
}

struct StatRow: View {
    let snapshot: BatterySnapshot

    var body: some View {
        HStack(spacing: 10) {
            Tile(title: "Zell-Delta", value: fmt(snapshot.cellDeltaMV, 0), unit: "mV", tint: deltaColor)
            Tile(title: "Zelle min / max", value: "\(fmt(snapshot.cellMin, 3)) / \(fmt(snapshot.cellMax, 3))", unit: "V", tint: .primary)
            Tile(title: "Temperatur", value: "\(fmt(snapshot.tempMin, 0)) – \(fmt(snapshot.tempMax, 0))", unit: "°C", tint: .primary)
        }
    }

    private var deltaColor: Color {
        guard let d = snapshot.cellDeltaMV else { return .primary }
        return d < 30 ? Theme.accent : d < 80 ? .yellow : .red
    }
}

private struct Tile: View {
    let title: String
    let value: String
    let unit: String
    let tint: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
            Text(value).font(.system(.callout, design: .rounded).weight(.semibold)).monospacedDigit()
                .foregroundStyle(tint).lineLimit(1).minimumScaleFactor(0.6)
            Text(unit).font(.caption2).foregroundStyle(.tertiary)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Theme.card, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }
}
