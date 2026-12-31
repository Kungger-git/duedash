import SwiftUI

@main
struct DueDashApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    init() {
        #if DEBUG
        QASelfCheck.resetIfRequested()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            #if DEBUG
            if QASelfCheck.isRequested {
                QASelfCheckView()
            } else {
                DueDashMainView()
            }
            #else
            DueDashMainView()
            #endif
        }
    }
}

/// Defers resolving `AppEnvironment.shared` until the real app (not the QA report
/// screen) is shown, so a debug self-check never opens or touches the user's database.
struct DueDashMainView: View {
    var body: some View {
        let environment = AppEnvironment.shared
        RootView(
            settings: environment.settings,
            model: environment.model,
            lock: environment.lock
        )
    }
}
