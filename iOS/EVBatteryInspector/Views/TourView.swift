import SwiftUI

/// The app tour: a few pages, each showing where its feature lives with a small copy of the tab
/// bar (the matching tab lit) and the path to it in the app's own words. No pictures.
/// Shown once at the first start and again from Connection. Same pages as TourScreen.kt.
struct TourView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Switches the app to the overview, where the demo shows its values.
    let showOverview: () -> Void
    @State private var page = 0

    private struct Page {
        let icon: String
        let title: String
        let text: String
        /// The tabs lit in the small tab bar; empty shows no tab bar.
        var tabs: [AppTab] = []
        /// Where to tap, each one line from the tab inwards.
        var paths: [[String]] = []
    }

    private var pages: [Page] {
        [
            Page(icon: "bolt.car.fill", title: L.tourWelcomeTitle, text: L.tourWelcomeText),
            Page(icon: AppTab.connection.icon, title: L.tourConnectTitle, text: L.tourConnectText,
                 tabs: [.connection], paths: [[L.connectionTitle, L.connectionProfile, L.connectionAdapter, L.connectionConnect]]),
            Page(icon: AppTab.overview.icon, title: L.tourOverviewTitle, text: L.tourOverviewText,
                 tabs: [.overview], paths: [[L.tabOverview]]),
            Page(icon: AppTab.trend.icon, title: L.tourDetailsTitle, text: L.tourDetailsText,
                 tabs: [.details, .trend], paths: [[L.tabDetails], [L.tabTrend]]),
            Page(icon: "bolt.badge.clock", title: L.tourChargeTitle, text: L.tourChargeText,
                 tabs: [.overview, .recordings], paths: [[L.tabOverview, L.chargeModeStart], [L.tabRecordings]]),
            Page(icon: "lock.shield", title: L.tourPrivacyTitle, text: L.tourPrivacyText,
                 tabs: [.connection], paths: [[L.connectionTitle, L.connectionReport]]),
        ]
    }

    private var isLast: Bool { page == pages.count - 1 }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Spacer()
                Button(L.tourSkip) { finish() }
                    .opacity(isLast ? 0 : 1)
                    .disabled(isLast)
            }
            .padding(.horizontal, 20)
            .frame(height: 44)

            TabView(selection: $page) {
                ForEach(pages.indices, id: \.self) { i in
                    PageView(page: pages[i]).tag(i)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .always))
            .indexViewStyle(.page(backgroundDisplayMode: .always))

            VStack(spacing: 10) {
                Button {
                    if isLast { finish() } else { withAnimation { page += 1 } }
                } label: {
                    Text(isLast ? L.tourDone : L.tourNext)
                        .font(.headline)
                        .foregroundStyle(.black)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(Theme.accent, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                // Without a car the demo shows the app with values straight away.
                Button(L.connectionDemo, systemImage: "play.circle") {
                    if model.phase == .idle { model.start(demo: true) }
                    showOverview()
                    finish()
                }
                .padding(.vertical, 8)
                .opacity(isLast ? 1 : 0)
                .disabled(!isLast)
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 12)
        }
        .background(Theme.background)
    }

    private func finish() {
        model.tourSeen = true
        dismiss()
    }

    private struct PageView: View {
        let page: Page

        var body: some View {
            VStack(spacing: 18) {
                Spacer(minLength: 0)
                Image(systemName: page.icon)
                    .font(.system(size: 44, weight: .semibold))
                    .foregroundStyle(Theme.accent)
                    .frame(width: 96, height: 96)
                    .background(Theme.card, in: Circle())
                Text(page.title)
                    .font(.title2.bold())
                    .multilineTextAlignment(.center)
                Text(page.text)
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                if !page.paths.isEmpty {
                    VStack(spacing: 8) {
                        ForEach(page.paths.indices, id: \.self) { i in
                            PathChip(steps: page.paths[i])
                        }
                    }
                    .padding(.top, 4)
                }
                Spacer(minLength: 0)
                if !page.tabs.isEmpty {
                    MiniTabBar(lit: page.tabs)
                }
            }
            .padding(.horizontal, 28)
            .padding(.bottom, 48) // room for the page dots
        }
    }

    /// One way through the app, e.g. "Connection › Report my car".
    private struct PathChip: View {
        let steps: [String]

        var body: some View {
            // Breaks only between the steps, never inside one.
            Text(steps.map { $0.replacingOccurrences(of: " ", with: "\u{00A0}") }.joined(separator: " › "))
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Theme.accent)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(Theme.accent.opacity(0.12), in: Capsule())
        }
    }

    /// A copy of the tab bar with the tabs of this page lit and pointed at.
    private struct MiniTabBar: View {
        let lit: [AppTab]
        @State private var bounce = false

        var body: some View {
            HStack(spacing: 0) {
                ForEach(AppTab.order, id: \.self) { tab in
                    let on = lit.contains(tab)
                    VStack(spacing: 4) {
                        Image(systemName: "arrowtriangle.down.fill")
                            .font(.caption)
                            .foregroundStyle(Theme.accent)
                            .offset(y: bounce ? 3 : -3)
                            .opacity(on ? 1 : 0)
                        Image(systemName: tab.icon)
                            .font(.title3)
                            .frame(height: 26)
                        Text(tab.title)
                            .font(.caption2)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                    }
                    .foregroundStyle(on ? Theme.accent : Color.secondary.opacity(0.5))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                    .background(on ? Theme.accent.opacity(0.12) : .clear, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                }
            }
            .padding(6)
            .background(Theme.card, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            .accessibilityHidden(true)
            .onAppear {
                withAnimation(.easeInOut(duration: 0.6).repeatForever(autoreverses: true)) { bounce = true }
            }
        }
    }
}
