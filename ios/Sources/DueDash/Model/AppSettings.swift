import Foundation

/// Single storage-location abstraction for the local database and device settings.
/// Keeping every path here makes a future paid-account widget/App Group swap a one-file
/// change; the free build uses Application Support inside the app sandbox.
struct AppStorageLocations {
    let baseDirectory: URL

    var databaseURL: URL { baseDirectory.appendingPathComponent("duedash.db") }
    var settingsURL: URL { baseDirectory.appendingPathComponent("settings.json") }

    static func make(baseDirectory: URL? = nil) -> AppStorageLocations {
        let directory: URL
        if let baseDirectory {
            directory = baseDirectory
        } else {
            let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            directory = support.appendingPathComponent("DueDash", isDirectory: true)
        }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return AppStorageLocations(baseDirectory: directory)
    }

    /// Removes the local business database and device settings (used by debug QA resets).
    func reset() {
        let manager = FileManager.default
        for name in ["duedash.db", "duedash.db-wal", "duedash.db-shm", "settings.json"] {
            try? manager.removeItem(at: baseDirectory.appendingPathComponent(name))
        }
    }
}

/// Device-local preferences that never enter the Rust backup: theme, app logo and the
/// optional biometric app lock. Stored separately from the SQLite business database.
@MainActor
final class AppSettingsStore: ObservableObject {
    @Published private(set) var themeMode: ThemeMode = .dark
    @Published private(set) var logo: AppLogo = .fallback
    @Published private(set) var appLockEnabled = false

    private let locations: AppStorageLocations

    private struct Stored: Codable {
        var themeMode: String?
        var logo: String?
        var appLockEnabled: Bool?
    }

    init(locations: AppStorageLocations) {
        self.locations = locations
        if let data = try? Data(contentsOf: locations.settingsURL),
           let stored = try? JSONDecoder().decode(Stored.self, from: data) {
            themeMode = ThemeMode(rawValue: stored.themeMode ?? "") ?? .dark
            logo = AppLogo(rawValue: stored.logo ?? "") ?? .fallback
            appLockEnabled = stored.appLockEnabled ?? false
        }
    }

    func setThemeMode(_ mode: ThemeMode) {
        guard themeMode != mode else { return }
        themeMode = mode
        persist()
    }

    func setLogo(_ selected: AppLogo) {
        guard logo != selected else { return }
        logo = selected
        persist()
    }

    func setAppLockEnabled(_ enabled: Bool) {
        guard appLockEnabled != enabled else { return }
        appLockEnabled = enabled
        persist()
    }

    private func persist() {
        let stored = Stored(
            themeMode: themeMode.rawValue,
            logo: logo.rawValue,
            appLockEnabled: appLockEnabled
        )
        guard let data = try? JSONEncoder().encode(stored) else { return }
        try? data.write(to: locations.settingsURL, options: .atomic)
    }
}
