import SwiftUI

/// Full-screen privacy gate shown whenever app lock is on and the session is locked.
/// No payment data is composed behind it.
struct AppLockView: View {
    @ObservedObject var lock: AppLockController
    @ObservedObject var settings: AppSettingsStore
    @Environment(\.dueDashPalette) private var palette
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        VStack(spacing: 0) {
            Spacer(minLength: 0)
            logoImage(settings.logo, isDark: palette.isDark)
                .resizable()
                .scaledToFit()
                .frame(width: 72, height: 72)
                .clipShape(RoundedRectangle(cornerRadius: 20))
                .padding(.bottom, 14)
            Text("DueDash")
                .font(.system(size: 26, weight: .bold))
                .foregroundStyle(palette.primary)
                .padding(.bottom, 10)
            Text("App locked")
                .font(.system(size: 24, weight: .semibold))
                .foregroundStyle(palette.onBackground)
                .multilineTextAlignment(.center)
                .padding(.bottom, 8)
            Text(lock.available
                 ? "Verify it's you to view your payments."
                 : "Set up Face ID or Touch ID in system settings to open DueDash.")
                .font(.system(size: 15))
                .foregroundStyle(palette.onSurfaceVariant)
                .multilineTextAlignment(.center)
            if let error = lock.error {
                Text(error)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.error)
                    .multilineTextAlignment(.center)
                    .padding(.top, 14)
            }
            Button {
                lock.refreshAvailability()
                lock.unlock()
            } label: {
                Text("Unlock")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.onPrimary)
                    .frame(maxWidth: .infinity, minHeight: 52)
                    .background(RoundedRectangle(cornerRadius: 12).fill(palette.primary))
            }
            .buttonStyle(.plain)
            .padding(.top, 24)
            .accessibilityLabel("Unlock DueDash")
            if !lock.available || lock.error != nil {
                Button {
                    lock.openSecuritySettings()
                } label: {
                    Text("Open security settings")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .frame(minHeight: 48)
                        .padding(.horizontal, 12)
                }
                .buttonStyle(.plain)
                .padding(.top, 4)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(palette.background.ignoresSafeArea())
        .task {
            lock.refreshAvailability()
            lock.unlock()
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                lock.refreshAvailability()
                if lock.available { lock.unlock() }
            }
        }
    }
}
