@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.duedash.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.duedash.app.ui.theme.LocalDueDashPalette
import com.duedash.core.BackupSummary
import com.duedash.core.ImportPreview
import com.duedash.core.ImportRow
import com.duedash.core.ItemType

/**
 * Preview of a chosen CSV: every parsed row is listed with its outcome before anything is
 * written. Malformed rows are shown with the core's row error and are skipped on commit.
 */
@Composable
fun ImportPreviewSheet(
    loading: Boolean,
    preview: ImportPreview?,
    errorText: String?,
    onCommit: () -> Unit,
    onCancel: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val palette = LocalDueDashPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Import from sheet",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("import-cancel"),
                ) {
                    Text("Close")
                }
            }

            when {
                loading && preview == null && errorText == null -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 22.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Reading rows…",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("import-loading"),
                        )
                    }
                }

                errorText != null && preview == null -> {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                            .testTag("import-error"),
                    )
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Close")
                    }
                    Spacer(Modifier.height(12.dp))
                }

                preview != null -> {
                    Text(
                        text = previewSummary(preview),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import-summary"),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Valid rows are added to your list in file order. Rows already on your list are added again, not merged.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))

                    if (preview.rows.isEmpty()) {
                        Text(
                            text = "No rows found in that file.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp)
                                .testTag("import-empty"),
                        )
                    } else {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = palette.field,
                            border = BorderStroke(1.dp, palette.cardBorder),
                        ) {
                            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                                items(preview.rows, key = { it.rowNumber }) { row ->
                                    ImportRowItem(row = row)
                                    if (row.rowNumber != preview.rows.last().rowNumber) {
                                        HorizontalDivider(
                                            thickness = 1.dp,
                                            color = palette.cardBorder,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))

                    if (errorText != null) {
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                                .testTag("import-error"),
                        )
                    }
                    Button(
                        onClick = onCommit,
                        enabled = preview.validCount > 0L && !loading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .testTag("import-confirm"),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            text = when {
                                loading -> "Importing…"
                                preview.validCount == 0L -> "Nothing to import"
                                preview.validCount == 1L -> "Import 1 item"
                                else -> "Import ${preview.validCount} items"
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (preview.invalidCount > 0L) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Rows marked “Skipped” are not imported. Fix them in the sheet and import the file again.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("import-skip-note"),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                }
            }
        }
    }
}

private fun previewSummary(preview: ImportPreview): String {
    val valid = preview.validCount
    val invalid = preview.invalidCount
    val validText = if (valid == 1L) "1 row ready to import" else "$valid rows ready to import"
    return when {
        invalid == 0L -> validText
        invalid == 1L -> "$validText · 1 row needs fixing"
        else -> "$validText · $invalid rows need fixing"
    }
}

@Composable
private fun ImportRowItem(row: ImportRow) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .testTag("import-row-${row.rowNumber}"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Row ${row.rowNumber}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
            Text(
                text = row.name.ifBlank { "(no name)" },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (row.valid) "Ready" else "Skipped",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (row.valid) LocalDueDashPalette.current.success else MaterialTheme.colorScheme.error,
            )
        }
        if (row.valid) {
            Text(
                text = rowDetail(row),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val raw = listOf(row.amountText, row.dueDateText)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (raw.isNotBlank()) {
                Text(
                    text = raw,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = row.error ?: "This row could not be read.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun rowDetail(row: ImportRow): String {
    val parts = buildList {
        add(row.amountText)
        if (row.dueDateText.isNotBlank()) add(row.dueDateText)
        add(itemTypeLabel(row.itemType))
        row.installments?.let { add("${it.paid}/${it.total} paid") }
    }
    return parts.joinToString(" · ")
}

private fun itemTypeLabel(type: ItemType): String = when (type) {
    ItemType.CREDIT -> "Credit"
    ItemType.BILL -> "Bill"
    ItemType.LOAN -> "Loan"
}

/**
 * Confirmation before replacing everything with a validated backup. The summary comes from
 * the core's preview, so an invalid or tampered file never reaches this sheet.
 */
@Composable
fun RestoreConfirmSheet(
    summary: BackupSummary,
    errorText: String?,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val palette = LocalDueDashPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
        ) {
            Text(
                text = "Restore this backup?",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(10.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = palette.field,
                border = BorderStroke(1.dp, palette.cardBorder),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = backupSummaryText(summary),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("restore-summary"),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "This replaces all items and payment history on this phone with the backup. Your theme and other device settings stay as they are.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            if (errorText != null) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("restore-error"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .testTag("restore-cancel"),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = onConfirm,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .testTag("restore-confirm"),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Restore", fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun backupSummaryText(summary: BackupSummary): String {
    fun count(value: Long, singular: String, plural: String = "${singular}s"): String =
        if (value == 1L) "1 $singular" else "$value $plural"

    return listOf(
        count(summary.itemsCount, "item"),
        count(summary.paymentsCount, "payment"),
        count(summary.completedCount, "completed item"),
    ).joinToString(" · ")
}
