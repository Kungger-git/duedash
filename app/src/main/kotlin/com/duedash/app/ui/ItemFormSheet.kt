@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.duedash.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.duedash.app.ui.theme.LocalDueDashPalette
import com.duedash.core.AmountMode
import com.duedash.core.CivilDate
import com.duedash.core.ItemType
import com.duedash.core.QuickDateAction
import com.duedash.core.RepeatRule
import com.duedash.core.amountModeHint
import com.duedash.core.formatDateLong
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Keyboard-safe Add/Edit form in a modal bottom sheet. Draft values live in the
 * ViewModel, so tapping the scrim keeps them for the next open. Validation, default
 * amount modes, anchor math and quick-date math are all answered by the Rust core.
 */
@Composable
fun ItemFormSheet(
    title: String,
    draft: ItemFormDraft,
    isEdit: Boolean,
    onDraftChange: (ItemFormDraft) -> Unit,
    onNameChange: ((String) -> Unit)?,
    onTypeChange: (ItemType) -> Unit,
    onRepeatChange: (RepeatRule) -> Unit,
    onQuickDate: (QuickDateAction) -> Unit,
    onPickDate: (CivilDate) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onDismissRequest: () -> Unit,
    errorText: String? = null,
) {
    val palette = LocalDueDashPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val amountFocus = remember { FocusRequester() }
    val nameFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var amountField by remember {
        mutableStateOf(
            TextFieldValue(
                text = draft.amountText,
                selection = TextRange(0, draft.amountText.length),
            ),
        )
    }
    var showDatePicker by remember { mutableStateOf(false) }
    var showInstallmentsHelp by remember { mutableStateOf(false) }

    LaunchedEffect(draft.amountText) {
        if (amountField.text != draft.amountText) {
            amountField = TextFieldValue(
                text = draft.amountText,
                selection = TextRange(draft.amountText.length),
            )
        }
    }

    // Edit opens with the old amount selected in the numeric keypad; Add starts at Name.
    LaunchedEffect(Unit) {
        delay(180)
        if (isEdit) {
            amountFocus.requestFocus()
        } else {
            nameFocus.requestFocus()
        }
        keyboard?.show()
    }

    val effectiveMode = effectiveAmountMode(draft)

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outline) },
    ) {
        Column(modifier = Modifier.fillMaxWidth().imePadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("form-cancel"),
                ) {
                    Text("Cancel")
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
            ) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { value ->
                        if (onNameChange != null) {
                            onNameChange(value)
                        } else {
                            onDraftChange(draft.copy(name = value))
                        }
                    },
                    label = { Text("Name") },
                    placeholder = { Text("e.g. Rent, Meralco, Card") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(nameFocus)
                        .testTag("form-name"),
                )
                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = amountField,
                    onValueChange = { value ->
                        amountField = value
                        onDraftChange(draft.copy(amountText = value.text))
                    },
                    label = { Text("Amount") },
                    prefix = { Text("₱") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(amountFocus)
                        .testTag("form-amount"),
                )
                Spacer(Modifier.height(14.dp))

                FormLabel("Type")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ItemType.entries.forEach { type ->
                        FilterPill(
                            label = typeLabel(type),
                            selected = draft.itemType == type,
                            onClick = { onTypeChange(type) },
                            modifier = Modifier.testTag("form-type-${type.name}"),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                FormLabel("Repeat")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RepeatRule.entries.forEach { rule ->
                        FilterPill(
                            label = repeatLabel(rule),
                            selected = draft.repeatRule == rule,
                            onClick = { onRepeatChange(rule) },
                            modifier = Modifier.testTag("form-repeat-${rule.name}"),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                FormLabel("Amount mode")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AmountMode.entries.forEach { mode ->
                        FilterPill(
                            label = amountModeLabel(mode),
                            selected = effectiveMode == mode,
                            onClick = { onDraftChange(draft.copy(amountModeOverride = mode)) },
                            modifier = Modifier.testTag("form-mode-${mode.name}"),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = amountModeHint(effectiveMode),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("form-mode-hint"),
                )
                Spacer(Modifier.height(14.dp))

                FormLabel("Due date")
                Surface(
                    onClick = { showDatePicker = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("form-due-date"),
                    shape = RoundedCornerShape(12.dp),
                    color = palette.field,
                    border = BorderStroke(1.dp, palette.cardBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = formatDateLong(draft.dueDate),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Tap to pick a day",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = "Change",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterPill(
                        label = "+1 month",
                        selected = false,
                        onClick = { onQuickDate(QuickDateAction.PLUS_MONTH) },
                        modifier = Modifier.testTag("date-plus-month"),
                    )
                    FilterPill(
                        label = "+1 week",
                        selected = false,
                        onClick = { onQuickDate(QuickDateAction.PLUS_WEEK) },
                        modifier = Modifier.testTag("date-plus-week"),
                    )
                    FilterPill(
                        label = anchorChipLabel(draft.repeatRule, draft.anchorDay),
                        selected = false,
                        onClick = { onQuickDate(QuickDateAction.ANCHOR_DAY) },
                        modifier = Modifier.testTag("date-anchor-day"),
                    )
                }
                Spacer(Modifier.height(14.dp))

                if (!draft.installmentsEnabled) {
                    OutlinedButton(
                        onClick = { onDraftChange(draft.copy(installmentsEnabled = true)) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("add-installments"),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Add installments (optional)")
                    }
                } else {
                    FormLabel("Installments")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = draft.installmentsPaid,
                            onValueChange = { value ->
                                onDraftChange(
                                    draft.copy(
                                        installmentsPaid = value.filter { it.isDigit() }.take(4),
                                    ),
                                )
                            },
                            label = { Text("Paid") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("form-installments-paid"),
                        )
                        OutlinedTextField(
                            value = draft.installmentsTotal,
                            onValueChange = { value ->
                                onDraftChange(
                                    draft.copy(
                                        installmentsTotal = value.filter { it.isDigit() }.take(4),
                                    ),
                                )
                            },
                            label = { Text("Total") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("form-installments-total"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Paying advances the count; the last payment completes it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onDraftChange(draft.copy(installmentsEnabled = false)) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("remove-installments"),
                        ) {
                            Text("Remove")
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            if (errorText != null) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 4.dp)
                        .testTag("form-error"),
                )
            }
            Button(
                onClick = {
                    keyboard?.hide()
                    onSave()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 10.dp)
                    .heightIn(min = 52.dp)
                    .testTag("form-save"),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Save", fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (showDatePicker) {
        DueDatePickerDialog(
            initial = draft.dueDate,
            onPicked = { date ->
                onPickDate(date)
                showDatePicker = false
            },
            onDismiss = { showDatePicker = false },
        )
    }
}

@Composable
private fun FormLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
private fun DueDatePickerDialog(
    initial: CivilDate,
    onPicked: (CivilDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialMillis = remember(initial) { initial.toUtcMillis() }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initialMillis,
        initialDisplayedMonthMillis = initialMillis,
        yearRange = 1900..9999,
    )
    // Tapping a day applies it immediately and closes the picker: no extra Save.
    LaunchedEffect(state.selectedDateMillis) {
        val millis = state.selectedDateMillis
        if (millis != null && millis != initialMillis) {
            onPicked(millis.toCivilDateUtc())
        }
    }
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    ) {
        DatePicker(
            state = state,
            title = {
                Text(
                    text = "Pick a due date",
                    modifier = Modifier.padding(start = 24.dp, top = 16.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            headline = null,
            showModeToggle = false,
            modifier = Modifier.testTag("date-picker"),
        )
    }
}

/** Partial payment sheet: opens with the full outstanding amount selected (numeric keypad). */
@Composable
fun PartialPaySheet(
    form: PartialPayForm,
    onAmountChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onDismissRequest: () -> Unit,
    errorText: String? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val amountFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var amountField by remember {
        mutableStateOf(
            TextFieldValue(
                text = form.amountInput,
                selection = TextRange(0, form.amountInput.length),
            ),
        )
    }
    LaunchedEffect(form.amountInput) {
        if (amountField.text != form.amountInput) {
            amountField = TextFieldValue(
                text = form.amountInput,
                selection = TextRange(form.amountInput.length),
            )
        }
    }
    LaunchedEffect(Unit) {
        delay(180)
        amountFocus.requestFocus()
        keyboard?.show()
    }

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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Partial payment",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${form.itemName} · ${form.outstandingText} outstanding",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("partial-cancel"),
                ) {
                    Text("Cancel")
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = amountField,
                onValueChange = { value ->
                    amountField = value
                    onAmountChange(value.text)
                },
                label = { Text("Amount") },
                prefix = { Text("₱") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(amountFocus)
                    .testTag("partial-amount"),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Paying less keeps the same due date and reduces this balance. Paying the full amount settles the cycle.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            if (errorText != null) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .testTag("partial-error"),
                )
            }
            Button(
                onClick = {
                    keyboard?.hide()
                    onSave()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("partial-save"),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Record payment", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

private fun CivilDate.toUtcMillis(): Long =
    LocalDate.of(year, month, day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toCivilDateUtc(): CivilDate {
    val date = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
    return CivilDate(date.year, date.monthValue, date.dayOfMonth)
}

private fun typeLabel(type: ItemType): String = when (type) {
    ItemType.CREDIT -> "Credit"
    ItemType.BILL -> "Bill"
    ItemType.LOAN -> "Loan"
}

private fun repeatLabel(rule: RepeatRule): String = when (rule) {
    RepeatRule.MONTHLY -> "Monthly"
    RepeatRule.WEEKLY -> "Weekly"
    RepeatRule.YEARLY -> "Yearly"
    RepeatRule.ONCE -> "Once"
}

private fun amountModeLabel(mode: AmountMode): String = when (mode) {
    AmountMode.FIXED -> "Fixed"
    AmountMode.ESTIMATE -> "Estimate"
    AmountMode.STATEMENT -> "Statement"
}

private fun anchorChipLabel(repeat: RepeatRule, anchorDay: Long): String = when (repeat) {
    RepeatRule.MONTHLY, RepeatRule.ONCE -> "Next day $anchorDay"
    RepeatRule.WEEKLY -> "Next weekday"
    RepeatRule.YEARLY -> "Next due day"
}
