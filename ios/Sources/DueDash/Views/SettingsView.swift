import SwiftUI
import DueDashCore

struct SettingsView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var settings: AppSettingsStore
    @ObservedObject var lock: AppLockController
    let onBack: () -> Void
    let onImportFromSheet: () -> Void
    let onExportCsv: () -> Void
    let onBackup: () -> Void
    let onRestoreBackup: () -> Void
    let onEnableNotifications: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        ZStack {
            palette.background.ignoresSafeArea()
            VStack(spacing: 0) {
                SecondaryTopBar(title: "Settings", backLabel: "Back", onBack: onBack)
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        sectionHeader("Appearance")
                        SettingsCard {
                            ForEach(ThemeMode.allCases, id: \.self) { mode in
                                if mode != ThemeMode.allCases.first { CardDivider() }
                                ThemeOptionRow(mode: mode, selected: settings.themeMode == mode) {
                                    settings.setThemeMode(mode)
                                }
                            }
                        }
                        footnote("Dark is the default. Light switches immediately from the header. System follows your phone's day/night setting. This choice stays on this device and is not included in backups.")

                        spacer(18)
                        sectionHeader("App logo")
                        SettingsCard {
                            ForEach(AppLogo.allCases, id: \.self) { option in
                                if option != AppLogo.allCases.first { CardDivider() }
                                LogoOptionRow(
                                    logo: option,
                                    selected: settings.logo == option,
                                    isDark: palette.isDark
                                ) {
                                    settings.setLogo(option)
                                }
                            }
                        }
                        footnote("Shown in the app header, lock screen and phone launcher. Light mode uses the light variant of your chosen logo. This choice stays on this device and is not included in backups.")

                        spacer(22)
                        sectionHeader("Reminders")
                        SettingsCard {
                            DataActionRow(
                                title: "Notification permission",
                                subtitle: "Due reminders at 09:00, 3 days before and on the due day",
                                action: onEnableNotifications
                            )
                        }
                        footnote("Notifications include Mark paid and Undo, and hide amounts when app lock is on. Everything stays on this phone.")

                        spacer(22)
                        sectionHeader("Security")
                        SettingsCard {
                            HStack(alignment: .center, spacing: 12) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("App lock")
                                        .font(.system(size: 16, weight: .semibold))
                                        .foregroundStyle(palette.onSurface)
                                    Text("Require Face ID or Touch ID; hides amounts in notifications")
                                        .font(.system(size: 13))
                                        .foregroundStyle(palette.onSurfaceVariant)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                Toggle(
                                    "",
                                    isOn: Binding(
                                        get: { settings.appLockEnabled },
                                        set: { newValue in
                                            lock.setEnabled(newValue) { message in
                                                model.notifyData(message)
                                            }
                                        }
                                    )
                                )
                                .labelsHidden()
                                .tint(palette.primary)
                            }
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)
                            .frame(minHeight: 56)
                        }
                        footnote("Off by default. Turning it on asks for Face ID or Touch ID first. This setting stays on this device and is not included in backups.")

                        spacer(22)
                        sectionHeader("Data")
                        SettingsCard {
                            DataActionRow(
                                title: "Import from sheet",
                                subtitle: "Open a CSV, preview every row, then add the valid ones",
                                action: onImportFromSheet
                            )
                            DataActionRow(
                                title: "Export CSV",
                                subtitle: "Save Name, Amount, Due Date, Type for your sheet",
                                dividerAbove: true,
                                action: onExportCsv
                            )
                            DataActionRow(
                                title: "Back up to file",
                                subtitle: "Checksummed JSON with items, payments and preferences",
                                dividerAbove: true,
                                action: onBackup
                            )
                            DataActionRow(
                                title: "Restore from backup",
                                subtitle: "Preview what a backup holds, then replace this phone's data",
                                dividerAbove: true,
                                action: onRestoreBackup
                            )
                        }
                        footnote("Files are written only where you choose with the system file picker. DueDash never uploads anything.")

                        spacer(22)
                        sectionHeader("About")
                        SettingsCard {
                            VStack(alignment: .leading, spacing: 4) {
                                Text("DueDash 1.0")
                                    .font(.system(size: 16, weight: .semibold))
                                    .foregroundStyle(palette.onSurface)
                                Text("Offline due-payment tracker. No account, no ads, no internet permission. Amounts are in Philippine pesos.")
                                    .font(.system(size: 13))
                                    .foregroundStyle(palette.onSurfaceVariant)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        spacer(24)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                }
            }
        }
    }

    private func sectionHeader(_ text: String) -> some View {
        SettingsSectionHeader(text: text)
            .padding(.bottom, 8)
    }

    private func footnote(_ text: String) -> some View {
        SettingsFootnote(text: text)
            .padding(.top, 8)
    }

    private func spacer(_ height: CGFloat) -> some View {
        Color.clear.frame(height: height)
    }
}

private struct SettingsCard<Content: View>: View {
    let content: Content
    @Environment(\.dueDashPalette) private var palette

    init(@ViewBuilder content: () -> Content) {
        self.content = content()
    }

    var body: some View {
        VStack(spacing: 0) {
            content
        }
        .frame(maxWidth: .infinity)
        .background(RoundedRectangle(cornerRadius: 16).fill(palette.surface))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(palette.cardBorder, lineWidth: 1))
    }
}

private struct ThemeOptionRow: View {
    let mode: ThemeMode
    let selected: Bool
    let onSelect: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Button(action: onSelect) {
            HStack(spacing: 8) {
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .font(.system(size: 22))
                    .foregroundStyle(selected ? palette.primary : palette.onSurfaceVariant)
                VStack(alignment: .leading, spacing: 1) {
                    Text(mode.title)
                        .font(.system(size: 17))
                        .foregroundStyle(palette.onSurface)
                    Text(mode.detail)
                        .font(.system(size: 13))
                        .foregroundStyle(palette.onSurfaceVariant)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct LogoOptionRow: View {
    let logo: AppLogo
    let selected: Bool
    let isDark: Bool
    let onSelect: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Button(action: onSelect) {
            HStack(spacing: 12) {
                logoImage(logo, isDark: isDark)
                    .resizable()
                    .scaledToFit()
                    .frame(width: 44, height: 44)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                Text(logo.title)
                    .font(.system(size: 17))
                    .foregroundStyle(palette.onSurface)
                Spacer(minLength: 0)
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .font(.system(size: 22))
                    .foregroundStyle(selected ? palette.primary : palette.onSurfaceVariant)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(logo.title)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
