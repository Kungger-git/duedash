import Foundation
import DueDashCore

/// Editable values for the Add/Edit form. Validation still lives in the Rust core.
struct ItemFormDraft: Equatable {
    var name: String = ""
    var amountText: String = ""
    var dueDate: CivilDate
    var anchorDay: Int64
    var itemType: ItemType = .bill
    var repeatRule: RepeatRule = .monthly
    var installmentsEnabled: Bool = false
    var installmentsPaid: String = "0"
    var installmentsTotal: String = "12"
    var amountModeOverride: AmountMode? = nil
}

struct AddForm: Equatable {
    var draft: ItemFormDraft
    var typeTouched: Bool = false
    var repeatTouched: Bool = false
}

struct EditForm: Equatable {
    let itemId: String
    let original: Item
    let originalAmountInput: String
    var draft: ItemFormDraft
}

struct PartialPayForm: Equatable {
    let itemId: String
    let itemName: String
    let outstandingText: String
    var amountInput: String
}

enum ActiveSheet: Identifiable, Equatable {
    case add
    case edit(String)
    case partialPay
    case importPreview
    case restoreConfirm

    var id: String {
        switch self {
        case .add: return "add"
        case .edit(let id): return "edit-\(id)"
        case .partialPay: return "partial-pay"
        case .importPreview: return "import-preview"
        case .restoreConfirm: return "restore-confirm"
        }
    }
}

enum AppRoute: Hashable {
    case item(String)
    case history(String?)
    case settings
}

enum UndoAction: Equatable {
    case payment(String)
    case delete(String)
}

struct UndoToast: Identifiable, Equatable {
    let id: Int
    let message: String
    let action: UndoAction?
    let restored: Bool
}

struct DataNotice: Identifiable, Equatable {
    let id: Int
    let text: String
}

struct RowHighlight: Equatable {
    let itemId: String
    let token: Int
}

func effectiveAmountMode(_ draft: ItemFormDraft) -> AmountMode {
    draft.amountModeOverride ?? defaultAmountModeFor(
        itemType: draft.itemType,
        hasInstallments: draft.installmentsEnabled
    )
}

func toItemDraft(_ draft: ItemFormDraft) -> ItemDraft {
    ItemDraft(
        name: draft.name,
        amountInput: draft.amountText,
        dueDate: draft.dueDate,
        itemType: draft.itemType,
        repeatRule: draft.repeatRule,
        installments: draft.installmentsEnabled
            ? InstallmentInput(
                paid: Int64(draft.installmentsPaid) ?? 0,
                total: Int64(draft.installmentsTotal) ?? 0
            )
            : nil,
        amountMode: draft.amountModeOverride
    )
}

/// Builds a minimal patch so untouched fields (and estimate flags) keep their meaning.
extension EditForm {
    func buildPatch() -> ItemPatch? {
        let d = draft
        let originalPaid = original.installmentsPaid
        let originalTotal = original.installmentsTotal
        let hadInstallments = originalPaid != nil && originalTotal != nil
        let installmentsPatch: InstallmentUpdate?
        if d.installmentsEnabled && hadInstallments {
            let paid = Int64(d.installmentsPaid) ?? 0
            let total = Int64(d.installmentsTotal) ?? 0
            if paid == originalPaid && total == originalTotal {
                installmentsPatch = nil
            } else {
                installmentsPatch = .set(InstallmentInput(paid: paid, total: total))
            }
        } else if d.installmentsEnabled {
            installmentsPatch = .set(
                InstallmentInput(
                    paid: Int64(d.installmentsPaid) ?? 0,
                    total: Int64(d.installmentsTotal) ?? 0
                )
            )
        } else if hadInstallments {
            installmentsPatch = .clear
        } else {
            installmentsPatch = nil
        }
        let mode = effectiveAmountMode(d)
        let patch = ItemPatch(
            name: d.name != original.name ? d.name : nil,
            amountInput: d.amountText != originalAmountInput ? d.amountText : nil,
            dueDate: d.dueDate != original.dueDate ? d.dueDate : nil,
            itemType: d.itemType != original.itemType ? d.itemType : nil,
            repeatRule: d.repeatRule != original.repeatRule ? d.repeatRule : nil,
            installments: installmentsPatch,
            amountMode: mode != original.amountMode ? mode : nil
        )
        let unchanged = patch.name == nil
            && patch.amountInput == nil
            && patch.dueDate == nil
            && patch.itemType == nil
            && patch.repeatRule == nil
            && patch.installments == nil
            && patch.amountMode == nil
        return unchanged ? nil : patch
    }
}
