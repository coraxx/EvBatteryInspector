import CoreMotion
import Foundation

/// Height change during a session from the phone's barometer: no location, no GPS. Only runs
/// when the user turned on "Record altitude"; iOS asks once for Motion & Fitness access.
@MainActor
final class Altimeter {
    enum Access { case unavailable, notAsked, allowed, denied }

    static var access: Access {
        guard CMAltimeter.isRelativeAltitudeAvailable() else { return .unavailable }
        switch CMAltimeter.authorizationStatus() {
        case .notDetermined: return .notAsked
        case .authorized: return .allowed
        default: return .denied
        }
    }

    private let altimeter = CMAltimeter()
    private var running = false
    /// Metres above the point where `start()` was called; nil until the first reading.
    private(set) var metres: Double?
    /// Called once the user answered the access question (or it failed).
    var onAccessChange: (() -> Void)?

    func start() {
        guard !running, CMAltimeter.isRelativeAltitudeAvailable() else { return }
        running = true
        metres = nil
        altimeter.startRelativeAltitudeUpdates(to: .main) { [weak self] data, error in
            MainActor.assumeIsolated {
                guard let self else { return }
                if let data {
                    self.metres = data.relativeAltitude.doubleValue
                } else if error != nil {
                    self.stop()
                }
                self.onAccessChange?()
            }
        }
    }

    func stop() {
        guard running else { return }
        altimeter.stopRelativeAltitudeUpdates()
        running = false
        metres = nil
    }
}
