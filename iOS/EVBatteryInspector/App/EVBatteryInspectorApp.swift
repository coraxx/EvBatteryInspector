import SwiftUI

@main
struct EVBatteryInspectorApp: App {
    @State private var model = AppModel.shared

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .preferredColorScheme(.dark)
                .tint(Theme.accent)
                .onAppear {
                    // Lets screenshots and UI checks start straight in demo mode.
                    if ProcessInfo.processInfo.arguments.contains("-demo") { model.start(demo: true) }
                }
        }
    }
}

enum Theme {
    static let accent = Color(red: 0.30, green: 0.88, blue: 0.66)
    static let background = Color(red: 0.045, green: 0.05, blue: 0.065)
    static let card = Color(red: 0.10, green: 0.11, blue: 0.135)
    static let low = Color(red: 0.25, green: 0.55, blue: 1.0)
    static let high = Color(red: 1.0, green: 0.62, blue: 0.22)
    static let neutral = Color(red: 0.24, green: 0.26, blue: 0.31)
    static let cool = Color(red: 0.16, green: 0.62, blue: 0.72)
    static let hot = Color(red: 0.96, green: 0.33, blue: 0.30)
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @State private var tab = 0

    var body: some View {
        TabView(selection: $tab) {
            Tab(L.tabOverview, systemImage: "square.grid.3x3.fill", value: 0) {
                OverviewView(showConnection: { tab = 3 })
            }
            Tab(L.tabDetails, systemImage: "list.bullet.rectangle", value: 1) {
                DetailsView()
            }
            Tab(L.tabTrend, systemImage: "chart.line.uptrend.xyaxis", value: 4) {
                TrendView()
            }
            Tab(L.tabRecordings, systemImage: "record.circle", value: 2) {
                RecordingsView()
            }
            Tab(L.connectionTitle, systemImage: "dot.radiowaves.left.and.right", value: 3) {
                ConnectionView()
            }
        }
    }
}

/// Rounded dark panel used for every block of content.
struct Card<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        content
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.card, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
    }
}

/// System share sheet for a file on disk.
struct ShareSheet: UIViewControllerRepresentable {
    let urls: [URL]

    init(url: URL) { urls = [url] }
    init(urls: [URL]) { self.urls = urls }

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: urls, applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

extension URL: @retroactive Identifiable {
    public var id: String { absoluteString }
}

/// Several files for one share sheet.
struct SharedFiles: Identifiable {
    let id = UUID()
    let urls: [URL]
}
