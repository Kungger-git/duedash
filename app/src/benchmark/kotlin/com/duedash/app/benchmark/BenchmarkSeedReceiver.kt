package com.duedash.app.benchmark

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.coreDatabasePath
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.RepeatRule
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDate

/** Benchmark-build-only fixture: resets the local database to a repeatable item list. */
class BenchmarkSeedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val count = intent.getIntExtra("count", 30).coerceIn(1, 120)
        val dbPath = coreDatabasePath(context)
        listOf(dbPath, "$dbPath-wal", "$dbPath-shm").forEach { path ->
            File(path).delete()
        }
        val today = LocalDate.now()
        val repository = DueDashRepository(dbPath, clock = { today })
        try {
            runBlocking {
                repeat(count) { index ->
                    val due = today.plusDays((index % 30 - 8).toLong())
                    val type = when (index % 5) {
                        0 -> ItemType.LOAN
                        1 -> ItemType.CREDIT
                        else -> ItemType.BILL
                    }
                    val pending = repository.submit(
                        Command.AddItem(
                            ItemDraft(
                                name = "Benchmark item ${index + 1}",
                                amountInput = "${(index + 1) * 125}.50",
                                dueDate = CivilDate(due.year, due.monthValue, due.dayOfMonth),
                                itemType = type,
                                repeatRule = RepeatRule.MONTHLY,
                                installments = null,
                                amountMode = null,
                            ),
                        ),
                    )
                    repository.commit(pending.token)
                }
            }
        } finally {
            repository.close()
        }
        setResultCode(android.app.Activity.RESULT_OK)
    }
}
