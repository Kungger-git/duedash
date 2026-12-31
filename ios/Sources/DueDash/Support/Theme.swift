import SwiftUI
import UIKit
import DueDashCore

extension Color {
    init(hex: UInt32, opacity: Double = 1) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255,
            opacity: opacity
        )
    }
}

/// Theme choice stored on the device (never in backups or the Rust database).
enum ThemeMode: String, CaseIterable, Codable {
    case dark = "DARK"
    case light = "LIGHT"
    case system = "SYSTEM"

    var title: String {
        switch self {
        case .dark: return "Dark"
        case .light: return "Light"
        case .system: return "System"
        }
    }

    var detail: String {
        switch self {
        case .dark: return "Obsidian surfaces, default"
        case .light: return "Warm paper surfaces"
        case .system: return "Follow the phone's dark theme"
        }
    }

    var preferredColorScheme: ColorScheme? {
        switch self {
        case .dark: return .dark
        case .light: return .light
        case .system: return nil
        }
    }
}

/// One of the five DueDash logo concepts, each with dark and light artwork.
enum AppLogo: String, CaseIterable, Codable {
    case dueDial = "DUE_DIAL"
    case dateMark = "DATE_MARK"
    case dashD = "DASH_D"
    case pesoCoin = "PESO_COIN"
    case checkDash = "CHECK_DASH"

    static let fallback: AppLogo = .dashD

    var title: String {
        switch self {
        case .dueDial: return "DueDial"
        case .dateMark: return "DateMark"
        case .dashD: return "DashD"
        case .pesoCoin: return "PesoCoin"
        case .checkDash: return "CheckDash"
        }
    }

    func assetName(isDark: Bool) -> String {
        let base: String
        switch self {
        case .dueDial: base = "duedial"
        case .dateMark: base = "datemark"
        case .dashD: base = "dashd"
        case .pesoCoin: base = "pesocoin"
        case .checkDash: base = "checkdash"
        }
        return "logo_\(base)_\(isDark ? "dark" : "light")"
    }
}

/// Semantic colours mirroring the Android DueDash palette.
struct DueDashPalette {
    let isDark: Bool
    let background: Color
    let onBackground: Color
    let surface: Color
    let onSurface: Color
    let surfaceVariant: Color
    let onSurfaceVariant: Color
    let primary: Color
    let onPrimary: Color
    let primaryContainer: Color
    let onPrimaryContainer: Color
    let error: Color
    let onError: Color
    let errorContainer: Color
    let outline: Color
    let outlineVariant: Color
    let cardBorder: Color
    let field: Color
    let success: Color
    let successContent: Color
    let overdue: Color
    let creditBg: Color
    let creditFg: Color
    let billBg: Color
    let billFg: Color
    let loanBg: Color
    let loanFg: Color
    let inverseSurface: Color
    let inverseOnSurface: Color
    let inversePrimary: Color
    let scrim: Color

    static let dark = DueDashPalette(
        isDark: true,
        background: Color(hex: 0x0B0D10),
        onBackground: Color(hex: 0xECEFF4),
        surface: Color(hex: 0x12151A),
        onSurface: Color(hex: 0xECEFF4),
        surfaceVariant: Color(hex: 0x1A1F27),
        onSurfaceVariant: Color(hex: 0xA6AEBB),
        primary: Color(hex: 0xF2C14E),
        onPrimary: Color(hex: 0x1A1408),
        primaryContainer: Color(hex: 0x3A2E12),
        onPrimaryContainer: Color(hex: 0xFFE3A3),
        error: Color(hex: 0xFF7B72),
        onError: Color(hex: 0x2A0603),
        errorContainer: Color(hex: 0x3B1210),
        outline: Color(hex: 0x3A424E),
        outlineVariant: Color(hex: 0x252B34),
        cardBorder: Color(hex: 0x252B34),
        field: Color(hex: 0x1A1F27),
        success: Color(hex: 0x1F6F54),
        successContent: Color(hex: 0xE6FFF4),
        overdue: Color(hex: 0xFF7B72),
        creditBg: Color(hex: 0x16352A),
        creditFg: Color(hex: 0x7EE2B8),
        billBg: Color(hex: 0x172E4D),
        billFg: Color(hex: 0x8AB8FF),
        loanBg: Color(hex: 0x2A2F38),
        loanFg: Color(hex: 0xC5CCD8),
        inverseSurface: Color(hex: 0xE3E6EB),
        inverseOnSurface: Color(hex: 0x1A1D22),
        inversePrimary: Color(hex: 0x6B4E00),
        scrim: Color(hex: 0x000000, opacity: 0.8)
    )

    static let light = DueDashPalette(
        isDark: false,
        background: Color(hex: 0xF5F2EB),
        onBackground: Color(hex: 0x1B1A17),
        surface: Color(hex: 0xFFFFFF),
        onSurface: Color(hex: 0x1B1A17),
        surfaceVariant: Color(hex: 0xEFECE4),
        onSurfaceVariant: Color(hex: 0x63605A),
        primary: Color(hex: 0x7A5200),
        onPrimary: Color(hex: 0xFFFFFF),
        primaryContainer: Color(hex: 0xFFE8B8),
        onPrimaryContainer: Color(hex: 0x2A1B00),
        error: Color(hex: 0xB3261E),
        onError: Color(hex: 0xFFFFFF),
        errorContainer: Color(hex: 0xF9DEDC),
        outline: Color(hex: 0xA9A398),
        outlineVariant: Color(hex: 0xE0DBD1),
        cardBorder: Color(hex: 0xE0DBD1),
        field: Color(hex: 0xF1EEE7),
        success: Color(hex: 0x1E7F5C),
        successContent: Color(hex: 0xFFFFFF),
        overdue: Color(hex: 0xB3261E),
        creditBg: Color(hex: 0xE2F3EA),
        creditFg: Color(hex: 0x17603F),
        billBg: Color(hex: 0xE4EEFC),
        billFg: Color(hex: 0x1F4F96),
        loanBg: Color(hex: 0xECEAE5),
        loanFg: Color(hex: 0x56534E),
        inverseSurface: Color(hex: 0x30302C),
        inverseOnSurface: Color(hex: 0xF3F0EA),
        inversePrimary: Color(hex: 0xF2C14E),
        scrim: Color(hex: 0x000000, opacity: 0.6)
    )

    static func forScheme(_ scheme: ColorScheme) -> DueDashPalette {
        scheme == .dark ? .dark : .light
    }

    func badgeColors(_ type: ItemType) -> (background: Color, foreground: Color) {
        switch type {
        case .credit: return (creditBg, creditFg)
        case .bill: return (billBg, billFg)
        case .loan: return (loanBg, loanFg)
        }
    }
}

private struct DueDashPaletteKey: EnvironmentKey {
    static let defaultValue = DueDashPalette.dark
}

extension EnvironmentValues {
    var dueDashPalette: DueDashPalette {
        get { self[DueDashPaletteKey.self] }
        set { self[DueDashPaletteKey.self] = newValue }
    }
}

/// Loads a bundled logo PNG directly so resource lookup never depends on asset catalogs.
func logoImage(_ logo: AppLogo, isDark: Bool) -> Image {
    let name = logo.assetName(isDark: isDark)
    if let url = Bundle.module.url(forResource: name, withExtension: "png"),
       let data = try? Data(contentsOf: url),
       let image = UIImage(data: data) {
        return Image(uiImage: image)
    }
    return Image(systemName: "circle.hexagongrid.fill")
}

let allItemTypes: [ItemType] = [.credit, .bill, .loan]
let allRepeatRules: [RepeatRule] = [.monthly, .weekly, .yearly, .once]
let allAmountModes: [AmountMode] = [.fixed, .estimate, .statement]
let allTypeFilters: [TypeFilter] = [.all, .credit, .bill, .loan]

func typeDisplayName(_ type: ItemType) -> String {
    switch type {
    case .credit: return "Credit"
    case .bill: return "Bill"
    case .loan: return "Loan"
    }
}

func repeatDisplayName(_ rule: RepeatRule) -> String {
    switch rule {
    case .monthly: return "Monthly"
    case .weekly: return "Weekly"
    case .yearly: return "Yearly"
    case .once: return "Once"
    }
}

func amountModeDisplayName(_ mode: AmountMode) -> String {
    switch mode {
    case .fixed: return "Fixed"
    case .estimate: return "Estimate"
    case .statement: return "Statement"
    }
}

func filterDisplayName(_ filter: TypeFilter) -> String {
    switch filter {
    case .all: return "All"
    case .credit: return "Credit"
    case .bill: return "Bill"
    case .loan: return "Loan"
    }
}

func anchorChipLabel(_ rule: RepeatRule, _ anchorDay: Int64) -> String {
    switch rule {
    case .monthly, .once: return "Next day \(anchorDay)"
    case .weekly: return "Next weekday"
    case .yearly: return "Next due day"
    }
}
