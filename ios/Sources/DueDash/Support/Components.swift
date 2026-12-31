import SwiftUI
import DueDashCore

/// Small shared building blocks matching the Android Material components.

struct FilterPill: View {
    let label: String
    let selected: Bool
    let action: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Button(action: action) {
            Text(label)
                .font(.system(size: 14, weight: .semibold))
                .lineLimit(1)
                .padding(.horizontal, 13)
                .frame(minHeight: 44)
                .foregroundStyle(selected ? palette.onPrimary : palette.onSurfaceVariant)
                .background(
                    Capsule().fill(selected ? palette.primary : Color.clear)
                )
                .overlay(
                    Capsule().stroke(selected ? Color.clear : palette.outlineVariant, lineWidth: 1)
                )
        }
        .buttonStyle(.plain)
        .contentShape(Capsule())
    }
}

struct FilterPillRow<Item: Hashable>: View {
    let items: [Item]
    let label: (Item) -> String
    let selection: Item
    let onSelect: (Item) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(items, id: \.self) { item in
                    FilterPill(
                        label: label(item),
                        selected: item == selection,
                        action: { onSelect(item) }
                    )
                }
            }
            .padding(.horizontal, 12)
        }
    }
}

struct TypeBadge: View {
    let type: ItemType
    let label: String
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        let colors = palette.badgeColors(type)
        Text(label)
            .font(.system(size: 11, weight: .semibold))
            .lineLimit(1)
            .foregroundStyle(colors.foreground)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(RoundedRectangle(cornerRadius: 6).fill(colors.background))
    }
}

struct DueDashCard<Content: View>: View {
    let content: Content
    @Environment(\.dueDashPalette) private var palette

    init(@ViewBuilder content: () -> Content) {
        self.content = content()
    }

    var body: some View {
        content
            .background(
                RoundedRectangle(cornerRadius: 16).fill(palette.surface)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 16).stroke(palette.cardBorder, lineWidth: 1)
            )
    }
}

struct PrimaryButtonStyle: ButtonStyle {
    @Environment(\.dueDashPalette) private var palette

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 15, weight: .semibold))
            .foregroundStyle(palette.onPrimary)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(
                RoundedRectangle(cornerRadius: 12)
                    .fill(palette.primary.opacity(configuration.isPressed ? 0.82 : 1))
            )
    }
}

struct SecondaryButtonStyle: ButtonStyle {
    @Environment(\.dueDashPalette) private var palette

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 15, weight: .semibold))
            .foregroundStyle(palette.primary)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(
                RoundedRectangle(cornerRadius: 12)
                    .fill(palette.primary.opacity(configuration.isPressed ? 0.14 : 0))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 12)
                    .stroke(palette.outlineVariant, lineWidth: 1)
            )
    }
}

struct FormLabel: View {
    let text: String
    @Environment(\.dueDashPalette) private var palette

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text)
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(palette.onSurfaceVariant)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.bottom, 6)
    }
}

struct CardDivider: View {
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Rectangle()
            .fill(palette.cardBorder)
            .frame(height: 1)
            .padding(.horizontal, 14)
    }
}

struct SettingsSectionHeader: View {
    let text: String
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Text(text)
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(palette.onSurfaceVariant)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct SettingsFootnote: View {
    let text: String
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Text(text)
            .font(.system(size: 12))
            .foregroundStyle(palette.onSurfaceVariant)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 4)
    }
}

/// Toast shown for Undo offers and the brief "Restored" confirmation.
struct UndoToastView: View {
    let toast: UndoToast
    let onUndo: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        HStack(spacing: 10) {
            if toast.restored {
                Text("✓")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(palette.inversePrimary)
                Text(toast.message)
                    .font(.system(size: 14))
                    .foregroundStyle(palette.inverseOnSurface)
                    .lineLimit(2)
                Spacer(minLength: 0)
            } else {
                ProgressView()
                    .tint(palette.inversePrimary)
                    .scaleEffect(0.8)
                Text(toast.message)
                    .font(.system(size: 14))
                    .foregroundStyle(palette.inverseOnSurface)
                    .lineLimit(2)
                Spacer(minLength: 0)
                if toast.action != nil {
                    Button("Undo", action: onUndo)
                        .font(.system(size: 14, weight: .bold))
                        .foregroundStyle(palette.inversePrimary)
                        .padding(.horizontal, 10)
                        .frame(minHeight: 44)
                }
            }
        }
        .padding(.leading, 16)
        .padding(.trailing, 8)
        .frame(minHeight: 56)
        .background(
            RoundedRectangle(cornerRadius: 14)
                .fill(palette.inverseSurface)
                .shadow(color: .black.opacity(0.25), radius: 10, y: 4)
        )
    }
}

/// App-level notice styled like the Android snackbar.
struct NoticeToastView: View {
    let text: String
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        Text(text)
            .font(.system(size: 14))
            .foregroundStyle(palette.inverseOnSurface)
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(
                RoundedRectangle(cornerRadius: 12)
                    .fill(palette.inverseSurface)
                    .shadow(color: .black.opacity(0.25), radius: 8, y: 3)
            )
    }
}

/// Status/action row used in Settings cards.
struct DataActionRow: View {
    let title: String
    let subtitle: String
    let dividerAbove: Bool
    let action: () -> Void
    @Environment(\.dueDashPalette) private var palette

    init(title: String, subtitle: String, dividerAbove: Bool = false, action: @escaping () -> Void) {
        self.title = title
        self.subtitle = subtitle
        self.dividerAbove = dividerAbove
        self.action = action
    }

    var body: some View {
        VStack(spacing: 0) {
            if dividerAbove {
                CardDivider()
            }
            Button(action: action) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(palette.onSurface)
                    Text(subtitle)
                        .font(.system(size: 12))
                        .foregroundStyle(palette.onSurfaceVariant)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }
}

/// Custom top bar used by secondary screens.
struct SecondaryTopBar: View {
    let title: String
    let backLabel: String
    let onBack: () -> Void
    @Environment(\.dueDashPalette) private var palette

    var body: some View {
        HStack(spacing: 4) {
            Button(action: onBack) {
                Text(backLabel)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.primary)
                    .padding(.horizontal, 12)
                    .frame(minHeight: 48)
            }
            .buttonStyle(.plain)
            Text(title)
                .font(.system(size: 21, weight: .semibold))
                .foregroundStyle(palette.onBackground)
                .lineLimit(1)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 4)
        .frame(minHeight: 56)
    }
}

/// Text field with a Material-like outlined container that adapts to the active theme.
struct ThemedTextField: View {
    let label: String
    let placeholder: String
    let prefix: String?
    let keyboard: UIKeyboardType
    let submitLabel: SubmitLabel
    let capitalization: TextInputAutocapitalization
    @Binding var text: String
    var onSubmit: (() -> Void)? = nil
    var onFocusChange: ((Bool) -> Void)? = nil
    @Environment(\.dueDashPalette) private var palette
    @FocusState private var focused: Bool

    init(
        label: String,
        text: Binding<String>,
        placeholder: String = "",
        prefix: String? = nil,
        keyboard: UIKeyboardType = .default,
        submitLabel: SubmitLabel = .done,
        capitalization: TextInputAutocapitalization = .sentences,
        onSubmit: (() -> Void)? = nil,
        onFocusChange: ((Bool) -> Void)? = nil
    ) {
        self.label = label
        self.placeholder = placeholder
        self._text = text
        self.prefix = prefix
        self.keyboard = keyboard
        self.submitLabel = submitLabel
        self.capitalization = capitalization
        self.onSubmit = onSubmit
        self.onFocusChange = onFocusChange
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label)
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(palette.onSurfaceVariant)
            HStack(spacing: 4) {
                if let prefix {
                    Text(prefix)
                        .font(.system(size: 17))
                        .foregroundStyle(palette.onSurfaceVariant)
                }
                TextField(placeholder, text: $text)
                    .font(.system(size: 17))
                    .foregroundStyle(palette.onSurface)
                    .keyboardType(keyboard)
                    .textInputAutocapitalization(capitalization)
                    .autocorrectionDisabled()
                    .submitLabel(submitLabel)
                    .focused($focused)
                    .onSubmit { onSubmit?() }
                    .onChange(of: focused) { _, value in onFocusChange?(value) }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .frame(minHeight: 56)
        .background(
            RoundedRectangle(cornerRadius: 10).fill(palette.field)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(focused ? palette.primary : palette.outlineVariant, lineWidth: focused ? 1.5 : 1)
        )
    }
}
