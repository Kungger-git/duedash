import SwiftUI
import DueDashCore

private struct DueDateEdit: Identifiable {
    let itemId: String
    let dueDate: CivilDate
    var id: String { itemId }
}

/// Home screen mirroring the Android Material layout and copy: totals that collapse on
/// scroll, sectioned list, swipe actions, custom row menu, detail overlay, sheet overlays
/// and the command palette.
struct HomeScreenView: View {
    @ObservedObject var model: AppModel
    let isDark: Bool
    let logo: AppLogo
    let onToggleTheme: () -> Void
    let onOpenHistory: () -> Void
    let onOpenItemHistory: (String) -> Void
    let onOpenSettings: () -> Void
    let onImportFromSheet: () -> Void
    let onExportCsv: () -> Void

    @Environment(\.dueDashPalette) private var palette
    @State private var totalsCollapsed = false
    @State private var menuRowId: String?
    @State private var dateEdit: DueDateEdit?

    private var expandedRow: RowView? {
        guard let id = model.expandedItemId else { return nil }
        if let row = model.view?.sections.flatMap({ $0.rows }).first(where: { $0.item.id == id }) {
            return row
        }
        if let details = model.details, details.row.item.id == id {
            return details.row
        }
        return nil
    }

    private var menuRow: RowView? {
        guard let id = menuRowId else { return nil }
        return model.view?.sections.flatMap({ $0.rows }).first(where: { $0.item.id == id })
            ?? model.details?.row
    }

    var body: some View {
        ZStack {
            palette.background.ignoresSafeArea()
            VStack(spacing: 0) {
                topBar
                content
                bottomBar
            }

            if let row = expandedRow {
                ItemDetailOverlayView(
                    model: model,
                    row: row,
                    onCollapse: { model.collapseExpanded() },
                    onPay: { model.pay(row.item.id) },
                    onPartialPay: { model.openPartialPay(row.item.id) },
                    onEdit: { model.openEditSheet(row.item.id) },
                    onDelete: { model.delete(row.item.id) },
                    onChangeDueDate: {
                        dateEdit = DueDateEdit(itemId: row.item.id, dueDate: row.item.dueDate)
                    },
                    onUndoPayment: { model.undoPayment($0) },
                    onRestore: { model.restoreCompleted(row.item.id) }
                )
                .transition(.opacity)
                .zIndex(2)
            }

            if let row = menuRow, expandedRow == nil {
                RowActionsOverlay(
                    row: row,
                    onDismiss: { menuRowId = nil },
                    onPayPart: { amount in
                        menuRowId = nil
                        model.payAmount(row.item.id, amount)
                    },
                    onEdit: {
                        menuRowId = nil
                        model.openEditSheet(row.item.id)
                    },
                    onChangeType: { type in
                        menuRowId = nil
                        model.changeType(row.item.id, type)
                    },
                    onHistory: {
                        menuRowId = nil
                        onOpenItemHistory(row.item.id)
                    },
                    onDelete: {
                        menuRowId = nil
                        model.delete(row.item.id)
                    },
                    onRestore: {
                        menuRowId = nil
                        model.restoreCompleted(row.item.id)
                    }
                )
                .zIndex(3)
            }

            sheetLayer
                .zIndex(4)

            if let toast = model.undoToast {
                VStack {
                    Spacer()
                    UndoToastView(toast: toast, onUndo: { model.performUndoFromToast() })
                        .padding(.horizontal, 12)
                        .padding(.bottom, 84)
                }
                .transition(.opacity)
                .zIndex(5)
            }
        }
        .animation(.easeInOut(duration: 0.18), value: model.expandedItemId)
        .animation(.easeInOut(duration: 0.16), value: model.undoToast?.id)
        .sheet(item: $dateEdit) { edit in
            DueDateDialog(initial: edit.dueDate) { date in
                dateEdit = nil
                model.changeDueDate(edit.itemId, date)
            }
        }
    }

    // ---- Top bar -----------------------------------------------------------------------

    private var topBar: some View {
        HStack(spacing: 0) {
            HStack(spacing: 8) {
                logoImage(logo, isDark: isDark)
                    .resizable()
                    .scaledToFit()
                    .frame(width: 32, height: 32)
                    .clipShape(RoundedRectangle(cornerRadius: 9))
                    .accessibilityHidden(true)
                Text("DueDash")
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(palette.onBackground)
                    .lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            topBarButton(isDark ? "Light" : "Dark", accessibility: isDark ? "Switch to light theme" : "Switch to dark theme") {
                onToggleTheme()
            }
            topBarButton("History") { onOpenHistory() }
            topBarButton("Settings") { onOpenSettings() }
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .frame(minHeight: 56)
    }

    private func topBarButton(_ label: String, accessibility: String? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(palette.primary)
                .padding(.horizontal, 8)
                .frame(minHeight: 48)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibility ?? label)
    }

    // ---- Main content ------------------------------------------------------------------

    @ViewBuilder
    private var content: some View {
        if let view = model.view {
            VStack(spacing: 0) {
                TotalsHeaderView(totals: view.totals, collapsed: totalsCollapsed)
                ZStack {
                    if !view.hasAnyItems {
                        FirstRunEmptyStateView(onAddFirst: { model.openAddSheet() }, onImport: onImportFromSheet)
                    } else if view.sections.allSatisfy({ $0.rows.isEmpty }) {
                        FilterEmptyStateView(filter: view.filter) {
                            model.setFilter(.all)
                        }
                    } else {
                        homeList(view)
                    }

                    if model.paletteOpen && model.expandedItemId == nil && model.activeSheet == nil {
                        SearchPaletteOverlay(
                            model: model,
                            onPickResult: { model.pickPaletteHit($0) },
                            onRecentAction: { model.onPaletteQueryChange($0) },
                            onRunBest: {
                                model.runPalette(
                                    onTheme: onToggleTheme,
                                    onImport: onImportFromSheet,
                                    onExport: onExportCsv
                                )
                            }
                        )
                        .transition(.opacity)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        } else if let error = model.startupError {
            VStack(spacing: 8) {
                Text("Couldn't open DueDash")
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(palette.onBackground)
                Text(error)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .multilineTextAlignment(.center)
            }
            .padding(24)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ProgressView()
                .tint(palette.primary)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func homeList(_ view: HomeView) -> some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                GeometryReader { geo in
                    Color.clear.preference(
                        key: HomeScrollOffsetKey.self,
                        value: geo.frame(in: .named("homeList")).minY
                    )
                }
                .frame(height: 0)

                ForEach(view.sections, id: \.section) { section in
                    if !section.rows.isEmpty {
                        SectionHeaderView(
                            section: section,
                            completedExpanded: model.completedExpanded,
                            onToggleCompleted: { model.setCompletedExpanded($0) }
                        )
                        let visibleRows = section.section == .completed && !model.completedExpanded
                            ? []
                            : section.rows
                        ForEach(visibleRows, id: \.item.id) { row in
                            ItemRowView(
                                row: row,
                                expanded: model.expandedItemId == row.item.id,
                                highlighted: model.highlight?.itemId == row.item.id,
                                onToggle: { model.toggleExpanded(row.item.id) },
                                onPay: { model.pay(row.item.id) },
                                onDelete: { model.delete(row.item.id) },
                                onPartialPay: { model.openPartialPay(row.item.id) },
                                onEdit: { model.openEditSheet(row.item.id) },
                                onChangeDueDate: {
                                    dateEdit = DueDateEdit(itemId: row.item.id, dueDate: row.item.dueDate)
                                },
                                onOpenMenu: { menuRowId = row.item.id },
                                onOpenHistory: { onOpenItemHistory(row.item.id) }
                            )
                            .padding(.horizontal, 12)
                            .padding(.vertical, 4)
                        }
                    }
                }
            }
            .padding(.top, 2)
            .padding(.bottom, 16)
        }
        .coordinateSpace(name: "homeList")
        .onPreferenceChange(HomeScrollOffsetKey.self) { offset in
            let collapsed = offset < -28
            if collapsed != totalsCollapsed {
                totalsCollapsed = collapsed
            }
        }
        .onChange(of: model.filter) { _, _ in
            totalsCollapsed = false
        }
    }

    // ---- Bottom bar --------------------------------------------------------------------

    private var bottomBar: some View {
        VStack(spacing: 0) {
            Rectangle()
                .fill(palette.cardBorder)
                .frame(height: 1)
            if model.paletteOpen {
                PaletteSearchBar(
                    model: model,
                    onSubmit: {
                        model.runPalette(
                            onTheme: onToggleTheme,
                            onImport: onImportFromSheet,
                            onExport: onExportCsv
                        )
                    },
                    onClose: { model.closePalette() }
                )
            } else {
                HStack(spacing: 0) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(allTypeFilters, id: \.self) { option in
                                FilterPill(
                                    label: filterDisplayName(option),
                                    selected: model.filter == option
                                ) {
                                    model.setFilter(option)
                                }
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.trailing, 4)

                    Button {
                        model.openPalette()
                    } label: {
                        Text("Search")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(palette.primary)
                            .padding(.horizontal, 10)
                            .frame(minWidth: 64, minHeight: 48)
                    }
                    .buttonStyle(.plain)
                    .padding(.trailing, 4)

                    Button {
                        model.openAddSheet()
                    } label: {
                        Text("+ Add")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(palette.onPrimary)
                            .padding(.horizontal, 16)
                            .frame(minWidth: 72, minHeight: 48)
                            .background(RoundedRectangle(cornerRadius: 12).fill(palette.primary))
                    }
                    .buttonStyle(.plain)
                    .disabled(model.view == nil)
                    .opacity(model.view == nil ? 0.45 : 1)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
            }
        }
        .background(palette.surface)
    }

    // ---- Overlay sheets ----------------------------------------------------------------

    @ViewBuilder
    private var sheetLayer: some View {
        switch model.activeSheet {
        case .add:
            if let form = model.addForm {
                BottomSheetOverlay(onScrimTap: { model.dismissSheet() }) {
                    ItemFormSheet(
                        title: "Add item",
                        draft: form.draft,
                        isEdit: false,
                        onDraftChange: { model.updateAddDraft($0) },
                        onNameChange: { model.onAddNameChanged($0) },
                        onTypeChange: { model.setAddType($0) },
                        onRepeatChange: { model.setAddRepeat($0) },
                        onQuickDate: { model.applyAddQuickDate($0) },
                        onPickDate: { model.setAddDate($0) },
                        onSave: { model.saveAdd() },
                        onCancel: { model.cancelAdd() },
                        onDismissRequest: { model.dismissSheet() },
                        errorText: model.formError
                    )
                }
            }
        case .edit(let itemId):
            if let form = model.editForms[itemId] {
                BottomSheetOverlay(onScrimTap: { model.dismissSheet() }) {
                    ItemFormSheet(
                        title: "Edit item",
                        draft: form.draft,
                        isEdit: true,
                        onDraftChange: { model.updateEditDraft(itemId, $0) },
                        onNameChange: nil,
                        onTypeChange: { model.setEditType(itemId, $0) },
                        onRepeatChange: { model.setEditRepeat(itemId, $0) },
                        onQuickDate: { model.applyEditQuickDate(itemId, $0) },
                        onPickDate: { model.setEditDate(itemId, $0) },
                        onSave: { model.saveEdit(itemId) },
                        onCancel: { model.cancelEdit(itemId) },
                        onDismissRequest: { model.dismissSheet() },
                        errorText: model.formError
                    )
                }
            }
        case .partialPay:
            if let form = model.partialPayForm {
                BottomSheetOverlay(onScrimTap: { model.dismissSheet() }) {
                    PartialPaySheet(
                        form: form,
                        onAmountChange: { model.updatePartialPayAmount($0) },
                        onSave: { model.savePartialPay() },
                        onCancel: { model.cancelPartialPay() },
                        onDismissRequest: { model.dismissSheet() },
                        errorText: model.formError
                    )
                }
            }
        default:
            EmptyView()
        }
    }
}

private struct HomeScrollOffsetKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = nextValue()
    }
}

// ---- Top-level pieces ------------------------------------------------------------------

private struct TotalsHeaderView: View {
    let totals: Totals
    let collapsed: Bool
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Group {
            if collapsed {
                HStack(spacing: 8) {
                    CompactTotalCell(label: "Outstanding", value: totals.outstandingText, color: palette.onSurface)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    CompactTotalCell(
                        label: "Overdue",
                        value: totals.overdueText,
                        color: totals.overdueCents > 0 ? palette.error : palette.onSurface
                    )
                    .frame(maxWidth: .infinity, alignment: .leading)
                    CompactTotalCell(label: "Next 7 days", value: totals.due7Text, color: palette.onSurface)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
            } else {
                VStack(alignment: .leading, spacing: 0) {
                    Text("Outstanding")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(palette.onSurfaceVariant)
                    Text(totals.outstandingText)
                        .font(.system(size: 24, weight: .bold))
                        .foregroundStyle(palette.onSurface)
                        .lineLimit(1)
                        .padding(.top, 2)
                    HStack(spacing: 0) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Overdue")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(palette.onSurfaceVariant)
                            Text(totals.overdueText)
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(totals.overdueCents > 0 ? palette.error : palette.onSurface)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Next 7 days")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(palette.onSurfaceVariant)
                            Text(totals.due7Text)
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(palette.onSurface)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.top, 10)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 16).fill(palette.surface))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(palette.cardBorder, lineWidth: 1))
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .animation(.easeInOut(duration: 0.16), value: collapsed)
    }
}

private struct CompactTotalCell: View {
    let label: String
    let value: String
    let color: Color
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(palette.onSurfaceVariant)
                .lineLimit(1)
            Text(value)
                .font(.system(size: 14, weight: .bold))
                .foregroundStyle(color)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        }
    }
}

private struct SectionHeaderView: View {
    let section: SectionView
    let completedExpanded: Bool
    let onToggleCompleted: (Bool) -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        let isCompleted = section.section == .completed
        let titleColor: Color = section.section == .overdue ? palette.error : palette.onSurfaceVariant
        Group {
            if isCompleted {
                Button {
                    onToggleCompleted(!completedExpanded)
                } label: {
                    headerRow(titleColor: titleColor, isCompleted: true)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(completedExpanded ? "Hide completed items" : "Show completed items")
            } else {
                headerRow(titleColor: titleColor, isCompleted: false)
            }
        }
    }

    private func headerRow(titleColor: Color, isCompleted: Bool) -> some View {
        HStack(spacing: 10) {
            Text(section.title)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(titleColor)
                .lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)
            Text("\(section.rows.count)")
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(palette.onSurfaceVariant)
            if isCompleted {
                Text(completedExpanded ? "Hide" : "Show")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(palette.primary)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .frame(minHeight: 48)
        .contentShape(Rectangle())
    }
}

private struct FirstRunEmptyStateView: View {
    let onAddFirst: () -> Void
    let onImport: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        VStack(spacing: 0) {
            Text("Nothing due yet")
                .font(.system(size: 24, weight: .semibold))
                .foregroundStyle(palette.onBackground)
                .multilineTextAlignment(.center)
            Text("Add your first bill, or bring over your existing sheet. Everything stays on this phone.")
                .font(.system(size: 15))
                .foregroundStyle(palette.onSurfaceVariant)
                .multilineTextAlignment(.center)
                .padding(.top, 8)
            Button {
                onAddFirst()
            } label: {
                Text("Add first item")
            }
            .buttonStyle(PrimaryButtonStyle())
            .padding(.top, 20)
            Button {
                onImport()
            } label: {
                Text("Import from sheet")
            }
            .buttonStyle(SecondaryButtonStyle())
            .padding(.top, 10)
        }
        .padding(.horizontal, 28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct FilterEmptyStateView: View {
    let filter: TypeFilter
    let onShowAll: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        VStack(spacing: 0) {
            Text("No \(filterDisplayName(filter)) items")
                .font(.system(size: 22, weight: .semibold))
                .foregroundStyle(palette.onBackground)
                .multilineTextAlignment(.center)
            Text("Try another filter or add a new item.")
                .font(.system(size: 15))
                .foregroundStyle(palette.onSurfaceVariant)
                .multilineTextAlignment(.center)
                .padding(.top, 6)
            Button {
                onShowAll()
            } label: {
                Text("Show all items")
                    .padding(.horizontal, 16)
                    .frame(minHeight: 48)
            }
            .buttonStyle(SecondaryButtonStyle())
            .padding(.top, 14)
        }
        .padding(.horizontal, 28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

// ---- Rows ------------------------------------------------------------------------------

private struct ItemRowView: View {
    let row: RowView
    let expanded: Bool
    let highlighted: Bool
    let onToggle: () -> Void
    let onPay: () -> Void
    let onDelete: () -> Void
    let onPartialPay: () -> Void
    let onEdit: () -> Void
    let onChangeDueDate: () -> Void
    let onOpenMenu: () -> Void
    let onOpenHistory: () -> Void

    @Environment(\.dueDashPalette) private var palette
    @GestureState private var drag: CGSize = .zero
    @State private var dragOffset: CGFloat = 0

    private var rowMetaRest: String {
        var parts: [String] = []
        if let installments = row.installmentText {
            parts.append("Installments \(installments)")
        }
        parts.append(row.repeatText)
        return " · " + parts.joined(separator: " · ")
    }

    private var revealOffset: CGFloat {
        dragOffset + drag.width
    }

    var body: some View {
        ZStack {
            // Swipe action background.
            HStack {
                if revealOffset > 0 {
                    Text("Pay")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(palette.successContent)
                        .padding(.leading, 22)
                    Spacer(minLength: 0)
                } else if revealOffset < 0 {
                    Spacer(minLength: 0)
                    Text("Delete")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(palette.onError)
                        .padding(.trailing, 22)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(
                RoundedRectangle(cornerRadius: 16)
                    .fill(revealOffset > 0 ? palette.success : (revealOffset < 0 ? palette.error : Color.clear))
            )

            rowCard
                .offset(x: revealOffset)
        }
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .contentShape(Rectangle())
        .gesture(
            DragGesture(minimumDistance: 24)
                .updating($drag) { value, state, _ in
                    if abs(value.translation.width) > abs(value.translation.height) {
                        state = CGSize(width: value.translation.width, height: 0)
                    }
                }
                .onEnded { value in
                    guard abs(value.translation.width) > abs(value.translation.height) else {
                        dragOffset = 0
                        return
                    }
                    let threshold: CGFloat = 90
                    if value.translation.width > threshold && row.canPay {
                        dragOffset = 0
                        onPay()
                    } else if value.translation.width < -threshold {
                        dragOffset = 0
                        onDelete()
                    } else {
                        withAnimation(.easeOut(duration: 0.15)) {
                            dragOffset = 0
                        }
                    }
                }
        )
    }

    private var rowCard: some View {
        HStack(alignment: .center, spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .top, spacing: 10) {
                    Text(row.item.name)
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(palette.onSurface)
                        .lineLimit(2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .contentShape(Rectangle())
                        .onTapGesture { onToggle() }
                        .onLongPressGesture(minimumDuration: 0.45) { onOpenMenu() }
                    Button(action: onEdit) {
                        Text(row.amountText)
                            .font(.system(size: 17, weight: .bold))
                            .foregroundStyle(palette.onSurface)
                            .lineLimit(1)
                            .frame(minHeight: 48, alignment: .trailing)
                            .padding(.horizontal, 4)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Edit amount for \(row.item.name)")
                }
                .padding(.top, 2)

                HStack(spacing: 8) {
                    TypeBadge(type: row.item.itemType, label: row.typeLabel)
                    Text(row.statusText)
                        .font(.system(size: 12))
                        .foregroundStyle(row.section == .overdue ? palette.error : palette.onSurfaceVariant)
                        .lineLimit(1)
                }
                .padding(.top, 6)

                HStack(spacing: 0) {
                    Button(action: onChangeDueDate) {
                        Text(row.dueText)
                            .font(.system(size: 12))
                            .foregroundStyle(palette.onSurfaceVariant)
                            .lineLimit(1)
                            .frame(minHeight: 48, alignment: .leading)
                            .padding(.horizontal, 2)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Change due date for \(row.item.name)")

                    Text(rowMetaRest)
                        .font(.system(size: 12))
                        .foregroundStyle(palette.onSurfaceVariant)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.top, 2)
            }
            .padding(.leading, 14)
            .padding(.trailing, 8)
            .padding(.vertical, 10)
            .contentShape(Rectangle())
            .onTapGesture { onToggle() }
            .onLongPressGesture(minimumDuration: 0.45) { onOpenMenu() }

            if row.canPay {
                PayButton(label: "Pay", accessibility: "Mark \(row.item.name) paid", onTap: onPay, onLongPress: onPartialPay)
                    .padding(.trailing, 2)
            } else if row.item.archived {
                Text("Paid")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .padding(.trailing, 4)
            } else {
                Color.clear.frame(width: 4)
            }

            Button(action: onOpenMenu) {
                Text("⋯")
                    .font(.system(size: 22, weight: .medium))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .frame(width: 48, height: 48)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("More actions for \(row.item.name)")
        }
        .background(
            RoundedRectangle(cornerRadius: 16)
                .fill(highlighted ? palette.primaryContainer.opacity(0.45) : palette.surface)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 16)
                .stroke(
                    highlighted || expanded
                        ? palette.primary
                        : palette.cardBorder,
                    lineWidth: highlighted ? 2 : 1
                )
        )
        .animation(.easeInOut(duration: 0.18), value: highlighted)
    }
}

private struct PayButton: View {
    let label: String
    let accessibility: String
    let onTap: () -> Void
    let onLongPress: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Text(label)
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(palette.onPrimary)
            .padding(.horizontal, 14)
            .frame(minWidth: 64, minHeight: 48)
            .background(RoundedRectangle(cornerRadius: 12).fill(palette.primary))
            .contentShape(RoundedRectangle(cornerRadius: 12))
            .onTapGesture { onTap() }
            .onLongPressGesture(minimumDuration: 0.45) { onLongPress() }
            .accessibilityLabel(accessibility)
            .accessibilityAddTraits(.isButton)
            .accessibilityAction(named: "Partial payment") { onLongPress() }
    }
}

// ---- Row menu --------------------------------------------------------------------------

private enum RowMenuPage {
    case main
    case payPart
    case changeType
}

private struct RowActionsOverlay: View {
    let row: RowView
    let onDismiss: () -> Void
    let onPayPart: (String) -> Void
    let onEdit: () -> Void
    let onChangeType: (ItemType) -> Void
    let onHistory: () -> Void
    let onDelete: () -> Void
    let onRestore: () -> Void

    @Environment(\.dueDashPalette) private var palette
    @State private var page: RowMenuPage = .main
    @State private var amount: String = ""

    var body: some View {
        ZStack {
            Color.black.opacity(0.45)
                .ignoresSafeArea()
                .onTapGesture { onDismiss() }
            VStack(alignment: .leading, spacing: 0) {
                switch page {
                case .main:
                    mainPage
                case .payPart:
                    payPartPage
                case .changeType:
                    changeTypePage
                }
            }
            .frame(width: 272)
            .background(RoundedRectangle(cornerRadius: 16).fill(palette.surfaceVariant))
            .overlay(
                RoundedRectangle(cornerRadius: 16).stroke(palette.outlineVariant, lineWidth: 1)
            )
            .shadow(color: .black.opacity(0.3), radius: 18, y: 8)
        }
        .onAppear {
            amount = row.amountInput
        }
    }

    private var mainPage: some View {
        VStack(alignment: .leading, spacing: 0) {
            if row.item.archived {
                menuButton("Restore", action: onRestore)
            } else if row.canPay {
                menuButton("Pay part") { page = .payPart }
            }
            menuButton("Edit", action: onEdit)
            menuButton("Change type") { page = .changeType }
            menuButton("History", action: onHistory)
            Rectangle()
                .fill(palette.outlineVariant)
                .frame(height: 1)
            menuButton("Delete", color: palette.error, action: onDelete)
        }
    }

    private var payPartPage: some View {
        VStack(alignment: .leading, spacing: 0) {
            menuHeader("Pay part")
            Text("Outstanding \(row.amountText)")
                .font(.system(size: 12))
                .foregroundStyle(palette.onSurfaceVariant)
                .padding(.horizontal, 16)
            ThemedTextField(
                label: "Amount",
                text: $amount,
                prefix: "₱",
                keyboard: .decimalPad
            )
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            Button {
                onPayPart(amount)
            } label: {
                Text("Record payment")
            }
            .buttonStyle(PrimaryButtonStyle())
            .disabled(amount.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            .opacity(amount.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.45 : 1)
            .padding(.horizontal, 12)
            .padding(.vertical, 4)
            Color.clear.frame(height: 6)
        }
    }

    private var changeTypePage: some View {
        VStack(alignment: .leading, spacing: 0) {
            menuHeader("Change type")
            ForEach(allItemTypes, id: \.self) { type in
                Button {
                    onChangeType(type)
                } label: {
                    HStack {
                        Text(typeDisplayName(type))
                            .font(.system(size: 17))
                            .foregroundStyle(palette.onSurface)
                        Spacer(minLength: 0)
                        if type == row.item.itemType {
                            Text("✓")
                                .foregroundStyle(palette.primary)
                        }
                    }
                    .padding(.horizontal, 16)
                    .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            Color.clear.frame(height: 4)
        }
    }

    private func menuHeader(_ title: String) -> some View {
        HStack(spacing: 4) {
            Button {
                page = .main
            } label: {
                Text("←")
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(palette.onSurface)
                    .frame(width: 48, height: 48)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Back")
            Text(title)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(palette.onSurface)
            Spacer(minLength: 0)
        }
        .padding(.leading, 4)
        .padding(.trailing, 12)
        .frame(minHeight: 48)
    }

    private func menuButton(_ title: String, color: Color? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 17))
                .foregroundStyle(color ?? palette.onSurface)
                .padding(.horizontal, 16)
                .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

// ---- Detail overlay --------------------------------------------------------------------

private struct ItemDetailOverlayView: View {
    @ObservedObject var model: AppModel
    let row: RowView
    let onCollapse: () -> Void
    let onPay: () -> Void
    let onPartialPay: () -> Void
    let onEdit: () -> Void
    let onDelete: () -> Void
    let onChangeDueDate: () -> Void
    let onUndoPayment: (String) -> Void
    let onRestore: () -> Void

    @Environment(\.dueDashPalette) private var palette
    @State private var tab = 0

    private var details: ItemDetails? {
        guard let loaded = model.details, loaded.row.item.id == row.item.id else { return nil }
        return loaded
    }

    private var installmentProgress: String {
        if let paid = row.item.installmentsPaid, let total = row.item.installmentsTotal {
            return "\(paid) of \(total) paid"
        }
        return "No installments"
    }

    var body: some View {
        ZStack {
            palette.background.ignoresSafeArea()
            VStack(spacing: 0) {
                HStack(spacing: 0) {
                    Button(action: onCollapse) {
                        Text("←")
                            .font(.system(size: 22, weight: .semibold))
                            .foregroundStyle(palette.onSurface)
                            .frame(width: 48, height: 48)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Back")
                    Text("Details")
                        .font(.system(size: 17, weight: .medium))
                        .foregroundStyle(palette.onSurface)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.leading, 4)
                .padding(.trailing, 12)
                .frame(minHeight: 56)

                VStack(alignment: .leading, spacing: 0) {
                    Capsule()
                        .fill(palette.outlineVariant)
                        .frame(width: 36, height: 4)
                        .frame(maxWidth: .infinity)
                        .padding(.bottom, 8)
                    Text(row.item.name)
                        .font(.system(size: 24, weight: .semibold))
                        .foregroundStyle(palette.onSurface)
                    HStack(spacing: 8) {
                        Button(action: onEdit) {
                            Text(row.amountText)
                                .font(.system(size: 22, weight: .bold))
                                .foregroundStyle(palette.onSurface)
                                .frame(minHeight: 48)
                                .padding(.trailing, 8)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Edit amount for \(row.item.name)")
                        Spacer(minLength: 0)
                        TypeBadge(type: row.item.itemType, label: row.typeLabel)
                    }
                    Text(row.statusText)
                        .font(.system(size: 12))
                        .foregroundStyle(row.section == .overdue ? palette.error : palette.onSurfaceVariant)
                }
                .padding(.horizontal, 16)

                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        HStack(spacing: 8) {
                            FilterPill(label: "Overview", selected: tab == 0) { tab = 0 }
                            FilterPill(label: "History", selected: tab == 1) { tab = 1 }
                        }
                        .padding(.top, 12)

                        if tab == 0 {
                            overview
                        } else {
                            historyTab
                        }
                        Color.clear.frame(height: 20)
                    }
                    .padding(.horizontal, 16)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                bottomBar
            }
        }
    }

    private var overview: some View {
        VStack(alignment: .leading, spacing: 0) {
            detailField("Due date", value: row.dueText, action: onChangeDueDate)
            detailField("Type", value: row.typeLabel)
            detailField("Repeat", value: details?.repeatDetail ?? row.repeatText)
            detailField("Amount mode", value: details?.amountModeDetail ?? row.amountModeText)
            detailField("Installments", value: installmentProgress)
            if let details {
                Text("Paid \(details.totalPaidText) · \(details.paymentCount) payment" + (details.paymentCount == 1 ? "" : "s"))
                    .font(.system(size: 12))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .padding(.top, 4)
            }
            HStack(spacing: 4) {
                if row.canPay {
                    Button("Partial payment", action: onPartialPay)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 8)
                        .frame(minHeight: 48)
                        .buttonStyle(.plain)
                }
                Button("Edit", action: onEdit)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.primary)
                    .padding(.horizontal, 8)
                    .frame(minHeight: 48)
                    .buttonStyle(.plain)
                Button("Delete", action: onDelete)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.error)
                    .padding(.horizontal, 8)
                    .frame(minHeight: 48)
                    .buttonStyle(.plain)
            }
            .padding(.top, 8)
        }
        .padding(.top, 10)
    }

    private func detailField(_ label: String, value: String, action: (() -> Void)? = nil) -> some View {
        Button {
            action?()
        } label: {
            HStack(alignment: .center, spacing: 0) {
                Text(label)
                    .font(.system(size: 13))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .frame(width: 104, alignment: .leading)
                Text(value)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.vertical, 4)
            .frame(minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(action == nil)
    }

    private var historyTab: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Payment history")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(palette.onSurface)
            Color.clear.frame(height: 4)
            if details == nil {
                HStack(spacing: 8) {
                    ProgressView()
                        .tint(palette.primary)
                        .scaleEffect(0.8)
                    Text("Loading details…")
                        .font(.system(size: 12))
                        .foregroundStyle(palette.onSurfaceVariant)
                }
            } else if details?.payments.isEmpty == true {
                Text("No payments yet.")
                    .font(.system(size: 12))
                    .foregroundStyle(palette.onSurfaceVariant)
            } else if let details {
                ForEach(details.payments, id: \.id) { payment in
                    HStack(alignment: .center, spacing: 8) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(
                                "\(payment.amountText) · \(payment.kindLabel)"
                                    + (payment.undone ? " · Undone" : "")
                            )
                            .font(.system(size: 15))
                            .foregroundStyle(payment.undone ? palette.onSurfaceVariant : palette.onSurface)
                            .strikethrough(payment.undone)
                            Text("Paid \(payment.paidOnText) · due \(payment.settledDueText)")
                                .font(.system(size: 12))
                                .foregroundStyle(palette.onSurfaceVariant)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        if payment.canUndo {
                            Button("Undo") {
                                onUndoPayment(payment.id)
                            }
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(palette.primary)
                            .padding(.horizontal, 10)
                            .frame(minHeight: 48)
                            .buttonStyle(.plain)
                            .accessibilityLabel("Undo payment \(payment.amountText) for \(row.item.name)")
                        }
                    }
                    .padding(.vertical, 4)
                }
            }
        }
        .padding(.top, 10)
    }

    private var bottomBar: some View {
        HStack(spacing: 12) {
            if row.canPay {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Outstanding")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(palette.onSurfaceVariant)
                    Text(row.amountText)
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(palette.onSurface)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button(action: onPay) {
                    Text("Pay")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.onPrimary)
                        .padding(.horizontal, 24)
                        .frame(minWidth: 96, minHeight: 48)
                        .background(RoundedRectangle(cornerRadius: 12).fill(palette.primary))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Mark \(row.item.name) paid")
            } else if row.item.archived {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Completed")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(palette.onSurfaceVariant)
                    Text(row.statusText)
                        .font(.system(size: 15))
                        .foregroundStyle(palette.onSurface)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button(action: onRestore) {
                    Text("Restore")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 16)
                        .frame(minHeight: 48)
                        .overlay(
                            RoundedRectangle(cornerRadius: 12).stroke(palette.outlineVariant, lineWidth: 1)
                        )
                }
                .buttonStyle(.plain)
            } else {
                Text("Nothing due")
                    .font(.system(size: 15))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .padding(.vertical, 12)
                Spacer(minLength: 0)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(palette.surface)
        .overlay(alignment: .top) {
            Rectangle().fill(palette.cardBorder).frame(height: 1)
        }
    }
}

// ---- Custom bottom sheet ---------------------------------------------------------------

struct BottomSheetOverlay<Content: View>: View {
    let onScrimTap: () -> Void
    @ViewBuilder let content: () -> Content
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .bottom) {
                Color.black.opacity(0.55)
                    .ignoresSafeArea()
                    .onTapGesture { onScrimTap() }
                content()
                    .frame(maxWidth: 560)
                    .frame(maxHeight: geo.size.height * 0.9)
                    .background(palette.surface)
                    .clipShape(RoundedRectangle(cornerRadius: 24))
                    .overlay(
                        RoundedRectangle(cornerRadius: 24)
                            .stroke(palette.cardBorder, lineWidth: 1)
                    )
                    .padding(.horizontal, 8)
                    .padding(.bottom, 8)
                    .transition(.move(edge: .bottom))
            }
        }
    }
}
