import Foundation
import DueDashCore

extension Error {
    var dueDashMessage: String {
        if let coreError = self as? CoreError {
            switch coreError {
            case .Validation(_, let detail),
                 .Stale(let detail),
                 .NotFound(let detail),
                 .Conflict(let detail),
                 .Parse(let detail),
                 .Storage(let detail),
                 .Restore(let detail):
                return detail
            }
        }
        return "Something went wrong. Try again."
    }
}

/// App-scoped state and command execution. Every business rule, date calculation,
/// optimistic overlay and rollback lives in the Rust core; this model only mirrors the
/// Android state machine and moves values into SwiftUI projections.
@MainActor
final class AppModel: ObservableObject {
    private var core: DueDash?
    private let settings: AppSettingsStore
    let locations: AppStorageLocations
    private let schedulesNotifications: Bool
    private var queryToday: CivilDate?

    @Published private(set) var startupError: String?
    @Published private(set) var view: HomeView?
    @Published private(set) var filter: TypeFilter = .all
    @Published var expandedItemId: String?
    @Published private(set) var details: ItemDetails?
    @Published var completedExpanded = false
    @Published private(set) var history: HistoryPage?
    @Published private(set) var recentlyDeleted: RecentlyDeletedPage?

    // Search / command palette
    @Published var paletteOpen = false
    @Published var paletteQuery = ""
    @Published private(set) var palette: PaletteResponse?
    @Published private(set) var paletteLoading = false

    // Transient highlights, forms and sheets
    @Published private(set) var highlight: RowHighlight?
    @Published var activeSheet: ActiveSheet?
    @Published private(set) var addForm: AddForm?
    @Published private(set) var editForms: [String: EditForm] = [:]
    @Published private(set) var partialPayForm: PartialPayForm?
    @Published private(set) var formError: String?

    // Import / export / backup
    @Published private(set) var importCsv: String?
    @Published private(set) var importPreview: ImportPreview?
    @Published private(set) var importLoading = false
    @Published private(set) var importError: String?
    @Published private(set) var restoreJson: String?
    @Published private(set) var restoreSummary: BackupSummary?
    @Published private(set) var restoreError: String?

    // App-level notices and undo toasts
    @Published private(set) var dataNotice: DataNotice?
    @Published private(set) var undoToast: UndoToast?

    private var historyOpen = false
    private var historyItemId: String?
    private var lastPayAt: [String: TimeInterval] = [:]
    private var noticeId: Int = 0
    private var highlightId: Int = 0
    private var toastId: Int = 0
    private var noticeTask: Task<Void, Never>?
    private var highlightTask: Task<Void, Never>?
    private var undoToastTask: Task<Void, Never>?

    init(settings: AppSettingsStore, locations: AppStorageLocations, schedulesNotifications: Bool = true) {
        self.settings = settings
        self.locations = locations
        self.schedulesNotifications = schedulesNotifications
        do {
            let opened = try DueDash(dbPath: locations.databaseURL.path)
            self.core = opened
            let today = CivilDate.today()
            let initial = try opened.setQuery(query: HomeQuery(today: today, filter: .all))
            self.queryToday = today
            self.view = initial
            self.filter = initial.filter
        } catch {
            self.core = nil
            self.startupError = error.dueDashMessage
        }
        scheduleReminders()
    }

    // ---- Query / lifecycle -----------------------------------------------------------

    private func loadView(_ next: HomeView) {
        view = next
        filter = next.filter
        if let expanded = expandedItemId {
            let stillExists = next.sections.contains { section in
                section.rows.contains { $0.item.id == expanded }
            }
            if !stillExists {
                expandedItemId = nil
                details = nil
            }
        }
    }

    private func ensureQueryFresh() -> Bool {
        guard let core else { return false }
        let today = CivilDate.today()
        if queryToday == today { return true }
        do {
            let next = try core.setQuery(query: HomeQuery(today: today, filter: filter))
            queryToday = today
            loadView(next)
            return true
        } catch {
            showMessage(error.dueDashMessage)
            return false
        }
    }

    /// Re-evaluates "today" and the active filter, then refreshes open secondary state.
    func handleForeground() {
        guard let core else { return }
        let today = CivilDate.today()
        do {
            let next = try core.setQuery(query: HomeQuery(today: today, filter: filter))
            queryToday = today
            loadView(next)
        } catch {
            showMessage(error.dueDashMessage)
        }
        refreshDetails()
        if historyOpen { refreshHistory() }
        scheduleReminders()
    }

    func setFilter(_ newFilter: TypeFilter) {
        guard filter != newFilter, let core else { return }
        filter = newFilter
        let today = CivilDate.today()
        do {
            let next = try core.setQuery(query: HomeQuery(today: today, filter: newFilter))
            queryToday = today
            loadView(next)
        } catch {
            showMessage(error.dueDashMessage)
        }
    }

    // ---- Detail expansion ------------------------------------------------------------

    func toggleExpanded(_ itemId: String) {
        if expandedItemId == itemId {
            expandedItemId = nil
        } else {
            expandItem(itemId)
        }
    }

    func expandItem(_ itemId: String) {
        if expandedItemId == itemId { return }
        expandedItemId = itemId
        details = nil
        refreshDetails()
    }

    func collapseExpanded() {
        guard expandedItemId != nil else { return }
        expandedItemId = nil
    }

    private func refreshDetails() {
        guard let itemId = expandedItemId, let core else { return }
        if let loaded = try? core.itemDetails(itemId: itemId) {
            if expandedItemId == itemId {
                details = loaded
            }
        } else if expandedItemId == itemId {
            expandedItemId = nil
            details = nil
        }
    }

    func setCompletedExpanded(_ expanded: Bool) {
        completedExpanded = expanded
    }

    // ---- Row actions -----------------------------------------------------------------

    private func payOnce(_ itemId: String, command: Command) {
        let now = ProcessInfo.processInfo.systemUptime
        if let previous = lastPayAt[itemId], now - previous < 0.7 { return }
        lastPayAt[itemId] = now
        execute(command)
    }

    func pay(_ itemId: String) {
        payOnce(itemId, command: .markPaid(itemId: itemId, amountInput: nil, commandId: nil))
    }

    func payAmount(_ itemId: String, _ amountInput: String) {
        payOnce(itemId, command: .markPaid(itemId: itemId, amountInput: amountInput, commandId: nil))
    }

    func delete(_ itemId: String) {
        execute(.deleteItem(itemId: itemId))
    }

    func undoPayment(_ paymentId: String) {
        execute(.undoPayment(paymentId: paymentId))
    }

    func undoDelete(_ itemId: String) {
        execute(.undoDelete(itemId: itemId))
    }

    func performUndo(_ action: UndoAction) {
        switch action {
        case .payment(let paymentId):
            undoPayment(paymentId)
        case .delete(let itemId):
            undoDelete(itemId)
        }
    }

    func performUndoFromToast() {
        guard let toast = undoToast, let action = toast.action else {
            undoToast = nil
            return
        }
        undoToastTask?.cancel()
        undoToast = nil
        performUndo(action)
    }

    func changeDueDate(_ itemId: String, _ date: CivilDate) {
        execute(.updateItem(
            itemId: itemId,
            patch: ItemPatch(
                name: nil,
                amountInput: nil,
                dueDate: date,
                itemType: nil,
                repeatRule: nil,
                installments: nil,
                amountMode: nil
            )
        ))
    }

    func changeType(_ itemId: String, _ type: ItemType) {
        execute(.updateItem(
            itemId: itemId,
            patch: ItemPatch(
                name: nil,
                amountInput: nil,
                dueDate: nil,
                itemType: type,
                repeatRule: nil,
                installments: nil,
                amountMode: nil
            )
        ))
    }

    func restoreCompleted(_ itemId: String) {
        execute(.restoreCompleted(itemId: itemId))
    }

    // ---- Search / command palette ----------------------------------------------------

    func openPalette() {
        guard !paletteOpen else { return }
        paletteOpen = true
        paletteQuery = ""
        palette = nil
        paletteLoading = true
        runPaletteSearch("")
    }

    func closePalette() {
        guard paletteOpen else { return }
        paletteOpen = false
        paletteQuery = ""
        palette = nil
        paletteLoading = false
    }

    func onPaletteQueryChange(_ query: String) {
        guard paletteOpen else { return }
        paletteQuery = query
        palette = nil
        paletteLoading = true
        runPaletteSearch(query)
    }

    private func runPaletteSearch(_ query: String) {
        guard let core else {
            paletteLoading = false
            return
        }
        do {
            let response = try core.search(query: query)
            if paletteOpen && paletteQuery == query {
                palette = response
                paletteLoading = false
            }
        } catch {
            if paletteOpen && paletteQuery == query {
                paletteLoading = false
            }
            showMessage(error.dueDashMessage)
        }
    }

    func pickPaletteHit(_ itemId: String) {
        closePalette()
        expandItem(itemId)
    }

    func runPalette(
        onTheme: @escaping () -> Void,
        onImport: @escaping () -> Void,
        onExport: @escaping () -> Void
    ) {
        guard paletteOpen else { return }
        let query = paletteQuery
        let response: PaletteResponse
        if let existing = palette, existing.query == query {
            response = existing
        } else if let core, let fetched = try? core.search(query: query) {
            response = fetched
            if paletteOpen && paletteQuery == query {
                palette = fetched
                paletteLoading = false
            }
        } else {
            return
        }
        if let command = response.command {
            guard command.canExecute else { return }
            switch command.kind {
            case .pay:
                guard let itemId = command.targetItemId else { return }
                closePalette()
                pay(itemId)
            case .add:
                let name = command.argument
                closePalette()
                openAddSheetWithName(name)
            case .theme:
                closePalette()
                recordRecent(.theme, itemId: nil)
                onTheme()
            case .`import`:
                closePalette()
                recordRecent(.`import`, itemId: nil)
                onImport()
            case .export:
                closePalette()
                recordRecent(.export, itemId: nil)
                onExport()
            }
            return
        }
        if let best = response.results.first {
            pickPaletteHit(best.row.item.id)
        }
    }

    private func recordRecent(_ kind: RecentActionKind, itemId: String?) {
        try? core?.recordRecentAction(kind: kind, itemId: itemId)
    }

    // ---- Add sheet -------------------------------------------------------------------

    func openAddSheet() {
        openAddSheetWithName("")
    }

    func openAddSheetWithName(_ name: String) {
        if addForm != nil {
            activeSheet = .add
            return
        }
        guard let core else { return }
        let today = view?.today ?? CivilDate.today()
        let suggestion = (try? core.suggest(name: name))
            ?? Suggestion(itemType: .bill, repeatRule: .monthly)
        let anchor = (try? anchorDayFor(dueDate: today, repeatRule: suggestion.repeatRule))
            ?? Int64(today.day)
        let draft = ItemFormDraft(
            name: name,
            amountText: "",
            dueDate: today,
            anchorDay: anchor,
            itemType: suggestion.itemType,
            repeatRule: suggestion.repeatRule
        )
        addForm = AddForm(draft: draft)
        activeSheet = .add
    }

    func dismissSheet() {
        activeSheet = nil
        formError = nil
    }

    func cancelAdd() {
        activeSheet = nil
        addForm = nil
        formError = nil
    }

    func onAddNameChanged(_ name: String) {
        guard var form = addForm else { return }
        form.draft.name = name
        addForm = form
        guard let core, let suggestion = try? core.suggest(name: name) else { return }
        guard var latest = addForm, latest.draft.name == name else { return }
        let nextType = latest.typeTouched ? latest.draft.itemType : suggestion.itemType
        let nextRepeat = latest.repeatTouched ? latest.draft.repeatRule : suggestion.repeatRule
        let nextAnchor = nextRepeat != latest.draft.repeatRule
            ? ((try? anchorDayFor(dueDate: latest.draft.dueDate, repeatRule: nextRepeat)) ?? latest.draft.anchorDay)
            : latest.draft.anchorDay
        latest.draft.itemType = nextType
        latest.draft.repeatRule = nextRepeat
        latest.draft.anchorDay = nextAnchor
        addForm = latest
    }

    func updateAddDraft(_ draft: ItemFormDraft) {
        guard var form = addForm else { return }
        form.draft = draft
        addForm = form
        formError = nil
    }

    func setAddType(_ type: ItemType) {
        guard var form = addForm else { return }
        form.draft.itemType = type
        form.typeTouched = true
        addForm = form
    }

    func setAddRepeat(_ repeatRule: RepeatRule) {
        guard var form = addForm else { return }
        let anchor = (try? anchorDayFor(dueDate: form.draft.dueDate, repeatRule: repeatRule))
            ?? form.draft.anchorDay
        form.draft.repeatRule = repeatRule
        form.draft.anchorDay = anchor
        form.repeatTouched = true
        addForm = form
    }

    func setAddDate(_ date: CivilDate) {
        guard var form = addForm else { return }
        let anchor = (try? anchorDayFor(dueDate: date, repeatRule: form.draft.repeatRule))
            ?? form.draft.anchorDay
        form.draft.dueDate = date
        form.draft.anchorDay = anchor
        addForm = form
    }

    func applyAddQuickDate(_ action: QuickDateAction) {
        guard let form = addForm else { return }
        let today = view?.today ?? CivilDate.today()
        do {
            let next = try quickDate(
                action: action,
                currentDate: form.draft.dueDate,
                anchorDay: form.draft.anchorDay,
                repeatRule: form.draft.repeatRule,
                today: today
            )
            var draft = form.draft
            draft.dueDate = next
            updateAddDraft(draft)
        } catch {
            showMessage(error.dueDashMessage)
        }
    }

    func saveAdd() {
        guard let form = addForm else { return }
        if execute(.addItem(draft: toItemDraft(form.draft))) {
            if activeSheet == .add { activeSheet = nil }
            addForm = nil
        }
    }

    // ---- Edit sheet ------------------------------------------------------------------

    func openEditSheet(_ itemId: String) {
        if editForms[itemId] != nil {
            activeSheet = .edit(itemId)
            return
        }
        guard let core else { return }
        let loaded: ItemDetails
        do {
            loaded = try core.itemDetails(itemId: itemId)
        } catch {
            showMessage(error.dueDashMessage)
            return
        }
        let row = loaded.row
        let item = row.item
        let hasInstallments = item.installmentsPaid != nil && item.installmentsTotal != nil
        let defaultMode = defaultAmountModeFor(itemType: item.itemType, hasInstallments: hasInstallments)
        let draft = ItemFormDraft(
            name: item.name,
            amountText: row.amountInput,
            dueDate: item.dueDate,
            anchorDay: item.anchorDay,
            itemType: item.itemType,
            repeatRule: item.repeatRule,
            installmentsEnabled: hasInstallments,
            installmentsPaid: String(item.installmentsPaid ?? 0),
            installmentsTotal: String(item.installmentsTotal ?? 0),
            amountModeOverride: item.amountMode != defaultMode ? item.amountMode : nil
        )
        let form = EditForm(
            itemId: itemId,
            original: item,
            originalAmountInput: row.amountInput,
            draft: draft
        )
        editForms[itemId] = form
        activeSheet = .edit(itemId)
    }

    func updateEditDraft(_ itemId: String, _ draft: ItemFormDraft) {
        guard var form = editForms[itemId] else { return }
        form.draft = draft
        editForms[itemId] = form
        formError = nil
    }

    private func updateEditDraft(_ itemId: String, transform: (inout ItemFormDraft) -> Void) {
        guard var form = editForms[itemId] else { return }
        transform(&form.draft)
        editForms[itemId] = form
        formError = nil
    }

    func setEditType(_ itemId: String, _ type: ItemType) {
        updateEditDraft(itemId) { $0.itemType = type }
    }

    func setEditRepeat(_ itemId: String, _ repeatRule: RepeatRule) {
        updateEditDraft(itemId) { draft in
            draft.repeatRule = repeatRule
            draft.anchorDay = (try? anchorDayFor(dueDate: draft.dueDate, repeatRule: repeatRule))
                ?? draft.anchorDay
        }
    }

    func setEditDate(_ itemId: String, _ date: CivilDate) {
        updateEditDraft(itemId) { draft in
            draft.dueDate = date
            draft.anchorDay = (try? anchorDayFor(dueDate: date, repeatRule: draft.repeatRule))
                ?? draft.anchorDay
        }
    }

    func applyEditQuickDate(_ itemId: String, _ action: QuickDateAction) {
        guard let form = editForms[itemId] else { return }
        let today = view?.today ?? CivilDate.today()
        do {
            let next = try quickDate(
                action: action,
                currentDate: form.draft.dueDate,
                anchorDay: form.draft.anchorDay,
                repeatRule: form.draft.repeatRule,
                today: today
            )
            updateEditDraft(itemId) { $0.dueDate = next }
        } catch {
            showMessage(error.dueDashMessage)
        }
    }

    func saveEdit(_ itemId: String) {
        guard let form = editForms[itemId] else { return }
        guard let patch = form.buildPatch() else {
            if activeSheet == .edit(itemId) { activeSheet = nil }
            editForms.removeValue(forKey: itemId)
            return
        }
        if execute(.updateItem(itemId: itemId, patch: patch)) {
            if activeSheet == .edit(itemId) { activeSheet = nil }
            editForms.removeValue(forKey: itemId)
            if expandedItemId == itemId {
                expandedItemId = nil
                details = nil
            }
        }
    }

    func cancelEdit(_ itemId: String) {
        if activeSheet == .edit(itemId) { activeSheet = nil }
        editForms.removeValue(forKey: itemId)
        formError = nil
    }

    // ---- Partial payment sheet -------------------------------------------------------

    func openPartialPay(_ itemId: String) {
        guard let row = view?.sections.flatMap({ $0.rows }).first(where: { $0.item.id == itemId }),
              row.canPay else { return }
        let form: PartialPayForm
        if let existing = partialPayForm, existing.itemId == itemId {
            form = existing
        } else {
            form = PartialPayForm(
                itemId: itemId,
                itemName: row.item.name,
                outstandingText: row.amountText,
                amountInput: row.amountInput
            )
        }
        partialPayForm = form
        activeSheet = .partialPay
    }

    func updatePartialPayAmount(_ input: String) {
        guard var form = partialPayForm else { return }
        form.amountInput = input
        partialPayForm = form
        formError = nil
    }

    func savePartialPay() {
        guard let form = partialPayForm else { return }
        if execute(.markPaid(itemId: form.itemId, amountInput: form.amountInput, commandId: nil)) {
            if activeSheet == .partialPay { activeSheet = nil }
            partialPayForm = nil
        }
    }

    func cancelPartialPay() {
        let itemId = partialPayForm?.itemId
        if case .partialPay = activeSheet {
            if itemId == nil || activeSheet == .partialPay {
                activeSheet = nil
            }
        }
        partialPayForm = nil
        formError = nil
    }

    // ---- Core execution --------------------------------------------------------------

    @discardableResult
    private func execute(_ command: Command) -> Bool {
        executeLocked(command)
    }

    @discardableResult
    private func executeLocked(_ command: Command) -> Bool {
        formError = nil
        guard let core else { return false }
        guard ensureQueryFresh() else { return false }
        let pending: PendingView
        do {
            pending = try core.submit(command: command)
        } catch {
            let message = error.dueDashMessage
            formError = message
            showMessage(message)
            return false
        }
        // Paint the optimistic projection immediately, then commit.
        loadView(pending.view)

        let outcome: CommitOutcome
        do {
            outcome = try core.commit(token: pending.token)
        } catch {
            if let recovered = try? core.discard(token: pending.token) {
                loadView(recovered)
            } else {
                expandedItemId = nil
                details = nil
            }
            showMessage(error.dueDashMessage)
            return false
        }
        loadView(outcome.view)

        if case .deleteItem(let itemId) = command {
            editForms.removeValue(forKey: itemId)
            if partialPayForm?.itemId == itemId { partialPayForm = nil }
        }

        let ok = announce(outcome)
        if ok {
            switch command {
            case .markPaid:
                if let itemId = outcome.itemId {
                    recordRecent(.paid, itemId: itemId)
                }
            case .addItem:
                if let itemId = outcome.itemId {
                    recordRecent(.added, itemId: itemId)
                }
            default:
                break
            }
            switch command {
            case .undoPayment, .undoDelete:
                if let restoredId = outcome.itemId {
                    highlightId += 1
                    let token = highlightId
                    highlight = RowHighlight(itemId: restoredId, token: token)
                    showRestoredToast()
                    highlightTask?.cancel()
                    highlightTask = Task { [weak self] in
                        try? await Task.sleep(nanoseconds: 1_000_000_000)
                        guard !Task.isCancelled else { return }
                        if let self, self.highlight?.token == token { self.highlight = nil }
                    }
                }
            default:
                break
            }
        }
        refreshDetails()
        if historyOpen { refreshHistory() }
        scheduleReminders()
        return ok
    }

    private func announce(_ outcome: CommitOutcome) -> Bool {
        if let failure = outcome.failure {
            formError = failure.message
            showMessage(failure.message)
            return false
        }
        guard let offer = outcome.undo else { return true }
        let action: UndoAction?
        if let paymentId = offer.paymentId {
            action = .payment(paymentId)
        } else if let itemId = offer.itemId {
            action = .delete(itemId)
        } else {
            action = nil
        }
        if let action {
            showUndoToast(message: offer.message, action: action)
        }
        return true
    }

    private func showUndoToast(message: String, action: UndoAction) {
        toastId += 1
        let id = toastId
        undoToast = UndoToast(id: id, message: message, action: action, restored: false)
        undoToastTask?.cancel()
        undoToastTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            guard !Task.isCancelled else { return }
            if let self, self.undoToast?.id == id { self.undoToast = nil }
        }
    }

    private func showRestoredToast() {
        toastId += 1
        let id = toastId
        undoToast = UndoToast(id: id, message: "Restored", action: nil, restored: true)
        undoToastTask?.cancel()
        undoToastTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled else { return }
            if let self, self.undoToast?.id == id { self.undoToast = nil }
        }
    }

    // ---- History ---------------------------------------------------------------------

    func openHistory(itemId: String? = nil) {
        closePalette()
        historyOpen = true
        historyItemId = itemId
        history = nil
        recentlyDeleted = nil
        refreshHistory()
    }

    func closeHistory() {
        historyOpen = false
        historyItemId = nil
    }

    func reloadHistory() {
        guard historyOpen else { return }
        refreshHistory()
    }

    private func refreshHistory() {
        guard historyOpen, let core else { return }
        do {
            let itemId = historyItemId
            let loadedHistory = try core.history(itemId: itemId)
            let deleted = try core.recentlyDeleted()
            history = loadedHistory
            recentlyDeleted = deleted
        } catch {
            showMessage(error.dueDashMessage)
        }
    }

    func restoreDeleted(_ itemId: String) {
        undoDelete(itemId)
    }

    // ---- App-level notices -----------------------------------------------------------

    func showMessage(_ text: String) {
        notifyData(text)
    }

    func notifyData(_ text: String) {
        noticeId += 1
        let id = noticeId
        dataNotice = DataNotice(id: id, text: text)
        noticeTask?.cancel()
        noticeTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            if let self, self.dataNotice?.id == id { self.dataNotice = nil }
        }
    }

    func clearDataNotice(_ id: Int) {
        if dataNotice?.id == id { dataNotice = nil }
    }

    // ---- Import / export / backup ----------------------------------------------------

    func previewImport(csvText: String) {
        importCsv = csvText
        importPreview = nil
        importLoading = true
        importError = nil
        guard let core else { return }
        do {
            let preview = try core.previewImport(csvText: csvText)
            if importCsv == csvText {
                importPreview = preview
                importLoading = false
            }
        } catch {
            if importCsv == csvText {
                importLoading = false
                importError = error.dueDashMessage
            }
        }
    }

    func cancelImport() {
        importCsv = nil
        importPreview = nil
        importLoading = false
        importError = nil
    }

    func commitImport() {
        guard let csv = importCsv, let core else { return }
        importLoading = true
        importError = nil
        do {
            let outcome = try core.commitImport(csvText: csv)
            importCsv = nil
            importPreview = nil
            importLoading = false
            importError = nil
            loadView(outcome.view)
            refreshDetails()
            if historyOpen { refreshHistory() }
            scheduleReminders()
            let imported = outcome.result.importedCount
            let skipped = outcome.result.skippedCount
            let noun = imported == 1 ? "item" : "items"
            let skippedText: String
            if skipped <= 0 {
                skippedText = ""
            } else if skipped == 1 {
                skippedText = " · skipped 1 row"
            } else {
                skippedText = " · skipped \(skipped) rows"
            }
            notifyData("Imported \(imported) \(noun)\(skippedText)")
        } catch {
            importLoading = false
            importError = error.dueDashMessage
        }
    }

    func previewRestore(backupJson: String) {
        do {
            let summary = try previewBackupRestore(backup: backupJson)
            restoreJson = backupJson
            restoreSummary = summary
            restoreError = nil
        } catch {
            notifyData(error.dueDashMessage)
        }
    }

    func cancelRestore() {
        restoreJson = nil
        restoreSummary = nil
        restoreError = nil
    }

    func confirmRestore() {
        guard let json = restoreJson, let core else { return }
        do {
            let next = try core.restoreBackup(backup: json)
            restoreJson = nil
            restoreSummary = nil
            restoreError = nil
            expandedItemId = nil
            details = nil
            editForms = [:]
            partialPayForm = nil
            addForm = nil
            activeSheet = nil
            loadView(next)
            if historyOpen { refreshHistory() }
            scheduleReminders()
            notifyData("Backup restored")
        } catch {
            restoreError = error.dueDashMessage
        }
    }

    func exportCsvText() -> String? {
        guard let core else { return nil }
        do {
            return try core.exportCsv()
        } catch {
            notifyData(error.dueDashMessage)
            return nil
        }
    }

    func exportBackupText() -> String? {
        guard let core else { return nil }
        do {
            return try core.exportBackup()
        } catch {
            notifyData(error.dueDashMessage)
            return nil
        }
    }

    // ---- Notifications ---------------------------------------------------------------

    func scheduleReminders() {
        guard schedulesNotifications else { return }
        Task { [weak self] in
            await self?.rescheduleNotifications()
        }
    }

    func rescheduleNotifications() async {
        guard schedulesNotifications, let core else { return }
        let today = CivilDate.today()
        let events = (try? core.reminderEvents(today: today)) ?? []
        let activeAgenda = (try? core.agenda(today: today, limit: nil)) ?? []
        await NotificationScheduler.reschedule(
            events: events,
            activeAgenda: activeAgenda,
            hideAmounts: settings.appLockEnabled
        )
    }

    /// Scrub and re-post reminders after the app lock preference changes.
    func refreshPrivacyNotifications() {
        Task { [weak self] in
            await NotificationScheduler.cancelAllReminders()
            await self?.rescheduleNotifications()
        }
    }

    func handleNotificationAction(_ action: DueDashNotificationAction) {
        switch action {
        case .markPaid(let itemId, let commandId):
            handleNotificationMarkPaid(itemId: itemId, commandId: commandId)
        case .undoPayment(let paymentId, let itemIdHint):
            handleNotificationUndo(paymentId: paymentId, itemIdHint: itemIdHint)
        }
    }

    private func handleNotificationMarkPaid(itemId: String, commandId: String) {
        guard let core else { return }
        let detailsBefore = try? core.itemDetails(itemId: itemId)
        do {
            let pending = try core.submit(
                command: .markPaid(itemId: itemId, amountInput: nil, commandId: commandId)
            )
            let outcome = try core.commit(token: pending.token)
            loadView(outcome.view)
            if let failure = outcome.failure {
                showMessage(failure.message)
                return
            }
            if let paymentId = outcome.paymentId {
                let itemName = detailsBefore?.row.item.name ?? "Item"
                let amountText = detailsBefore?.row.amountText
                let hide = settings.appLockEnabled
                Task {
                    await NotificationScheduler.cancelReminders(itemId: itemId)
                    await NotificationScheduler.postPaidConfirmation(
                        itemId: itemId,
                        itemName: itemName,
                        amountText: amountText,
                        paymentId: paymentId,
                        hideAmounts: hide
                    )
                    await rescheduleNotifications()
                }
            }
            refreshDetails()
            if historyOpen { refreshHistory() }
        } catch {
            showMessage(error.dueDashMessage)
        }
    }

    private func handleNotificationUndo(paymentId: String, itemIdHint: String?) {
        guard let core else { return }
        let historyBefore = try? core.history(itemId: nil)
        let itemId = historyBefore?.payments.first(where: { $0.id == paymentId })?.itemId ?? itemIdHint
        do {
            let pending = try core.submit(command: .undoPayment(paymentId: paymentId))
            let outcome = try core.commit(token: pending.token)
            loadView(outcome.view)
            if let failure = outcome.failure {
                showMessage(failure.message)
                return
            }
            if let itemId {
                Task { await NotificationScheduler.cancelPaid(itemId: itemId) }
            }
            refreshDetails()
            if historyOpen { refreshHistory() }
            scheduleReminders()
        } catch {
            showMessage(error.dueDashMessage)
        }
    }
}
