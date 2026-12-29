package com.duedash.app.data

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
import com.duedash.core.PendingView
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

    suspend fun commit(token: String): CommitOutcome = onCore { core.commit(token) }

    suspend fun discard(token: String): HomeView = onCore { core.discard(token) }

    suspend fun itemDetails(itemId: String): ItemDetails = onCore { core.itemDetails(itemId) }

    suspend fun history(itemId: String? = null): com.duedash.core.HistoryPage = onCore {
        core.history(itemId)
    }

    suspend fun suggest(name: String): Suggestion = onCore { core.suggest(name) }

    suspend fun previewImport(csvText: String): ImportPreview = onCore {
        core.previewImport(csvText)
    }

    suspend fun commitImport(csvText: String): ImportOutcome = onCore {
        core.commitImport(csvText)
    }

    suspend fun exportCsv(): String = onCore { core.exportCsv() }

    suspend fun exportBackup(): String = onCore { core.exportBackup() }

    suspend fun previewBackupRestore(backupJson: String): BackupSummary = onCore {
        com.duedash.core.previewBackupRestore(backupJson)
    }

    suspend fun restoreBackup(backupJson: String): HomeView = onCore {
        core.restoreBackup(backupJson)
    }

    override fun close() {
        core.close()
    }
}
