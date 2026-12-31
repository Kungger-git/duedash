#if DEBUG
import Foundation
import SwiftUI
import DueDashCore

struct QASelfCheckResult: Identifiable {
    let id = UUID()
    let name: String
    let passed: Bool
    let detail: String
}

struct QASelfCheckReport {
    let results: [QASelfCheckResult]

    var passedCount: Int {
        results.filter { $0.passed }.count
    }

    var allPassed: Bool {
        results.allSatisfy { $0.passed }
    }

    var summary: String {
        allPassed
            ? "PASSED · \(passedCount)/\(results.count)"
            : "FAILED · \(passedCount)/\(results.count) checks passed"
    }
}

private struct QAFailure: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

private func expect(_ condition: Bool, _ message: String) throws {
    if !condition {
        throw QAFailure(message: message)
    }
}

private func rows(_ view: HomeView) -> [RowView] {
    view.sections.flatMap { $0.rows }
}

/// Debug-only launch self-check. Exercises the Rust core and the app model against an
/// isolated temporary SQLite database so device smoke checks do not need UI automation
/// and never touch the user's real data or notification schedule.
enum QASelfCheck {
    static var isRequested: Bool {
        ProcessInfo.processInfo.arguments.contains("--qa-self-check")
    }

    static var resetRequested: Bool {
        ProcessInfo.processInfo.arguments.contains("--qa-reset")
    }

    static func resetIfRequested() {
        guard resetRequested else { return }
        AppStorageLocations.make().reset()
    }

    @MainActor
    static func run() -> QASelfCheckReport {
        var results: [QASelfCheckResult] = []

        func check(_ name: String, _ body: () throws -> String) {
            do {
                let detail = try body()
                results.append(QASelfCheckResult(name: name, passed: true, detail: detail))
            } catch {
                results.append(QASelfCheckResult(
                    name: name,
                    passed: false,
                    detail: error.localizedDescription
                ))
            }
        }

        let scratch = FileManager.default.temporaryDirectory
            .appendingPathComponent("DueDashQASelfCheck-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
        let today = CivilDate.today()
        let corePath = scratch.appendingPathComponent("qa.db").path
        var core: DueDash?
        var rentId = ""
        var coffeeId = ""

        func requireCore() throws -> DueDash {
            guard let core else {
                throw QAFailure(message: "database was not opened")
            }
            return core
        }

        check("open fresh database") {
            let opened = try DueDash(dbPath: corePath)
            core = opened
            let view = try opened.setQuery(query: HomeQuery(today: today, filter: .all))
            try expect(!view.hasAnyItems, "expected an empty first-run view")
            return "fresh SQLite session"
        }

        check("add item and PHP formatting") {
            let draft = ItemDraft(
                name: "Rent",
                amountInput: "1,200.50",
                dueDate: today,
                itemType: .bill,
                repeatRule: .once,
                installments: nil,
                amountMode: nil
            )
            let pending = try requireCore().submit(command: .addItem(draft: draft))
            let outcome = try requireCore().commit(token: pending.token)
            try expect(outcome.failure == nil, outcome.failure?.message ?? "add failed")
            guard let row = rows(outcome.view).first(where: { $0.item.name == "Rent" }) else {
                throw QAFailure(message: "added item missing from home view")
            }
            rentId = row.item.id
            try expect(row.item.amountCents == 120_050, "expected 120050 centavos")
            try expect(row.amountText == formatPhp(cents: 120_050), "unexpected amount label")
            try expect(row.canPay, "new item should be payable")
            return row.amountText
        }

        check("partial payment and undo") {
            let pending = try requireCore().submit(
                command: .markPaid(itemId: rentId, amountInput: "500", commandId: nil)
            )
            let outcome = try requireCore().commit(token: pending.token)
            try expect(outcome.failure == nil, outcome.failure?.message ?? "partial pay failed")
            guard let paymentId = outcome.paymentId else {
                throw QAFailure(message: "partial payment returned no id")
            }
            let details = try requireCore().itemDetails(itemId: rentId)
            try expect(details.totalPaidCents == 50_000, "partial total was not recorded")
            try expect(details.row.item.amountCents == 70_050, "remaining balance wrong")
            try expect(details.paymentCount == 1, "payment count wrong")

            let undoPending = try requireCore().submit(
                command: .undoPayment(paymentId: paymentId)
            )
            let undoOutcome = try requireCore().commit(token: undoPending.token)
            try expect(undoOutcome.failure == nil, undoOutcome.failure?.message ?? "undo failed")
            let restored = try requireCore().itemDetails(itemId: rentId)
            try expect(restored.row.item.amountCents == 120_050, "undo did not restore balance")
            try expect(restored.totalPaidCents == 0, "undo did not zero total paid")
            try expect(
                restored.paymentCount == 1 && restored.payments.allSatisfy { $0.undone },
                "undo did not mark the payment history row undone"
            )
            return "partial \(formatPhp(cents: 50_000)) recorded then undone"
        }

        check("full payment, archive and restore completed") {
            let pending = try requireCore().submit(
                command: .markPaid(itemId: rentId, amountInput: nil, commandId: nil)
            )
            let paid = try requireCore().commit(token: pending.token)
            try expect(paid.failure == nil, paid.failure?.message ?? "full pay failed")
            guard let paymentId = paid.paymentId else {
                throw QAFailure(message: "full payment returned no id")
            }
            let archived = try requireCore().itemDetails(itemId: rentId)
            try expect(archived.row.item.archived, "once item should archive")
            try expect(!archived.row.canPay, "archived item should not be payable")

            let undoPending = try requireCore().submit(
                command: .undoPayment(paymentId: paymentId)
            )
            let undone = try requireCore().commit(token: undoPending.token)
            try expect(undone.failure == nil, undone.failure?.message ?? "full undo failed")
            try expect(
                !(try requireCore().itemDetails(itemId: rentId).row.item.archived),
                "undo did not reactivate item"
            )

            // Pay again, then use the Restore action from the Completed section.
            let repayPending = try requireCore().submit(
                command: .markPaid(itemId: rentId, amountInput: nil, commandId: nil)
            )
            let repaid = try requireCore().commit(token: repayPending.token)
            try expect(repaid.failure == nil, repaid.failure?.message ?? "repay failed")
            let reopenPending = try requireCore().submit(
                command: .restoreCompleted(itemId: rentId)
            )
            let reopened = try requireCore().commit(token: reopenPending.token)
            try expect(reopened.failure == nil, reopened.failure?.message ?? "reopen failed")
            guard let reopenedRow = rows(reopened.view).first(where: { $0.item.id == rentId }) else {
                throw QAFailure(message: "reopened item missing")
            }
            try expect(!reopenedRow.item.archived && reopenedRow.canPay, "item did not reopen")
            return "archived, undone, then reopened from Completed"
        }

        check("delete, recently deleted and restore") {
            let pending = try requireCore().submit(command: .deleteItem(itemId: rentId))
            let deleted = try requireCore().commit(token: pending.token)
            try expect(deleted.failure == nil, deleted.failure?.message ?? "delete failed")
            try expect(
                !rows(deleted.view).contains(where: { $0.item.id == rentId }),
                "deleted item still on home"
            )
            let recentlyDeleted = try requireCore().recentlyDeleted()
            try expect(
                recentlyDeleted.rows.contains(where: { $0.itemId == rentId && $0.canRestore }),
                "deleted item missing from Recently deleted"
            )
            let restorePending = try requireCore().submit(command: .undoDelete(itemId: rentId))
            let restored = try requireCore().commit(token: restorePending.token)
            try expect(restored.failure == nil, restored.failure?.message ?? "undelete failed")
            try expect(
                rows(restored.view).contains(where: { $0.item.id == rentId }),
                "restored item missing from home"
            )
            return "soft delete kept restorable, then restored"
        }

        check("search palette and recent actions") {
            let core = try requireCore()
            let hits = try core.search(query: "rent")
            try expect(
                hits.results.contains(where: { $0.row.item.id == rentId }),
                "name search missed Rent"
            )
            let pay = try core.search(query: "pay rent")
            guard let payCommand = pay.command else {
                throw QAFailure(message: "pay command missing")
            }
            try expect(
                payCommand.kind == .pay
                    && payCommand.canExecute
                    && payCommand.targetItemId == rentId,
                "pay command did not target Rent"
            )
            let theme = try core.search(query: "theme")
            try expect(theme.command?.kind == .theme, "theme command missing")
            try core.recordRecentAction(kind: .paid, itemId: rentId)
            let empty = try core.search(query: "")
            try expect(!empty.recentActions.isEmpty, "recent action was not remembered")
            return "matches, pay/theme commands and recent action"
        }

        check("CSV preview, import and export") {
            let core = try requireCore()
            let csv = """
            Name,Amount,Due Date,Type
            Coffee,₱250.00,12/31/2030,Bill
            Broken,not-money,12/31/2030,Bill
            """
            let preview = try core.previewImport(csvText: csv)
            try expect(preview.validCount == 1 && preview.invalidCount == 1, "preview counts wrong")
            let imported = try core.commitImport(csvText: csv)
            try expect(imported.result.importedCount == 1, "valid row not imported")
            try expect(imported.result.skippedCount == 1, "invalid row not skipped")
            guard let coffee = rows(imported.view).first(where: { $0.item.name == "Coffee" }) else {
                throw QAFailure(message: "Coffee row missing after import")
            }
            coffeeId = coffee.item.id
            try expect(coffee.item.amountCents == 25_000, "imported amount wrong")
            let exported = try core.exportCsv()
            try expect(exported.contains("Rent"), "export missed Rent")
            try expect(exported.contains("Coffee"), "export missed Coffee")
            try expect(!exported.contains("₱"), "export leaked peso symbol")
            return "1 valid + 1 skipped row, export verified"
        }

        check("backup preview and restore") {
            let core = try requireCore()
            let backup = try core.exportBackup()
            let summary = try previewBackupRestore(backup: backup)
            try expect(summary.itemsCount == 2, "expected 2 items in backup, got \(summary.itemsCount)")
            try expect(summary.completedCount == 0, "expected no completed items in backup")

            let deletePending = try core.submit(command: .deleteItem(itemId: coffeeId))
            let deleted = try core.commit(token: deletePending.token)
            try expect(deleted.failure == nil, deleted.failure?.message ?? "setup delete failed")
            try expect(
                !rows(deleted.view).contains(where: { $0.item.id == coffeeId }),
                "setup delete did not hide Coffee"
            )

            _ = try core.restoreBackup(backup: backup)
            let view = try core.setQuery(query: HomeQuery(today: today, filter: .all))
            try expect(
                rows(view).contains(where: { $0.item.id == coffeeId }),
                "restore did not bring Coffee back"
            )
            try expect(
                rows(view).contains(where: { $0.item.id == rentId }),
                "restore did not bring Rent back"
            )
            return "replaced edited database with backup"
        }

        check("agenda and reminder projections") {
            let core = try requireCore()
            let dueDate = CivilDate(date: Calendar.current.date(byAdding: .day, value: 5, to: Date()) ?? Date())
            let draft = ItemDraft(
                name: "Future Due",
                amountInput: "300",
                dueDate: dueDate,
                itemType: .bill,
                repeatRule: .once,
                installments: nil,
                amountMode: nil
            )
            let pending = try core.submit(command: .addItem(draft: draft))
            let outcome = try core.commit(token: pending.token)
            try expect(outcome.failure == nil, outcome.failure?.message ?? "future add failed")
            let agenda = try core.agenda(today: today, limit: nil)
            guard let future = agenda.first(where: { $0.name == "Future Due" }) else {
                throw QAFailure(message: "Future Due missing from agenda")
            }
            try expect(try core.agenda(today: today, limit: 1).count <= 1, "agenda limit ignored")
            let events = try core.reminderEvents(today: today)
            try expect(
                events.contains(where: { $0.itemId == future.itemId && $0.kind == .dueIn3Days }),
                "3-day reminder missing"
            )
            try expect(
                events.contains(where: { $0.itemId == future.itemId && $0.kind == .dueToday }),
                "due-day reminder missing"
            )
            try expect(NotificationScheduler.maxPending == 64, "pending cap changed")
            try expect(NotificationScheduler.triggerHour == 9, "trigger hour changed")
            return "agenda entry + both 09:00 reminder triggers"
        }

        check("form and calendar helpers") {
            let parsed = try parseAmountText(input: "₱1,234.56")
            try expect(parsed == 123_456, "amount parse wrong")
            try expect(formatPhp(cents: parsed) == "₱1,234.56", "amount format wrong")
            let clamp = try quickDate(
                action: .plusMonth,
                currentDate: CivilDate(year: 2027, month: 1, day: 31),
                anchorDay: 31,
                repeatRule: .monthly,
                today: CivilDate(year: 2027, month: 1, day: 1)
            )
            try expect(clamp == CivilDate(year: 2027, month: 2, day: 28), "month-end clamp wrong")
            try expect(defaultAmountModeFor(itemType: .credit, hasInstallments: false) == .statement, "credit mode wrong")
            try expect(defaultAmountModeFor(itemType: .bill, hasInstallments: true) == .fixed, "installment mode wrong")
            return "peso parse/format, anchor clamp and default modes"
        }

        check("bundled logo artwork") {
            for logo in AppLogo.allCases {
                for isDark in [true, false] {
                    let name = logo.assetName(isDark: isDark)
                    try expect(
                        Bundle.module.url(forResource: name, withExtension: "png") != nil,
                        "missing bundled \(name).png"
                    )
                }
            }
            return "\(AppLogo.allCases.count * 2) logo PNGs found"
        }

        check("app model add/validation/pay/undo/edit/partial") {
            let locations = AppStorageLocations.make(
                baseDirectory: scratch.appendingPathComponent("model", isDirectory: true)
            )
            let settings = AppSettingsStore(locations: locations)
            let model = AppModel(
                settings: settings,
                locations: locations,
                schedulesNotifications: false
            )
            try expect(model.startupError == nil, model.startupError ?? "model failed to start")
            try expect(model.view?.hasAnyItems == false, "model did not start empty")

            @MainActor func modelRow(_ name: String) -> RowView? {
                rows(model.view!).first(where: { $0.item.name == name })
            }

            // Invalid add keeps the sheet open and reports the core error inside it.
            model.openAddSheet()
            guard var emptyDraft = model.addForm?.draft else {
                throw QAFailure(message: "add form did not open")
            }
            emptyDraft.amountText = "100"
            emptyDraft.dueDate = today
            emptyDraft.repeatRule = .once
            emptyDraft.itemType = .bill
            model.updateAddDraft(emptyDraft)
            model.saveAdd()
            try expect(model.activeSheet == .add, "invalid add closed the sheet")
            try expect(model.formError != nil, "invalid add showed no error")
            model.cancelAdd()

            model.openAddSheetWithName("Internet")
            guard var internetDraft = model.addForm?.draft else {
                throw QAFailure(message: "add form did not reopen")
            }
            internetDraft.name = "Internet"
            internetDraft.amountText = "999"
            internetDraft.dueDate = today
            internetDraft.repeatRule = .once
            internetDraft.itemType = .bill
            model.updateAddDraft(internetDraft)
            model.saveAdd()
            try expect(model.activeSheet == nil, "valid add left sheet open")
            guard let internet = modelRow("Internet") else {
                throw QAFailure(message: "Internet row missing")
            }
            let internetId = internet.item.id

            model.pay(internetId)
            try expect(model.undoToast != nil, "pay showed no undo toast")
            try expect(modelRow("Internet")?.item.archived == true, "once item did not archive")
            model.performUndoFromToast()
            try expect(modelRow("Internet")?.item.archived == false, "model undo failed")
            try expect(model.highlight?.itemId == internetId, "undo did not highlight row")

            model.openAddSheetWithName("Loan")
            guard var loanDraft = model.addForm?.draft else {
                throw QAFailure(message: "second add form missing")
            }
            loanDraft.name = "Loan"
            loanDraft.amountText = "2000"
            loanDraft.dueDate = today
            loanDraft.repeatRule = .once
            loanDraft.itemType = .bill
            model.updateAddDraft(loanDraft)
            model.saveAdd()
            guard let loan = modelRow("Loan") else {
                throw QAFailure(message: "Loan row missing")
            }
            model.openPartialPay(loan.item.id)
            try expect(model.partialPayForm != nil, "partial pay form did not open")
            model.updatePartialPayAmount("500")
            model.savePartialPay()
            try expect(model.activeSheet == nil, "partial pay sheet stayed open")
            try expect(modelRow("Loan")?.item.amountCents == 150_000, "model partial pay wrong")

            model.openEditSheet(internetId)
            guard var editDraft = model.editForms[internetId]?.draft else {
                throw QAFailure(message: "edit form did not open")
            }
            editDraft.amountText = "1,111"
            model.updateEditDraft(internetId, editDraft)
            model.saveEdit(internetId)
            try expect(modelRow("Internet")?.item.amountCents == 111_100, "model edit wrong")

            return "validation + add + pay/undo + partial + edit"
        }

        check("app model palette/files/settings") {
            let locations = AppStorageLocations.make(
                baseDirectory: scratch.appendingPathComponent("files-model", isDirectory: true)
            )
            let settings = AppSettingsStore(locations: locations)
            let model = AppModel(
                settings: settings,
                locations: locations,
                schedulesNotifications: false
            )
            model.openAddSheetWithName("Internet")
            guard var addDraft = model.addForm?.draft else {
                throw QAFailure(message: "add form did not open")
            }
            addDraft.name = "Internet"
            addDraft.amountText = "999"
            addDraft.dueDate = today
            addDraft.repeatRule = .once
            addDraft.itemType = .bill
            model.updateAddDraft(addDraft)
            model.saveAdd()
            guard let internet = rows(model.view!).first(where: { $0.item.name == "Internet" }) else {
                throw QAFailure(message: "Internet missing")
            }

            model.openPalette()
            model.onPaletteQueryChange("internet")
            try expect(
                model.palette?.results.contains(where: { $0.row.item.id == internet.item.id }) == true,
                "palette did not find Internet"
            )
            model.closePalette()

            guard let backup = model.exportBackupText() else {
                throw QAFailure(message: "backup export returned nil")
            }
            model.previewImport(csvText: "Name,Amount,Due Date,Type\nCoffee,₱250.00,12/31/2030,Bill\n")
            try expect(model.importPreview?.validCount == 1, "import preview count wrong")
            model.commitImport()
            try expect(model.importCsv == nil, "import sheet did not close")
            try expect(
                rows(model.view!).contains(where: { $0.item.name == "Coffee" }),
                "Coffee missing after model import"
            )

            model.previewRestore(backupJson: backup)
            try expect(model.restoreSummary?.itemsCount == 1, "restore preview wrong")
            model.confirmRestore()
            try expect(
                rows(model.view!).contains(where: { $0.item.name == "Internet" })
                    && !rows(model.view!).contains(where: { $0.item.name == "Coffee" }),
                "model restore did not replace data"
            )

            settings.setThemeMode(.light)
            settings.setLogo(.dueDial)
            let reloaded = AppSettingsStore(locations: locations)
            try expect(reloaded.themeMode == .light, "theme did not persist")
            try expect(reloaded.logo == .dueDial, "logo did not persist")
            try expect(!reloaded.appLockEnabled, "app lock should default off")
            reloaded.setAppLockEnabled(true)
            let reloadedLocked = AppSettingsStore(locations: locations)
            try expect(reloadedLocked.appLockEnabled, "app lock preference did not persist")
            let controller = AppLockController(settings: reloadedLocked)
            try expect(!controller.unlocked, "enabled app lock must start locked")
            controller.lockIfNeeded()
            try expect(!controller.unlocked, "lock lifecycle should stay locked")
            return "palette, import/restore, settings.json and lock gate state"
        }

        let report = QASelfCheckReport(results: results)
        for result in results {
            let line = "[QA] \(result.passed ? "PASS" : "FAIL") \(result.name) — \(result.detail)"
            print(line)
            NSLog("%@", line)
        }
        print("[QA] \(report.summary)")
        NSLog("[QA] %@", report.summary)
        return report
    }
}

struct QASelfCheckView: View {
    private let palette = DueDashPalette.dark
    @State private var report: QASelfCheckReport?
    @State private var showApp = false

    var body: some View {
        if showApp {
            DueDashMainView()
        } else {
            ZStack {
                palette.background.ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("DueDash QA self-check")
                            .font(.system(size: 24, weight: .bold))
                            .foregroundStyle(palette.onBackground)
                        if let report {
                            Text(report.summary)
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(report.allPassed ? palette.success : palette.error)
                            ForEach(report.results) { result in
                                HStack(alignment: .top, spacing: 10) {
                                    Image(systemName: result.passed ? "checkmark.circle.fill" : "xmark.circle.fill")
                                        .foregroundStyle(result.passed ? palette.success : palette.error)
                                        .font(.system(size: 18))
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(result.name)
                                            .font(.system(size: 15, weight: .semibold))
                                            .foregroundStyle(palette.onSurface)
                                        Text(result.detail)
                                            .font(.system(size: 13))
                                            .foregroundStyle(palette.onSurfaceVariant)
                                            .fixedSize(horizontal: false, vertical: true)
                                    }
                                    Spacer(minLength: 0)
                                }
                                .padding(12)
                                .background(RoundedRectangle(cornerRadius: 12).fill(palette.surface))
                                .overlay(RoundedRectangle(cornerRadius: 12).stroke(palette.cardBorder, lineWidth: 1))
                            }
                            Button {
                                showApp = true
                            } label: {
                                Text("Open DueDash")
                                    .font(.system(size: 15, weight: .semibold))
                                    .foregroundStyle(palette.onPrimary)
                                    .frame(maxWidth: .infinity, minHeight: 50)
                                    .background(RoundedRectangle(cornerRadius: 12).fill(palette.primary))
                            }
                            .buttonStyle(.plain)
                            .padding(.top, 6)
                        } else {
                            Text("Running checks…")
                                .font(.system(size: 15))
                                .foregroundStyle(palette.onSurfaceVariant)
                        }
                    }
                    .padding(20)
                }
            }
            .task {
                if report == nil {
                    report = QASelfCheck.run()
                }
            }
        }
    }
}
#endif
