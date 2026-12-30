@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.animation.ExperimentalSharedTransitionApi::class,
)

package com.duedash.app.ui

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.duedash.app.data.AppLogo
import com.duedash.app.ui.theme.LocalDueDashPalette
import com.duedash.app.ui.theme.badgeColors
import com.duedash.core.CivilDate
import com.duedash.core.HomeView
import com.duedash.core.ItemDetails
import com.duedash.core.ItemType
import com.duedash.core.PaymentView
import com.duedash.core.RowView
import com.duedash.core.SectionKind
import com.duedash.core.SectionView
import com.duedash.core.Totals
import com.duedash.core.TypeFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val UNDO_TIMEOUT_MS = 6_000L
private const val RESTORED_TOAST_MS = 1_200L
private const val EXPANSION_DURATION_MS = 450
private const val REDUCED_MOTION_MS = 120

private fun expansionBoundsTransform(reducedMotion: Boolean): BoundsTransform =
    object : BoundsTransform {
        override fun createAnimationSpec(
            initialBounds: Rect,
            targetBounds: Rect,
        ): FiniteAnimationSpec<Rect> = tween(
            durationMillis = if (reducedMotion) REDUCED_MOTION_MS else EXPANSION_DURATION_MS,
            easing = FastOutSlowInEasing,
        )
    }

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    isDark: Boolean,
    logo: AppLogo = AppLogo.default,
    onToggleTheme: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenItemHistory: (String) -> Unit = { itemId ->
        viewModel.openHistory(itemId)
        onOpenHistory()
    },
    onAddItem: () -> Unit = { viewModel.openAddSheet() },
    onImportFromSheet: () -> Unit = {
        viewModel.showMessage("Import from sheet is coming in the next step.")
    },
    onExportCsv: () -> Unit = {},
    reducedMotion: Boolean = isReducedMotion(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var undoToast by remember { mutableStateOf<UndoToastState?>(null) }
    var toastSeq by remember { mutableLongStateOf(0L) }

    // Events are collected latest-first: a new action replaces the toast, earlier actions
    // stay available from History (payments) or Recently deleted (deletions).
    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is UiEvent.Message -> {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        message = event.text,
                        duration = SnackbarDuration.Short,
                    )
                }

                is UiEvent.Undo -> {
                    val id = ++toastSeq
                    undoToast = UndoToastState(
                        id = id,
                        message = event.message,
                        action = event.action,
                        restored = false,
                        startedAtMs = android.os.SystemClock.elapsedRealtime(),
                    )
                }

                UiEvent.UndoRestored -> {
                    val id = ++toastSeq
                    undoToast = UndoToastState(
                        id = id,
                        message = "Restored",
                        action = null,
                        restored = true,
                        startedAtMs = android.os.SystemClock.elapsedRealtime(),
                    )
                }
            }
        }
    }

    val currentToast = undoToast
    LaunchedEffect(currentToast?.id) {
        val toast = currentToast ?: return@LaunchedEffect
        val timeout = if (toast.restored) RESTORED_TOAST_MS else recommendedUndoTimeout(context)
        // Countdown progress may be driven by the test frame clock, which can run faster
        // than wall time. Dismiss only once the real timeout has actually elapsed.
        while (true) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - toast.startedAtMs
            val remaining = timeout - elapsed
            if (remaining <= 0) break
            delay(remaining)
        }
        if (undoToast?.id == toast.id) undoToast = null
    }

    var dateEdit by remember { mutableStateOf<DueDateEdit?>(null) }
    val backProgress = remember { Animatable(0f) }
    val expandedItemId = state.expandedItemId
    val expandedRow = expandedItemId?.let { id ->
        state.view?.sections?.asSequence()
            ?.flatMap { it.rows.asSequence() }
            ?.firstOrNull { it.item.id == id }
            ?: state.details?.takeIf { it.row.item.id == id }?.row
    }
    val scrimAlpha by animateFloatAsState(
        targetValue = if (expandedItemId != null) 1f else 0f,
        animationSpec = tween(if (reducedMotion) 100 else 420),
        label = "list-scrim",
    )

    BackHandler(enabled = state.paletteOpen && expandedItemId == null) {
        viewModel.closePalette()
    }

    // Predictive back previews the collapse; a completed gesture commits it.
    PredictiveBackHandler(enabled = expandedItemId != null) { progress ->
        try {
            progress.collect { event -> backProgress.snapTo(event.progress) }
            viewModel.collapseExpanded()
        } finally {
            backProgress.snapTo(0f)
        }
    }

    CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
    SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
        val sharedScope = this
    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .graphicsLayer {
                val scale = 1f - 0.04f * scrimAlpha
                scaleX = scale
                scaleY = scale
                alpha = 1f - 0.25f * scrimAlpha
            }
            .then(if (expandedItemId != null) Modifier.clearAndSetSemantics {} else Modifier),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    shape = RoundedCornerShape(12.dp),
                    containerColor = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    actionColor = MaterialTheme.colorScheme.inversePrimary,
                    dismissActionContentColor = MaterialTheme.colorScheme.inverseOnSurface,
                )
            }
        },
        topBar = {
            HomeTopBar(
                isDark = isDark,
                logo = logo,
                onToggleTheme = onToggleTheme,
                onHistory = onOpenHistory,
                onSettings = onOpenSettings,
            )
        },
        bottomBar = {
            AnimatedContent(
                targetState = state.paletteOpen,
                transitionSpec = {
                    val duration = if (reducedMotion) REDUCED_MOTION_MS else 220
                    if (reducedMotion) {
                        fadeIn(tween(duration)) togetherWith fadeOut(tween(duration))
                    } else {
                        (fadeIn(tween(duration)) + slideInVertically(tween(duration)) { it / 3 }) togetherWith
                            (fadeOut(tween(duration)) + slideOutVertically(tween(duration)) { -it / 3 })
                    }
                },
                label = "bottom-search-morph",
            ) { paletteOpen ->
                if (paletteOpen) {
                    PaletteSearchBar(
                        query = state.paletteQuery,
                        onQueryChange = viewModel::onPaletteQueryChange,
                        onClose = viewModel::closePalette,
                        onSubmit = {
                            viewModel.runPalette(
                                onTheme = onToggleTheme,
                                onImport = onImportFromSheet,
                                onExport = onExportCsv,
                            )
                        },
                    )
                } else {
                    HomeBottomBar(
                        filter = state.filter,
                        onFilter = viewModel::setFilter,
                        onAdd = onAddItem,
                        addEnabled = !state.loading,
                        onSearch = viewModel::openPalette,
                    )
                }
            }
        },
    ) { padding ->
        val view = state.view
        if (view == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
            return@Scaffold
        }

        val listState = rememberLazyListState()
        val collapsed by remember {
            derivedStateOf {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 28
            }
        }
        // A filter change shows a fresh list: back to the top with the expanded totals.
        LaunchedEffect(view.filter) {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(0)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            TotalsHeader(totals = view.totals, collapsed = collapsed)
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (!view.hasAnyItems) {
                    FirstRunEmptyState(
                        onAddFirst = onAddItem,
                        onImport = onImportFromSheet,
                    )
                } else if (view.sections.none { it.rows.isNotEmpty() }) {
                    FilterEmptyState(
                        filter = view.filter,
                        onShowAll = { viewModel.setFilter(TypeFilter.ALL) },
                    )
                } else {
                    HomeList(
                        view = view,
                        listState = listState,
                        expandedItemId = state.expandedItemId,
                        highlight = state.highlight,
                        completedExpanded = state.completedExpanded,
                        onToggleCompleted = viewModel::setCompletedExpanded,
                        onToggleRow = viewModel::toggleExpanded,
                        onPay = { viewModel.pay(it) },
                        onDelete = { viewModel.delete(it) },
                        onPartialPay = { viewModel.openPartialPay(it) },
                        onEdit = { viewModel.openEditSheet(it) },
                        onChangeDueDate = { row -> dateEdit = DueDateEdit(row.item.id, row.item.dueDate) },
                        onPayAmount = { id, input -> viewModel.payAmount(id, input) },
                        onChangeType = { id, type -> viewModel.changeType(id, type) },
                        onRestoreCompleted = { id -> viewModel.restoreCompleted(id) },
                        onOpenItemHistory = { id -> onOpenItemHistory(id) },
                        sharedScope = sharedScope,
                        reducedMotion = reducedMotion,
                    )
                }
            }
        }

    }

    AnimatedVisibility(
        visible = state.paletteOpen && expandedItemId == null && state.activeSheet == null,
        modifier = Modifier.fillMaxSize(),
        enter = fadeIn(tween(if (reducedMotion) REDUCED_MOTION_MS else 180)),
        exit = fadeOut(tween(if (reducedMotion) REDUCED_MOTION_MS else 150)),
    ) {
        SearchPaletteOverlay(
            state = state,
            onDismiss = viewModel::closePalette,
            onPickResult = viewModel::pickPaletteHit,
            onRecentAction = viewModel::onPaletteQueryChange,
            onRunBest = {
                viewModel.runPalette(
                    onTheme = onToggleTheme,
                    onImport = onImportFromSheet,
                    onExport = onExportCsv,
                )
            },
        )
    }

    if (scrimAlpha > 0f) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .testTag("detail-scrim")
                .graphicsLayer { alpha = scrimAlpha * 0.72f }
                .background(MaterialTheme.colorScheme.scrim),
        )
    }

    AnimatedContent(
        targetState = expandedRow,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            val duration = if (reducedMotion) 120 else 380
            (fadeIn(tween(duration, easing = FastOutSlowInEasing)) togetherWith
                fadeOut(tween(duration, easing = FastOutSlowInEasing)))
                .using(SizeTransform(clip = false))
        },
        contentKey = { it?.item?.id ?: "closed" },
        label = "item-detail",
    ) { targetRow ->
        if (targetRow != null) {
            ItemDetailOverlay(
                sharedScope = sharedScope,
                visibilityScope = this,
                row = targetRow,
                details = state.details?.takeIf { it.row.item.id == targetRow.item.id },
                reducedMotion = reducedMotion,
                predictiveBackProgress = backProgress.value,
                onCollapse = viewModel::collapseExpanded,
                onPay = { viewModel.pay(targetRow.item.id) },
                onPartialPay = { viewModel.openPartialPay(targetRow.item.id) },
                onEdit = { viewModel.openEditSheet(targetRow.item.id) },
                onDelete = { viewModel.delete(targetRow.item.id) },
                onChangeDueDate = { dateEdit = DueDateEdit(targetRow.item.id, targetRow.item.dueDate) },
                onUndoPayment = viewModel::undoPayment,
                onRestore = { viewModel.restoreCompleted(targetRow.item.id) },
            )
        }
    }

    when (val sheet = state.activeSheet) {
        ActiveSheet.Add -> {
            val form = state.addForm
            if (form != null) {
                ItemFormSheet(
                    title = "Add item",
                    draft = form.draft,
                    isEdit = false,
                    onDraftChange = viewModel::updateAddDraft,
                    onNameChange = viewModel::onAddNameChanged,
                    onTypeChange = viewModel::setAddType,
                    onRepeatChange = viewModel::setAddRepeat,
                    onQuickDate = viewModel::applyAddQuickDate,
                    onPickDate = viewModel::setAddDate,
                    onSave = viewModel::saveAdd,
                    onCancel = viewModel::cancelAdd,
                    onDismissRequest = viewModel::dismissSheet,
                    errorText = state.formError,
                )
            }
        }

        is ActiveSheet.Edit -> {
            val form = state.editForms[sheet.itemId]
            if (form != null) {
                ItemFormSheet(
                    title = "Edit item",
                    draft = form.draft,
                    isEdit = true,
                    onDraftChange = { viewModel.updateEditDraft(sheet.itemId, it) },
                    onNameChange = null,
                    onTypeChange = { viewModel.setEditType(sheet.itemId, it) },
                    onRepeatChange = { viewModel.setEditRepeat(sheet.itemId, it) },
                    onQuickDate = { viewModel.applyEditQuickDate(sheet.itemId, it) },
                    onPickDate = { viewModel.setEditDate(sheet.itemId, it) },
                    onSave = { viewModel.saveEdit(sheet.itemId) },
                    onCancel = { viewModel.cancelEdit(sheet.itemId) },
                    onDismissRequest = viewModel::dismissSheet,
                    errorText = state.formError,
                )
            } else {
                LaunchedEffect(sheet.itemId) { viewModel.dismissSheet() }
            }
        }

        is ActiveSheet.PartialPay -> {
            val form = state.partialPayForm
            if (form != null) {
                PartialPaySheet(
                    form = form,
                    onAmountChange = viewModel::updatePartialPayAmount,
                    onSave = viewModel::savePartialPay,
                    onCancel = viewModel::cancelPartialPay,
                    onDismissRequest = viewModel::dismissSheet,
                    errorText = state.formError,
                )
            }
        }

        null -> Unit
    }

    val editingDate = dateEdit
    if (editingDate != null) {
        DueDatePickerDialog(
            initial = editingDate.dueDate,
            onPicked = { date ->
                dateEdit = null
                viewModel.changeDueDate(editingDate.itemId, date)
            },
            onDismiss = { dateEdit = null },
        )
    }

    val toast = undoToast
    if (toast != null) {
        UndoToastOverlay(
            toast = toast,
            onUndo = {
                val action = toast.action
                undoToast = null
                if (action != null) viewModel.performUndo(action)
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 78.dp),
        )
    }
    }
    }
    }
}

private data class UndoToastState(
    val id: Long,
    val message: String,
    val action: UndoAction?,
    val restored: Boolean,
    val startedAtMs: Long,
)

internal fun recommendedUndoTimeout(context: Context): Long {
    val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        ?: return UNDO_TIMEOUT_MS
    val flags = AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_TEXT
    val recommended = manager.getRecommendedTimeoutMillis(UNDO_TIMEOUT_MS.toInt(), flags).toLong()
    // Accessibility settings may extend the toast; never shorten below the 6 s default.
    return recommended.coerceIn(UNDO_TIMEOUT_MS, 60_000L)
}

@Composable
private fun UndoToastOverlay(
    toast: UndoToastState,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val timeout = remember(toast.id) {
        if (toast.restored) RESTORED_TOAST_MS else recommendedUndoTimeout(context)
    }
    val progress = remember(toast.id) { Animatable(1f) }
    LaunchedEffect(toast.id) {
        if (!toast.restored) {
            progress.animateTo(0f, tween(timeout.toInt(), easing = LinearEasing))
        }
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(if (toast.restored) "restored-toast" else "undo-toast")
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (toast.restored) contentDescription = "Restored, check mark"
            },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (toast.restored) {
                Text(
                    text = "✓",
                    style = MaterialTheme.typography.titleMedium,
                    color = LocalDueDashPalette.current.success,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = toast.message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("restored-message"),
                )
            } else {
                CircularProgressIndicator(
                    progress = { progress.value },
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.inversePrimary,
                    trackColor = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.25f),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = toast.message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(6.dp))
                TextButton(
                    onClick = onUndo,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("undo-button"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "Undo",
                        color = MaterialTheme.colorScheme.inversePrimary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

private data class DueDateEdit(val itemId: String, val dueDate: CivilDate)


@Composable
private fun HomeTopBar(
    isDark: Boolean,
    logo: AppLogo,
    onToggleTheme: () -> Unit,
    onHistory: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(logo.drawableRes(isDark)),
                contentDescription = null,
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .testTag("app-logo-${logo.name}-${if (isDark) "dark" else "light"}"),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "DueDash",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            onClick = onToggleTheme,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("theme-toggle")
                .semantics {
                    contentDescription = if (isDark) "Switch to light theme" else "Switch to dark theme"
                },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) {
            Text(if (isDark) "Light" else "Dark", maxLines = 1)
        }
        TextButton(
            onClick = onHistory,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("open-history"),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) {
            Text("History", maxLines = 1)
        }
        TextButton(
            onClick = onSettings,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("open-settings"),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) {
            Text("Settings", maxLines = 1)
        }
    }
}

@Composable
private fun HomeBottomBar(
    filter: TypeFilter,
    onFilter: (TypeFilter) -> Unit,
    onAdd: () -> Unit,
    addEnabled: Boolean,
    onSearch: () -> Unit,
) {
    val palette = LocalDueDashPalette.current
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column {
            HorizontalDivider(thickness = 1.dp, color = palette.cardBorder)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TypeFilter.entries.forEach { option ->
                        FilterPill(
                            label = option.labelText(),
                            selected = filter == option,
                            onClick = { onFilter(option) },
                            modifier = Modifier.testTag("filter-${option.name}"),
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                TextButton(
                    onClick = onSearch,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(min = 64.dp)
                        .testTag("open-search"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) {
                    Text("Search", maxLines = 1)
                }
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = onAdd,
                    enabled = addEnabled,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(min = 72.dp)
                        .testTag("add-item"),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                ) {
                    Text("+ Add", maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun FilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        selected = selected,
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(24.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(horizontal = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TotalsHeader(totals: Totals, collapsed: Boolean) {
    val palette = LocalDueDashPalette.current
    val reducedMotion = LocalReducedMotion.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .animateContentSize(
                animationSpec = tween(if (reducedMotion) REDUCED_MOTION_MS else 160),
            )
            .testTag("totals"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, palette.cardBorder),
    ) {
        if (collapsed) {
            CompactTotals(totals)
        } else {
            ExpandedTotals(totals)
        }
    }
}

@Composable
private fun ExpandedTotals(totals: Totals) {
    val overdueColor = if (totals.overdueCents > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            text = "Outstanding",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = totals.outstandingText,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.testTag("total-outstanding"),
        )
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Overdue",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = totals.overdueText,
                    style = MaterialTheme.typography.titleMedium,
                    color = overdueColor,
                    maxLines = 1,
                    modifier = Modifier.testTag("total-overdue"),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Next 7 days",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = totals.due7Text,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.testTag("total-due7"),
                )
            }
        }
    }
}

@Composable
private fun CompactTotals(totals: Totals) {
    val overdueColor = if (totals.overdueCents > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactTotalCell(
            label = "Outstanding",
            value = totals.outstandingText,
            valueColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1.2f),
        )
        CompactTotalCell(
            label = "Overdue",
            value = totals.overdueText,
            valueColor = overdueColor,
            modifier = Modifier.weight(1f),
        )
        CompactTotalCell(
            label = "Next 7 days",
            value = totals.due7Text,
            valueColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CompactTotalCell(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = valueColor,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeList(
    view: HomeView,
    listState: androidx.compose.foundation.lazy.LazyListState,
    expandedItemId: String?,
    highlight: RowHighlight?,
    completedExpanded: Boolean,
    onToggleCompleted: (Boolean) -> Unit,
    onToggleRow: (String) -> Unit,
    onPay: (String) -> Unit,
    onDelete: (String) -> Unit,
    onPartialPay: (String) -> Unit,
    onEdit: (String) -> Unit,
    onChangeDueDate: (RowView) -> Unit,
    onPayAmount: (String, String) -> Unit,
    onChangeType: (String, ItemType) -> Unit,
    onRestoreCompleted: (String) -> Unit,
    onOpenItemHistory: (String) -> Unit,
    sharedScope: SharedTransitionScope,
    reducedMotion: Boolean,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("home-list"),
        contentPadding = PaddingValues(top = 2.dp, bottom = 16.dp),
    ) {
        view.sections.forEach { section ->
            if (section.rows.isNotEmpty()) {
                item(
                    key = "section-${section.section.name}",
                    contentType = "section",
                ) {
                    SectionHeader(
                        section = section,
                        completedExpanded = completedExpanded,
                        onToggleCompleted = onToggleCompleted,
                    )
                }
                val visibleRows = if (section.section == SectionKind.COMPLETED && !completedExpanded) {
                    emptyList()
                } else {
                    section.rows
                }
                items(
                    items = visibleRows,
                    key = { "row-${it.item.id}" },
                    contentType = { "item" },
                ) { row ->
                    val expanded = expandedItemId == row.item.id
                    ItemRow(
                        row = row,
                        expanded = expanded,
                        highlighted = highlight?.itemId == row.item.id,
                        onToggle = { onToggleRow(row.item.id) },
                        onPay = { onPay(row.item.id) },
                        onDelete = { onDelete(row.item.id) },
                        onPartialPay = { onPartialPay(row.item.id) },
                        onEdit = { onEdit(row.item.id) },
                        onChangeDueDate = { onChangeDueDate(row) },
                        onPayAmount = { input -> onPayAmount(row.item.id, input) },
                        onChangeType = { type -> onChangeType(row.item.id, type) },
                        onRestore = { onRestoreCompleted(row.item.id) },
                        onOpenHistory = { onOpenItemHistory(row.item.id) },
                        sharedScope = sharedScope,
                        reducedMotion = reducedMotion,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    section: SectionView,
    completedExpanded: Boolean,
    onToggleCompleted: (Boolean) -> Unit,
) {
    val palette = LocalDueDashPalette.current
    val isCompleted = section.section == SectionKind.COMPLETED
    val titleColor = when (section.section) {
        SectionKind.OVERDUE -> MaterialTheme.colorScheme.error
        SectionKind.COMPLETED -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val baseModifier = Modifier
        .fillMaxWidth()
        .testTag("section-${section.section.name}")
    val clickModifier = if (isCompleted) {
        baseModifier
            .heightIn(min = 48.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = if (completedExpanded) "Hide completed items" else "Show completed items",
            ) { onToggleCompleted(!completedExpanded) }
    } else {
        baseModifier
    }
    Row(
        modifier = clickModifier
            .semantics(mergeDescendants = true) { heading() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = section.title,
            style = MaterialTheme.typography.labelLarge,
            color = titleColor,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        Text(
            text = section.rows.size.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (isCompleted) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (completedExpanded) "Hide" else "Show",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ItemRow(
    row: RowView,
    expanded: Boolean,
    highlighted: Boolean = false,
    onToggle: () -> Unit,
    onPay: () -> Unit,
    onDelete: () -> Unit,
    onPartialPay: () -> Unit,
    onEdit: () -> Unit,
    onChangeDueDate: () -> Unit,
    onPayAmount: (String) -> Unit,
    onChangeType: (ItemType) -> Unit,
    onRestore: () -> Unit,
    onOpenHistory: () -> Unit,
    sharedScope: SharedTransitionScope,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalDueDashPalette.current
    val shape = RoundedCornerShape(16.dp)
    val scope = rememberCoroutineScope()
    var menuOpen by remember(row.item.id) { mutableStateOf(false) }
    val nameSharedState = with(sharedScope) { rememberSharedContentState("name-${row.item.id}") }
    val amountSharedState = with(sharedScope) { rememberSharedContentState("amount-${row.item.id}") }
    val boundsTransform = remember(reducedMotion) { expansionBoundsTransform(reducedMotion) }
    val nameSharedModifier = if (reducedMotion) {
        Modifier
    } else {
        with(sharedScope) {
            Modifier.sharedElementWithCallerManagedVisibility(
                sharedContentState = nameSharedState,
                visible = !expanded,
                boundsTransform = boundsTransform,
            )
        }
    }
    val amountSharedModifier = if (reducedMotion) {
        Modifier
    } else {
        with(sharedScope) {
            Modifier.sharedElementWithCallerManagedVisibility(
                sharedContentState = amountSharedState,
                visible = !expanded,
                boundsTransform = boundsTransform,
            )
        }
    }
    val borderColor by animateColorAsState(
        targetValue = when {
            highlighted -> MaterialTheme.colorScheme.primary
            expanded -> MaterialTheme.colorScheme.primary
            else -> palette.cardBorder
        },
        animationSpec = tween(if (reducedMotion) REDUCED_MOTION_MS else 180),
        label = "row-border",
    )
    val containerColor by animateColorAsState(
        targetValue = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        animationSpec = tween(if (reducedMotion) REDUCED_MOTION_MS else 220),
        label = "row-highlight",
    )
    val currentCanPay by rememberUpdatedState(row.canPay)
    val currentOnPay by rememberUpdatedState(onPay)
    val currentOnDelete by rememberUpdatedState(onDelete)

    val dismissState = rememberSwipeToDismissBoxState(
        positionalThreshold = { distance -> distance * 0.35f },
    )
    val direction = dismissState.dismissDirection

    Box(modifier = modifier.fillMaxWidth()) {
    SwipeToDismissBox(
        state = dismissState,
        modifier = Modifier.fillMaxWidth(),
        enableDismissFromStartToEnd = row.canPay,
        enableDismissFromEndToStart = true,
        gesturesEnabled = true,
        onDismiss = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> if (currentCanPay) currentOnPay()
                SwipeToDismissBoxValue.EndToStart -> currentOnDelete()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            // The list updates optimistically; snap this row back so a moved or reused
            // row is never left off-screen at the dismissed anchor.
            scope.launch { dismissState.reset() }
        },
        backgroundContent = {
            val background = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> palette.success
                SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.error
                SwipeToDismissBoxValue.Settled -> Color.Transparent
            }
            val label = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> "Pay"
                SwipeToDismissBoxValue.EndToStart -> "Delete"
                SwipeToDismissBoxValue.Settled -> ""
            }
            val labelColor = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> palette.successContent
                SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.onError
                SwipeToDismissBoxValue.Settled -> Color.Transparent
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(background)
                    .padding(horizontal = 22.dp),
                contentAlignment = if (direction == SwipeToDismissBoxValue.EndToStart) {
                    Alignment.CenterEnd
                } else {
                    Alignment.CenterStart
                },
            ) {
                if (direction != SwipeToDismissBoxValue.Settled) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium,
                        color = labelColor,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("card-${row.item.id}")
                .animateContentSize(
                    animationSpec = tween(if (reducedMotion) REDUCED_MOTION_MS else 180),
                ),
            shape = shape,
            color = containerColor,
            border = BorderStroke(
                width = if (highlighted) 2.dp else 1.dp,
                color = borderColor,
            ),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .combinedClickable(
                                role = Role.Button,
                                onClickLabel = if (expanded) "Hide details" else "Show details",
                                onLongClickLabel = "Open item actions",
                                onClick = onToggle,
                                onLongClick = { menuOpen = true },
                            )
                            .testTag("row-${row.item.id}")
                            .semantics {
                                stateDescription = when {
                                    highlighted -> "Restored"
                                    expanded -> "Expanded"
                                    else -> "Collapsed"
                                }
                            }
                            .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                text = row.item.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .weight(1f)
                                    .then(nameSharedModifier)
                                    .testTag("name-${row.item.id}"),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(10.dp))
                            val currentOnEdit by rememberUpdatedState(onEdit)
                            Text(
                                text = row.amountText,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                modifier = Modifier
                                    .then(amountSharedModifier)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = "Edit amount for ${row.item.name}",
                                        onClick = { currentOnEdit() },
                                    )
                                    .testTag("amount-${row.item.id}")
                                    .padding(horizontal = 4.dp),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TypeBadge(type = row.item.itemType, label = row.typeLabel)
                            Text(
                                text = row.statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (row.section == SectionKind.OVERDUE) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val currentOnChangeDueDate by rememberUpdatedState(onChangeDueDate)
                            Text(
                                text = row.dueText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = "Change due date for ${row.item.name}",
                                        onClick = { currentOnChangeDueDate() },
                                    )
                                    .testTag("due-${row.item.id}")
                                    .padding(horizontal = 2.dp),
                            )
                            Text(
                                text = rowMetaRest(row),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    when {
                        row.canPay -> {
                            val currentOnPartialPay by rememberUpdatedState(onPartialPay)
                            Surface(
                                modifier = Modifier
                                    .padding(end = 2.dp)
                                    .heightIn(min = 48.dp)
                                    .widthIn(min = 64.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .testTag("pay-${row.item.id}")
                                    .semantics {
                                        contentDescription = "Mark ${row.item.name} paid"
                                        customActions = listOf(
                                            CustomAccessibilityAction("Partial payment") {
                                                currentOnPartialPay()
                                                true
                                            },
                                        )
                                    }
                                    .combinedClickable(
                                        onClick = onPay,
                                        onLongClick = onPartialPay,
                                        role = Role.Button,
                                        onClickLabel = "Pay in full",
                                        onLongClickLabel = "Enter a partial amount",
                                    ),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .padding(horizontal = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Pay",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        row.item.archived -> {
                            Text(
                                text = "Paid",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                        }

                        else -> Spacer(Modifier.width(4.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .testTag("more-${row.item.id}")
                            .semantics {
                                contentDescription = "More actions for ${row.item.name}"
                            }
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Open actions",
                                onClick = { menuOpen = true },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "⋯",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    RowActionsMenu(
        row = row,
        expanded = menuOpen,
        reducedMotion = reducedMotion,
        onDismissRequest = { menuOpen = false },
        onPayPart = { input ->
            menuOpen = false
            onPayAmount(input)
        },
        onEdit = {
            menuOpen = false
            onEdit()
        },
        onChangeType = { type ->
            menuOpen = false
            onChangeType(type)
        },
        onHistory = {
            menuOpen = false
            onOpenHistory()
        },
        onDelete = {
            menuOpen = false
            onDelete()
        },
        onRestore = {
            menuOpen = false
            onRestore()
        },
    )
    }
}

private enum class RowMenuPage { MAIN, PAY_PART, CHANGE_TYPE }

@Composable
private fun RowActionsMenu(
    row: RowView,
    expanded: Boolean,
    reducedMotion: Boolean,
    onDismissRequest: () -> Unit,
    onPayPart: (String) -> Unit,
    onEdit: () -> Unit,
    onChangeType: (ItemType) -> Unit,
    onHistory: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
) {
    var page by remember(expanded) { mutableStateOf(RowMenuPage.MAIN) }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier
            .width(272.dp)
            .testTag("row-menu-${row.item.id}"),
    ) {
        Column(
            modifier = Modifier.animateContentSize(
                tween(if (reducedMotion) REDUCED_MOTION_MS else 180),
            ),
        ) {
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    val transform = if (reducedMotion) {
                        fadeIn(tween(REDUCED_MOTION_MS)) togetherWith
                            fadeOut(tween(REDUCED_MOTION_MS))
                    } else {
                        val forward = targetState.ordinal > initialState.ordinal
                        if (forward) {
                            (slideInHorizontally(tween(200)) { it } + fadeIn(tween(160))) togetherWith
                                (slideOutHorizontally(tween(200)) { -it } + fadeOut(tween(120)))
                        } else {
                            (slideInHorizontally(tween(200)) { -it } + fadeIn(tween(160))) togetherWith
                                (slideOutHorizontally(tween(200)) { it } + fadeOut(tween(120)))
                        }
                    }
                    transform.using(SizeTransform(clip = false))
                },
                label = "row-menu-page",
            ) { current ->
                when (current) {
                    RowMenuPage.MAIN -> RowMenuMain(
                        row = row,
                        onPayPart = { page = RowMenuPage.PAY_PART },
                        onChangeType = { page = RowMenuPage.CHANGE_TYPE },
                        onEdit = onEdit,
                        onHistory = onHistory,
                        onDelete = onDelete,
                        onRestore = onRestore,
                    )

                    RowMenuPage.PAY_PART -> RowMenuPayPart(
                        row = row,
                        onBack = { page = RowMenuPage.MAIN },
                        onSave = onPayPart,
                    )

                    RowMenuPage.CHANGE_TYPE -> RowMenuChangeType(
                        row = row,
                        onBack = { page = RowMenuPage.MAIN },
                        onPick = onChangeType,
                    )
                }
            }
        }
    }
}

@Composable
private fun RowMenuMain(
    row: RowView,
    onPayPart: () -> Unit,
    onChangeType: () -> Unit,
    onEdit: () -> Unit,
    onHistory: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().testTag("menu-page-main")) {
        if (row.item.archived) {
            DropdownMenuItem(
                text = { Text("Restore") },
                onClick = onRestore,
                modifier = Modifier.heightIn(min = 48.dp).testTag("menu-restore"),
            )
        } else if (row.canPay) {
            DropdownMenuItem(
                text = { Text("Pay part") },
                onClick = onPayPart,
                modifier = Modifier.heightIn(min = 48.dp).testTag("menu-pay-part"),
            )
        }
        DropdownMenuItem(
            text = { Text("Edit") },
            onClick = onEdit,
            modifier = Modifier.heightIn(min = 48.dp).testTag("menu-edit"),
        )
        DropdownMenuItem(
            text = { Text("Change type") },
            onClick = onChangeType,
            modifier = Modifier.heightIn(min = 48.dp).testTag("menu-change-type"),
        )
        DropdownMenuItem(
            text = { Text("History") },
            onClick = onHistory,
            modifier = Modifier.heightIn(min = 48.dp).testTag("menu-history"),
        )
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        DropdownMenuItem(
            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
            onClick = onDelete,
            modifier = Modifier.heightIn(min = 48.dp).testTag("menu-delete"),
        )
    }
}

@Composable
private fun RowMenuHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 4.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .testTag("row-menu-back")
                .semantics { contentDescription = "Back" }
                .clickable(role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "←",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun RowMenuPayPart(
    row: RowView,
    onBack: () -> Unit,
    onSave: (String) -> Unit,
) {
    var amount by remember(row.item.id) { mutableStateOf(row.amountInput) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("menu-page-pay-part"),
    ) {
        RowMenuHeader(title = "Pay part", onBack = onBack)
        Text(
            text = "Outstanding ${row.amountText}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        OutlinedTextField(
            value = amount,
            onValueChange = { amount = it },
            label = { Text("Amount") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("menu-pay-amount"),
        )
        Button(
            onClick = { onSave(amount) },
            enabled = amount.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .heightIn(min = 48.dp)
                .testTag("menu-pay-save"),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text("Record payment")
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun RowMenuChangeType(
    row: RowView,
    onBack: () -> Unit,
    onPick: (ItemType) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("menu-page-change-type"),
    ) {
        RowMenuHeader(title = "Change type", onBack = onBack)
        ItemType.entries.forEach { type ->
            DropdownMenuItem(
                text = { Text(rowMenuTypeLabel(type)) },
                trailingIcon = if (type == row.item.itemType) {
                    { Text("✓", color = MaterialTheme.colorScheme.primary) }
                } else {
                    null
                },
                onClick = { onPick(type) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("menu-type-${type.name}"),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

private fun rowMenuTypeLabel(type: ItemType): String = when (type) {
    ItemType.CREDIT -> "Credit"
    ItemType.BILL -> "Bill"
    ItemType.LOAN -> "Loan"
}

private fun rowMetaRest(row: RowView): String {
    val parts = buildList {
        row.installmentText?.let { add("Installments $it") }
        add(row.repeatText)
    }
    return " · " + parts.joinToString(" · ")
}

@Composable
private fun TypeBadge(type: ItemType, label: String, modifier: Modifier = Modifier) {
    val (background, foreground) = LocalDueDashPalette.current.badgeColors(type)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = foreground,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun ItemDetailOverlay(
    sharedScope: SharedTransitionScope,
    visibilityScope: AnimatedVisibilityScope,
    row: RowView,
    details: ItemDetails?,
    reducedMotion: Boolean,
    predictiveBackProgress: Float,
    onCollapse: () -> Unit,
    onPay: () -> Unit,
    onPartialPay: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onChangeDueDate: () -> Unit,
    onUndoPayment: (String) -> Unit,
    onRestore: () -> Unit,
) {
    val palette = LocalDueDashPalette.current
    val density = LocalDensity.current
    val scrollState = rememberScrollState()
    var tab by remember(row.item.id) { mutableIntStateOf(0) }
    var revealed by remember(row.item.id) { mutableStateOf(false) }
    val itemId = row.item.id

    LaunchedEffect(itemId, reducedMotion) {
        if (reducedMotion) {
            revealed = true
        } else {
            delay(40)
            revealed = true
        }
    }

    val nameSharedState = with(sharedScope) { rememberSharedContentState("name-$itemId") }
    val amountSharedState = with(sharedScope) { rememberSharedContentState("amount-$itemId") }
    val boundsTransform = remember(reducedMotion) { expansionBoundsTransform(reducedMotion) }
    val nameSharedModifier = if (reducedMotion) {
        Modifier
    } else {
        with(sharedScope) {
            Modifier.sharedElement(
                sharedContentState = nameSharedState,
                animatedVisibilityScope = visibilityScope,
                boundsTransform = boundsTransform,
            )
        }
    }
    val amountSharedModifier = if (reducedMotion) {
        Modifier
    } else {
        with(sharedScope) {
            Modifier.sharedElement(
                sharedContentState = amountSharedState,
                animatedVisibilityScope = visibilityScope,
                boundsTransform = boundsTransform,
            )
        }
    }
    val collapseThresholdPx = with(density) { 72.dp.toPx() }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("detail-$itemId")
            .graphicsLayer {
                if (!reducedMotion) {
                    translationX = size.width * 0.05f * predictiveBackProgress
                }
            }
            // Passive vertical-drag detector: swipe-down at the top of the panel reverses
            // the expansion without stealing scroll gestures from the content below.
            .pointerInput(itemId, reducedMotion) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var downward = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dy = change.position.y - change.previousPosition.y
                        if (dy > 0f && scrollState.value == 0) {
                            downward += dy
                        } else if (dy < 0f) {
                            downward = (downward + dy).coerceAtLeast(0f)
                        }
                        if (downward >= collapseThresholdPx) {
                            onCollapse()
                            break
                        }
                    }
                }
            },
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("detail-overlay"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(start = 4.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .testTag("detail-back")
                        .semantics { contentDescription = "Back" }
                        .clickable(role = Role.Button, onClick = onCollapse),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "←",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = "Details",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = row.item.name,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .then(nameSharedModifier)
                        .testTag("detail-name-$itemId"),
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = row.amountText,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .then(amountSharedModifier)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Edit amount for ${row.item.name}",
                                onClick = onEdit,
                            )
                            .testTag("detail-amount-$itemId")
                            .padding(end = 8.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    TypeBadge(type = row.item.itemType, label = row.typeLabel)
                }
                Text(
                    text = row.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (row.section == SectionKind.OVERDUE) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp),
            ) {
                StaggeredReveal(
                    index = 5,
                    revealed = revealed,
                    reducedMotion = reducedMotion,
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterPill(
                            label = "Overview",
                            selected = tab == 0,
                            onClick = { tab = 0 },
                            modifier = Modifier.testTag("detail-tab-overview"),
                        )
                        FilterPill(
                            label = "History",
                            selected = tab == 1,
                            onClick = { tab = 1 },
                            modifier = Modifier.testTag("detail-tab-history"),
                        )
                    }
                }
                if (tab == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .testTag("detail-overview"),
                    ) {
                        StaggeredReveal(index = 0, revealed = revealed, reducedMotion = reducedMotion) {
                            DetailField(
                                label = "Due date",
                                value = row.dueText,
                                modifier = Modifier
                                    .testTag("detail-due-$itemId")
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = "Change due date for ${row.item.name}",
                                        onClick = onChangeDueDate,
                                    ),
                            )
                        }
                        StaggeredReveal(index = 1, revealed = revealed, reducedMotion = reducedMotion) {
                            DetailField(
                                label = "Type",
                                value = row.typeLabel,
                                modifier = Modifier.testTag("detail-type"),
                            )
                        }
                        StaggeredReveal(index = 2, revealed = revealed, reducedMotion = reducedMotion) {
                            DetailField(
                                label = "Repeat",
                                value = details?.repeatDetail ?: row.repeatText,
                                modifier = Modifier.testTag("detail-repeat"),
                            )
                        }
                        StaggeredReveal(index = 3, revealed = revealed, reducedMotion = reducedMotion) {
                            DetailField(
                                label = "Amount mode",
                                value = details?.amountModeDetail ?: row.amountModeText,
                                modifier = Modifier.testTag("detail-amount-mode"),
                            )
                        }
                        StaggeredReveal(index = 4, revealed = revealed, reducedMotion = reducedMotion) {
                            DetailField(
                                label = "Installments",
                                value = installmentProgress(row),
                                modifier = Modifier.testTag("detail-installments"),
                            )
                        }
                        if (details != null) {
                            Text(
                                text = "Paid ${details.totalPaidText} · ${details.paymentCount} payment" +
                                    if (details.paymentCount == 1L) "" else "s",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (row.canPay) {
                            TextButton(
                                onClick = onPartialPay,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("partial-pay-$itemId"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text("Partial payment")
                            }
                        }
                        TextButton(
                            onClick = onEdit,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("edit-$itemId"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("Edit")
                        }
                        TextButton(
                            onClick = onDelete,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("delete-$itemId"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("Delete", color = MaterialTheme.colorScheme.error)
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .testTag("detail-history"),
                    ) {
                        Text(
                            text = "Payment history",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        when {
                            details == null -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Loading details…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            details.payments.isEmpty() -> {
                                Text(
                                    text = "No payments yet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            else -> {
                                details.payments.forEach { payment ->
                                    PaymentHistoryRow(
                                        payment = payment,
                                        itemName = row.item.name,
                                        onUndoPayment = onUndoPayment,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
            StaggeredReveal(index = 6, revealed = revealed, reducedMotion = reducedMotion) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, palette.cardBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            row.canPay -> {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Outstanding",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = row.amountText,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Button(
                                    onClick = onPay,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .widthIn(min = 96.dp)
                                        .testTag("detail-pay")
                                        .semantics {
                                            contentDescription = "Mark ${row.item.name} paid"
                                        },
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Pay")
                                }
                            }

                            row.item.archived -> {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Completed",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = row.statusText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                OutlinedButton(
                                    onClick = onRestore,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("detail-restore"),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Restore")
                                }
                            }

                            else -> {
                                Text(
                                    text = "Nothing due",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StaggeredReveal(
    index: Int,
    revealed: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val delay = if (reducedMotion) 0 else index * 45
    AnimatedVisibility(
        visible = revealed,
        modifier = modifier,
        enter = if (reducedMotion) {
            fadeIn(tween(REDUCED_MOTION_MS))
        } else {
            fadeIn(tween(180, delayMillis = delay)) +
                slideInVertically(tween(200, delayMillis = delay)) { height -> height / 8 }
        },
        exit = fadeOut(tween(90)),
    ) {
        content()
    }
}

@Composable
private fun DetailField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(104.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun installmentProgress(row: RowView): String {
    val paid = row.item.installmentsPaid
    val total = row.item.installmentsTotal
    return if (paid != null && total != null) "$paid of $total paid" else "No installments"
}

@Composable
private fun PaymentHistoryRow(
    payment: PaymentView,
    itemName: String,
    onUndoPayment: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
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
            Text(
                text = "Paid ${payment.paidOnText} · due ${payment.settledDueText}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (payment.canUndo) {
            TextButton(
                onClick = { onUndoPayment(payment.id) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("undo-payment-${payment.id}")
                    .semantics {
                        contentDescription = "Undo payment ${payment.amountText} for $itemName"
                    },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            ) {
                Text("Undo")
            }
        }
    }
}


@Composable
private fun FirstRunEmptyState(
    onAddFirst: () -> Unit,
    onImport: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp)
            .testTag("empty-first-run"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "Nothing due yet",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Add your first bill, or bring over your existing sheet. Everything stays on this phone.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onAddFirst,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("add-first-item"),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text("Add first item")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onImport,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("import-from-sheet"),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text("Import from sheet")
        }
    }
}

@Composable
private fun FilterEmptyState(filter: TypeFilter, onShowAll: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp)
            .testTag("empty-filter"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "No ${filter.labelText()} items",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Try another filter or add a new item.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        OutlinedButton(
            onClick = onShowAll,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text("Show all items")
        }
    }
}

fun TypeFilter.labelText(): String = when (this) {
    TypeFilter.ALL -> "All"
    TypeFilter.CREDIT -> "Credit"
    TypeFilter.BILL -> "Bill"
    TypeFilter.LOAN -> "Loan"
}
