package com.duedash.app.data

import com.duedash.core.AgendaEntry
import com.duedash.core.BackupSummary
import com.duedash.core.Command
import com.duedash.core.CommitOutcome
import com.duedash.core.CivilDate
import com.duedash.core.DueDash
import com.duedash.core.HomeQuery
import com.duedash.core.HomeView
import com.duedash.core.ImportOutcome
import com.duedash.core.ImportPreview
import com.duedash.core.ItemDetails
import com.duedash.core.PaletteResponse
import com.duedash.core.PendingView
import com.duedash.core.RecentActionKind
import com.duedash.core.RecentlyDeletedPage
import com.duedash.core.ReminderEvent
import com.duedash.core.Suggestion
import com.duedash.core.TypeFilter
import com.duedash.core.previewBackupRestore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.time.LocalDate

/**
 * Thin coroutine-friendly facade over the Rust [DueDash] session. All business rules stay
 * in Rust; this class only supplies the device's local date and moves bytes for
 * import/export/backup. Every core call is serialized on [io] (a single-threaded
 * dispatcher) so submit/commit ordering and SQLite access are safe.
 */
class DueDashRepository(
    dbPath: String,
    private val clock: () -> LocalDate = { LocalDate.now() },
    private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    /** Called after a write commits so reminders and the widget can refresh. */
    private val onChanged: suspend () -> Unit = {},
) : Closeable {
    private val core = DueDash(dbPath)
    private var filter: TypeFilter = TypeFilter.ALL
    private var query: HomeQuery? = null

    private fun today(): CivilDate {
        val date = clock()
        return CivilDate(date.year, date.monthValue, date.dayOfMonth)
    }

    private suspend fun <T> onCore(block: () -> T): T = withContext(io) { block() }

    private fun applyQuery(): HomeView {
        val next = HomeQuery(today(), filter)
        query = next
        return core.setQuery(next)
    }

    /** Changes the active type filter and returns the projected home view. */
    suspend fun setFilter(newFilter: TypeFilter): HomeView = onCore {
        filter = newFilter
        applyQuery()
    }

    /** Re-evaluates "today" (for example after midnight or on resume). */
    suspend fun refresh(): HomeView = onCore {
        applyQuery()
    }

    suspend fun submit(command: Command): PendingView = onCore {
        if (query?.today != today()) applyQuery()
        core.submit(command)
    }

    suspend fun commit(token: String): CommitOutcome {
        val outcome = onCore { core.commit(token) }
        onChanged()
        return outcome
    }

    suspend fun discard(token: String): HomeView = onCore { core.discard(token) }

    suspend fun itemDetails(itemId: String): ItemDetails = onCore { core.itemDetails(itemId) }

    suspend fun history(itemId: String? = null): com.duedash.core.HistoryPage = onCore {
        core.history(itemId)
    }

    suspend fun recentlyDeleted(): RecentlyDeletedPage = onCore {
        core.recentlyDeleted()
    }

    suspend fun suggest(name: String): Suggestion = onCore { core.suggest(name) }

    suspend fun search(query: String): PaletteResponse = onCore { core.search(query) }

    suspend fun recordRecentAction(kind: RecentActionKind, itemId: String?) {
        onCore { core.recordRecentAction(kind, itemId) }
    }

    suspend fun previewImport(csvText: String): ImportPreview = onCore {
        core.previewImport(csvText)
    }

    suspend fun commitImport(csvText: String): ImportOutcome {
        val outcome = onCore { core.commitImport(csvText) }
        onChanged()
        return outcome
    }

    suspend fun exportCsv(): String = onCore { core.exportCsv() }

    suspend fun exportBackup(): String = onCore { core.exportBackup() }

    suspend fun previewBackupRestore(backupJson: String): BackupSummary = onCore {
        com.duedash.core.previewBackupRestore(backupJson)
    }

    suspend fun restoreBackup(backupJson: String): HomeView {
        val view = onCore { core.restoreBackup(backupJson) }
        onChanged()
        return view
    }

    /** Upcoming/overdue active dues for the home widget. */
    suspend fun agenda(today: LocalDate = clock(), limit: Int? = null): List<AgendaEntry> = onCore {
        core.agenda(today.toCivilDate(), limit?.toLong())
    }

    /** Reminder triggers at or after [today] (three days before and due day at 09:00). */
    suspend fun reminderEvents(today: LocalDate = clock()): List<ReminderEvent> = onCore {
        core.reminderEvents(today.toCivilDate())
    }

    override fun close() {
        core.close()
    }
}

private fun LocalDate.toCivilDate(): CivilDate = CivilDate(year, monthValue, dayOfMonth)
