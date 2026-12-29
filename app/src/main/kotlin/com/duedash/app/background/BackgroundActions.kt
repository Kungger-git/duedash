package com.duedash.app.background

import com.duedash.app.data.coreDatabasePath
import com.duedash.core.AgendaEntry
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.CoreException
import com.duedash.core.DueDash
import com.duedash.core.HomeQuery
import com.duedash.core.ReminderEvent
import com.duedash.core.TypeFilter
import java.time.LocalDate

data class PayResult(
    val paymentId: String?,
    val itemName: String?,
    val amountText: String?,
    val error: String?,
) {
    val succeeded: Boolean get() = paymentId != null
}

data class UndoResult(val itemId: String?, val error: String?)

/**
 * Writes and reads the Rust core from background entry points (notification actions,
 * widget actions, alarms). Every rule, date calculation and transaction stays in Rust;
 * this class only supplies the local date and the SQLite path.
 */
class BackgroundActions(
    private val dbPath: String,
    private val clock: () -> LocalDate = { LocalDate.now() },
) {
    fun today(): CivilDate = clock().let { CivilDate(it.year, it.monthValue, it.dayOfMonth) }

    fun agenda(limit: Int? = null): List<AgendaEntry> = DueDash(dbPath).use { core ->
        core.agenda(today(), limit?.toLong())
    }

    fun reminderEvents(today: LocalDate = clock()): List<ReminderEvent> = DueDash(dbPath).use { core ->
        core.reminderEvents(today.toCivilDate())
    }

    /** Marks the full outstanding balance paid with a caller-chosen idempotency key. */
    fun markPaid(itemId: String, commandId: String): PayResult = try {
        DueDash(dbPath).use { core ->
            val view = core.setQuery(HomeQuery(today(), TypeFilter.ALL))
            val row = view.sections.flatMap { it.rows }.firstOrNull { it.item.id == itemId }
            val pending = core.submit(Command.MarkPaid(itemId, null, commandId))
            val outcome = core.commit(pending.token)
            val failure = outcome.failure
            if (failure != null) {
                PayResult(
                    paymentId = null,
                    itemName = row?.item?.name,
                    amountText = row?.amountText,
                    error = failure.message,
                )
            } else {
                PayResult(
                    paymentId = outcome.paymentId ?: outcome.undo?.paymentId,
                    itemName = row?.item?.name,
                    amountText = row?.amountText,
                    error = null,
                )
            }
        }
    } catch (error: CoreException) {
        PayResult(null, null, null, error.detailText())
    } catch (error: Throwable) {
        PayResult(null, null, null, "Couldn't mark that item paid.")
    }

    /** Undoes one payment; returns the owning item so its paid notification can be cleared. */
    fun undoPayment(paymentId: String): UndoResult = try {
        DueDash(dbPath).use { core ->
            core.setQuery(HomeQuery(today(), TypeFilter.ALL))
            val itemId = core.history(null).payments.firstOrNull { it.id == paymentId }?.itemId
            val pending = core.submit(Command.UndoPayment(paymentId))
            val outcome = core.commit(pending.token)
            val failure = outcome.failure
            if (failure != null) {
                UndoResult(itemId = null, error = failure.message)
            } else {
                UndoResult(itemId = itemId, error = null)
            }
        }
    } catch (error: CoreException) {
        UndoResult(null, error.detailText())
    } catch (error: Throwable) {
        UndoResult(null, "Couldn't undo that payment.")
    }
}

private fun LocalDate.toCivilDate(): CivilDate = CivilDate(year, monthValue, dayOfMonth)

private fun CoreException.detailText(): String = when (this) {
    is CoreException.Validation -> detail
    is CoreException.Stale -> detail
    is CoreException.NotFound -> detail
    is CoreException.Conflict -> detail
    is CoreException.Parse -> detail
    is CoreException.Storage -> detail
    is CoreException.Restore -> detail
}

fun defaultBackgroundActions(context: android.content.Context): BackgroundActions =
    BackgroundActions(coreDatabasePath(context.applicationContext))
