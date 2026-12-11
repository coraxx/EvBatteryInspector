import Charts
import MapKit
import SwiftUI

/// The arrival forecast on the overview: turn it on, pick a destination, then the charge on
/// arrival with its range, the height profile and a sketch of the route. Android has the same
/// card in TripCard.kt.
struct TripCard: View {
    @Environment(AppModel.self) private var model
    @State private var searching = false
    @State private var asking = false

    private var trip: TripPlanner { model.trip }

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Image(systemName: "flag.checkered").foregroundStyle(Theme.accent)
                    Text(L.tripTitle).font(.headline)
                    Spacer()
                    InfoButton(text: L.tripInfo)
                }
                content
            }
        }
        .sheet(isPresented: $searching) { DestinationSearch() }
        .alert(L.tripTitle, isPresented: $asking) {
            Button(L.tripTurnOn) { model.trip.enabled = true }
            Button(L.commonCancel, role: .cancel) {}
        } message: {
            Text(L.tripInfo)
        }
        .onAppear { trip.refreshAccess() }
    }

    @ViewBuilder
    private var content: some View {
        if !trip.enabled {
            Text(L.tripOffHint).font(.subheadline).foregroundStyle(.secondary)
            Button(L.tripTurnOn, systemImage: "location") { asking = true }
                .font(.subheadline.weight(.semibold))
        } else if trip.access == .denied {
            Text(L.tripLocationDenied).font(.subheadline).foregroundStyle(.orange)
            Button(L.connectionAltitudeOpenSettings) {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }
            .font(.subheadline)
        } else {
            switch trip.state {
            case .none:
                chooseButton(L.tripChoose)
            case .routing:
                HStack(spacing: 8) {
                    ProgressView()
                    Text(L.tripRouting).font(.subheadline).foregroundStyle(.secondary)
                }
                if let name = trip.destination { Text(name).font(.subheadline) }
            case .failed(let why):
                Text(why).font(.subheadline).foregroundStyle(.orange)
                chooseButton(L.tripChoose)
            case .ready:
                ready
            }
        }
    }

    private func chooseButton(_ title: String) -> some View {
        Button(title, systemImage: "magnifyingglass") { searching = true }
            .font(.subheadline.weight(.semibold))
    }

    @ViewBuilder
    private var ready: some View {
        if let name = trip.destination { Text(name).font(.subheadline).lineLimit(2) }
        VStack(alignment: .leading, spacing: 1) {
            Text(L.tripArrival).font(.caption).foregroundStyle(.secondary)
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Text(verbatim: trip.result.map { $0.soc < 0 ? "< 0 %" : "≈ " + fmt($0.soc, 0, "%") } ?? "–")
                    .font(.system(size: 34, weight: .bold, design: .rounded)).monospacedDigit()
                    .foregroundStyle(trip.result.map { $0.soc < 0 } == true ? Theme.hot : .primary)
                if let r = trip.result, r.soc >= 0 {
                    Text(verbatim: "\(fmt(max(r.socLow, 0), 0))–\(fmt(r.socHigh, 0, "%"))")
                        .font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
                }
            }
        }
        if trip.rerouting {
            HStack(spacing: 8) {
                ProgressView().controlSize(.small)
                Text(L.tripRerouting).font(.subheadline).foregroundStyle(.secondary)
            }
        }
        if let r = trip.result, r.soc < 0 {
            Text(L.tripNotEnough).font(.subheadline).foregroundStyle(Theme.hot)
        }
        let c = trip.climb
        Text(verbatim: "\(fmt(max(trip.totalKm - trip.drivenKm, 0), 0, "km")) · \(minutesText(trip.minutes)) · ↑ \(fmt(c.up, 0, "m")) ↓ \(fmt(c.down, 0, "m"))")
            .font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
        profile
        RouteSketch(points: trip.points, km: trip.km, drivenKm: trip.drivenKm)
            .frame(height: 90)
        Text(L.tripHeightsSource).font(.caption2).foregroundStyle(.secondary)
        HStack {
            chooseButton(L.tripOther)
            Spacer()
            Button(L.tripRemove, systemImage: "xmark", role: .destructive) { model.trip.clear() }
                .font(.subheadline)
        }
    }

    /// Height over distance; the part already driven in the accent colour.
    private var profile: some View {
        let low = (trip.heights.min() ?? 0) - 20
        return Chart {
            ForEach(Array(zip(trip.km, trip.heights).enumerated()), id: \.offset) { _, p in
                AreaMark(x: .value("km", p.0), yStart: .value("m", low), yEnd: .value("m", p.1))
                    .foregroundStyle(p.0 <= trip.drivenKm ? Theme.accent.opacity(0.45) : Theme.neutral.opacity(0.7))
            }
            RuleMark(x: .value("km", trip.drivenKm)).foregroundStyle(Theme.accent)
        }
        .chartYScale(domain: low...((trip.heights.max() ?? 0) + 20))
        .chartXAxis { AxisMarks { v in AxisValueLabel { if let km = v.as(Double.self) { Text(verbatim: fmt(km, 0, "km")) } } } }
        .chartYAxis { AxisMarks { v in AxisGridLine(); AxisValueLabel { if let m = v.as(Double.self) { Text(verbatim: fmt(m, 0, "m")) } } } }
        .frame(height: 110)
    }

    private func minutesText(_ minutes: Double) -> String {
        let m = Int(minutes.rounded())
        return m >= 60 ? "\(m / 60) h \(m % 60) min" : "\(m) min"
    }
}

/// The route as a line, without a map: north up, the driven part in the accent colour. Also draws
/// the route of a recording, with the moment being played as the driven part.
struct RouteSketch: View {
    let points: [RoutePoint]
    let km: [Double]
    let drivenKm: Double

    var body: some View {
        Canvas { context, size in
            guard points.count > 1 else { return }
            let scaleX = cos(points[0].lat * .pi / 180)
            let xs = points.map { $0.lon * scaleX }, ys = points.map(\.lat)
            let minX = xs.min()!, maxX = xs.max()!, minY = ys.min()!, maxY = ys.max()!
            let span = max(maxX - minX, maxY - minY, 1e-6)
            let scale = min(size.width, size.height) / span * 0.9
            let offX = (size.width - (maxX - minX) * scale) / 2, offY = (size.height - (maxY - minY) * scale) / 2
            func at(_ i: Int) -> CGPoint { CGPoint(x: offX + (xs[i] - minX) * scale, y: size.height - offY - (ys[i] - minY) * scale) }
            var all = Path(), done = Path()
            all.move(to: at(0))
            done.move(to: at(0))
            var here = at(0)
            for i in 1..<points.count {
                all.addLine(to: at(i))
                if km[i] <= drivenKm { done.addLine(to: at(i)); here = at(i) }
            }
            context.stroke(all, with: .color(Theme.neutral), style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
            context.stroke(done, with: .color(Theme.accent), style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
            let end = at(points.count - 1)
            context.fill(Path(ellipseIn: CGRect(x: end.x - 5, y: end.y - 5, width: 10, height: 10)), with: .color(.white))
            context.fill(Path(ellipseIn: CGRect(x: here.x - 6, y: here.y - 6, width: 12, height: 12)), with: .color(Theme.accent))
        }
    }
}

/// Search for a destination with Apple's suggestions.
private struct DestinationSearch: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var search = PlaceSearch()
    @State private var opening = false
    @State private var typing = true

    var body: some View {
        NavigationStack {
            List {
                ForEach(search.results, id: \.self) { result in
                    Button {
                        open(result)
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: result.title).foregroundStyle(.primary)
                            if !result.subtitle.isEmpty {
                                Text(verbatim: result.subtitle).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                    .tint(.primary)
                    .disabled(opening)
                }
            }
            .overlay { if opening { ProgressView() } }
            .searchable(text: $search.query, isPresented: $typing, placement: .navigationBarDrawer(displayMode: .always), prompt: L.tripSearch)
            .navigationTitle(L.tripChoose)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L.commonCancel) { dismiss() } }
            }
        }
    }

    private func open(_ result: MKLocalSearchCompletion) {
        opening = true
        Task {
            if let item = await search.item(for: result) {
                model.planTrip(to: item, name: result.title)
                dismiss()
            }
            opening = false
        }
    }
}
