import Foundation
import UniformTypeIdentifiers

/// Everything the app keeps, in one file to take to another phone, iPhone or Android.
///
/// A plain ZIP archive (entries stored, the recordings are compressed already):
///   backup.json                    format, date and the settings worth taking along
///   Fahrzeuge/<VIN>.json           one car with its history, as `GarageStore` writes it
///   Aufnahmen/<id>.meta.json       one recording's description, as `RecordingStore` writes it
///   Aufnahmen/<id>.jsonl.zlib      its data, raw DEFLATE
/// The Android app writes and reads the same file (`Backup.kt`).
enum Backup {
    static let format = 1
    static let manifestName = "backup.json"
    /// Its own ending, so the app is offered for backups only and not for every ZIP file
    /// (declared in Info.plist; older backups ending in .zip are still read).
    static let fileExtension = "evbibackup"

    struct Settings: Codable {
        var profileID: String?
        var nominalKWh: Double?
        var keepAwake: Bool?
        var wifiHost: String?
        var wifiPort: Int?
    }

    struct Manifest: Codable {
        var format: Int
        var created: Date
        var settings: Settings
    }

    enum Failure: Error {
        case invalid, newer, writeFailed
    }

    struct Restored {
        var vehicles = 0
        var recordings = 0
    }

    /// File names inside the archive come from outside: nothing that could leave its folder.
    static func isSafeName(_ name: String) -> Bool {
        !name.isEmpty && !name.hasPrefix(".") && name.count <= 120
            && name.unicodeScalars.allSatisfy { $0.isASCII && (CharacterSet.alphanumerics.contains($0) || "._-".unicodeScalars.contains($0)) }
    }

    static func fileName(_ date: Date = Date()) -> String {
        "EV-Battery-Inspector-" + date.formatted(Date.ISO8601FormatStyle(timeZone: .current).year().month().day()) + "." + fileExtension
    }

    // MARK: - Writing

    @MainActor
    static func create(model: AppModel) async throws -> URL {
        let manifest = Manifest(format: format, created: Date(), settings: Settings(
            profileID: model.profileID, nominalKWh: model.nominalKWh, keepAwake: model.keepAwake,
            wifiHost: model.wifiHost, wifiPort: model.wifiPort))
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let manifestData = try encoder.encode(manifest)

        var files: [(String, URL)] = []
        let manager = FileManager.default
        for url in (try? manager.contentsOfDirectory(at: model.garage.folder, includingPropertiesForKeys: nil)) ?? []
        where url.pathExtension == "json" && isSafeName(url.lastPathComponent) {
            files.append(("Fahrzeuge/" + url.lastPathComponent, url))
        }
        // A recording still being written has no packed file yet and stays out.
        for meta in model.recordings.recordings where isSafeName(meta.id) {
            let packed = model.recordings.packedURL(meta.id)
            guard manager.fileExists(atPath: packed.path) else { continue }
            files.append(("Aufnahmen/\(meta.id).meta.json", model.recordings.metaURL(meta.id)))
            files.append(("Aufnahmen/\(meta.id).jsonl.zlib", packed))
        }

        let url = manager.temporaryDirectory.appendingPathComponent(fileName())
        try await Task.detached(priority: .userInitiated) {
            var zip = try ZipWriter(url: url)
            try zip.add(manifestName, manifestData)
            for (name, source) in files {
                guard let data = try? Data(contentsOf: source) else { continue }
                try zip.add(name, data)
            }
            try zip.finish()
        }.value
        return url
    }

    // MARK: - Reading

    @MainActor
    static func restore(from url: URL, model: AppModel) async throws -> Restored {
        let entries = try await Task.detached(priority: .userInitiated) { () throws -> [String: Data] in
            let access = url.startAccessingSecurityScopedResource()
            defer { if access { url.stopAccessingSecurityScopedResource() } }
            guard let data = try? Data(contentsOf: url, options: .mappedIfSafe) else { throw Failure.invalid }
            return try ZipReader.entries(data)
        }.value

        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let manifestData = entries[manifestName],
              let manifest = try? decoder.decode(Manifest.self, from: manifestData) else { throw Failure.invalid }
        guard manifest.format <= format else { throw Failure.newer }

        var result = Restored()
        for (name, data) in entries.sorted(by: { $0.key < $1.key }) {
            guard name.hasPrefix("Fahrzeuge/"), name.hasSuffix(".json"),
                  isSafeName(String(name.dropFirst("Fahrzeuge/".count))),
                  model.garage.restore(data) else { continue }
            result.vehicles += 1
        }
        for (name, meta) in entries where name.hasPrefix("Aufnahmen/") && name.hasSuffix(".meta.json") {
            let id = String(name.dropFirst("Aufnahmen/".count).dropLast(".meta.json".count))
            guard isSafeName(id), let packed = entries["Aufnahmen/\(id).jsonl.zlib"],
                  model.recordings.restore(id: id, meta: meta, packed: packed) else { continue }
            result.recordings += 1
        }
        // Recordings whose car file was missing still give their point.
        model.garage.importRecordings(from: model.recordings)

        let s = manifest.settings
        if let id = s.profileID, ProfileInfo.all.contains(where: { $0.id == id }) { model.profileID = id }
        if let kWh = s.nominalKWh, kWh > 0 { model.nominalKWh = kWh }
        if let keepAwake = s.keepAwake { model.keepAwake = keepAwake }
        if let host = s.wifiHost, !host.isEmpty { model.wifiHost = host }
        if let port = s.wifiPort, (1...65535).contains(port) { model.wifiPort = port }
        return result
    }
}

// MARK: - Single recordings

extension Backup {
    /// Reads recordings shared from the list (`RecordingStore.exportURL`, `exportFile` on Android):
    /// the description on the first line, then one line per moment. Returns how many were new.
    @MainActor
    static func importRecordings(_ urls: [URL], model: AppModel) -> Int {
        var imported = 0
        for url in urls {
            let access = url.startAccessingSecurityScopedResource()
            defer { if access { url.stopAccessingSecurityScopedResource() } }
            guard let data = try? Data(contentsOf: url), importRecording(data, store: model.recordings) else { continue }
            imported += 1
        }
        // The car's history gets a point for each new recording.
        if imported > 0 { model.garage.importRecordings(from: model.recordings) }
        return imported
    }

    /// False when the file is no recording of this app or the recording is already here.
    @MainActor
    static func importRecording(_ data: Data, store: RecordingStore) -> Bool {
        let newline = UInt8(ascii: "\n")
        guard let end = data.firstIndex(of: newline) else { return false }
        let metaData = Data(data[data.startIndex..<end])
        let body = Data(data[data.index(after: end)...])
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let meta = try? decoder.decode(RecordingMeta.self, from: metaData), isSafeName(meta.id),
              let first = body.split(separator: newline).first,
              (try? JSONDecoder().decode(RecordedSample.self, from: Data(first))) != nil,
              let packed = try? (body as NSData).compressed(using: .zlib) as Data else { return false }
        return store.restore(id: meta.id, meta: metaData, packed: packed)
    }
}

extension UTType {
    /// Declared in Info.plist (UTExportedTypeDeclarations).
    static let evbiBackup = UTType(exportedAs: "net.coraxx.EVBatteryInspector.backup")
}

// MARK: - ZIP

/// CRC-32 as ZIP uses it.
private enum CRC32 {
    static let table: [UInt32] = (0..<256).map { n in
        var c = UInt32(n)
        for _ in 0..<8 { c = c & 1 != 0 ? 0xEDB8_8320 ^ (c >> 1) : c >> 1 }
        return c
    }

    static func checksum(_ data: Data) -> UInt32 {
        var crc: UInt32 = 0xFFFF_FFFF
        data.withUnsafeBytes { (bytes: UnsafeRawBufferPointer) in
            for byte in bytes { crc = table[Int((crc ^ UInt32(byte)) & 0xFF)] ^ (crc >> 8) }
        }
        return crc ^ 0xFFFF_FFFF
    }
}

private extension Data {
    mutating func le16(_ v: Int) { append(UInt8(v & 0xFF)); append(UInt8((v >> 8) & 0xFF)) }
    mutating func le32(_ v: UInt32) { for shift in stride(from: 0, to: 32, by: 8) { append(UInt8((v >> UInt32(shift)) & 0xFF)) } }
}

/// Writes a ZIP with stored entries, one at a time, so large backups do not sit in memory.
private struct ZipWriter {
    private let handle: FileHandle
    private var central = Data()
    private var count = 0
    private var offset: UInt64 = 0
    private let time: Int
    private let date: Int

    init(url: URL) throws {
        guard FileManager.default.createFile(atPath: url.path, contents: nil) else { throw Backup.Failure.writeFailed }
        handle = try FileHandle(forWritingTo: url)
        let c = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: Date())
        time = (c.hour ?? 0) << 11 | (c.minute ?? 0) << 5 | (c.second ?? 0) / 2
        date = max(0, (c.year ?? 1980) - 1980) << 9 | (c.month ?? 1) << 5 | (c.day ?? 1)
    }

    mutating func add(_ name: String, _ data: Data) throws {
        let nameData = Data(name.utf8)
        guard data.count < Int(UInt32.max), offset + UInt64(data.count) < UInt64(UInt32.max), count < 0xFFFF
        else { throw Backup.Failure.writeFailed }
        let crc = CRC32.checksum(data)
        let size = UInt32(data.count)

        var local = Data()
        local.le32(0x0403_4B50)
        local.le16(20)          // version needed
        local.le16(0x0800)      // names in UTF-8
        local.le16(0)           // stored
        local.le16(time)
        local.le16(date)
        local.le32(crc)
        local.le32(size)
        local.le32(size)
        local.le16(nameData.count)
        local.le16(0)
        local.append(nameData)

        central.le32(0x0201_4B50)
        central.le16(20)        // made by
        central.le16(20)
        central.le16(0x0800)
        central.le16(0)
        central.le16(time)
        central.le16(date)
        central.le32(crc)
        central.le32(size)
        central.le32(size)
        central.le16(nameData.count)
        central.le16(0)         // extra
        central.le16(0)         // comment
        central.le16(0)         // disk
        central.le16(0)         // internal attributes
        central.le32(0)         // external attributes
        central.le32(UInt32(offset))
        central.append(nameData)

        try handle.write(contentsOf: local)
        try handle.write(contentsOf: data)
        offset += UInt64(local.count + data.count)
        count += 1
    }

    mutating func finish() throws {
        var end = Data()
        end.le32(0x0605_4B50)
        end.le16(0)
        end.le16(0)
        end.le16(count)
        end.le16(count)
        end.le32(UInt32(central.count))
        end.le32(UInt32(offset))
        end.le16(0)
        try handle.write(contentsOf: central)
        try handle.write(contentsOf: end)
        try handle.close()
    }
}

/// Reads the entries of a ZIP through its central directory; stored and deflated entries.
private enum ZipReader {
    static func entries(_ data: Data) throws -> [String: Data] {
        let bytes = [UInt8](data)
        func u16(_ i: Int) throws -> Int {
            guard i >= 0, i + 2 <= bytes.count else { throw Backup.Failure.invalid }
            return Int(bytes[i]) | Int(bytes[i + 1]) << 8
        }
        func u32(_ i: Int) throws -> Int {
            guard i >= 0, i + 4 <= bytes.count else { throw Backup.Failure.invalid }
            return Int(bytes[i]) | Int(bytes[i + 1]) << 8 | Int(bytes[i + 2]) << 16 | Int(bytes[i + 3]) << 24
        }

        // The end record sits at the end, after a comment of at most 64 KB.
        var end = -1
        var i = bytes.count - 22
        while i >= max(0, bytes.count - 22 - 0xFFFF) {
            if try u32(i) == 0x0605_4B50 { end = i; break }
            i -= 1
        }
        guard end >= 0 else { throw Backup.Failure.invalid }

        let count = try u16(end + 10)
        var p = try u32(end + 16)
        var result: [String: Data] = [:]
        for _ in 0..<count {
            guard try u32(p) == 0x0201_4B50 else { throw Backup.Failure.invalid }
            let method = try u16(p + 10)
            let crc = UInt32(try u32(p + 16))
            let packedSize = try u32(p + 20)
            let size = try u32(p + 24)
            let nameLength = try u16(p + 28)
            let next = try p + 46 + nameLength + u16(p + 30) + u16(p + 32)
            let localOffset = try u32(p + 42)
            guard p + 46 + nameLength <= bytes.count,
                  let name = String(bytes: bytes[(p + 46)..<(p + 46 + nameLength)], encoding: .utf8)
            else { throw Backup.Failure.invalid }
            p = next

            guard try u32(localOffset) == 0x0403_4B50 else { throw Backup.Failure.invalid }
            let start = try localOffset + 30 + u16(localOffset + 26) + u16(localOffset + 28)
            guard start + packedSize <= bytes.count else { throw Backup.Failure.invalid }
            let raw = Data(bytes[start..<(start + packedSize)])
            let content: Data
            switch method {
            case 0: content = raw
            case 8:
                guard let unpacked = try? (raw as NSData).decompressed(using: .zlib) as Data else { throw Backup.Failure.invalid }
                content = unpacked
            default: continue
            }
            guard content.count == size, CRC32.checksum(content) == crc else { throw Backup.Failure.invalid }
            result[name] = content
        }
        return result
    }
}
