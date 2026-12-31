import SwiftUI
import DueDashCore

struct PaletteSearchBar: View {
    @ObservedObject var model: AppModel
    let onSubmit: () -> Void
    let onClose: () -> Void
    @Environment(\.dueDashPalette) private var palette
    @FocusState private var focused: Bool

    var body: some View {
        VStack(spacing: 0) {
            Rectangle()
                .fill(palette.cardBorder)
                .frame(height: 1)
            HStack(spacing: 6) {
                TextField(
                    "Search or type a command",
                    text: Binding(
                        get: { model.paletteQuery },
                        set: { model.onPaletteQueryChange($0) }
                    )
                )
                .font(.system(size: 17))
                .foregroundStyle(palette.onSurface)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .focused($focused)
                .onSubmit { onSubmit() }
                .padding(.horizontal, 14)
                .frame(minHeight: 50)
                .background(RoundedRectangle(cornerRadius: 14).fill(palette.field))
                .overlay(
                    RoundedRectangle(cornerRadius: 14)
                        .stroke(focused ? palette.primary : palette.outlineVariant, lineWidth: 1)
                )
                .accessibilityLabel("Search items or type a command")

                Button(action: onClose) {
                    Text("Close")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 10)
                        .frame(minHeight: 48)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
        }
        .background(palette.surface)
        .onAppear {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.09) {
                focused = true
            }
        }
    }
}

struct SearchPaletteOverlay: View {
    @ObservedObject var model: AppModel
    let onPickResult: (String) -> Void
    let onRecentAction: (String) -> Void
    let onRunBest: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .bottom) {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    .onTapGesture { model.closePalette() }
                ViewThatFits(in: .vertical) {
                    panelContent
                    ScrollView {
                        panelContent
                    }
                }
                .frame(maxHeight: min(540, geo.size.height - 16), alignment: .top)
                .background(RoundedRectangle(cornerRadius: 18).fill(palette.surface))
                .overlay(
                    RoundedRectangle(cornerRadius: 18).stroke(palette.cardBorder, lineWidth: 1)
                )
                .shadow(color: .black.opacity(0.3), radius: 14, y: 6)
                .padding(.horizontal, 12)
                .padding(.bottom, 12)
            }
        }
    }

    @ViewBuilder
    private var panelContent: some View {
        if model.paletteLoading && model.palette == nil {
            HStack(spacing: 12) {
                ProgressView()
                    .tint(palette.primary)
                Text("Searching…")
                    .font(.system(size: 15))
                    .foregroundStyle(palette.onSurfaceVariant)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 22)
        } else if let response = model.palette {
            VStack(alignment: .leading, spacing: 0) {
                if model.paletteQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    blankContent(response)
                } else {
                    queryContent(response)
                }
            }
            .padding(.vertical, 8)
        } else {
            PaletteHint(text: "Type to search items or run a command.")
        }
    }

    @ViewBuilder
    private func blankContent(_ response: PaletteResponse) -> some View {
        if !response.overdue.isEmpty {
            PaletteSectionHeader(title: "Overdue")
            ForEach(response.overdue.indices, id: \.self) { index in
                let hit = response.overdue[index]
                PaletteHitRow(hit: hit, best: false) {
                    onPickResult(hit.row.item.id)
                }
            }
        }
        if let hit = response.nextDue {
            PaletteSectionHeader(title: "Next due")
            PaletteHitRow(hit: hit, best: false) {
                onPickResult(hit.row.item.id)
            }
        }
        if !response.recentActions.isEmpty {
            PaletteSectionHeader(title: "Recent actions")
            ForEach(response.recentActions.indices, id: \.self) { index in
                let action = response.recentActions[index]
                RecentActionRow(action: action) {
                    onRecentAction(action.query)
                }
            }
        }
        if response.overdue.isEmpty && response.nextDue == nil && response.recentActions.isEmpty {
            PaletteHint(text: "Try 'pay rent', 'add groceries', 'theme', 'import' or 'export'.")
        }
    }

    @ViewBuilder
    private func queryContent(_ response: PaletteResponse) -> some View {
        if let command = response.command {
            PaletteCommandRow(command: command, best: true, onClick: onRunBest)
        }
        if !response.results.isEmpty {
            PaletteSectionHeader(title: response.command?.kind == .pay ? "Matches" : "Items")
            ForEach(response.results.indices, id: \.self) { index in
                let hit = response.results[index]
                PaletteHitRow(hit: hit, best: response.command == nil && index == 0) {
                    onPickResult(hit.row.item.id)
                }
            }
        }
        if let message = response.message {
            Text(message)
                .font(.system(size: 13))
                .foregroundStyle(palette.onSurfaceVariant)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 18)
                .padding(.vertical, 10)
        }
        if response.command == nil && response.results.isEmpty && response.message == nil {
            PaletteHint(text: "No matches. Try a name, type or command.")
        }
    }
}

private struct PaletteSectionHeader: View {
    let title: String
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Text(title)
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(palette.onSurfaceVariant)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.top, 10)
            .padding(.bottom, 4)
            .padding(.horizontal, 18)
            .accessibilityAddTraits(.isHeader)
    }
}

private struct PaletteHint: View {
    let text: String
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Text(text)
            .font(.system(size: 15))
            .foregroundStyle(palette.onSurfaceVariant)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 18)
            .padding(.vertical, 18)
    }
}

private struct PaletteCommandRow: View {
    let command: PaletteCommand
    let best: Bool
    let onClick: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Button(action: onClick) {
            VStack(alignment: .leading, spacing: 3) {
                if best {
                    Text(command.requiresChoice ? "Choose an item" : "Best match")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(palette.primary)
                }
                Text(command.label)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.onSurface)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                Text(command.detail)
                    .font(.system(size: 13))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 14)
                    .fill(command.canExecute ? palette.primaryContainer.opacity(0.55) : palette.surfaceVariant)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14).stroke(palette.cardBorder, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
        .disabled(!command.canExecute)
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
    }
}

private struct PaletteHitRow: View {
    let hit: SearchHit
    let best: Bool
    let onClick: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Button(action: onClick) {
            VStack(alignment: .leading, spacing: 4) {
                if best {
                    Text("Best match")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(palette.primary)
                }
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(highlightedName)
                        .font(.system(size: 17))
                        .foregroundStyle(palette.onSurface)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Text(hit.row.amountText)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(palette.onSurface)
                        .lineLimit(1)
                }
                HStack(spacing: 0) {
                    Text(highlightedType)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(palette.badgeColors(hit.row.item.itemType).foreground)
                    Text(" · \(hit.row.statusText) · \(hit.row.dueText)")
                        .font(.system(size: 13))
                        .foregroundStyle(palette.onSurfaceVariant)
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 14)
                    .fill(best ? palette.primaryContainer.opacity(0.28) : palette.surface)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14)
                    .stroke(best ? palette.primary.opacity(0.55) : palette.cardBorder, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 10)
        .padding(.vertical, 3)
    }

    private var highlightedName: AttributedString {
        highlighted(
            hit.row.item.name,
            spans: hit.nameHighlights,
            baseSize: 17
        )
    }

    private var highlightedType: AttributedString {
        if hit.typeHighlight {
            return highlighted(
                hit.row.typeLabel,
                spans: [HighlightSpan(start: 0, end: Int64(hit.row.typeLabel.count))],
                baseSize: 13
            )
        }
        return AttributedString(hit.row.typeLabel)
    }

    private func highlighted(_ text: String, spans: [HighlightSpan], baseSize: CGFloat) -> AttributedString {
        var attr = AttributedString(text)
        let count = text.count
        for span in spans {
            let start = max(0, min(Int(span.start), count))
            let end = max(start, min(Int(span.end), count))
            guard end > start else { continue }
            let lower = attr.characters.index(attr.startIndex, offsetBy: start)
            let upper = attr.characters.index(attr.startIndex, offsetBy: end)
            attr[lower..<upper].backgroundColor = palette.primary.opacity(0.35)
            attr[lower..<upper].font = .system(size: baseSize, weight: .bold)
        }
        return attr
    }
}

private struct RecentActionRow: View {
    let action: RecentAction
    let onClick: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Button(action: onClick) {
            VStack(alignment: .leading, spacing: 2) {
                Text(action.label)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.onSurface)
                    .lineLimit(1)
                Text(action.detail)
                    .font(.system(size: 13))
                    .foregroundStyle(palette.onSurfaceVariant)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(RoundedRectangle(cornerRadius: 14).fill(palette.surface))
            .overlay(
                RoundedRectangle(cornerRadius: 14).stroke(palette.cardBorder, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 10)
        .padding(.vertical, 3)
    }
}
