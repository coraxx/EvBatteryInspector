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
                if let name = trip.destination { Text(name).font(.subheadline) }
                Text(why).font(.subheadline).foregroundStyle(.orange)
                HStack {
                    if trip.canRetry {
                        Button(L.tripRetry, systemImage: "arrow.clockwise") { model.trip.retry() }
                            .font(.subheadline.weight(.semibold))
                        Spacer()
                    }
                    chooseButton(trip.canRetry ? L.tripOther : L.tripChoose)
                }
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
        let others = trip.routes.indices.filter { $0 != trip.chosen }
        RouteSketch(points: trip.points, km: trip.km, drivenKm: trip.drivenKm,
                    others: others.map { trip.routes[$0].points },
                    pick: others.isEmpty ? nil : { model.trip.choose(others[$0]) })
            .frame(height: others.isEmpty ? 90 : 170)
        if trip.routes.count > 1 { routeChoice }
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

    /// The suggested routes side by side: duration, length and the planned charge on arrival.
    private var routeChoice: some View {
        HStack(spacing: 8) {
            // The routes themselves, not their indices: after "Remove" SwiftUI updates the old
            // tiles once more while `routes` is already empty.
            ForEach(Array(trip.routes.enumerated()), id: \.offset) { i, r in
                let on = i == trip.chosen
                Button { model.trip.choose(i) } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: minutesText(r.minutes)).font(.subheadline.weight(.semibold))
                        Text(verbatim: fmt(r.totalKm, 0, "km")).font(.caption).foregroundStyle(.secondary)
                        Text(verbatim: trip.plannedSoc(i).map { $0 < 0 ? "< 0 %" : "≈ " + fmt($0, 0, "%") } ?? "–")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(trip.plannedSoc(i).map { $0 < 0 } == true ? Theme.hot : .primary)
                    }
                    .monospacedDigit()
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                    .padding(8)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(on ? Theme.accent.opacity(0.18) : Color.secondary.opacity(0.12), in: .rect(cornerRadius: 10))
                    .overlay { if on { RoundedRectangle(cornerRadius: 10).stroke(Theme.accent, lineWidth: 1.5) } }
                    .opacity(on ? 1 : 0.75)
                }
                .buttonStyle(.plain)
            }
        }
    }

    private func minutesText(_ minutes: Double) -> String {
        let m = Int(minutes.rounded())
        return m >= 60 ? "\(m / 60) h \(m % 60) min" : "\(m) min"
    }
}

/// The route as a line, without a map: north up, the driven part in the accent colour. Also draws
/// the route of a recording, with the moment being played as the driven part. Other suggested
/// routes are drawn lighter behind it; tapping one of them calls `pick` with its index in `others`.
struct RouteSketch: View {
    let points: [RoutePoint]
    let km: [Double]
    let drivenKm: Double
    var others: [[RoutePoint]] = []
    var pick: ((Int) -> Void)? = nil

    var body: some View {
        GeometryReader { geo in
            let frame = SketchFrame([points] + others, size: geo.size)
            Canvas { context, size in
                guard let frame, points.count > 1 else { return }
                let style = StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round)
                for line in others where line.count > 1 {
                    context.stroke(frame.path(line), with: .color(.white.opacity(0.25)), style: style)
                }
                var done = Path()
                done.move(to: frame.at(points[0]))
                var here = frame.at(points[0])
                for i in 1..<points.count where km[i] <= drivenKm {
                    here = frame.at(points[i])
                    done.addLine(to: here)
                }
                // With other routes beside it, the active one stands out brighter.
                context.stroke(frame.path(points), with: .color(others.isEmpty ? Theme.neutral : .white.opacity(0.7)), style: style)
                context.stroke(done, with: .color(Theme.accent), style: style)
                let end = frame.at(points[points.count - 1])
                context.fill(Path(ellipseIn: CGRect(x: end.x - 5, y: end.y - 5, width: 10, height: 10)), with: .color(.white))
                context.fill(Path(ellipseIn: CGRect(x: here.x - 6, y: here.y - 6, width: 12, height: 12)), with: .color(Theme.accent))
            }
            .contentShape(Rectangle())
            .gesture(SpatialTapGesture().onEnded { tap in
                // The nearest line within reach of the finger; the active route wins where they overlap.
                guard let frame, let pick else { return }
                let lines = [points] + others
                let distances = lines.map { frame.distance(tap.location, to: $0) }
                if let best = distances.indices.min(by: { distances[$0] < distances[$1] }), best > 0, distances[best] < 24 {
                    pick(best - 1)
                }
            }, including: pick == nil ? .none : .all)
        }
    }
}

/// Where the points of a route sketch go: north up, all lines fitted into the size.
private struct SketchFrame {
    let scaleX, minX, minY, scale, offX, offY, height: Double

    init?(_ lines: [[RoutePoint]], size: CGSize) {
        let all = lines.flatMap { $0 }
        guard let first = all.first else { return nil }
        let sx = cos(first.lat * .pi / 180)
        scaleX = sx
        let xs = all.map { $0.lon * sx }, ys = all.map(\.lat)
        minX = xs.min()!
        minY = ys.min()!
        let maxX = xs.max()!, maxY = ys.max()!
        let span = max(maxX - minX, maxY - minY, 1e-6)
        scale = min(size.width, size.height) / span * 0.9
        offX = (size.width - (maxX - minX) * scale) / 2
        offY = (size.height - (maxY - minY) * scale) / 2
        height = size.height
    }

    func at(_ p: RoutePoint) -> CGPoint {
        CGPoint(x: offX + (p.lon * scaleX - minX) * scale, y: height - offY - (p.lat - minY) * scale)
    }

    func path(_ line: [RoutePoint]) -> Path {
        var path = Path()
        path.addLines(line.map(at))
        return path
    }

    /// The distance on screen from a point to the nearest stretch of a line.
    func distance(_ q: CGPoint, to line: [RoutePoint]) -> Double {
        let ps = line.map(at)
        guard ps.count > 1 else { return ps.first.map { hypot(q.x - $0.x, q.y - $0.y) } ?? .infinity }
        var best = Double.infinity
        for (a, b) in zip(ps, ps.dropFirst()) {
            let dx = b.x - a.x, dy = b.y - a.y, len = dx * dx + dy * dy
            let t = len > 0 ? min(max(((q.x - a.x) * dx + (q.y - a.y) * dy) / len, 0), 1) : 0
            best = min(best, hypot(q.x - (a.x + t * dx), q.y - (a.y + t * dy)))
        }
        return best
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
