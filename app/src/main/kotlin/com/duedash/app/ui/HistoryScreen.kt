package com.duedash.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.duedash.app.ui.theme.LocalDueDashPalette
import com.duedash.core.DeletedRow
import com.duedash.core.HistoryPage
import com.duedash.core.PaymentView
import com.duedash.core.RecentlyDeletedPage

/**
 * Every payment, newest first. Undo is offered only on the latest non-undone payment
 * for each item (the core sets [PaymentView.canUndo]).
 */
@Composable
fun HistoryScreen(
    history: HistoryPage?,
    onBack: () -> Unit,
    onUndoPayment: (String) -> Unit,
    recentlyDeleted: RecentlyDeletedPage? = null,
    onRestoreDeleted: (String) -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onBack,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("history-back")
                        .semantics { contentDescription = "Back to DueDash" },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text("Back")
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Payment history",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterPill(
                    label = "Payments",
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    modifier = Modifier.testTag("history-tab-payments"),
                )
                FilterPill(
                    label = if (recentlyDeleted == null) {
                        "Recently deleted"
                    } else {
                        "Recently deleted (${recentlyDeleted.rows.size})"
                    },
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    modifier = Modifier.testTag("history-tab-deleted"),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (tab == 0) {
                    when {
                        history == null -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            }
                        }

                        history.payments.isEmpty() -> {
                            EmptyHistoryMessage(
                                title = "No payments yet",
                                body = "Payments you record will show up here, with a single-tap undo for the latest one.",
                            )
                        }

                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(history.payments, key = { it.id }) { payment ->
                                    HistoryCard(payment = payment, onUndoPayment = onUndoPayment)
                                }
                            }
                        }
                    }
                } else {
                    val page = recentlyDeleted
                    when {
                        page == null -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            }
                        }

                        page.rows.isEmpty() -> {
                            EmptyHistoryMessage(
                                title = "No recently deleted items",
                                body = "Deleted items stay here for 30 days so you can restore them.",
                            )
                        }

                        else -> {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("recently-deleted-list"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(page.rows, key = { it.itemId }) { row ->
                                    DeletedCard(row = row, onRestore = { onRestoreDeleted(row.itemId) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyHistoryMessage(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DeletedCard(row: DeletedRow, onRestore: () -> Unit) {
    val palette = LocalDueDashPalette.current
    val daysText = if (row.daysLeft == 1L) "1 day left" else "${row.daysLeft} days left"
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("deleted-item-${row.itemId}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, palette.cardBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${row.amountText} · ${row.typeLabel}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Due ${row.dueText} · deleted ${row.deletedOnText} · $daysText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (row.canRestore) {
                TextButton(
                    onClick = onRestore,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("restore-deleted-${row.itemId}")
                        .semantics { contentDescription = "Restore ${row.name}" },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text("Restore")
                }
            }
        }
    }
}

@Composable
private fun HistoryCard(payment: PaymentView, onUndoPayment: (String) -> Unit) {
    val palette = LocalDueDashPalette.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("history-item-${payment.id}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, palette.cardBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = payment.itemName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${payment.amountText} · ${payment.kindLabel}" + if (payment.undone) " · Undone" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (payment.undone) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    textDecoration = if (payment.undone) TextDecoration.LineThrough else null,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Paid ${payment.paidOnText} · for due ${payment.settledDueText}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (payment.canUndo) {
                TextButton(
                    onClick = { onUndoPayment(payment.id) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("history-undo-${payment.id}")
                        .semantics {
                            contentDescription = "Undo payment for ${payment.itemName}"
                        },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text("Undo")
                }
            }
        }
    }
}
