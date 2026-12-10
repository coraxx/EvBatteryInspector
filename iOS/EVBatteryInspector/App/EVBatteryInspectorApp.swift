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
    /// Worth watching, not yet a problem.
    static let watch = Color(red: 1.0, green: 0.84, blue: 0.04)
}

/// The tabs, in the order of the tab bar. The raw value is the tab's selection value.
enum AppTab: Int, CaseIterable {
    case overview = 0, details = 1, trend = 4, recordings = 2, connection = 3

    static let order: [AppTab] = [.overview, .details, .trend, .recordings, .connection]

    var title: String {
        switch self {
        case .overview: L.tabOverview
        case .details: L.tabDetails
        case .trend: L.tabTrend
        case .recordings: L.tabRecordings
        case .connection: L.connectionTitle
        }
    }

    var icon: String {
        switch self {
        case .overview: "square.grid.3x3.fill"
        case .details: "list.bullet.rectangle"
        case .trend: "chart.line.uptrend.xyaxis"
        case .recordings: "record.circle"
        case .connection: "dot.radiowaves.left.and.right"
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @State private var tab = AppTab.overview.rawValue
    /// A backup opened from another app (Files, Mail, AirDrop), waiting for the user's yes.
    @State private var openedBackup: URL?
    @State private var openMessage: String?

    var body: some View {
        @Bindable var model = model
        TabView(selection: $tab) {
            Tab(value: AppTab.overview.rawValue) {
                OverviewView(showConnection: { tab = AppTab.connection.rawValue })
            } label: { tabLabel(.overview) }
            Tab(value: AppTab.details.rawValue) {
                DetailsView()
            } label: { tabLabel(.details) }
            Tab(value: AppTab.trend.rawValue) {
                TrendView()
            } label: { tabLabel(.trend) }
            Tab(value: AppTab.recordings.rawValue) {
                RecordingsView()
            } label: { tabLabel(.recordings) }
            Tab(value: AppTab.connection.rawValue) {
                ConnectionView()
            } label: { tabLabel(.connection) }
        }
        // No sidebar: SwiftUI gives it the same labels as the bar, so with icon-only tabs it
        // would show icons only as well. Each screen names itself in its large title.
        .tabViewStyle(.tabBarOnly)
        .fullScreenCover(isPresented: $model.showTour, onDismiss: { model.tourSeen = true }) {
            TourView(showOverview: { tab = AppTab.overview.rawValue })
        }
        .onOpenURL(perform: open)
        .confirmationDialog(L.backupRestoreAsk, isPresented: Binding(get: { openedBackup != nil }, set: { if !$0 { openedBackup = nil } }),
                            titleVisibility: .visible, presenting: openedBackup) { url in
            Button(L.backupRestore) { Task { await restore(url) } }
            Button(L.commonCancel, role: .cancel) { removeInboxCopy(url) }
        }
        .alert(openMessage ?? "", isPresented: Binding(get: { openMessage != nil }, set: { if !$0 { openMessage = nil } })) {
            Button(L.commonOk) {}
        }
    }

    /// A backup or a shared recording opened from another app.
    private func open(_ url: URL) {
        guard url.isFileURL else { return }
        switch url.pathExtension.lowercased() {
        case Backup.fileExtension, "zip":
            if model.carSessionRunning {
                openMessage = L.backupDisconnectFirst
                removeInboxCopy(url)
            } else {
                openedBackup = url
            }
        case "jsonl":
            let imported = Backup.importRecordings([url], model: model)
            removeInboxCopy(url)
            tab = AppTab.recordings.rawValue
            openMessage = imported > 0 ? L.recImported(imported, 1) : L.recImportSkipped
        default:
            openMessage = L.openUnknown
        }
    }

    private func restore(_ url: URL) async {
        defer { removeInboxCopy(url) }
        do {
            let done = try await Backup.restore(from: url, model: model)
            openMessage = L.backupRestored(done.vehicles, done.recordings)
        } catch Backup.Failure.newer {
            openMessage = L.backupNewer
        } catch {
            openMessage = L.backupInvalid
        }
    }

    /// Files handed over as a copy land in Documents/Inbox, which the Files app shows; they go once read.
    private func removeInboxCopy(_ url: URL) {
        let inbox = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Inbox", isDirectory: true).standardizedFileURL.path
        if url.standardizedFileURL.path.hasPrefix(inbox + "/") { try? FileManager.default.removeItem(at: url) }
    }

    /// The iPad's tab bar at the top has a fixed width; with five German titles it would scroll,
    /// so there the tabs show their icon only. VoiceOver still reads the titles.
    @ViewBuilder
    private func tabLabel(_ tab: AppTab) -> some View {
        if UIDevice.current.userInterfaceIdiom == .pad {
            Label(tab.title, systemImage: tab.icon).labelStyle(.iconOnly)
        } else {
            Label(tab.title, systemImage: tab.icon)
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

/// Window widths from which a screen shows its iPad layout: cards side by side instead of one
/// column. Phones never reach it; an iPad in Slide Over or a narrow Split View stays below it.
enum Layout {
    static let wide: CGFloat = 700
}

extension View {
    /// Writes the view's width into `width`, for layouts that change with the window size.
    func readWidth(_ width: Binding<CGFloat>) -> some View {
        onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width.wrappedValue = $0 }
    }
}

/// Keeps a list at a readable width on wide windows (iPad); on the iPhone it changes nothing.
struct ReadableWidth: ViewModifier {
    static let maxWidth: CGFloat = 720
    @State private var width: CGFloat = 0

    func body(content: Content) -> some View {
        // Narrower windows keep the list's own margins: any value here, even 0, would replace them.
        Group {
            if width > Self.maxWidth + 80 {
                content.contentMargins(.horizontal, (width - Self.maxWidth) / 2, for: .scrollContent)
            } else {
                content
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    }
}

extension View {
    func readableWidth() -> some View { modifier(ReadableWidth()) }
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
