import SwiftUI

/// A small ⓘ that shows a longer explanation in a popover, so screens can stay short.
struct InfoButton: View {
    let text: String
    @State private var shown = false

    var body: some View {
        Button {
            shown = true
        } label: {
            Image(systemName: "info.circle")
                .font(.body)
                .foregroundStyle(Theme.accent)
        }
        .buttonStyle(.borderless)
        .accessibilityLabel(L.commonInfo)
        .popover(isPresented: $shown) {
            ScrollView {
                Text(text)
                    .font(.callout)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding()
            }
            .frame(width: 320)
            .frame(maxHeight: 420)
            .presentationCompactAdaptation(.popover)
        }
    }
}

/// A section footer with one short line and, if there is more to say, an ⓘ.
struct HintFooter: View {
    let hint: String
    var info: String?

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(hint)
            Spacer(minLength: 0)
            if let info { InfoButton(text: info) }
        }
    }
}
