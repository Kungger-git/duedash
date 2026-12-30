@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.duedash.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.duedash.app.ui.theme.LocalDueDashPalette
import com.duedash.app.ui.theme.badgeColors
import com.duedash.core.PaletteCommand
import com.duedash.core.PaletteCommandKind
import com.duedash.core.RecentAction
import com.duedash.core.SearchHit
import kotlinx.coroutines.delay

/**
 * Bottom bar search button that morphs into the command/search field. It sits in the
 * Scaffold's bottomBar slot so the home list resizes smoothly around it.
 */
@Composable
fun PaletteSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalDueDashPalette.current
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        // Let the morph settle before requesting focus so the keyboard appears above it.
        delay(90)
        try {
            focusRequester.requestFocus()
        } catch (_: IllegalStateException) {
            // The field may already be detached if the palette closed during the morph.
        }
        keyboard?.show()
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column {
            HorizontalDivider(thickness = 1.dp, color = palette.cardBorder)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester)
                        .onPreviewKeyEvent { event ->
                            val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
                            if (event.type == KeyEventType.KeyDown && enter) {
                                onSubmit()
                                true
                            } else {
                                false
                            }
                        }
                        .testTag("search-field")
                        .semantics { contentDescription = "Search items or type a command" },
                    placeholder = {
                        Text(
                            text = "Search or type a command",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        imeAction = ImeAction.Search,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { onSubmit() },
                        onDone = { onSubmit() },
                    ),
                )
                Spacer(Modifier.width(6.dp))
                TextButton(
                    onClick = onClose,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("palette-close"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) {
                    Text("Close")
                }
            }
        }
    }
}

/**
 * Result panel rendered above the bottom field. Empty queries show overdue, next-due and
 * recent actions; typed queries show the Rust-ranked command/best match and item hits.
 */
@Composable
fun SearchPaletteOverlay(
    state: HomeUiState,
    onDismiss: () -> Unit,
    onPickResult: (String) -> Unit,
    onRecentAction: (String) -> Unit,
    onRunBest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalDueDashPalette.current
    val density = LocalDensity.current
    val safeBottom = with(density) { WindowInsets.safeDrawing.getBottom(this).toDp() }
    val bottomBarClearance = safeBottom + 76.dp
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("search-palette"),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(bottom = bottomBarClearance)
                .testTag("palette-scrim")
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                .pointerInput(Unit) { detectTapGestures { onDismiss() } },
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = bottomBarClearance + 4.dp),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 540.dp)
                    .testTag("palette-panel"),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, palette.cardBorder),
                tonalElevation = 4.dp,
                shadowElevation = 10.dp,
            ) {
                PalettePanelContent(
                    state = state,
                    onPickResult = onPickResult,
                    onRecentAction = onRecentAction,
                    onRunBest = onRunBest,
                )
            }
        }
    }
}

@Composable
private fun PalettePanelContent(
    state: HomeUiState,
    onPickResult: (String) -> Unit,
    onRecentAction: (String) -> Unit,
    onRunBest: () -> Unit,
) {
    val response = state.palette
    if (state.paletteLoading && response == null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "Searching…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("palette-loading"),
            )
        }
        return
    }
    if (response == null) {
        PaletteHint("Type to search items or run a command.")
        return
    }

    val queryBlank = state.paletteQuery.trim().isEmpty()
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("palette-results"),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        if (queryBlank) {
            if (response.overdue.isNotEmpty()) {
                item(key = "header-overdue") {
                    PaletteSectionHeader("Overdue", "palette-section-overdue")
                }
                items(
                    items = response.overdue,
                    key = { "overdue-${it.row.item.id}" },
                ) { hit ->
                    PaletteHitRow(
                        hit = hit,
                        best = false,
                        onClick = { onPickResult(hit.row.item.id) },
                    )
                }
            }
            response.nextDue?.let { hit ->
                item(key = "header-next-due") {
                    PaletteSectionHeader("Next due", "palette-section-next-due")
                }
                item(key = "next-due-${hit.row.item.id}") {
                    PaletteHitRow(
                        hit = hit,
                        best = false,
                        onClick = { onPickResult(hit.row.item.id) },
                    )
                }
            }
            if (response.recentActions.isNotEmpty()) {
                item(key = "header-recent") {
                    PaletteSectionHeader("Recent actions", "palette-section-recent")
                }
                itemsIndexed(
                    items = response.recentActions,
                    key = { index, action -> "recent-$index-${action.kind.name}" },
                ) { index, action ->
                    RecentActionRow(
                        action = action,
                        modifier = Modifier.testTag("recent-action-$index"),
                        onClick = { onRecentAction(action.query) },
                    )
                }
            }
            if (response.overdue.isEmpty() &&
                response.nextDue == null &&
                response.recentActions.isEmpty()
            ) {
                item(key = "empty-hint") {
                    PaletteHint("Try 'pay rent', 'add groceries', 'theme', 'import' or 'export'.")
                }
            }
        } else {
            val command = response.command
            if (command != null) {
                item(key = "command") {
                    PaletteCommandRow(
                        command = command,
                        best = true,
                        onClick = onRunBest,
                    )
                }
            }
            if (response.results.isNotEmpty()) {
                item(key = "header-results") {
                    PaletteSectionHeader(
                        title = if (command?.kind == PaletteCommandKind.PAY) "Matches" else "Items",
                        tag = "palette-section-results",
                    )
                }
                itemsIndexed(
                    items = response.results,
                    key = { _, hit -> "result-${hit.row.item.id}" },
                ) { index, hit ->
                    PaletteHitRow(
                        hit = hit,
                        best = command == null && index == 0,
                        onClick = { onPickResult(hit.row.item.id) },
                    )
                }
            }
            response.message?.let { message ->
                item(key = "message") {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                            .testTag("palette-message"),
                    )
                }
            }
            if (command == null && response.results.isEmpty() && response.message == null) {
                item(key = "no-matches") {
                    PaletteHint("No matches. Try a name, type or command.")
                }
            }
        }
    }
}

@Composable
private fun PaletteSectionHeader(title: String, tag: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 4.dp)
            .semantics { heading() }
            .testTag(tag),
    )
}

@Composable
private fun PaletteHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 18.dp)
            .testTag("palette-hint"),
    )
}

@Composable
private fun PaletteCommandRow(
    command: PaletteCommand,
    best: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalDueDashPalette.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag("palette-command")
            .clickable(
                enabled = command.canExecute,
                role = Role.Button,
                onClickLabel = if (command.canExecute) null else "Unavailable",
                onClick = onClick,
            ),
        shape = RoundedCornerShape(14.dp),
        color = if (command.canExecute) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = BorderStroke(1.dp, palette.cardBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (best) {
                Text(
                    text = if (command.requiresChoice) "Choose an item" else "Best match",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .testTag("best-match")
                        .semantics(mergeDescendants = true) {},
                )
            }
            Text(
                text = command.label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = command.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PaletteHitRow(
    hit: SearchHit,
    best: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalDueDashPalette.current
    val row = hit.row
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Bold,
    )
    val nameText = remember(hit, MaterialTheme.colorScheme.primary) {
        buildAnnotatedString {
            append(row.item.name)
            val length = row.item.name.length
            hit.nameHighlights.forEach { span ->
                val start = span.start.toInt().coerceIn(0, length)
                val end = span.end.toInt().coerceIn(start, length)
                if (end > start) addStyle(highlightStyle, start, end)
            }
        }
    }
    val typeText = remember(hit, MaterialTheme.colorScheme.primary) {
        buildAnnotatedString {
            append(row.typeLabel)
            if (hit.typeHighlight && row.typeLabel.isNotEmpty()) {
                addStyle(highlightStyle, 0, row.typeLabel.length)
            }
        }
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .testTag("search-result-${row.item.id}")
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (best) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (best) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else palette.cardBorder,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (best) {
                Text(
                    text = "Best match",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .testTag("best-match")
                        .semantics(mergeDescendants = true) {},
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = nameText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = row.amountText,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = typeText,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.badgeColors(row.item.itemType).second,
                )
                Text(
                    text = " · ${row.statusText} · ${row.dueText}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RecentActionRow(
    action: RecentAction,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalDueDashPalette.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, palette.cardBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text = action.label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = action.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
