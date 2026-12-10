import Foundation

/// Rough forecast of the charge left on arrival, from the route's length, speed and climbs, the
/// car's mass and how much the car used on its last drives. During the drive the energy measured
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
    static let defaultMassKg = 1800.0
    // A typical car; how much the user's car differs is learned from its drives (calibration).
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

    /// How much this car uses compared with the plain physics, from the last 10 drives of at least
    /// 5 km. 1 until there are 20 km together; kept between 0.6 and 1.8.
    static func calibration(_ drives: [PastDrive], massKg: Double) -> Double {
        let usable = drives.filter { $0.km >= 5 && $0.kWh > 0 && $0.hours > 0 }.suffix(10)
        let km = usable.reduce(0) { $0 + $1.km }
        guard km >= 20 else { return 1 }
        var predicted = 0.0, measured = 0.0
        for d in usable {
            let e = level(speedKmh: d.km / d.hours, massKg: massKg)
            predicted += d.km * (e.wheel / driveEfficiency + e.aux)
            measured += d.kWh
        }
        return min(max(measured / predicted, 0.6), 1.8)
    }

    /// Battery energy of one segment in kWh; negative when a descent gives back more than the
    /// stretch costs. Going down, gravity first pays for rolling and air; only the rest is recovered.
    static func energy(_ s: Segment, massKg: Double, factor: Double) -> (all: Double, level: Double) {
        let e = level(speedKmh: s.speedKmh, massKg: massKg)
        let wheel = e.wheel * s.km * factor
        let aux = e.aux * s.km * factor
        let levelKWh = wheel / driveEfficiency + aux
        let height = massKg * gravity * abs(s.climbM) / 3_600_000
        if s.climbM >= 0 { return ((wheel + height) / driveEfficiency + aux, levelKWh) }
        if height <= wheel { return ((wheel - height) / driveEfficiency + aux, levelKWh) }
        return (aux - (height - wheel) * recovery, levelKWh)
    }

    static func plan(_ route: [Segment], massKg: Double, factor: Double) -> Plan {
        let parts = route.map { energy($0, massKg: massKg, factor: factor) }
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

