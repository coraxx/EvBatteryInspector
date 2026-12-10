import SwiftUI

/// Version, project links, privacy and where the vehicle data comes from.
struct AboutView: View {
    private let repo = "https://github.com/coraxx/EvBatteryInspector"

    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 6) {
                    Text(verbatim: "EV Battery Inspector").font(.title3.weight(.semibold))
                    Text(L.aboutTagline).font(.subheadline).foregroundStyle(.secondary)
                }
                .padding(.vertical, 4)
                LabeledContent(L.aboutVersion, value: appVersion)
                LabeledContent(L.aboutDeveloper, value: "Jan Arnold")
            }
            .listRowBackground(Theme.card)

            Section {
                link(L.aboutGithub, "chevron.left.forwardslash.chevron.right", repo)
                link(L.aboutReport, "exclamationmark.bubble", repo + "/issues/new")
            } footer: {
                Text(L.aboutSupportText)
            }
            .listRowBackground(Theme.card)

            Section {
                link(L.aboutPrivacy, "hand.raised", repo + "/blob/main/PRIVACY.md")
                link(L.aboutLicence, "doc.text", repo + "/blob/main/LICENSE")
            } footer: {
                Text(L.aboutPrivacyShort)
            }
            .listRowBackground(Theme.card)

            Section {
                ForEach(ProfileInfo.all.filter { !$0.sources.isEmpty }) { info in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(info.name)
                        ForEach(info.sources, id: \.self) { Text($0).font(.caption).foregroundStyle(.secondary) }
                    }
                }
                link(L.aboutCreditsAll, "list.bullet", repo + "/blob/main/NOTICE.md")
            } header: {
                Text(L.aboutCredits)
            } footer: {
                Text(L.aboutDisclaimer)
            }
            .listRowBackground(Theme.card)
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .readableWidth()
        .navigationTitle(L.aboutTitle)
        .navigationBarTitleDisplayMode(.inline)
    }

    private func link(_ title: String, _ icon: String, _ url: String) -> some View {
        Link(destination: URL(string: url)!) {
            Label(title, systemImage: icon)
        }
    }

    /// Marketing version and build number from the bundle, e.g. "2026.12.0 (33)".
    private var appVersion: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        return "\(version) (\(build))"
    }
}
