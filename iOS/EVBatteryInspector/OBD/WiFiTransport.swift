import Foundation
import Network

/// Talks to a Wi-Fi OBD adapter over a plain TCP connection (commonly 192.168.0.10:35000).
@MainActor
final class WiFiTransport: OBDTransport {
    var onData: ((String) -> Void)?
    private(set) var isOpen = false
    private let host: String
    private let port: Int
    private var connection: NWConnection?

    init(host: String, port: Int) {
        self.host = host
        self.port = port
    }

    func open() async throws {
        let unreachable = OBDError.notConnected(
            "Adapter unter \(host):\(port) nicht erreichbar. Ist das iPhone mit dem WLAN des Adapters verbunden und der Zugriff auf das lokale Netzwerk erlaubt?")
        guard port > 0, port < 65536, let endpointPort = NWEndpoint.Port(rawValue: UInt16(port)) else { throw unreachable }

        let connection = NWConnection(host: NWEndpoint.Host(host), port: endpointPort, using: .tcp)
        self.connection = connection
        connection.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in
                switch state {
                case .ready: self?.isOpen = true
                case .failed, .cancelled: self?.isOpen = false
                default: break
                }
            }
        }
        connection.start(queue: .main)

        let deadline = Date().addingTimeInterval(6)
        while !isOpen {
            if Date() > deadline {
                close()
                throw unreachable
            }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        receive(on: connection)
    }

    func close() {
        isOpen = false
        connection?.stateUpdateHandler = nil
        connection?.cancel()
        connection = nil
    }

    func write(_ text: String) {
        connection?.send(content: Data(text.utf8), completion: .contentProcessed { [weak self] error in
            guard error != nil else { return }
            Task { @MainActor in self?.isOpen = false }
        })
    }

    private func receive(on connection: NWConnection) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 4096) { [weak self] data, _, finished, error in
            Task { @MainActor in
                guard let self, self.connection === connection else { return }
                if let data, !data.isEmpty { self.onData?(String(decoding: data, as: UTF8.self)) }
                if finished || error != nil {
                    self.isOpen = false
                } else {
                    self.receive(on: connection)
                }
            }
        }
    }
}
