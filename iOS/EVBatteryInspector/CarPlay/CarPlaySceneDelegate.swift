import CarPlay
import UIKit

/// Entry point for the car screen. The phone and the car share one `AppModel`, so a session
/// started on either side shows up on both.
final class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    private var dashboard: CarDashboard?
    private var interface: CPInterfaceController?

    func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                  didConnect interfaceController: CPInterfaceController) {
        interface = interfaceController
        let dashboard = CarDashboard(interface: interfaceController, model: AppModel.shared,
                                     dark: isDark(scene.contentStyle))
        self.dashboard = dashboard
        dashboard.start()
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                  didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        dashboard?.stop()
        dashboard = nil
        interface = nil
    }

    func contentStyleDidChange(_ contentStyle: UIUserInterfaceStyle) {
        dashboard?.setDark(isDark(contentStyle))
    }

    /// The scene's style can be "unspecified"; then the car screen's own traits decide.
    /// Unknown counts as light, the CarPlay default.
    private func isDark(_ style: UIUserInterfaceStyle) -> Bool {
        switch style {
        case .dark: true
        case .light: false
        default: interface?.carTraitCollection.userInterfaceStyle == .dark
        }
    }
}
