import ExternalAccessory
import Foundation

struct AccessoryInfo: Identifiable, Hashable {
    let id: Int
    let name: String
    let detail: String
    let protocols: [String]
}

/// Talks to an MFi Bluetooth dongle such as the OBDLink MX+ through an accessory session.
@MainActor
final class ExternalAccessoryTransport: NSObject, OBDTransport, @preconcurrency StreamDelegate {
    /// Protocol names declared in Info.plist. iOS only shows accessories that offer one of them.
    static var declaredProtocols: [String] {
        Bundle.main.object(forInfoDictionaryKey: "UISupportedExternalAccessoryProtocols") as? [String] ?? []
    }

    static func connectedAccessories() -> [AccessoryInfo] {
        EAAccessoryManager.shared().connectedAccessories.map {
            AccessoryInfo(id: $0.connectionID,
                          name: $0.name,
                          detail: "\($0.manufacturer) \($0.modelNumber) · FW \($0.firmwareRevision)",
                          protocols: $0.protocolStrings)
        }
    }

    /// Finds the first connected accessory that offers a protocol this app declares.
    static func findDongle() -> (EAAccessory, String)? {
        let declared = declaredProtocols.map { $0.lowercased() }
        for accessory in EAAccessoryManager.shared().connectedAccessories {
            if let match = accessory.protocolStrings.first(where: { declared.contains($0.lowercased()) }) {
                return (accessory, match)
            }
        }
        return nil
    }

    var onData: ((String) -> Void)?
    private(set) var isOpen = false
    private let accessory: EAAccessory
    private let protocolString: String
    private var session: EASession?
    private var pending: [UInt8] = []

    init(accessory: EAAccessory, protocolString: String) {
        self.accessory = accessory
        self.protocolString = protocolString
    }

    func open() async throws {
        guard let session = EASession(accessory: accessory, forProtocol: protocolString),
              let input = session.inputStream, let output = session.outputStream else {
            throw OBDError.notConnected("Sitzung mit \(accessory.name) konnte nicht geöffnet werden (\(protocolString)).")
        }
        self.session = session
        for stream in [input, output] as [Stream] {
            stream.delegate = self
            stream.schedule(in: .main, forMode: .common)
            stream.open()
        }
        isOpen = true
        try await Task.sleep(nanoseconds: 300_000_000)
    }

    func close() {
        isOpen = false
        guard let session else { return }
        for stream in [session.inputStream, session.outputStream].compactMap({ $0 }) as [Stream] {
            stream.close()
            stream.remove(from: .main, forMode: .common)
            stream.delegate = nil
        }
        self.session = nil
        pending.removeAll()
    }

    func write(_ text: String) {
        pending.append(contentsOf: Array(text.utf8))
        flush()
    }

    private func flush() {
        guard let output = session?.outputStream else { return }
        while !pending.isEmpty, output.hasSpaceAvailable {
            let written = pending.withUnsafeBufferPointer { output.write($0.baseAddress!, maxLength: $0.count) }
            if written <= 0 { break }
            pending.removeFirst(written)
        }
    }

    func stream(_ stream: Stream, handle event: Stream.Event) {
        switch event {
        case .hasBytesAvailable:
            guard let input = stream as? InputStream else { return }
            var chunk = [UInt8](repeating: 0, count: 2048)
            while input.hasBytesAvailable {
                let n = input.read(&chunk, maxLength: chunk.count)
                if n <= 0 { break }
                onData?(String(decoding: chunk[0..<n], as: UTF8.self))
            }
        case .hasSpaceAvailable:
            flush()
        case .errorOccurred, .endEncountered:
            isOpen = false
        default:
            break
        }
    }
}
