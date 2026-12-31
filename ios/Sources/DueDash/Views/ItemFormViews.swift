import SwiftUI
import UIKit
import DueDashCore

struct ItemFormSheet: View {
    let title: String
    let draft: ItemFormDraft
    let isEdit: Bool
    let onDraftChange: (ItemFormDraft) -> Void
    let onNameChange: ((String) -> Void)?
    let onTypeChange: (ItemType) -> Void
    let onRepeatChange: (RepeatRule) -> Void
    let onQuickDate: (QuickDateAction) -> Void
    let onPickDate: (CivilDate) -> Void
    let onSave: () -> Void
    let onCancel: () -> Void
    let onDismissRequest: () -> Void
    let errorText: String?

    @Environment(\.dueDashPalette) private var palette
    @State private var showDatePicker = false

    var body: some View {
        VStack(spacing: 0) {
            Capsule()
                .fill(palette.outline)
                .frame(width: 36, height: 4)
                .padding(.top, 10)
                .padding(.bottom, 6)
            HStack(spacing: 8) {
                Text(title)
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(palette.onSurface)
                Spacer(minLength: 0)
                Button(action: onCancel) {
                    Text("Cancel")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 12)
                        .frame(minHeight: 48)
                }
                .buttonStyle(.plain)
            }
            .padding(.leading, 20)
            .padding(.trailing, 8)

            ViewThatFits(in: .vertical) {
                formFields
                ScrollView {
                    formFields
                }
            }

            if let errorText {
                Text(errorText)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.error)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 4)
            }
            Button(action: onSave) {
                Text("Save")
            }
            .buttonStyle(PrimaryButtonStyle())
            .padding(.horizontal, 18)
            .padding(.vertical, 10)
        }
        .sheet(isPresented: $showDatePicker) {
            DueDateDialog(initial: draft.dueDate) { picked in
                showDatePicker = false
                onPickDate(picked)
            }
        }
    }

    private var formFields: some View {
        VStack(alignment: .leading, spacing: 0) {
            ThemedTextField(
                label: "Name",
                text: nameBinding,
                placeholder: "e.g. Rent, Meralco, Card",
                submitLabel: .next,
                capitalization: .words
            )
            spacer(10)
            ThemedTextField(
                label: "Amount",
                text: amountBinding,
                prefix: "₱",
                keyboard: .decimalPad
            )
            spacer(14)

            FormLabel("Type")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(allItemTypes, id: \.self) { type in
                        FilterPill(
                            label: typeDisplayName(type),
                            selected: draft.itemType == type
                        ) {
                            onTypeChange(type)
                        }
                    }
                }
            }
            spacer(12)

            FormLabel("Repeat")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(allRepeatRules, id: \.self) { rule in
                        FilterPill(
                            label: repeatDisplayName(rule),
                            selected: draft.repeatRule == rule
                        ) {
                            onRepeatChange(rule)
                        }
                    }
                }
            }
            spacer(12)

            FormLabel("Amount mode")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(allAmountModes, id: \.self) { mode in
                        FilterPill(
                            label: amountModeDisplayName(mode),
                            selected: effectiveAmountMode(draft) == mode
                        ) {
                            var next = draft
                            next.amountModeOverride = mode
                            onDraftChange(next)
                        }
                    }
                }
            }
            Text(amountModeHint(mode: effectiveAmountMode(draft)))
                .font(.system(size: 13))
                .foregroundStyle(palette.onSurfaceVariant)
                .padding(.top, 4)
            spacer(14)

            FormLabel("Due date")
            Button {
                showDatePicker = true
            } label: {
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(formatDateLong(date: draft.dueDate))
                            .font(.system(size: 17, weight: .semibold))
                            .foregroundStyle(palette.onSurface)
                        Text("Tap to pick a day")
                            .font(.system(size: 13))
                            .foregroundStyle(palette.onSurfaceVariant)
                    }
                    Spacer(minLength: 0)
                    Text("Change")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .frame(maxWidth: .infinity, minHeight: 52)
                .background(RoundedRectangle(cornerRadius: 12).fill(palette.field))
                .overlay(
                    RoundedRectangle(cornerRadius: 12).stroke(palette.cardBorder, lineWidth: 1)
                )
            }
            .buttonStyle(.plain)
            spacer(8)

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    FilterPill(label: "+1 month", selected: false) {
                        onQuickDate(.plusMonth)
                    }
                    FilterPill(label: "+1 week", selected: false) {
                        onQuickDate(.plusWeek)
                    }
                    FilterPill(
                        label: anchorChipLabel(draft.repeatRule, draft.anchorDay),
                        selected: false
                    ) {
                        onQuickDate(.anchorDay)
                    }
                }
            }
            spacer(14)

            if !draft.installmentsEnabled {
                Button {
                    var next = draft
                    next.installmentsEnabled = true
                    onDraftChange(next)
                } label: {
                    Text("Add installments (optional)")
                }
                .buttonStyle(SecondaryButtonStyle())
            } else {
                FormLabel("Installments")
                HStack(spacing: 8) {
                    ThemedTextField(
                        label: "Paid",
                        text: installmentsPaidBinding,
                        keyboard: .numberPad
                    )
                    ThemedTextField(
                        label: "Total",
                        text: installmentsTotalBinding,
                        keyboard: .numberPad
                    )
                }
                HStack(alignment: .center, spacing: 8) {
                    Text("Paying advances the count; the last payment completes it.")
                        .font(.system(size: 13))
                        .foregroundStyle(palette.onSurfaceVariant)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Button {
                        var next = draft
                        next.installmentsEnabled = false
                        onDraftChange(next)
                    } label: {
                        Text("Remove")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(palette.primary)
                            .padding(.horizontal, 8)
                            .frame(minHeight: 48)
                    }
                    .buttonStyle(.plain)
                }
            }
            spacer(6)
        }
        .padding(.horizontal, 18)
    }

    private var nameBinding: Binding<String> {
        Binding(
            get: { draft.name },
            set: { value in
                if let onNameChange {
                    onNameChange(value)
                } else {
                    var next = draft
                    next.name = value
                    onDraftChange(next)
                }
            }
        )
    }

    private var amountBinding: Binding<String> {
        Binding(
            get: { draft.amountText },
            set: { value in
                var next = draft
                next.amountText = value
                onDraftChange(next)
            }
        )
    }

    private var installmentsPaidBinding: Binding<String> {
        Binding(
            get: { draft.installmentsPaid },
            set: { value in
                var next = draft
                next.installmentsPaid = String(value.filter(\.isNumber).prefix(4))
                onDraftChange(next)
            }
        )
    }

    private var installmentsTotalBinding: Binding<String> {
        Binding(
            get: { draft.installmentsTotal },
            set: { value in
                var next = draft
                next.installmentsTotal = String(value.filter(\.isNumber).prefix(4))
                onDraftChange(next)
            }
        )
    }

    private func spacer(_ height: CGFloat) -> some View {
        Color.clear.frame(height: height)
    }
}

struct PartialPaySheet: View {
    let form: PartialPayForm
    let onAmountChange: (String) -> Void
    let onSave: () -> Void
    let onCancel: () -> Void
    let onDismissRequest: () -> Void
    let errorText: String?
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        VStack(spacing: 0) {
            Capsule()
                .fill(palette.outline)
                .frame(width: 36, height: 4)
                .padding(.top, 10)
                .padding(.bottom, 6)
            HStack(alignment: .center, spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Partial payment")
                        .font(.system(size: 22, weight: .semibold))
                        .foregroundStyle(palette.onSurface)
                    Text("\(form.itemName) · \(form.outstandingText) outstanding")
                        .font(.system(size: 15))
                        .foregroundStyle(palette.onSurfaceVariant)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button(action: onCancel) {
                    Text("Cancel")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 8)
                        .frame(minHeight: 48)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 18)
            .padding(.bottom, 12)

            VStack(alignment: .leading, spacing: 0) {
                ThemedTextField(
                    label: "Amount",
                    text: Binding(
                        get: { form.amountInput },
                        set: { onAmountChange($0) }
                    ),
                    prefix: "₱",
                    keyboard: .decimalPad
                )
                Text("Paying less keeps the same due date and reduces this balance. Paying the full amount settles the cycle.")
                    .font(.system(size: 13))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 6)
                if let errorText {
                    Text(errorText)
                        .font(.system(size: 15))
                        .foregroundStyle(palette.error)
                        .padding(.top, 10)
                }
                Button(action: onSave) {
                    Text("Record payment")
                }
                .buttonStyle(PrimaryButtonStyle())
                .padding(.top, 14)
                Color.clear.frame(height: 10)
            }
            .padding(.horizontal, 18)
        }
    }
}

struct DueDateDialog: View {
    let initial: CivilDate
    let onPicked: (CivilDate) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dueDashPalette) private var palette
    @State private var selection: Date

    init(initial: CivilDate, onPicked: @escaping (CivilDate) -> Void) {
        self.initial = initial
        self.onPicked = onPicked
        _selection = State(initialValue: initial.date())
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Pick a due date")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(palette.onSurfaceVariant)
                .padding(.horizontal, 20)
                .padding(.top, 18)
            DatePicker(
                "Pick a due date",
                selection: $selection,
                displayedComponents: [.date]
            )
            .labelsHidden()
            .datePickerStyle(.graphical)
            .tint(palette.primary)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 8)
            Spacer(minLength: 0)
            HStack {
                Spacer(minLength: 0)
                Button("Cancel") { dismiss() }
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.primary)
                    .padding(.horizontal, 16)
                    .frame(minHeight: 48)
                    .buttonStyle(.plain)
            }
            .padding(.horizontal, 8)
            .padding(.bottom, 6)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(palette.background.ignoresSafeArea())
        .presentationDetents([.height(520)])
        .presentationDragIndicator(.visible)
        .onChange(of: selection) { _, value in
            let picked = CivilDate(date: value)
            if picked != initial {
                onPicked(picked)
                dismiss()
            }
        }
    }
}

// ---- Import preview and restore confirmation ----------------------------------------

struct ImportPreviewSheet: View {
    @ObservedObject var model: AppModel
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        VStack(spacing: 0) {
            Capsule()
                .fill(palette.outline)
                .frame(width: 36, height: 4)
                .padding(.top, 10)
                .padding(.bottom, 6)
            HStack(spacing: 8) {
                Text("Import from sheet")
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(palette.onSurface)
                Spacer(minLength: 0)
                Button(action: { model.cancelImport() }) {
                    Text("Close")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 12)
                        .frame(minHeight: 48)
                }
                .buttonStyle(.plain)
            }
            .padding(.leading, 18)
            .padding(.trailing, 8)

            if model.importLoading && model.importPreview == nil && model.importError == nil {
                HStack(spacing: 12) {
                    ProgressView()
                        .tint(palette.primary)
                    Text("Reading rows…")
                        .font(.system(size: 16))
                        .foregroundStyle(palette.onSurfaceVariant)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 22)
            } else if let error = model.importError, model.importPreview == nil {
                VStack(alignment: .leading, spacing: 12) {
                    Text(error)
                        .font(.system(size: 15))
                        .foregroundStyle(palette.error)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Button("Close") { model.cancelImport() }
                        .buttonStyle(SecondaryButtonStyle())
                    Color.clear.frame(height: 12)
                }
                .padding(.horizontal, 18)
            } else if let preview = model.importPreview {
                previewContent(preview)
            }
        }
    }

    private func previewContent(_ preview: ImportPreview) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(previewSummary(preview))
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(palette.onSurface)
            Text("Valid rows are added to your list in file order. Rows already on your list are added again, not merged.")
                .font(.system(size: 13))
                .foregroundStyle(palette.onSurfaceVariant)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 4)
            spacer(10)

            if preview.rows.isEmpty {
                Text("No rows found in that file.")
                    .font(.system(size: 15))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 12)
            } else {
                ScrollView {
                    LazyVStack(spacing: 0) {
                        ForEach(preview.rows, id: \.rowNumber) { row in
                            ImportRowItem(row: row)
                            if row.rowNumber != preview.rows.last?.rowNumber {
                                Rectangle()
                                    .fill(palette.cardBorder)
                                    .frame(height: 1)
                            }
                        }
                    }
                }
                .frame(maxHeight: 360)
                .background(RoundedRectangle(cornerRadius: 14).fill(palette.field))
                .overlay(
                    RoundedRectangle(cornerRadius: 14).stroke(palette.cardBorder, lineWidth: 1)
                )
            }
            spacer(10)

            if let error = model.importError {
                Text(error)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.error)
                    .padding(.bottom, 6)
            }
            let canCommit = preview.validCount > 0 && !model.importLoading
            Button {
                model.commitImport()
            } label: {
                Text(commitLabel(preview))
            }
            .buttonStyle(PrimaryButtonStyle())
            .disabled(!canCommit)
            .opacity(canCommit ? 1 : 0.45)

            if preview.invalidCount > 0 {
                Text("Rows marked “Skipped” are not imported. Fix them in the sheet and import the file again.")
                    .font(.system(size: 13))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 6)
            }
            spacer(14)
        }
        .padding(.horizontal, 18)
    }

    private func previewSummary(_ preview: ImportPreview) -> String {
        let valid = preview.validCount
        let invalid = preview.invalidCount
        let validText = valid == 1 ? "1 row ready to import" : "\(valid) rows ready to import"
        if invalid == 0 {
            return validText
        } else if invalid == 1 {
            return "\(validText) · 1 row needs fixing"
        } else {
            return "\(validText) · \(invalid) rows need fixing"
        }
    }

    private func commitLabel(_ preview: ImportPreview) -> String {
        if model.importLoading { return "Importing…" }
        if preview.validCount == 0 { return "Nothing to import" }
        if preview.validCount == 1 { return "Import 1 item" }
        return "Import \(preview.validCount) items"
    }

    private func spacer(_ height: CGFloat) -> some View {
        Color.clear.frame(height: height)
    }
}

private struct ImportRowItem: View {
    let row: ImportRow
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("Row \(row.rowNumber)")
                    .font(.system(size: 12))
                    .foregroundStyle(palette.onSurfaceVariant)
                Text(row.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "(no name)" : row.name)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.onSurface)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Text(row.valid ? "Ready" : "Skipped")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(row.valid ? palette.success : palette.error)
            }
            if row.valid {
                Text(rowDetail(row))
                    .font(.system(size: 13))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .lineLimit(2)
            } else {
                let raw = [row.amountText, row.dueDateText]
                    .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
                    .joined(separator: " · ")
                if !raw.isEmpty {
                    Text(raw)
                        .font(.system(size: 13))
                        .foregroundStyle(palette.onSurfaceVariant)
                        .lineLimit(1)
                }
                Text(row.error ?? "This row could not be read.")
                    .font(.system(size: 13))
                    .foregroundStyle(palette.error)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func rowDetail(_ row: ImportRow) -> String {
        var parts: [String] = [row.amountText]
        if !row.dueDateText.trimmingCharacters(in: .whitespaces).isEmpty {
            parts.append(row.dueDateText)
        }
        parts.append(typeDisplayName(row.itemType))
        if let installments = row.installments {
            parts.append("\(installments.paid)/\(installments.total) paid")
        }
        return parts.joined(separator: " · ")
    }
}

struct RestoreConfirmSheet: View {
    @ObservedObject var model: AppModel
    let summary: BackupSummary
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Capsule()
                .fill(palette.outline)
                .frame(width: 36, height: 4)
                .padding(.top, 10)
                .padding(.bottom, 6)
                .frame(maxWidth: .infinity)
            Text("Restore this backup?")
                .font(.system(size: 22, weight: .semibold))
                .foregroundStyle(palette.onSurface)
            spacer(10)
            VStack(alignment: .leading, spacing: 6) {
                Text(backupSummaryText(summary))
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(palette.onSurface)
                Text("This replaces all items and payment history on this phone with the backup. Your theme and other device settings stay as they are.")
                    .font(.system(size: 15))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 14).fill(palette.field))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(palette.cardBorder, lineWidth: 1))
            spacer(12)
            if let error = model.restoreError {
                Text(error)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.error)
                    .padding(.bottom, 8)
            }
            HStack(spacing: 10) {
                Button {
                    model.cancelRestore()
                } label: {
                    Text("Cancel")
                }
                .buttonStyle(SecondaryButtonStyle())
                Button {
                    model.confirmRestore()
                } label: {
                    Text("Restore")
                }
                .buttonStyle(PrimaryButtonStyle())
            }
            spacer(16)
        }
        .padding(.horizontal, 18)
    }

    private func backupSummaryText(_ summary: BackupSummary) -> String {
        func count(_ value: Int64, _ singular: String) -> String {
            value == 1 ? "1 \(singular)" : "\(value) \(singular)s"
        }
        return [
            count(summary.itemsCount, "item"),
            count(summary.paymentsCount, "payment"),
            count(summary.completedCount, "completed item"),
        ].joined(separator: " · ")
    }

    private func spacer(_ height: CGFloat) -> some View {
        Color.clear.frame(height: height)
    }
}
