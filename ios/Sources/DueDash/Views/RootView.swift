import SwiftUI
import UniformTypeIdentifiers
import DueDashCore

private enum RootScreen {
    case home
    case history
    case settings
}

private enum ExportKind {
    case csv
    case backup
}

/// App-level navigation, theme, optional lock gate, file pickers, import/restore sheets
/// and snackbar-style notices. Mirrors Android `DueDashRoot`.
struct RootView: View {
    @ObservedObject var settings: AppSettingsStore
    @ObservedObject var model: AppModel
    @ObservedObject var lock: AppLockController

    @Environment(\.colorScheme) private var systemColorScheme
    @Environment(\.scenePhase) private var scenePhase

    @State private var screen: RootScreen = .home
    @State private var showImportPicker = false
    @State private var showRestorePicker = false
    @State private var showExporter = false
    @State private var exportKind: ExportKind = .csv
    @State private var exportDocument = TextFileDocument()

    private var isDark: Bool {
        switch settings.themeMode {
        case .dark: return true
        case .light: return false
        case .system: return systemColorScheme == .dark
        }
    }

    private var palette: DueDashPalette {
        isDark ? .dark : .light
    }

    var body: some View {
        ZStack {
            if settings.appLockEnabled && !lock.unlocked {
                AppLockView(lock: lock, settings: settings)
            } else {
                appContent
            }
        }
        .environment(\.dueDashPalette, palette)
        .preferredColorScheme(settings.themeMode.preferredColorScheme)
        .tint(palette.primary)
        .onAppear {
            model.handleForeground()
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active:
                model.handleForeground()
                lock.refreshAvailability()
                if settings.appLockEnabled && !lock.unlocked {
                    lock.unlock()
                }
            case .background:
                lock.lockIfNeeded()
            default:
                break
            }
        }
        .onChange(of: settings.appLockEnabled) { _, _ in
            model.refreshPrivacyNotifications()
        }
        .onChange(of: settings.themeMode) { _, _ in
            // Theme changes only affect device-local settings; reminders stay as-is.
        }
        .fileImporter(
            isPresented: $showImportPicker,
            allowedContentTypes: DueDashDocuments.csvTypes,
            allowsMultipleSelection: false
        ) { result in
            handleImportResult(result)
        }
        .fileImporter(
            isPresented: $showRestorePicker,
            allowedContentTypes: DueDashDocuments.backupTypes,
            allowsMultipleSelection: false
        ) { result in
            handleRestoreResult(result)
        }
        .fileExporter(
            isPresented: $showExporter,
            document: exportDocument,
            contentType: exportKind == .csv ? .commaSeparatedText : .json,
            defaultFilename: exportKind == .csv
                ? DueDashDocuments.exportCsvName()
                : DueDashDocuments.exportBackupName()
        ) { result in
            handleExportResult(result)
        }
    }

    // ---- App content -------------------------------------------------------------------

    private var appContent: some View {
        ZStack {
            palette.background.ignoresSafeArea()

            switch screen {
            case .home:
                HomeScreenView(
                    model: model,
                    isDark: isDark,
                    logo: settings.logo,
                    onToggleTheme: {
                        settings.setThemeMode(isDark ? .light : .dark)
                    },
                    onOpenHistory: {
                        model.openHistory()
                        screen = .history
                    },
                    onOpenItemHistory: { itemId in
                        model.openHistory(itemId: itemId)
                        screen = .history
                    },
                    onOpenSettings: {
                        screen = .settings
                    },
                    onImportFromSheet: {
                        showImportPicker = true
                    },
                    onExportCsv: {
                        beginExport(.csv)
                    }
                )
            case .history:
                HistoryView(
                    model: model,
                    onBack: {
                        model.closeHistory()
                        screen = .home
                    }
                )
            case .settings:
                SettingsView(
                    model: model,
                    settings: settings,
                    lock: lock,
                    onBack: {
                        screen = .home
                    },
                    onImportFromSheet: {
                        showImportPicker = true
                    },
                    onExportCsv: {
                        beginExport(.csv)
                    },
                    onBackup: {
                        beginExport(.backup)
                    },
                    onRestoreBackup: {
                        showRestorePicker = true
                    },
                    onEnableNotifications: {
                        enableNotifications()
                    }
                )
            }

            if let notice = model.dataNotice {
                VStack {
                    Spacer(minLength: 0)
                    NoticeToastView(text: notice.text)
                        .padding(.horizontal, 8)
                        .padding(.bottom, screen == .home ? 80 : 12)
                        .onTapGesture { model.clearDataNotice(notice.id) }
                }
                .transition(.opacity)
                .zIndex(3)
            }

            if model.importCsv != nil {
                BottomSheetOverlay(onScrimTap: { model.cancelImport() }) {
                    ImportPreviewSheet(model: model)
                }
                .zIndex(4)
            }

            if model.restoreJson != nil, let summary = model.restoreSummary {
                BottomSheetOverlay(onScrimTap: { model.cancelRestore() }) {
                    RestoreConfirmSheet(model: model, summary: summary)
                }
                .zIndex(4)
            }
        }
        .animation(.easeInOut(duration: 0.16), value: model.dataNotice?.id)
    }

    // ---- Files -------------------------------------------------------------------------

    private func handleImportResult(_ result: Result<[URL], Error>) {
        switch result {
        case .success(let urls):
            guard let url = urls.first else { return }
            switch DueDashDocuments.readText(from: url) {
            case .success(let csv):
                model.previewImport(csvText: csv)
            case .failure:
                model.notifyData("Couldn't read that file. Try another one.")
            }
        case .failure(let error):
            if (error as NSError).code != NSUserCancelledError {
                model.notifyData("Couldn't read that file. Try another one.")
            }
        }
    }

    private func handleRestoreResult(_ result: Result<[URL], Error>) {
        switch result {
        case .success(let urls):
            guard let url = urls.first else { return }
            switch DueDashDocuments.readText(from: url) {
            case .success(let json):
                model.previewRestore(backupJson: json)
            case .failure:
                model.notifyData("Couldn't read that file. Try another one.")
            }
        case .failure(let error):
            if (error as NSError).code != NSUserCancelledError {
                model.notifyData("Couldn't read that file. Try another one.")
            }
        }
    }

    private func beginExport(_ kind: ExportKind) {
        let text: String?
        switch kind {
        case .csv:
            text = model.exportCsvText()
        case .backup:
            text = model.exportBackupText()
        }
        guard let text else { return }
        exportKind = kind
        exportDocument = TextFileDocument(text: text)
        showExporter = true
    }

    private func handleExportResult(_ result: Result<URL, Error>) {
        switch result {
        case .success:
            model.notifyData(exportKind == .csv ? "CSV exported." : "Backup saved.")
        case .failure(let error):
            if (error as NSError).code != NSUserCancelledError {
                model.notifyData(
                    exportKind == .csv ? "Couldn't save the CSV file." : "Couldn't save the backup file."
                )
            }
        }
    }

    // ---- Notifications -----------------------------------------------------------------

    private func enableNotifications() {
        Task {
            let status = await NotificationScheduler.authorizationStatus()
            if status == .notDetermined {
                let granted = await NotificationScheduler.requestAuthorization()
                if granted {
                    await model.rescheduleNotifications()
                } else {
                    NotificationScheduler.openSystemSettings()
                }
            } else {
                NotificationScheduler.openSystemSettings()
            }
        }
    }
}
