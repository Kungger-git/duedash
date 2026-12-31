import SwiftUI
import UniformTypeIdentifiers

/// Plain UTF-8 text document used by the system file importer/exporter for CSV and JSON.
struct TextFileDocument: FileDocument {
    static var readableContentTypes: [UTType] {
        [.plainText, .commaSeparatedText, .json, .text, .data]
    }

    var text: String

    init(text: String = "") {
        self.text = text
    }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents,
              let decoded = String(data: data, encoding: .utf8) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        text = decoded
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

enum DueDashDocuments {
    static let csvTypes: [UTType] = [.commaSeparatedText, .plainText, .utf8PlainText]
    static let backupTypes: [UTType] = [.json, .plainText, .utf8PlainText]

    static func exportCsvName(_ date: Date = Date()) -> String {
        "duedash-\(DeviceCalendar.exportFileStamp(date)).csv"
    }

    static func exportBackupName(_ date: Date = Date()) -> String {
        "duedash-backup-\(DeviceCalendar.exportFileStamp(date)).json"
    }

    static func readText(from url: URL) -> Result<String, Error> {
        let scoped = url.startAccessingSecurityScopedResource()
        defer {
            if scoped { url.stopAccessingSecurityScopedResource() }
        }
        return Result {
            let data = try Data(contentsOf: url)
            guard let text = String(data: data, encoding: .utf8) else {
                throw CocoaError(.fileReadInapplicableStringEncoding)
            }
            return text
        }
    }
}
