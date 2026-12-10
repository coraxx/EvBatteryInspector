import SwiftUI
import UniformTypeIdentifiers

/// Writes everything into one file for the share sheet and reads such a file back,
/// so cars, history and recordings move to a new phone.
struct BackupView: View {
    @Environment(AppModel.self) private var model
    @State private var share: URL?
    @State private var picking = false
    @State private var working = false
    @State private var message: String?

    var body: some View {
        let blocked = model.carSessionRunning || working
        List {
            Section {
                LabeledContent(L.backupTitle) {
                    Text(verbatim: L.backupContents(model.garage.vehicles.count, model.recordings.recordings.count))
                }
                Button(L.backupCreate, systemImage: "square.and.arrow.up") {
                    Task { await create() }
                }
                .disabled(blocked)
            } footer: {
                HintFooter(hint: model.carSessionRunning ? L.backupDisconnectFirst : L.backupCreateHint, info: L.backupInfo)
            }
            .listRowBackground(Theme.card)

            Section {
                Button(L.backupRestore, systemImage: "square.and.arrow.down") { picking = true }
                    .disabled(blocked)
                if working { ProgressView().frame(maxWidth: .infinity) }
            } footer: {
                Text(L.backupRestoreHint)
            }
            .listRowBackground(Theme.card)
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .readableWidth()
        .navigationTitle(L.backupTitle)
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $share) { ShareSheet(url: $0) }
        .fileImporter(isPresented: $picking, allowedContentTypes: [.evbiBackup, .zip, .data]) { result in
            if case .success(let url) = result { Task { await restore(url) } }
        }
        .alert(message ?? "", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button(L.commonOk) {}
        }
    }

    private func create() async {
        working = true
        defer { working = false }
        do {
            share = try await Backup.create(model: model)
        } catch {
            message = L.backupFailed
        }
    }

    private func restore(_ url: URL) async {
        working = true
        defer { working = false }
        do {
            let done = try await Backup.restore(from: url, model: model)
            message = L.backupRestored(done.vehicles, done.recordings)
        } catch Backup.Failure.newer {
            message = L.backupNewer
        } catch {
            message = L.backupInvalid
        }
    }
}
