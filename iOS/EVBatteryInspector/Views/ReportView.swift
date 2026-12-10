import SwiftUI

/// "Report my car": checks the adapter, reads the car once and shows the report before sending.
struct ReportView: View {
    @Environment(AppModel.self) private var model
    @State private var car = ""
    @State private var battery = ""
    @State private var note = ""

    var body: some View {
        List {
            Section {
                LabeledContent(L.reportCar) {
                    TextField(text: $car) { Text(L.reportCarPlaceholder) }
                        .multilineTextAlignment(.trailing)
                }
                LabeledContent(L.reportBattery) {
                    TextField(text: $battery) { Text(L.reportBatteryPlaceholder) }
                        .multilineTextAlignment(.trailing)
                }
                TextField(text: $note, axis: .vertical) { Text(L.reportNotePlaceholder) }
                    .lineLimit(2...6)
            } footer: {
                HintFooter(hint: L.reportHint, info: L.reportInfo)
            }
            .listRowBackground(Theme.card)

            Section {
                if model.reportRunning {
                    HStack {
                        ProgressView()
                        Text(model.reportStep).padding(.leading, 6)
                    }
                } else {
                    Button(L.reportCreate, systemImage: "doc.text.magnifyingglass") {
                        Task { await model.createReport(car: car, battery: battery, note: note) }
                    }
                    .disabled(!model.isConnected || model.scanRunning || model.fullScanRunning || needsCar)
                }
            } footer: {
                if !model.isConnected, !model.reportRunning {
                    Text(L.reportConnectFirst)
                } else if needsCar, !model.reportRunning {
                    Text(L.reportCarRequired)
                }
            }
            .listRowBackground(Theme.card)

            if let report = model.report {
                Section(L.reportAdapter) {
                    Label(Self.verdictText(report.verdict), systemImage: Self.verdictIcon(report.verdict))
                        .foregroundStyle(Self.verdictColor(report.verdict))
                    ForEach(report.reasons, id: \.self) { reason in
                        Text(Self.reasonText(reason)).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                .listRowBackground(Theme.card)

                Section {
                    NavigationLink {
                        ReportPreview(data: current(report))
                    } label: {
                        Label(L.reportShow, systemImage: "doc.text")
                    }
                }
                .listRowBackground(Theme.card)
            }
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .readableWidth()
        .navigationTitle(L.reportTitle)
        .navigationBarTitleDisplayMode(.inline)
    }

    /// For a car without a vehicle file the report is only useful with the car's name.
    private var needsCar: Bool {
        model.profileInfo.adapterOnly && car.trimmingCharacters(in: .whitespaces).isEmpty
    }

    /// The report with what is in the fields now, so edits after creating it still count.
    private func current(_ report: ReportData) -> ReportData {
        var data = report
        data.car = car
        data.battery = battery
        data.note = note
        return data
    }

    static func verdictText(_ verdict: ReportVerdict) -> String {
        switch verdict {
        case .good: L.reportVerdictGood
        case .limited: L.reportVerdictLimited
        case .unsuitable: L.reportVerdictUnsuitable
        case .unknown: L.reportVerdictUnknown
        }
    }

    static func verdictIcon(_ verdict: ReportVerdict) -> String {
        switch verdict {
        case .good: "checkmark.circle.fill"
        case .limited: "exclamationmark.triangle.fill"
        case .unsuitable: "xmark.octagon.fill"
        case .unknown: "questionmark.circle.fill"
        }
    }

    static func verdictColor(_ verdict: ReportVerdict) -> Color {
        switch verdict {
        case .good: Theme.accent
        case .limited: .orange
        case .unsuitable: .red
        case .unknown: .secondary
        }
    }

    static func reasonText(_ reason: ReportReason) -> String {
        switch reason {
        case .noAnswer: L.reportReasonNoAnswer
        case .noFlowControl: L.reportReasonNoFlowControl
        case .adapterErrors: L.reportReasonAdapterErrors
        case .slow: L.reportReasonSlow
        case .lowVoltage: L.reportReasonLowVoltage
        }
    }
}

/// The report exactly as it would be sent, with the removed parts highlighted.
struct ReportPreview: View {
    let data: ReportData
    @Environment(\.openURL) private var openURL
    @State private var confirm = false
    @State private var sending = false
    @State private var sent = false
    @State private var issueURL: URL?
    @State private var failure: String?
    @State private var share: URL?

    var body: some View {
        let text = ReportText.markdown(data)
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Label(L.reportMasked, systemImage: "eye.slash")
                    .font(.footnote)
                    .foregroundStyle(.orange)
                Text(Self.highlighted(text))
                    .font(.caption.monospaced())
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding()
        }
        .background(Theme.background)
        .navigationTitle(L.reportShow)
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 10) {
                if sent {
                    Label(L.reportSent, systemImage: "checkmark.circle.fill").foregroundStyle(Theme.accent)
                    if let issueURL {
                        Button(L.reportOpenIssue, systemImage: "arrow.up.right.square") { openURL(issueURL) }
                    }
                } else if let failure {
                    Text(failure).font(.footnote).foregroundStyle(.red)
                }
                if data.demo {
                    Text(L.reportDemoNoSend).font(.footnote).foregroundStyle(.secondary)
                }
                HStack {
                    Button(L.commonShare, systemImage: "square.and.arrow.up") { share = file(text) }
                        .buttonStyle(.bordered)
                    Button(sending ? L.reportSending : L.reportSend, systemImage: "paperplane") { confirm = true }
                        .buttonStyle(.borderedProminent)
                        .disabled(data.demo || sending || sent)
                }
            }
            .padding()
            .frame(maxWidth: .infinity)
            .background(.bar)
        }
        .confirmationDialog(L.reportSendConfirm, isPresented: $confirm, titleVisibility: .visible) {
            Button(L.reportSend) { Task { await send() } }
            Button(L.commonCancel, role: .cancel) {}
        } message: {
            Text(L.reportSendPublic)
        }
        .sheet(item: $share) { ShareSheet(url: $0) }
    }

    private func send() async {
        sending = true
        failure = nil
        defer { sending = false }
        do {
            issueURL = try await ReportSender.send(data)
            sent = true
        } catch {
            failure = L.reportSendFailed(error.localizedDescription)
        }
    }

    private func file(_ text: String) -> URL? {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("car-report-\(data.profileID).md")
        return (try? text.write(to: url, atomically: true, encoding: .utf8)) != nil ? url : nil
    }

    static func highlighted(_ text: String) -> AttributedString {
        var out = AttributedString(text)
        var start = out.startIndex
        while let range = out[start...].range(of: ReportText.mask) {
            out[range].backgroundColor = .orange.opacity(0.35)
            out[range].foregroundColor = .orange
            start = range.upperBound
        }
        return out
    }
}
