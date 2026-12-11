import Foundation

/// Rough forecast of the charge left on arrival, from the route's length, speed and climbs, the
/// car's mass and how much more (or less) than the plain physics the car used on its last drives. During the drive the energy measured
/// so far takes over step by step, so the forecast and its range get closer the further one gets.
/// Android has the same arithmetic in ArrivalForecast.kt; Tools/replay checks both give the same
/// numbers (forecast-expected.txt).
enum ArrivalForecast {
    /// One stretch of the route: length, height gained (negative = lost) and the expected speed.
    struct Segment: Codable, Hashable {
        var km: Double
        var climbM: Double
        var speedKmh: Double
    }

    /// One earlier drive from the history: distance, energy taken from the battery and time.
    struct PastDrive: Codable, Hashable {
        var km: Double
        var kWh: Double
        var hours: Double
    }

    /// What the route will cost: per segment the whole energy and the part that does not depend on
    /// height, which sets how wide the range is.
    struct Plan: Hashable {
        var segments: [Segment]
        var energyKWh: [Double]
        var flatKWh: [Double]
        var totalKWh: Double { energyKWh.reduce(0, +) }
        var totalKm: Double { segments.reduce(0) { $0 + $1.km } }
    }

    struct Result: Hashable {
        /// Energy still needed to the destination and its range, in kWh.
        var restKWh: Double
        var restLowKWh: Double
        var restHighKWh: Double
        /// Charge on arrival in %, with the range (low = the case that needs more energy).
        var soc: Double
        var socLow: Double
        var socHigh: Double
    }

    /// Used when the vehicle file gives no mass ("Other car").
    /// Further from the route than this, three times in a row, and a new route is worked out.
    static let offRouteM = 150.0
    static let defaultMassKg = 1800.0
    // A typical car; how much the user's car differs is learned from its drives (calibration),
    // as energy per km on top, so city drives do not inflate the air resistance at motorway speed.
    static let rollingResistance = 0.010
    static let dragAreaM2 = 0.70
    static let airDensity = 1.2
    static let gravity = 9.81
    /// Battery to wheels.
    static let driveEfficiency = 0.88
    /// Share of the energy of a descent that comes back into the battery beyond what rolling needs.
    static let recovery = 0.60
    /// Heating, cooling, electronics.
    static let auxKW = 0.6
    /// The measured energy of this drive counts half once this many km are driven.
    static let halfWeightKm = 15.0

    /// Energy per km on a level road: what reaches the wheels, and what the rest of the car uses.
    static func level(speedKmh: Double, massKg: Double) -> (wheel: Double, aux: Double) {
        let speed = max(speedKmh, 5)
        let v = speed / 3.6
        let force = rollingResistance * massKg * gravity + 0.5 * airDensity * dragAreaM2 * v * v
        return (force / 3600, auxKW / speed)
    }

    /// kWh per km this car used beyond the plain physics on its last 10 drives of at least 5 km
    /// (heating, stop and go, the car itself). 0 until there are 20 km together; kept between
    /// -0.04 and 0.10.
    static func calibration(_ drives: [PastDrive], massKg: Double) -> Double {
        let usable = drives.filter { $0.km >= 5 && $0.kWh > 0 && $0.hours > 0 }.suffix(10)
        let km = usable.reduce(0) { $0 + $1.km }
        guard km >= 20 else { return 0 }
        var predicted = 0.0, measured = 0.0
        for d in usable {
            let e = level(speedKmh: d.km / d.hours, massKg: massKg)
            predicted += d.km * (e.wheel / driveEfficiency + e.aux)
            measured += d.kWh
        }
        return min(max((measured - predicted) / km, -0.04), 0.10)
    }

    /// Battery energy of one segment in kWh; negative when a descent gives back more than the
    /// stretch costs. Going down, gravity first pays for rolling and air; only the rest is recovered.
    static func energy(_ s: Segment, massKg: Double, extra: Double) -> (all: Double, level: Double) {
        let e = level(speedKmh: s.speedKmh, massKg: massKg)
        let wheel = e.wheel * s.km
        let aux = max(e.aux + extra, 0) * s.km
        let levelKWh = wheel / driveEfficiency + aux
        let height = massKg * gravity * abs(s.climbM) / 3_600_000
        if s.climbM >= 0 { return ((wheel + height) / driveEfficiency + aux, levelKWh) }
        if height <= wheel { return ((wheel - height) / driveEfficiency + aux, levelKWh) }
        return (aux - (height - wheel) * recovery, levelKWh)
    }

    static func plan(_ route: [Segment], massKg: Double, extra: Double) -> Plan {
        let parts = route.map { energy($0, massKg: massKg, extra: extra) }
        return Plan(segments: route, energyKWh: parts.map(\.all), flatKWh: parts.map(\.level))
    }

    /// Planned energy up to `km` along the route, the last segment counted in part.
    static func planned(_ plan: Plan, upToKm km: Double) -> (all: Double, level: Double) {
        var left = km, all = 0.0, levelKWh = 0.0
        for i in plan.segments.indices {
            guard left > 0 else { break }
            let s = plan.segments[i]
            let share = s.km > 0 ? min(left / s.km, 1) : 1
            all += plan.energyKWh[i] * share
            levelKWh += plan.flatKWh[i] * share
            left -= s.km
        }
        return (all, levelKWh)
    }

    /// The forecast at one moment of the drive.
    /// - drivenKm: distance covered along the route so far.
    /// - usedKWh: energy taken from the battery since the start, nil when the car does not tell.
    /// - socNow: the charge now in %; usableKWh: the battery's usable energy.
    static func forecast(_ plan: Plan, drivenKm: Double, usedKWh: Double?, socNow: Double, usableKWh: Double) -> Result {
        let done = planned(plan, upToKm: drivenKm)
        let rest = plan.totalKWh - done.all
        let restLevel = plan.flatKWh.reduce(0, +) - done.level
        // Only compare once the planned part is large enough to say something.
        var weight = 0.0, ratio = 1.0
        if let usedKWh, drivenKm > 0, done.level >= 0.3 {
            weight = drivenKm / (drivenKm + halfWeightKm)
            // A stretch that went mostly downhill must not make the ratio explode.
            ratio = min(max(usedKWh / max(done.all, done.level * 0.3), 0.5), 2)
        }
        let factor = 1 + weight * (ratio - 1)
        let restKWh = rest * factor
        let spread = (0.15 * (1 - weight) + 0.03) * max(restLevel, 0) * factor
        let perKWh = 100 / max(usableKWh, 1)
        return Result(restKWh: restKWh, restLowKWh: restKWh - spread, restHighKWh: restKWh + spread,
                      soc: socNow - restKWh * perKWh,
                      socLow: socNow - (restKWh + spread) * perKWh,
                      socHigh: socNow - (restKWh - spread) * perKWh)
    }
}


/// A point of a route, in degrees.
struct RoutePoint: Codable, Hashable {
    var lat: Double
    var lon: Double
}

/// Turns a route line from a routing service into evenly spaced points, which get their heights
/// from an elevation service, and those into forecast segments. Also finds how far along the
/// route a position is. Android has the same in ArrivalForecast.kt (RouteProfile).
enum RouteProfile {
    static let earthRadiusM = 6_371_000.0

    /// Great-circle distance in metres.
    static func distanceM(_ a: RoutePoint, _ b: RoutePoint) -> Double {
        let rad = Double.pi / 180
        let dLat = (b.lat - a.lat) * rad, dLon = (b.lon - a.lon) * rad
        let h = sin(dLat / 2) * sin(dLat / 2) + cos(a.lat * rad) * cos(b.lat * rad) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * earthRadiusM * atan2(sqrt(h), sqrt(1 - h))
    }

    /// Spacing of the points: 200 m, wider on long routes so there are at most about 400 points.
    static func spacingM(totalM: Double) -> Double { max(200, totalM / 400) }

    /// Points every `spacingM` along the line plus its end, with the distance from the start in
    /// km and the speed of the stretch each lies on. `speeds` gives the speed of the stretch that
    /// starts at each point of `line`; nil means `defaultSpeedKmh` everywhere.
    static func resample(_ line: [RoutePoint], speeds: [Double]?, defaultSpeedKmh: Double,
                         spacingM: Double) -> (points: [RoutePoint], km: [Double], speeds: [Double]) {
        guard let first = line.first else { return ([], [], []) }
        func speed(_ i: Int) -> Double {
            guard let speeds, i < speeds.count, speeds[i] > 0 else { return defaultSpeedKmh }
            return speeds[i]
        }
        var points = [first], km = [0.0], out = [speed(0)]
        var travelled = 0.0, next = spacingM
        for i in 1..<max(line.count, 1) {
            let a = line[i - 1], b = line[i]
            let length = distanceM(a, b)
            guard length > 0 else { continue }
            while next <= travelled + length {
                let t = (next - travelled) / length
                points.append(RoutePoint(lat: a.lat + (b.lat - a.lat) * t, lon: a.lon + (b.lon - a.lon) * t))
                km.append(next / 1000)
                out.append(speed(i - 1))
                next += spacingM
            }
            travelled += length
        }
        if travelled > (km.last ?? 0) * 1000 + 1, let last = line.last {
            points.append(last)
            km.append(travelled / 1000)
            out.append(speed(line.count - 2))
        }
        return (points, km, out)
    }

    /// Heights without the elevation model's spikes (a bridge, a slope beside the road: the
    /// median of five points) and evened out over five points, so small steps do not add up to
    /// climbs that are not there.
    static func smooth(_ heights: [Double]) -> [Double] {
        let median = heights.indices.map { i -> Double in
            let lo = max(0, i - 2), hi = min(heights.count - 1, i + 2)
            let sorted = heights[lo...hi].sorted()
            return sorted.count % 2 == 1 ? sorted[sorted.count / 2] : (sorted[sorted.count / 2 - 1] + sorted[sorted.count / 2]) / 2
        }
        return median.indices.map { i in
            let lo = max(0, i - 2), hi = min(median.count - 1, i + 2)
            var sum = 0.0
            for j in lo...hi { sum += median[j] }
            return sum / Double(hi - lo + 1)
        }
    }

    /// One segment between each two neighbouring points.
    static func segments(km: [Double], heights: [Double], speeds: [Double]) -> [ArrivalForecast.Segment] {
        guard km.count > 1, heights.count == km.count, speeds.count == km.count else { return [] }
        return (1..<km.count).map { i in
            ArrivalForecast.Segment(km: km[i] - km[i - 1], climbM: heights[i] - heights[i - 1], speedKmh: speeds[i - 1])
        }
    }

    /// Metres up and down along the heights.
    static func climb(_ heights: [Double]) -> (up: Double, down: Double) {
        var up = 0.0, down = 0.0
        for (a, b) in zip(heights, heights.dropFirst()) {
            if b > a { up += b - a } else { down += a - b }
        }
        return (up, down)
    }

    /// The points whose heights are asked for when several routes are planned at once.
    struct HeightRequest {
        var asked: [RoutePoint]
        /// For each route and point: its place in `asked`, or nil.
        var index: [[Int?]]
        /// For each route and point: where it lies on the first route (km), if it does.
        var onFirst: [[Double?]]
    }

    /// The elevation service counts every point, so few are asked for: a point of another route
    /// that lies on the first one (within 30 m) takes the first route's height there, and when more
    /// than `limit` points are left, only every n-th of each stretch is asked for, plus its end.
    static func heightRequest(points: [[RoutePoint]], km: [[Double]], limit: Int) -> HeightRequest {
        let onFirst: [[Double?]] = points.indices.map { r in
            guard r > 0 else { return Array(repeating: nil, count: points[r].count) }
            return points[r].map { p in
                let at = progress(p, points: points[0], km: km[0])
                return at.offM <= 30 ? at.km : nil
            }
        }
        // Stretches of neighbouring points that need their own height.
        var runs: [(route: Int, from: Int, to: Int)] = []
        for r in points.indices {
            var start: Int?
            for i in points[r].indices {
                if onFirst[r][i] == nil {
                    if start == nil { start = i }
                } else if let s = start {
                    runs.append((r, s, i - 1))
                    start = nil
                }
            }
            if let s = start { runs.append((r, s, points[r].count - 1)) }
        }
        func pick(_ step: Int) -> [(Int, Int)] {
            runs.flatMap { run -> [(Int, Int)] in
                var out = Array(stride(from: run.from, through: run.to, by: step)).map { (run.route, $0) }
                if out.last?.1 != run.to { out.append((run.route, run.to)) }
                return out
            }
        }
        var step = 1, chosen = pick(1)
        while chosen.count > limit, step < 1000 {
            step += 1
            chosen = pick(step)
        }
        var index = points.map { [Int?](repeating: nil, count: $0.count) }
        var asked: [RoutePoint] = []
        for (r, i) in chosen {
            index[r][i] = asked.count
            asked.append(points[r][i])
        }
        return HeightRequest(asked: asked, index: index, onFirst: onFirst)
    }

    /// The heights of every route from the answers to a height request: asked points have theirs,
    /// points on the first route take its height there, the others follow linearly along the route.
    static func heights(_ request: HeightRequest, km: [[Double]], answers: [Double]) -> [[Double]] {
        var out: [[Double]] = []
        for r in km.indices {
            let known: [Double?] = km[r].indices.map { i in
                if let a = request.index[r][i], a < answers.count { return answers[a] }
                if r > 0, let at = request.onFirst[r][i], let first = out.first { return value(at, km: km[0], values: first) }
                return nil
            }
            out.append(filled(known, km: km[r]))
        }
        return out
    }

    /// The value at `at` km, linear between the neighbouring points.
    static func value(_ at: Double, km: [Double], values: [Double]) -> Double {
        guard let first = km.first, let last = km.last, !values.isEmpty else { return 0 }
        if at <= first { return values[0] }
        if at >= last { return values[values.count - 1] }
        var lo = 0, hi = km.count - 1
        while hi - lo > 1 {
            let mid = (lo + hi) / 2
            if km[mid] <= at { lo = mid } else { hi = mid }
        }
        let t = km[hi] > km[lo] ? (at - km[lo]) / (km[hi] - km[lo]) : 0
        return values[lo] + t * (values[hi] - values[lo])
    }

    /// Missing values linear between the known neighbours along the route; before the first and
    /// after the last known one the nearest known value.
    static func filled(_ known: [Double?], km: [Double]) -> [Double] {
        let have = known.indices.filter { known[$0] != nil }
        guard let firstKnown = have.first, let lastKnown = have.last else { return Array(repeating: 0, count: known.count) }
        var out = [Double](repeating: 0, count: known.count)
        var prev = firstKnown
        for i in known.indices {
            if let v = known[i] {
                out[i] = v
                prev = i
            } else if i < firstKnown {
                out[i] = known[firstKnown]!
            } else if i > lastKnown {
                out[i] = known[lastKnown]!
            } else {
                let next = have.first { $0 > i }!
                let t = km[next] > km[prev] ? (km[i] - km[prev]) / (km[next] - km[prev]) : 0
                out[i] = known[prev]! + t * (known[next]! - known[prev]!)
            }
        }
        return out
    }

    /// How far along the route `position` is (km) and how far it is from the route (m).
    static func progress(_ position: RoutePoint, points: [RoutePoint], km: [Double]) -> (km: Double, offM: Double) {
        guard !points.isEmpty, points.count == km.count else { return (0, .infinity) }
        var nearest = 0, best = Double.infinity
        for (i, p) in points.enumerated() {
            let d = distanceM(position, p)
            if d < best { best = d; nearest = i }
        }
        var result = (km: km[nearest], offM: best)
        // Closer still on the stretch before or after the nearest point, in a flat local frame.
        let rad = Double.pi / 180
        let scale = cos(position.lat * rad) * earthRadiusM * rad
        for j in [nearest - 1, nearest] where j >= 0 && j + 1 < points.count {
            let a = points[j], b = points[j + 1]
            let bx = (b.lon - a.lon) * scale, by = (b.lat - a.lat) * earthRadiusM * rad
            let px = (position.lon - a.lon) * scale, py = (position.lat - a.lat) * earthRadiusM * rad
            let length2 = bx * bx + by * by
            guard length2 > 0 else { continue }
            let t = min(max((px * bx + py * by) / length2, 0), 1)
            let dx = px - t * bx, dy = py - t * by
            let d = sqrt(dx * dx + dy * dy)
            if d < result.offM { result = (km[j] + t * (km[j + 1] - km[j]), d) }
        }
        return result
    }
}
