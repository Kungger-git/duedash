import Foundation

/// App-scoped singletons wired together once at launch: storage locations, device
/// settings, the Rust-backed model and the optional biometric lock.
@MainActor
final class AppEnvironment: ObservableObject {
    static let shared = AppEnvironment()

    let locations: AppStorageLocations
    let settings: AppSettingsStore
    let model: AppModel
    let lock: AppLockController

    init() {
        let locations = AppStorageLocations.make()
        self.locations = locations
        let settings = AppSettingsStore(locations: locations)
        self.settings = settings
        let model = AppModel(settings: settings, locations: locations)
        self.model = model
        self.lock = AppLockController(settings: settings)
        NotificationActionInbox.shared.setHandler { [weak model] action in
            model?.handleNotificationAction(action)
        }
    }
}
