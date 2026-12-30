package com.duedash.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.duedash.app.data.DueDashRepository
import com.duedash.core.AmountMode
import com.duedash.core.BackupSummary
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.CommitOutcome
import com.duedash.core.CoreException
import com.duedash.core.HistoryPage
import com.duedash.core.HomeView
import com.duedash.core.ImportPreview
import com.duedash.core.InstallmentInput
import com.duedash.core.InstallmentUpdate
import com.duedash.core.Item
import com.duedash.core.ItemDetails
import com.duedash.core.ItemDraft
import com.duedash.core.ItemPatch
import com.duedash.core.ItemType
import com.duedash.core.PaletteCommandKind
import com.duedash.core.PaletteResponse
import com.duedash.core.QuickDateAction
import com.duedash.core.RecentActionKind
import com.duedash.core.RecentlyDeletedPage
import com.duedash.core.RepeatRule
import com.duedash.core.TypeFilter
import com.duedash.core.anchorDayFor
import com.duedash.core.defaultAmountModeFor
import com.duedash.core.quickDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Editable form values for the Add/Edit bottom sheet. Validation stays in the Rust core. */
data class ItemFormDraft(
    val name: String = "",
    val amountText: String = "",
    val dueDate: CivilDate,
    val anchorDay: Long,
    val itemType: ItemType = ItemType.BILL,
    val repeatRule: RepeatRule = RepeatRule.MONTHLY,
    val installmentsEnabled: Boolean = false,
    val installmentsPaid: String = "0",
    val installmentsTotal: String = "12",
    val amountModeOverride: AmountMode? = null,
)

/** Add form state, kept while the Add sheet is open or dismissed by the scrim. */
data class AddForm(
    val draft: ItemFormDraft,
    val typeTouched: Boolean = false,
    val repeatTouched: Boolean = false,
)

/** Edit draft plus the original values needed to build a minimal patch on Save. */
data class EditForm(
    val itemId: String,
    val original: Item,
    val originalAmountInput: String,
    val draft: ItemFormDraft,
)

data class PartialPayForm(
    val itemId: String,
    val itemName: String,
    val outstandingText: String,
    val amountInput: String,
)

sealed interface ActiveSheet {
    data object Add : ActiveSheet
    data class Edit(val itemId: String) : ActiveSheet
    data class PartialPay(val itemId: String) : ActiveSheet
}

/** UI projection of the home screen. Domain values come from Rust; this is only view state. */
data class HomeUiState(
    val loading: Boolean = true,
    val view: HomeView? = null,
    val filter: TypeFilter = TypeFilter.ALL,
    val expandedItemId: String? = null,
    val details: ItemDetails? = null,
    val completedExpanded: Boolean = false,
    val historyOpen: Boolean = false,
    val history: HistoryPage? = null,
    val historyItemId: String? = null,
    val recentlyDeleted: RecentlyDeletedPage? = null,
    /** Search/command palette state. Ranking and parsing live in Rust. */
    val paletteOpen: Boolean = false,
    val paletteQuery: String = "",
    val palette: PaletteResponse? = null,
    val paletteLoading: Boolean = false,
    /** Row briefly highlighted after a successful Undo. */
    val highlight: RowHighlight? = null,
    val activeSheet: ActiveSheet? = null,
    val addForm: AddForm? = null,
    val editForms: Map<String, EditForm> = emptyMap(),
    val partialPayForm: PartialPayForm? = null,
    /** Validation or conflict message from the form's last Save attempt, shown inside the sheet. */
    val formError: String? = null,
    // ---- Import / export / backup -------------------------------------------------
    /** CSV text waiting in the preview sheet; null when no import is in progress. */
    val importCsv: String? = null,
    val importPreview: ImportPreview? = null,
    val importLoading: Boolean = false,
    val importError: String? = null,
    /** Backup JSON waiting for confirmation; null when no restore is in progress. */
    val restoreJson: String? = null,
    val restoreSummary: BackupSummary? = null,
    val restoreError: String? = null,
    /** App-level notice shown above any screen (export finished, import result, file error). */
    val dataNotice: DataNotice? = null,
)

data class DataNotice(val id: Long, val text: String)

data class RowHighlight(val itemId: String, val token: Long)

sealed interface UndoAction {
    data class Payment(val paymentId: String) : UndoAction
    data class Delete(val itemId: String) : UndoAction
}

sealed interface UiEvent {
    data class Message(val text: String) : UiEvent
    data class Undo(val message: String, val action: UndoAction) : UiEvent
    /** Shown with a check mark for about a second after an Undo succeeds. */
    data object UndoRestored : UiEvent
}

private const val PAY_DOUBLE_TAP_WINDOW_NANOS = 700_000_000L

/**
 * Serializes every core operation through one mutex so optimistic predictions and their
 * commits are applied in strict submission order. Each mutating action paints the
 * predicted view first, then commits it; a failed commit rolls the view back to the
 * authoritative projection and emits the core's failure message.
 */
class HomeViewModel(
    private val repository: DueDashRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private val mutex = Mutex()
    private var suggestJob: Job? = null
    private var paletteJob: Job? = null
    private var paletteGeneration = 0
    private val noticeIds = java.util.concurrent.atomic.AtomicLong(0)
    private val highlightIds = java.util.concurrent.atomic.AtomicLong(0)

    init {
        viewModelScope.launch {
            mutex.withLock {
                try {
                    loadViewLocked(repository.refresh())
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    _events.send(UiEvent.Message(error.userMessage()))
                }
            }
        }
    }

    /** Re-reads the core with the current filter and device date. */
    fun refresh() {
        viewModelScope.launch {
            mutex.withLock {
                try {
                    loadViewLocked(repository.refresh())
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    _events.send(UiEvent.Message(error.userMessage()))
                }
            }
        }
    }

    fun setFilter(filter: TypeFilter) {
        if (_state.value.filter == filter) return
        viewModelScope.launch {
            mutex.withLock {
                _state.update { it.copy(filter = filter) }
                try {
                    loadViewLocked(repository.setFilter(filter))
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    _events.send(UiEvent.Message(error.userMessage()))
                }
            }
        }
    }

    /** One-tap Pay (or swipe right): settles the full outstanding amount. */
    private val lastPayAtNanos = mutableMapOf<String, Long>()

    /**
     * Input-level double-tap guard: a second tap on the same item before the first
     * optimistic cycle update has painted is ignored instead of paying twice.
     */
    private fun payOnce(itemId: String, command: Command) {
        val now = System.nanoTime()
        val previous = lastPayAtNanos[itemId]
        if (previous != null && now - previous < PAY_DOUBLE_TAP_WINDOW_NANOS) return
        lastPayAtNanos[itemId] = now
        run(command)
    }

    fun pay(itemId: String) = payOnce(itemId, Command.MarkPaid(itemId, null, null))

    /** Partial payment from the amount sheet; the core decides partial vs full. */
    fun payAmount(itemId: String, amountInput: String) =
        payOnce(itemId, Command.MarkPaid(itemId, amountInput, null))

    /** Swipe left: soft deletes with an Undo offer. */
    fun delete(itemId: String) = run(Command.DeleteItem(itemId))

    fun undoPayment(paymentId: String) = run(Command.UndoPayment(paymentId))

    fun undoDelete(itemId: String) = run(Command.UndoDelete(itemId))

    fun performUndo(action: UndoAction) {
        when (action) {
            is UndoAction.Payment -> undoPayment(action.paymentId)
            is UndoAction.Delete -> undoDelete(action.itemId)
        }
    }

    fun toggleExpanded(itemId: String) {
        if (_state.value.expandedItemId == itemId) collapseExpanded() else expandItem(itemId)
    }

    /** Expands a row into the shared-element detail view and loads its full details. */
    fun expandItem(itemId: String) {
        if (_state.value.expandedItemId == itemId) return
        _state.update { it.copy(expandedItemId = itemId, details = null) }
        viewModelScope.launch {
            mutex.withLock { refreshDetailsLocked() }
        }
    }

    /**
     * Reverses the row expansion (Back, predictive back or swipe-down). Details are kept
     * so the closing transition can keep painting the same fields.
     */
    fun collapseExpanded() {
        _state.update { current ->
            if (current.expandedItemId == null) current else current.copy(expandedItemId = null)
        }
    }

    fun setCompletedExpanded(expanded: Boolean) {
        _state.update { it.copy(completedExpanded = expanded) }
    }

    // ---- Search / command palette ---------------------------------------------------

    fun openPalette() {
        if (_state.value.paletteOpen) return
        _state.update {
            it.copy(
                paletteOpen = true,
                paletteQuery = "",
                palette = null,
                paletteLoading = true,
            )
        }
        runPaletteSearch("")
    }

    fun closePalette() {
        paletteJob?.cancel()
        paletteGeneration++
        _state.update { current ->
            if (!current.paletteOpen) current else current.copy(
                paletteOpen = false,
                paletteQuery = "",
                palette = null,
                paletteLoading = false,
            )
        }
    }

    fun onPaletteQueryChange(query: String) {
        if (!_state.value.paletteOpen) return
        _state.update {
            it.copy(
                paletteQuery = query,
                palette = null,
                paletteLoading = true,
            )
        }
        runPaletteSearch(query)
    }

    private fun runPaletteSearch(query: String) {
        val generation = ++paletteGeneration
        paletteJob?.cancel()
        paletteJob = viewModelScope.launch {
            val response = try {
                repository.search(query)
            } catch (error: Throwable) {
                rethrowIfCancelled(error)
                if (paletteGeneration == generation) {
                    _state.update { if (it.paletteOpen) it.copy(paletteLoading = false) else it }
                }
                _events.trySend(UiEvent.Message(error.userMessage()))
                return@launch
            }
            _state.update { current ->
                if (current.paletteOpen && paletteGeneration == generation && current.paletteQuery == query) {
                    current.copy(palette = response, paletteLoading = false)
                } else {
                    current
                }
            }
        }
    }

    /** Picking a search result expands that row (closing the palette first). */
    fun pickPaletteHit(itemId: String) {
        closePalette()
        expandItem(itemId)
    }

    /**
     * Runs the Best match/command for the current query. Ambiguous or incomplete commands
     * return without doing anything; the core marks them non-executable.
     */
    fun runPalette(
        onTheme: () -> Unit,
        onImport: () -> Unit,
        onExport: () -> Unit,
    ) {
        val current = _state.value
        if (!current.paletteOpen) return
        val query = current.paletteQuery
        val response = current.palette?.takeIf { it.query == query }
        if (response != null) {
            executePaletteResponse(response, onTheme, onImport, onExport)
            return
        }
        viewModelScope.launch {
            val fetched = try {
                repository.search(query)
            } catch (error: Throwable) {
                rethrowIfCancelled(error)
                _events.trySend(UiEvent.Message(error.userMessage()))
                return@launch
            }
            val latest = _state.value
            if (latest.paletteOpen && latest.paletteQuery == query) {
                _state.update { it.copy(palette = fetched, paletteLoading = false) }
                executePaletteResponse(fetched, onTheme, onImport, onExport)
            }
        }
    }

    private fun executePaletteResponse(
        response: PaletteResponse,
        onTheme: () -> Unit,
        onImport: () -> Unit,
        onExport: () -> Unit,
    ) {
        val command = response.command
        if (command != null) {
            if (!command.canExecute) return
            when (command.kind) {
                PaletteCommandKind.PAY -> {
                    val itemId = command.targetItemId ?: return
                    closePalette()
                    pay(itemId)
                }
                PaletteCommandKind.ADD -> {
                    val name = command.argument
                    closePalette()
                    openAddSheetWithName(name)
                }
                PaletteCommandKind.THEME -> {
                    closePalette()
                    recordRecent(RecentActionKind.THEME, null)
                    onTheme()
                }
                PaletteCommandKind.IMPORT -> {
                    closePalette()
                    recordRecent(RecentActionKind.IMPORT, null)
                    onImport()
                }
                PaletteCommandKind.EXPORT -> {
                    closePalette()
                    recordRecent(RecentActionKind.EXPORT, null)
                    onExport()
                }
            }
            return
        }
        val best = response.results.firstOrNull() ?: return
        pickPaletteHit(best.row.item.id)
    }

    private fun recordRecent(kind: RecentActionKind, itemId: String?) {
        viewModelScope.launch { recordRecentLocked(kind, itemId) }
    }

    private suspend fun recordRecentLocked(kind: RecentActionKind, itemId: String?) {
        try {
            repository.recordRecentAction(kind, itemId)
        } catch (error: Throwable) {
            rethrowIfCancelled(error)
        }
    }

    /** Shows a one-off message in the snackbar (used for short UI notices). */
    fun showMessage(text: String) {
        _events.trySend(UiEvent.Message(text))
    }

    fun openHistory(itemId: String? = null) {
        _state.update {
            it.copy(
                historyOpen = true,
                history = null,
                historyItemId = itemId,
                recentlyDeleted = null,
            )
        }
        viewModelScope.launch {
            mutex.withLock { refreshHistoryLocked() }
        }
    }

    fun closeHistory() {
        _state.update { it.copy(historyOpen = false, historyItemId = null) }
    }

    /** Restores a row from the Recently deleted list and refreshes both history tabs. */
    fun restoreDeleted(itemId: String) {
        undoDelete(itemId)
    }

    fun reloadHistory() {
        viewModelScope.launch {
            mutex.withLock { refreshHistoryLocked() }
        }
    }

    // ---- Add sheet ------------------------------------------------------------------

    fun openAddSheet() {
        openAddSheetWithName("")
    }

    /** Opens the Add form pre-filled from the palette's `add <name>` command. */
    fun openAddSheetWithName(name: String) {
        if (_state.value.addForm != null) {
            _state.update { it.copy(activeSheet = ActiveSheet.Add) }
            return
        }
        viewModelScope.launch {
            mutex.withLock {
                if (_state.value.addForm != null) {
                    _state.update { it.copy(activeSheet = ActiveSheet.Add) }
                    return@withLock
                }
                val today = _state.value.view?.today ?: return@withLock
                val suggestion = try {
                    repository.suggest(name)
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    _events.send(UiEvent.Message(error.userMessage()))
                    return@withLock
                }
                val draft = ItemFormDraft(
                    name = name,
                    dueDate = today,
                    anchorDay = anchorDayFor(today, suggestion.repeatRule),
                    itemType = suggestion.itemType,
                    repeatRule = suggestion.repeatRule,
                )
                _state.update { it.copy(addForm = AddForm(draft), activeSheet = ActiveSheet.Add) }
            }
        }
    }

    /** Scrim/back dismissal keeps the in-progress draft so reopening restores it. */
    fun dismissSheet() {
        _state.update { it.copy(activeSheet = null, formError = null) }
    }

    fun cancelAdd() {
        suggestJob?.cancel()
        _state.update { it.copy(activeSheet = null, addForm = null) }
    }

    fun onAddNameChanged(name: String) {
        val form = _state.value.addForm ?: return
        _state.update {
            it.copy(addForm = form.copy(draft = form.draft.copy(name = name)))
        }
        suggestJob?.cancel()
        suggestJob = viewModelScope.launch {
            val suggestion = try {
                repository.suggest(name)
            } catch (error: Throwable) {
                rethrowIfCancelled(error)
                return@launch
            }
            val current = _state.value.addForm ?: return@launch
            if (current.draft.name != name) return@launch
            val nextType = if (current.typeTouched) current.draft.itemType else suggestion.itemType
            val nextRepeat = if (current.repeatTouched) current.draft.repeatRule else suggestion.repeatRule
            val nextAnchor = if (nextRepeat != current.draft.repeatRule) {
                anchorDayFor(current.draft.dueDate, nextRepeat)
            } else {
                current.draft.anchorDay
            }
            _state.update { latest ->
                val latestForm = latest.addForm ?: return@update latest
                if (latestForm.draft.name != name) return@update latest
                latest.copy(
                    addForm = latestForm.copy(
                        draft = latestForm.draft.copy(
                            itemType = nextType,
                            repeatRule = nextRepeat,
                            anchorDay = nextAnchor,
                        ),
                    ),
                )
            }
        }
    }

    fun updateAddDraft(draft: ItemFormDraft) {
        _state.update { current ->
            val form = current.addForm ?: return@update current
            current.copy(addForm = form.copy(draft = draft), formError = null)
        }
    }

    fun setAddType(type: ItemType) {
        _state.update { current ->
            val form = current.addForm ?: return@update current
            current.copy(
                addForm = form.copy(
                    draft = form.draft.copy(itemType = type),
                    typeTouched = true,
                ),
            )
        }
    }

    fun setAddRepeat(repeat: RepeatRule) {
        _state.update { current ->
            val form = current.addForm ?: return@update current
            val anchor = anchorDayFor(form.draft.dueDate, repeat)
            current.copy(
                addForm = form.copy(
                    draft = form.draft.copy(repeatRule = repeat, anchorDay = anchor),
                    repeatTouched = true,
                ),
            )
        }
    }

    fun setAddDate(date: CivilDate) {
        _state.update { current ->
            val form = current.addForm ?: return@update current
            val anchor = anchorDayFor(date, form.draft.repeatRule)
            current.copy(
                addForm = form.copy(
                    draft = form.draft.copy(dueDate = date, anchorDay = anchor),
                ),
            )
        }
    }

    fun applyAddQuickDate(action: QuickDateAction) {
        val form = _state.value.addForm ?: return
        val today = _state.value.view?.today ?: return
        val next = try {
            quickDate(action, form.draft.dueDate, form.draft.anchorDay, form.draft.repeatRule, today)
        } catch (error: CoreException) {
            _events.trySend(UiEvent.Message(error.userMessage()))
            return
        }
        updateAddDraft(form.draft.copy(dueDate = next))
    }

    fun saveAdd() {
        val form = _state.value.addForm ?: return
        val command = Command.AddItem(form.draft.toItemDraft())
        viewModelScope.launch {
            mutex.withLock {
                val ok = executeLocked(command)
                if (ok) {
                    _state.update { current ->
                        current.copy(
                            activeSheet = if (current.activeSheet == ActiveSheet.Add) null else current.activeSheet,
                            addForm = null,
                        )
                    }
                }
            }
        }
    }

    // ---- Edit sheet -----------------------------------------------------------------

    fun openEditSheet(itemId: String) {
        val existing = _state.value.editForms[itemId]
        if (existing != null) {
            _state.update { it.copy(activeSheet = ActiveSheet.Edit(itemId)) }
            return
        }
        viewModelScope.launch {
            mutex.withLock {
                if (_state.value.editForms[itemId] != null) {
                    _state.update { it.copy(activeSheet = ActiveSheet.Edit(itemId)) }
                    return@withLock
                }
                val details = try {
                    repository.itemDetails(itemId)
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    _events.send(UiEvent.Message(error.userMessage()))
                    return@withLock
                }
                val row = details.row
                val item = row.item
                val hasInstallments = item.installmentsPaid != null && item.installmentsTotal != null
                val defaultMode = defaultAmountModeFor(item.itemType, hasInstallments)
                val draft = ItemFormDraft(
                    name = item.name,
                    amountText = row.amountInput,
                    dueDate = item.dueDate,
                    anchorDay = item.anchorDay,
                    itemType = item.itemType,
                    repeatRule = item.repeatRule,
                    installmentsEnabled = hasInstallments,
                    installmentsPaid = (item.installmentsPaid ?: 0L).toString(),
                    installmentsTotal = (item.installmentsTotal ?: 0L).toString(),
                    amountModeOverride = item.amountMode.takeIf { it != defaultMode },
                )
                val form = EditForm(
                    itemId = itemId,
                    original = item,
                    originalAmountInput = row.amountInput,
                    draft = draft,
                )
                _state.update { current ->
                    current.copy(
                        editForms = current.editForms + (itemId to form),
                        activeSheet = ActiveSheet.Edit(itemId),
                    )
                }
            }
        }
    }

    fun updateEditDraft(itemId: String, draft: ItemFormDraft) {
        _state.update { current ->
            val form = current.editForms[itemId] ?: return@update current
            current.copy(
                editForms = current.editForms + (itemId to form.copy(draft = draft)),
                formError = null,
            )
        }
    }

    fun setEditType(itemId: String, type: ItemType) {
        _state.updateEditDraft(itemId) { it.copy(itemType = type) }
    }

    fun setEditRepeat(itemId: String, repeat: RepeatRule) {
        _state.updateEditDraft(itemId) {
            it.copy(repeatRule = repeat, anchorDay = anchorDayFor(it.dueDate, repeat))
        }
    }

    fun setEditDate(itemId: String, date: CivilDate) {
        _state.updateEditDraft(itemId) {
            it.copy(dueDate = date, anchorDay = anchorDayFor(date, it.repeatRule))
        }
    }

    fun applyEditQuickDate(itemId: String, action: QuickDateAction) {
        val form = _state.value.editForms[itemId] ?: return
        val today = _state.value.view?.today ?: return
        val next = try {
            quickDate(action, form.draft.dueDate, form.draft.anchorDay, form.draft.repeatRule, today)
        } catch (error: CoreException) {
            _events.trySend(UiEvent.Message(error.userMessage()))
            return
        }
        _state.updateEditDraft(itemId) { it.copy(dueDate = next) }
    }

    fun saveEdit(itemId: String) {
        val form = _state.value.editForms[itemId] ?: return
        val patch = form.buildPatch()
        if (patch == null) {
            _state.update { current ->
                current.copy(
                    activeSheet = if (current.activeSheet == ActiveSheet.Edit(itemId)) null else current.activeSheet,
                    editForms = current.editForms - itemId,
                )
            }
            return
        }
        viewModelScope.launch {
            mutex.withLock {
                val ok = executeLocked(Command.UpdateItem(itemId, patch))
                if (ok) {
                    _state.update { current ->
                        current.copy(
                            activeSheet = if (current.activeSheet == ActiveSheet.Edit(itemId)) null else current.activeSheet,
                            editForms = current.editForms - itemId,
                            expandedItemId = current.expandedItemId.takeUnless { it == itemId },
                            details = current.details?.takeUnless { it.row.item.id == itemId },
                        )
                    }
                }
            }
        }
    }

    fun cancelEdit(itemId: String) {
        _state.update { current ->
            current.copy(
                activeSheet = if (current.activeSheet == ActiveSheet.Edit(itemId)) null else current.activeSheet,
                editForms = current.editForms - itemId,
            )
        }
    }

    /** Direct due-date pick from a row: applies the edit immediately and closes. */
    fun changeDueDate(itemId: String, date: CivilDate) {
        run(
            Command.UpdateItem(
                itemId,
                ItemPatch(
                    name = null,
                    amountInput = null,
                    dueDate = date,
                    itemType = null,
                    repeatRule = null,
                    installments = null,
                    amountMode = null,
                ),
            ),
        )
    }

    /** Row menu: Change type applies a minimal patch through the optimistic path. */
    fun changeType(itemId: String, type: ItemType) {
        run(
            Command.UpdateItem(
                itemId,
                ItemPatch(
                    name = null,
                    amountInput = null,
                    dueDate = null,
                    itemType = type,
                    repeatRule = null,
                    installments = null,
                    amountMode = null,
                ),
            ),
        )
    }

    /** Row menu: reopens a completed item through the core. */
    fun restoreCompleted(itemId: String) {
        run(Command.RestoreCompleted(itemId))
    }

    // ---- Partial payment sheet ------------------------------------------------------

    fun openPartialPay(itemId: String) {
        val row = _state.value.view
            ?.sections
            ?.asSequence()
            ?.flatMap { it.rows.asSequence() }
            ?.firstOrNull { it.item.id == itemId }
            ?: return
        if (!row.canPay) return
        val existing = _state.value.partialPayForm
        val form = if (existing?.itemId == itemId) {
            existing
        } else {
            PartialPayForm(
                itemId = itemId,
                itemName = row.item.name,
                outstandingText = row.amountText,
                amountInput = row.amountInput,
            )
        }
        _state.update {
            it.copy(activeSheet = ActiveSheet.PartialPay(itemId), partialPayForm = form)
        }
    }

    fun updatePartialPayAmount(input: String) {
        _state.update { current ->
            val form = current.partialPayForm ?: return@update current
            current.copy(partialPayForm = form.copy(amountInput = input), formError = null)
        }
    }

    fun savePartialPay() {
        val form = _state.value.partialPayForm ?: return
        val command = Command.MarkPaid(form.itemId, form.amountInput, null)
        viewModelScope.launch {
            mutex.withLock {
                val ok = executeLocked(command)
                if (ok) {
                    _state.update { current ->
                        current.copy(
                            activeSheet = if (current.activeSheet == ActiveSheet.PartialPay(form.itemId)) {
                                null
                            } else {
                                current.activeSheet
                            },
                            partialPayForm = null,
                        )
                    }
                }
            }
        }
    }

    fun cancelPartialPay() {
        val itemId = _state.value.partialPayForm?.itemId
        _state.update {
            it.copy(
                activeSheet = if (it.activeSheet is ActiveSheet.PartialPay && (itemId == null || it.activeSheet.itemId == itemId)) {
                    null
                } else {
                    it.activeSheet
                },
                partialPayForm = null,
            )
        }
    }

    // ---- Core execution -------------------------------------------------------------

    /** Submits a command optimistically, then commits it and updates the projected view. */
    private fun run(command: Command) {
        viewModelScope.launch {
            mutex.withLock { executeLocked(command) }
        }
    }

    /** Returns true when the command was written; failures are announced and rolled back. */
    private suspend fun executeLocked(command: Command): Boolean {
        _state.update { it.copy(formError = null) }
        val pending = try {
            repository.submit(command)
        } catch (error: Throwable) {
            rethrowIfCancelled(error)
            val message = error.userMessage()
            _state.update { it.copy(formError = message) }
            _events.send(UiEvent.Message(message))
            return false
        }
        // Paint the predicted projection right away; the commit happens below.
        _state.update { it.copy(view = pending.view, filter = pending.view.filter, loading = false) }

        val outcome = try {
            repository.commit(pending.token)
        } catch (error: Throwable) {
            rethrowIfCancelled(error)
            val recovered = runCatching { repository.discard(pending.token) }.getOrNull()
            if (recovered != null) {
                loadViewLocked(recovered)
            } else {
                _state.update { it.copy(expandedItemId = null, details = null) }
            }
            _events.send(UiEvent.Message(error.userMessage()))
            return false
        }
        _state.update { it.copy(view = outcome.view, filter = outcome.view.filter, loading = false) }

        if (command is Command.DeleteItem) {
            _state.update { current ->
                current.copy(
                    editForms = current.editForms - command.itemId,
                    partialPayForm = current.partialPayForm?.takeUnless { it.itemId == command.itemId },
                )
            }
        }

        val ok = announce(outcome)
        if (ok) {
            when (command) {
                is Command.MarkPaid -> outcome.itemId?.let { recordRecentLocked(RecentActionKind.PAID, it) }
                is Command.AddItem -> outcome.itemId?.let { recordRecentLocked(RecentActionKind.ADDED, it) }
                else -> Unit
            }
        }
        if (ok && (command is Command.UndoPayment || command is Command.UndoDelete)) {
            val restoredId = outcome.itemId
            if (restoredId != null) {
                val token = highlightIds.incrementAndGet()
                _state.update { it.copy(highlight = RowHighlight(restoredId, token)) }
                _events.send(UiEvent.UndoRestored)
                viewModelScope.launch {
                    delay(1_000)
                    _state.update { current ->
                        if (current.highlight?.token == token) current.copy(highlight = null) else current
                    }
                }
            }
        }
        refreshDetailsLocked()
        if (_state.value.historyOpen) refreshHistoryLocked()
        return ok
    }

    private suspend fun announce(outcome: CommitOutcome): Boolean {
        val failure = outcome.failure
        if (failure != null) {
            _state.update { it.copy(formError = failure.message) }
            _events.send(UiEvent.Message(failure.message))
            return false
        }
        val offer = outcome.undo ?: return true
        val paymentId = offer.paymentId
        val itemId = offer.itemId
        val action = when {
            paymentId != null -> UndoAction.Payment(paymentId)
            itemId != null -> UndoAction.Delete(itemId)
            else -> null
        }
        if (action != null) {
            _events.send(UiEvent.Undo(offer.message, action))
        }
        return true
    }

    private fun loadViewLocked(view: HomeView) {
        _state.update { current ->
            val stillExists = current.expandedItemId != null &&
                view.sections.any { section -> section.rows.any { it.item.id == current.expandedItemId } }
            current.copy(
                view = view,
                filter = view.filter,
                loading = false,
                expandedItemId = if (stillExists) current.expandedItemId else null,
                details = if (stillExists) current.details else null,
            )
        }
    }

    private suspend fun refreshDetailsLocked() {
        val itemId = _state.value.expandedItemId ?: return
        val details = try {
            repository.itemDetails(itemId)
        } catch (error: Throwable) {
            rethrowIfCancelled(error)
            null
        }
        _state.update { current ->
            if (current.expandedItemId != itemId) {
                current
            } else if (details == null) {
                current.copy(expandedItemId = null, details = null)
            } else {
                current.copy(details = details)
            }
        }
    }

    private suspend fun refreshHistoryLocked() {
        if (!_state.value.historyOpen) return
        val itemId = _state.value.historyItemId
        val history = try {
            repository.history(itemId)
        } catch (error: Throwable) {
            rethrowIfCancelled(error)
            _events.send(UiEvent.Message(error.userMessage()))
            return
        }
        val recentlyDeleted = try {
            repository.recentlyDeleted()
        } catch (error: Throwable) {
            rethrowIfCancelled(error)
            _events.send(UiEvent.Message(error.userMessage()))
            return
        }
        _state.update { it.copy(history = history, recentlyDeleted = recentlyDeleted) }
    }

    // ---- Import / export / backup ---------------------------------------------------

    /** Shows an app-level notice (above Home, History, Settings and sheets). */
    fun notifyData(text: String) {
        _state.update { it.copy(dataNotice = DataNotice(noticeIds.incrementAndGet(), text)) }
    }

    fun clearDataNotice(id: Long) {
        _state.update { current ->
            if (current.dataNotice?.id == id) current.copy(dataNotice = null) else current
        }
    }

    /** Previews CSV rows without writing anything; the core reports malformed rows. */
    fun previewImport(csvText: String) {
        viewModelScope.launch {
            mutex.withLock {
                _state.update {
                    it.copy(
                        importCsv = csvText,
                        importPreview = null,
                        importLoading = true,
                        importError = null,
                    )
                }
                try {
                    val preview = repository.previewImport(csvText)
                    _state.update { current ->
                        if (current.importCsv == csvText) {
                            current.copy(importPreview = preview, importLoading = false)
                        } else {
                            current
                        }
                    }
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    _state.update { current ->
                        if (current.importCsv == csvText) {
                            current.copy(importLoading = false, importError = error.userMessage())
                        } else {
                            current
                        }
                    }
                }
            }
        }
    }

    fun cancelImport() {
        _state.update {
            it.copy(importCsv = null, importPreview = null, importLoading = false, importError = null)
        }
    }

    /** Appends the valid previewed rows in one transaction and announces skipped rows. */
    fun commitImport() {
        val csv = _state.value.importCsv ?: return
        viewModelScope.launch {
            mutex.withLock {
                if (_state.value.importCsv != csv) return@withLock
                _state.update { it.copy(importLoading = true, importError = null) }
                val outcome = try {
                    repository.commitImport(csv)
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    _state.update { it.copy(importLoading = false, importError = error.userMessage()) }
                    return@withLock
                }
                _state.update {
                    it.copy(
                        importCsv = null,
                        importPreview = null,
                        importLoading = false,
                        importError = null,
                    )
                }
                loadViewLocked(outcome.view)
                refreshDetailsLocked()
                if (_state.value.historyOpen) refreshHistoryLocked()
                val imported = outcome.result.importedCount
                val skipped = outcome.result.skippedCount
                val noun = if (imported == 1L) "item" else "items"
                val skippedText = when {
                    skipped <= 0L -> ""
                    skipped == 1L -> " · skipped 1 row"
                    else -> " · skipped $skipped rows"
                }
                notifyData("Imported $imported $noun$skippedText")
            }
        }
    }

    /** Validates a chosen backup file and opens the confirmation sheet; nothing is written yet. */
    fun previewRestore(backupJson: String) {
        viewModelScope.launch {
            mutex.withLock {
                try {
                    val summary = repository.previewBackupRestore(backupJson)
                    _state.update {
                        it.copy(restoreJson = backupJson, restoreSummary = summary, restoreError = null)
                    }
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    notifyData(error.userMessage())
                }
            }
        }
    }

    fun cancelRestore() {
        _state.update { it.copy(restoreJson = null, restoreSummary = null, restoreError = null) }
    }

    /** Replaces all business data after the user confirms the preview. */
    fun confirmRestore() {
        val json = _state.value.restoreJson ?: return
        viewModelScope.launch {
            mutex.withLock {
                if (_state.value.restoreJson != json) return@withLock
                val view = try {
                    repository.restoreBackup(json)
                } catch (error: Throwable) {
                    rethrowIfCancelled(error)
                    _state.update { it.copy(restoreError = error.userMessage()) }
                    return@withLock
                }
                _state.update { current ->
                    current.copy(
                        restoreJson = null,
                        restoreSummary = null,
                        restoreError = null,
                        expandedItemId = null,
                        details = null,
                        editForms = emptyMap(),
                        partialPayForm = null,
                        addForm = null,
                        activeSheet = null,
                    )
                }
                loadViewLocked(view)
                if (_state.value.historyOpen) refreshHistoryLocked()
                notifyData("Backup restored")
            }
        }
    }

    /** Exports the sheet CSV; returns null (and shows a notice) when the core rejects it. */
    suspend fun exportCsvText(): String? = try {
        repository.exportCsv()
    } catch (error: Throwable) {
        rethrowIfCancelled(error)
        notifyData(error.userMessage())
        null
    }

    /** Exports the checksummed JSON backup; returns null (and shows a notice) on failure. */
    suspend fun exportBackupText(): String? = try {
        repository.exportBackup()
    } catch (error: Throwable) {
        rethrowIfCancelled(error)
        notifyData(error.userMessage())
        null
    }

    companion object {
        fun factory(repository: DueDashRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { HomeViewModel(repository) }
        }
    }
}

private fun MutableStateFlow<HomeUiState>.updateEditDraft(
    itemId: String,
    transform: (ItemFormDraft) -> ItemFormDraft,
) {
    update { current ->
        val form = current.editForms[itemId] ?: return@update current
        current.copy(editForms = current.editForms + (itemId to form.copy(draft = transform(form.draft))))
    }
}

private fun rethrowIfCancelled(error: Throwable) {
    if (error is CancellationException) throw error
}

private fun Throwable.userMessage(): String = when (this) {
    is CoreException.Validation -> detail
    is CoreException.Stale -> detail
    is CoreException.NotFound -> detail
    is CoreException.Conflict -> detail
    is CoreException.Parse -> detail
    is CoreException.Storage -> detail
    is CoreException.Restore -> detail
    else -> "Something went wrong. Try again."
}

fun effectiveAmountMode(draft: ItemFormDraft): AmountMode =
    draft.amountModeOverride ?: defaultAmountModeFor(draft.itemType, draft.installmentsEnabled)

private fun ItemFormDraft.toItemDraft(): ItemDraft = ItemDraft(
    name = name,
    amountInput = amountText,
    dueDate = dueDate,
    itemType = itemType,
    repeatRule = repeatRule,
    installments = if (installmentsEnabled) {
        InstallmentInput(
            paid = installmentsPaid.toLongOrNull() ?: 0L,
            total = installmentsTotal.toLongOrNull() ?: 0L,
        )
    } else {
        null
    },
    amountMode = amountModeOverride,
)

/** Builds a minimal patch so untouched fields (and estimate flags) keep their meaning. */
private fun EditForm.buildPatch(): ItemPatch? {
    val d = draft
    val originalPaid = original.installmentsPaid
    val originalTotal = original.installmentsTotal
    val hadInstallments = originalPaid != null && originalTotal != null
    val installmentsPatch: InstallmentUpdate? = when {
        d.installmentsEnabled && hadInstallments -> {
            val paid = d.installmentsPaid.toLongOrNull() ?: 0L
            val total = d.installmentsTotal.toLongOrNull() ?: 0L
            if (paid == originalPaid && total == originalTotal) {
                null
            } else {
                InstallmentUpdate.Set(InstallmentInput(paid = paid, total = total))
            }
        }

        d.installmentsEnabled -> InstallmentUpdate.Set(
            InstallmentInput(
                paid = d.installmentsPaid.toLongOrNull() ?: 0L,
                total = d.installmentsTotal.toLongOrNull() ?: 0L,
            ),
        )

        hadInstallments -> InstallmentUpdate.Clear
        else -> null
    }
    val mode = effectiveAmountMode(d)
    val patch = ItemPatch(
        name = d.name.takeIf { it != original.name },
        amountInput = d.amountText.takeIf { it != originalAmountInput },
        dueDate = d.dueDate.takeIf { it != original.dueDate },
        itemType = d.itemType.takeIf { it != original.itemType },
        repeatRule = d.repeatRule.takeIf { it != original.repeatRule },
        installments = installmentsPatch,
        amountMode = mode.takeIf { it != original.amountMode },
    )
    val unchanged = patch.name == null &&
        patch.amountInput == null &&
        patch.dueDate == null &&
        patch.itemType == null &&
        patch.repeatRule == null &&
        patch.installments == null &&
        patch.amountMode == null
    return patch.takeUnless { unchanged }
}
