import CoreLocation
import Foundation
import MapKit
import Observation

/// "Arrival forecast" (opt-in): the user picks a destination, Apple's routes and the heights along
/// them from Open-Meteo give a plan for each, and the charge on arrival is worked out while driving.
/// Up to three suggested routes: the first is used, the others can be picked instead. The location
/// is only used while a destination is set (also in the background, with iOS's blue indicator) or
/// while "Record position" records a drive. When the car leaves the route, it changes to another
/// suggested route it is on, or a new one is worked out from where it is (without alternatives).
/// What is sent where is listed in PRIVACY.md: the search text and the route request go to Apple,
/// the routes' points to api.open-meteo.com for their heights.
@MainActor
@Observable
final class TripPlanner {
    enum State: Equatable {
        case none
        case routing
        case failed(String)
        case ready
    }

    /// One suggested route: evenly spaced points with their distance from the start and height,
    /// the duration and the energy plan.
    struct Route {
        var points: [RoutePoint]
        var km: [Double]
        var heights: [Double]
        var minutes: Double
        var plan: ArrivalForecast.Plan
        var totalKm: Double { km.last ?? 0 }
    }

    /// The opt-in. Turning it off drops the destination and stops the location.
    var enabled: Bool = UserDefaults.standard.bool(forKey: "arrivalForecast") {
        didSet {
            UserDefaults.standard.set(enabled, forKey: "arrivalForecast")
            if enabled { location.requestAccess() } else { clear() }
        }
    }
    private(set) var access = LocationReader.access
    private(set) var state: State = .none
    private(set) var destination: String?
    /// The suggested routes; `chosen` is the one the forecast follows.
    private(set) var routes: [Route] = []
    private(set) var chosen = 0
    private(set) var drivenKm: Double = 0
    private(set) var result: ArrivalForecast.Result?
    /// A new route is being worked out after the car left the old one.
    private(set) var rerouting = false
    /// The charge when the route was planned, and the battery's usable energy: the planned
    /// arrival of every suggested route is worked out from them.
    private(set) var startSoc: Double?
    private(set) var usableKWh: Double?

    private var route: Route? { routes.indices.contains(chosen) ? routes[chosen] : nil }
    var points: [RoutePoint] { route?.points ?? [] }
    var km: [Double] { route?.km ?? [] }
    var heights: [Double] { route?.heights ?? [] }
    var minutes: Double { route?.minutes ?? 0 }
    var climb: (up: Double, down: Double) { RouteProfile.climb(heights) }
    var totalKm: Double { km.last ?? 0 }
    var remainingKm: Double { max(totalKm - drivenKm, 0) }
    /// The last position, for recordings with "Record position" on.
    var lastFix: CLLocation? { location.last }
    /// A failed route can be tried again without searching for the destination again.
    var canRetry: Bool { target != nil }

    @ObservationIgnored private let location = LocationReader()
    @ObservationIgnored private var startEnergy: Double?
    @ObservationIgnored private var lastReading: BatterySnapshot?
    @ObservationIgnored private var routeTask: Task<Void, Never>?
    @ObservationIgnored private var target: (item: MKMapItem, history: [ArrivalForecast.PastDrive], massKg: Double)?
    /// Apple's routes of the last try, kept for a few minutes: when only the heights failed, trying
    /// again does not ask Apple again.
    @ObservationIgnored private var found: (routes: [AppleRoute.Route], at: Date)?
    @ObservationIgnored private var offRoute = 0
    @ObservationIgnored private var lastReroute = Date.distantPast
    /// Positions wanted for a recording, with or without a destination.
    @ObservationIgnored private var keep = false

    init() {
        location.onAccessChange = { [weak self] in
            self?.access = LocationReader.access
            self?.updateLocation()
        }
        location.onLocation = { [weak self] in self?.moved(to: $0) }
    }

    func refreshAccess() {
        access = LocationReader.access
        updateLocation()
    }

    func requestAccess() { location.requestAccess() }

    /// Keeps the location running for a recording ("Record position"), also without a destination.
    func keepPosition(_ on: Bool) {
        guard on != keep else { return }
        keep = on
        updateLocation()
    }

    private func updateLocation() {
        if state == .ready || keep { location.start() } else { location.stop() }
    }

    /// Works out the routes to a place found by the search, from where the phone is now.
    func go(to item: MKMapItem, name: String, history: [ArrivalForecast.PastDrive], massKg: Double) {
        routeTask?.cancel()
        clear()
        destination = name
        target = (item, history, massKg)
        plan()
    }

    /// Tries a failed route again: only the heights when Apple's routes are still fresh.
    func retry() {
        guard canRetry, state != .routing else { return }
        routeTask?.cancel()
        plan()
    }

    private func plan() {
        state = .routing
        routeTask = Task { [weak self] in
            guard let self, let target else { return }
            do {
                if let f = found, Date().timeIntervalSince(f.at) > 300 { found = nil }
                let suggested: [AppleRoute.Route]
                if let f = found {
                    suggested = f.routes
                } else {
                    let here = try await location.current()
                    suggested = try await AppleRoute.find(from: here.coordinate, to: target.item, alternatives: true)
                    found = (suggested, Date())
                }
                try await use(suggested)
                found = nil
                updateLocation()
            } catch is CancellationError {
                return
            } catch {
                state = .failed(error.localizedDescription)
            }
        }
    }

    /// The heights and plans of Apple's routes; the forecast starts again from the charge at the
    /// next reading. One height request for all of them (`RouteProfile.heightRequest`).
    private func use(_ suggested: [AppleRoute.Route]) async throws {
        guard let target else { throw CancellationError() }
        let extra = ArrivalForecast.calibration(target.history, massKg: target.massKg)
        let lines = suggested.map { route in
            var total = 0.0
            for (a, b) in zip(route.line, route.line.dropFirst()) { total += RouteProfile.distanceM(a, b) }
            return RouteProfile.resample(route.line, speeds: nil, defaultSpeedKmh: route.speedKmh,
                                         spacingM: RouteProfile.spacingM(totalM: total))
        }
        let request = RouteProfile.heightRequest(points: lines.map(\.points), km: lines.map(\.km), limit: Elevation.limit)
        let answers: [Double]
        do {
            answers = try await Elevation.heights(request.asked)
        } catch is Elevation.Busy {
            throw Elevation.Busy()
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            // A passing hiccup of the service: once more after a moment.
            try await Task.sleep(for: .seconds(2))
            answers = try await Elevation.heights(request.asked)
        }
        try Task.checkCancellation()
        let all = RouteProfile.heights(request, km: lines.map(\.km), answers: answers)
        routes = lines.indices.map { i in
            let heights = RouteProfile.smooth(all[i])
            let plan = ArrivalForecast.plan(RouteProfile.segments(km: lines[i].km, heights: heights, speeds: lines[i].speeds),
                                            massKg: target.massKg, extra: extra)
            return Route(points: lines[i].points, km: lines[i].km, heights: heights, minutes: suggested[i].seconds / 60, plan: plan)
        }
        chosen = 0
        drivenKm = 0
        startSoc = nil
        startEnergy = nil
        result = nil
        offRoute = 0
        state = .ready
        if let s = lastReading, let usableKWh { update(s, usableKWh: usableKWh) }
    }

    /// Follows another of the suggested routes. All start at the same place, so the energy used
    /// since then still counts; the distance driven is taken from where the car is on it.
    func choose(_ index: Int) {
        guard routes.indices.contains(index), index != chosen else { return }
        chosen = index
        offRoute = 0
        drivenKm = 0
        if let p = location.last {
            let at = RouteProfile.progress(RoutePoint(lat: p.coordinate.latitude, lon: p.coordinate.longitude),
                                           points: points, km: km)
            if at.offM < 300 { drivenKm = at.km }
        }
        if let s = lastReading, let usableKWh { update(s, usableKWh: usableKWh) } else { result = nil }
    }

    /// The charge on arrival planned for a suggested route, from the charge when it was planned.
    func plannedSoc(_ index: Int) -> Double? {
        guard routes.indices.contains(index), let startSoc, let usableKWh else { return nil }
        return ArrivalForecast.forecast(routes[index].plan, drivenKm: 0, usedKWh: nil, socNow: startSoc, usableKWh: usableKWh).soc
    }

    /// The car left the route: a new one from here, at most once a minute, without alternatives.
    /// The old one stays on screen until the new one is there, and stays if there is none.
    private func reroute(from position: CLLocation) {
        guard !rerouting, Date().timeIntervalSince(lastReroute) > 60, let target else { return }
        rerouting = true
        lastReroute = Date()
        routeTask = Task { [weak self] in
            guard let self else { return }
            if let r = try? await AppleRoute.find(from: position.coordinate, to: target.item, alternatives: false) {
                try? await use(r)
            }
            rerouting = false
        }
    }

    /// Drops the destination and stops the location.
    func clear() {
        routeTask?.cancel()
        routeTask = nil
        location.cancelWaiting()
        target = nil
        found = nil
        rerouting = false
        offRoute = 0
        lastReroute = .distantPast
        state = .none
        destination = nil
        routes = []
        chosen = 0
        result = nil
        startSoc = nil
        startEnergy = nil
        drivenKm = 0
        updateLocation()
    }

    /// A new reading from the car: the forecast follows the charge and the energy used since the
    /// route was planned.
    func update(_ s: BatterySnapshot, usableKWh: Double) {
        lastReading = s
        if self.usableKWh != usableKWh { self.usableKWh = usableKWh }
        guard let plan = route?.plan, let soc = s.socDisplay ?? s.soc else { return }
        if startSoc == nil {
            startSoc = soc
            startEnergy = s.energyRemainingKWh
        }
        var used: Double?
        if let start = startEnergy, let now = s.energyRemainingKWh {
            used = start - now
        } else if let start = startSoc {
            used = (start - soc) / 100 * usableKWh
        }
        result = ArrivalForecast.forecast(plan, drivenKm: drivenKm, usedKWh: used, socNow: soc, usableKWh: usableKWh)
    }

    private func moved(to position: CLLocation) {
        guard state == .ready, position.horizontalAccuracy >= 0, position.horizontalAccuracy < 100 else { return }
        let here = RoutePoint(lat: position.coordinate.latitude, lon: position.coordinate.longitude)
        let at = RouteProfile.progress(here, points: points, km: km)
        // Never backwards by more than a little: a wrong fix near a hairpin must not undo the drive.
        if at.offM < 300, at.km > drivenKm - 0.3 { drivenKm = max(drivenKm, at.km) }
        // Three fixes in a row more than 150 m away: the car took another way.
        offRoute = at.offM > ArrivalForecast.offRouteM ? offRoute + 1 : 0
        guard offRoute >= 3, remainingKm > 0.5 else { return }
        // On one of the other suggested routes: follow that one instead of asking for a new route.
        if let other = routes.indices.first(where: {
            $0 != chosen && RouteProfile.progress(here, points: routes[$0].points, km: routes[$0].km).offM <= ArrivalForecast.offRouteM
        }) {
            choose(other)
        } else {
            reroute(from: position)
        }
    }
}

/// The phone's position, only while a destination is set or a drive records it. iOS asks once
/// ("while using the app"); started in the foreground, it goes on in the background with the blue
/// indicator, so the forecast follows the drive with the screen off.
@MainActor
final class LocationReader: NSObject, CLLocationManagerDelegate {
    enum Access { case notAsked, allowed, denied }

    static var access: Access {
        switch CLLocationManager().authorizationStatus {
        case .notDetermined: .notAsked
        case .authorizedWhenInUse, .authorizedAlways: .allowed
        default: .denied
        }
    }

    var onLocation: ((CLLocation) -> Void)?
    var onAccessChange: (() -> Void)?
    private let manager = CLLocationManager()
    private var running = false
    /// The last good fix while running.
    private(set) var last: CLLocation?
    private var waiting: [CheckedContinuation<CLLocation, Error>] = []

    struct NoLocation: LocalizedError {
        var errorDescription: String? { L.tripNoLocation }
    }

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
        manager.distanceFilter = 25
        manager.activityType = .automotiveNavigation
        manager.pausesLocationUpdatesAutomatically = false
    }

    func requestAccess() {
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
    }

    func start() {
        guard !running, LocationReader.access == .allowed else { return }
        running = true
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.startUpdatingLocation()
    }

    func stop() {
        guard running else { return }
        running = false
        last = nil
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
    }

    /// Ends a wait for the position (the destination was dropped).
    func cancelWaiting() {
        for c in waiting { c.resume(throwing: CancellationError()) }
        waiting = []
    }

    /// The position now, or an error after 20 seconds without one.
    func current() async throws -> CLLocation {
        if let fix = manager.location, -fix.timestamp.timeIntervalSinceNow < 30, fix.horizontalAccuracy < 200 { return fix }
        guard manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways else {
            requestAccess()
            throw NoLocation()
        }
        let timeout = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 20_000_000_000)
            self?.fail(NoLocation())
        }
        defer { timeout.cancel() }
        return try await withCheckedThrowingContinuation { continuation in
            waiting.append(continuation)
            manager.requestLocation()
        }
    }

    private func fail(_ error: Error) {
        for c in waiting { c.resume(throwing: error) }
        waiting = []
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let last = locations.last else { return }
        MainActor.assumeIsolated {
            for c in waiting { c.resume(returning: last) }
            waiting = []
            guard running else { return }
            if last.horizontalAccuracy >= 0, last.horizontalAccuracy < 100 { self.last = last }
            onLocation?(last)
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        MainActor.assumeIsolated {
            // "Unknown" only means no fix yet; it keeps trying.
            if (error as? CLError)?.code != .locationUnknown { fail(NoLocation()) }
        }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        MainActor.assumeIsolated { onAccessChange?() }
    }
}

/// Apple's routes between two places: their line, average speed and duration. With alternatives,
/// up to three, the best first.
enum AppleRoute {
    struct Route {
        var line: [RoutePoint]
        var speedKmh: Double
        var seconds: Double
    }

    struct NoRoute: LocalizedError {
        var errorDescription: String? { L.tripNoRoute }
    }

    static func find(from start: CLLocationCoordinate2D, to item: MKMapItem, alternatives: Bool) async throws -> [Route] {
        let request = MKDirections.Request()
        if #available(iOS 26, *) {
            request.source = MKMapItem(location: CLLocation(latitude: start.latitude, longitude: start.longitude), address: nil)
        } else {
            request.source = MKMapItem(placemark: MKPlacemark(coordinate: start))
        }
        request.destination = item
        request.transportType = .automobile
        request.requestsAlternateRoutes = alternatives
        let routes = try await MKDirections(request: request).calculate().routes
            .filter { $0.expectedTravelTime > 0 && $0.polyline.pointCount > 1 }
            .prefix(alternatives ? 3 : 1)
            .map { route in
                let polyline = route.polyline
                var coordinates = [CLLocationCoordinate2D](repeating: kCLLocationCoordinate2DInvalid, count: polyline.pointCount)
                polyline.getCoordinates(&coordinates, range: NSRange(location: 0, length: polyline.pointCount))
                return Route(line: coordinates.map { RoutePoint(lat: $0.latitude, lon: $0.longitude) },
                             speedKmh: route.distance / route.expectedTravelTime * 3.6, seconds: route.expectedTravelTime)
            }
        guard !routes.isEmpty else { throw NoRoute() }
        return Array(routes)
    }
}

/// Heights along the route from Open-Meteo's elevation service (Copernicus DEM, CC BY 4.0).
/// 100 points per request; nothing but the points is sent, with a fixed user agent. Every point
/// counts as one call against the free limit (about 600 a minute, 10,000 a day).
enum Elevation {
    static let endpoint = "https://api.open-meteo.com/v1/elevation"

    /// Points asked for at most per route plan: the service allows about 600 a minute.
    static let limit = 500

    struct Failure: LocalizedError {
        var errorDescription: String? { L.tripNoHeights }
    }

    /// Too many points in the last minute: trying again right away does not help.
    struct Busy: LocalizedError {
        var errorDescription: String? { L.tripHeightsBusy }
    }

    static func heights(_ points: [RoutePoint]) async throws -> [Double] {
        let session = URLSession(configuration: .ephemeral)
        defer { session.finishTasksAndInvalidate() }
        var heights: [Double] = []
        for start in stride(from: 0, to: points.count, by: 100) {
            let chunk = points[start..<min(start + 100, points.count)]
            var parts = URLComponents(string: endpoint)!
            parts.queryItems = [
                URLQueryItem(name: "latitude", value: chunk.map { String(format: "%.5f", $0.lat) }.joined(separator: ",")),
                URLQueryItem(name: "longitude", value: chunk.map { String(format: "%.5f", $0.lon) }.joined(separator: ",")),
            ]
            var request = URLRequest(url: parts.url!, timeoutInterval: 20)
            request.setValue("EVBatteryInspector/\(ReportRunner.appVersion) (iOS)", forHTTPHeaderField: "User-Agent")
            let (data, response) = try await session.data(for: request)
            if (response as? HTTPURLResponse)?.statusCode == 429 { throw Busy() }
            guard (response as? HTTPURLResponse)?.statusCode == 200,
                  let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let values = json["elevation"] as? [Double], values.count == chunk.count else { throw Failure() }
            heights += values
        }
        return heights
    }
}

/// Suggestions while typing a destination, from Apple's search.
@MainActor
@Observable
final class PlaceSearch: NSObject, MKLocalSearchCompleterDelegate {
    var query = "" {
        didSet { completer.queryFragment = query }
    }
    private(set) var results: [MKLocalSearchCompletion] = []
    @ObservationIgnored private let completer = MKLocalSearchCompleter()

    override init() {
        super.init()
        completer.delegate = self
        completer.resultTypes = [.address, .pointOfInterest]
    }

    /// The place behind a suggestion.
    func item(for completion: MKLocalSearchCompletion) async -> MKMapItem? {
        try? await MKLocalSearch(request: MKLocalSearch.Request(completion: completion)).start().mapItems.first
    }

    nonisolated func completerDidUpdateResults(_ completer: MKLocalSearchCompleter) {
        MainActor.assumeIsolated { results = Array(completer.results.prefix(8)) }
    }

    nonisolated func completer(_ completer: MKLocalSearchCompleter, didFailWithError error: Error) {
        MainActor.assumeIsolated { results = [] }
    }
}
