import SwiftUI
import DueDashCore

/// Every payment, newest first, plus the 30-day Recently deleted bin.
/// Undo is offered only where the core sets `canUndo` on the latest payment.
struct HistoryView: View {
    @ObservedObject var model: AppModel
    let onBack: () -> Void
    @Environment(\.dueDashPalette) private var palette
    @State private var tab = 0

    var body: some View {
        ZStack {
            palette.background.ignoresSafeArea()
            VStack(spacing: 0) {
                SecondaryTopBar(title: "Payment history", backLabel: "Back", onBack: onBack)
                HStack(spacing: 8) {
                    FilterPill(label: "Payments", selected: tab == 0) { tab = 0 }
                    FilterPill(label: deletedLabel, selected: tab == 1) { tab = 1 }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 4)
                content
            }
        }
        .task { model.reloadHistory() }
    }

    private var deletedLabel: String {
        guard let page = model.recentlyDeleted else { return "Recently deleted" }
        return "Recently deleted (\(page.rows.count))"
    }

    @ViewBuilder
    private var content: some View {
        if tab == 0 {
            if let history = model.history {
                if history.payments.isEmpty {
                    EmptyHistoryMessage(
                        title: "No payments yet",
                        message: "Payments you record will show up here, with a single-tap undo for the latest one."
                    )
                } else {
                    ScrollView {
                        LazyVStack(spacing: 8) {
                            ForEach(history.payments, id: \.id) { payment in
                                HistoryCard(payment: payment) {
                                    model.undoPayment(payment.id)
                                }
                            }
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                    }
                }
            } else {
                ProgressView()
                    .tint(palette.primary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        } else {
            if let page = model.recentlyDeleted {
                if page.rows.isEmpty {
                    EmptyHistoryMessage(
                        title: "No recently deleted items",
                        message: "Deleted items stay here for 30 days so you can restore them."
                    )
                } else {
                    ScrollView {
                        LazyVStack(spacing: 8) {
                            ForEach(page.rows, id: \.itemId) { row in
                                DeletedCard(row: row) {
                                    model.restoreDeleted(row.itemId)
                                }
                            }
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                    }
                }
            } else {
                ProgressView()
                    .tint(palette.primary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
    }
}

private struct EmptyHistoryMessage: View {
    let title: String
    let message: String
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        VStack(spacing: 6) {
            Text(title)
                .font(.system(size: 22, weight: .semibold))
                .foregroundStyle(palette.onBackground)
                .multilineTextAlignment(.center)
            Text(message)
                .font(.system(size: 15))
                .foregroundStyle(palette.onSurfaceVariant)
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal, 28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct DeletedCard: View {
    let row: DeletedRow
    let onRestore: () -> Void
    @Environment(\.dueDashPalette) private var palette

    private var daysText: String {
        row.daysLeft == 1 ? "1 day left" : "\(row.daysLeft) days left"
    }

    var body: some View {
        HStack(alignment: .center, spacing: 6) {
            VStack(alignment: .leading, spacing: 2) {
                Text(row.name)
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(palette.onSurface)
                    .lineLimit(2)
                Text("\(row.amountText) · \(row.typeLabel)")
                    .font(.system(size: 15))
                    .foregroundStyle(palette.onSurface)
                Text("Due \(row.dueText) · deleted \(row.deletedOnText) · \(daysText)")
                    .font(.system(size: 13))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if row.canRestore {
                Button(action: onRestore) {
                    Text("Restore")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 12)
                        .frame(minHeight: 48)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Restore \(row.name)")
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 8)
        .padding(.vertical, 10)
        .background(RoundedRectangle(cornerRadius: 16).fill(palette.surface))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(palette.cardBorder, lineWidth: 1))
    }
}

private struct HistoryCard: View {
    let payment: PaymentView
    let onUndo: () -> Void
    @Environment(\.dueDashPalette) private var palette

    private var amountLine: String {
        "\(payment.amountText) · \(payment.kindLabel)" + (payment.undone ? " · Undone" : "")
    }

    var body: some View {
        HStack(alignment: .center, spacing: 6) {
            VStack(alignment: .leading, spacing: 2) {
                Text(payment.itemName)
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(palette.onSurface)
                    .lineLimit(2)
                Text(amountLine)
                    .font(.system(size: 15))
                    .foregroundStyle(payment.undone ? palette.onSurfaceVariant : palette.onSurface)
                    .strikethrough(payment.undone)
                Text("Paid \(payment.paidOnText) · for due \(payment.settledDueText)")
                    .font(.system(size: 13))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if payment.canUndo {
                Button(action: onUndo) {
                    Text("Undo")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 12)
                        .frame(minHeight: 48)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Undo payment for \(payment.itemName)")
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 8)
        .padding(.vertical, 10)
        .background(RoundedRectangle(cornerRadius: 16).fill(palette.surface))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(palette.cardBorder, lineWidth: 1))
    }
}
