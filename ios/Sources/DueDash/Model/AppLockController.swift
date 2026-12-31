import Foundation
import LocalAuthentication
import UIKit

enum BiometricAuth {
    struct AuthFailure: Error {
        let message: String?
    }

    static func isAvailable() -> Bool {
        let context = LAContext()
        var error: NSError?
        return context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &error)
    }

    static func authenticate(reason: String, completion: @escaping (Result<Void, AuthFailure>) -> Void) {
        let context = LAContext()
        context.localizedCancelTitle = "Cancel"
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &error) else {
            completion(.failure(AuthFailure(message: "Set up Face ID or Touch ID in system settings.")))
            return
        }
        context.evaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, localizedReason: reason) { success, error in
            if success {
                completion(.success(()))
                return
            }
            guard let laError = error as? LAError else {
                completion(.failure(AuthFailure(message: error?.localizedDescription ?? "Couldn't verify it's you.")))
                return
            }
            switch laError.code {
            case .userCancel, .systemCancel, .appCancel:
                completion(.failure(AuthFailure(message: nil)))
            case .biometryNotAvailable, .biometryNotEnrolled, .passcodeNotSet:
                completion(.failure(AuthFailure(message: "Set up Face ID or Touch ID in system settings.")))
            case .biometryLockout:
                completion(.failure(AuthFailure(message: "Too many attempts. Try again later.")))
            default:
                completion(.failure(AuthFailure(message: laError.localizedDescription)))
            }
        }
    }
}

@MainActor
final class AppLockController: ObservableObject {
    @Published private(set) var unlocked: Bool
    @Published private(set) var available: Bool
    @Published private(set) var error: String?

    private let settings: AppSettingsStore
    private var prompting = false
    private var generation = 0

    init(settings: AppSettingsStore) {
        self.settings = settings
        self.unlocked = !settings.appLockEnabled
        self.available = BiometricAuth.isAvailable()
    }

    func refreshAvailability() {
        available = BiometricAuth.isAvailable()
    }

    func lockIfNeeded() {
        guard settings.appLockEnabled else { return }
        generation += 1
        unlocked = false
        error = nil
        prompting = false
    }

    func unlock() {
        guard settings.appLockEnabled, !unlocked, !prompting else { return }
        refreshAvailability()
        guard available else {
            error = "Set up Face ID or Touch ID in system settings."
            return
        }
        prompting = true
        error = nil
        let currentGeneration = generation
        BiometricAuth.authenticate(reason: "Verify it's you to view your payments") { [weak self] result in
            DispatchQueue.main.async {
                guard let self, self.generation == currentGeneration else { return }
                self.prompting = false
                switch result {
                case .success:
                    self.unlocked = true
                    self.error = nil
                case .failure(let failure):
                    if let message = failure.message { self.error = message }
                }
            }
        }
    }

    /// Toggles the optional biometric lock from Settings. Enabling requires one
    /// successful biometric check first, matching the Android flow.
    func setEnabled(_ enabled: Bool, notify: @escaping (String) -> Void) {
        if !enabled {
            settings.setAppLockEnabled(false)
            unlocked = true
            error = nil
            prompting = false
            return
        }
        refreshAvailability()
        guard available else {
            notify("Set up Face ID or Touch ID in system settings first.")
            return
        }
        guard !prompting else { return }
        prompting = true
        error = nil
        BiometricAuth.authenticate(reason: "Verify it's you to view your payments") { [weak self] result in
            DispatchQueue.main.async {
                guard let self else { return }
                self.prompting = false
                switch result {
                case .success:
                    self.unlocked = true
                    self.error = nil
                    self.settings.setAppLockEnabled(true)
                case .failure(let failure):
                    if let message = failure.message { notify(message) }
                }
            }
        }
    }

    func openSecuritySettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) {
            UIApplication.shared.open(url)
        }
    }
}
