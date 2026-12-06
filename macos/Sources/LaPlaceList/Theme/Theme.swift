import AppKit
import LaPlaceUI
import SwiftUI

// MARK: - List-Specific Domain Tokens & Helpers (LDS 3.0)

enum LPListTheme {
    /// Canonical horizontal margin for List workspace canvases (matching Reader macOS 28pt rhythm).
    static let pagePadding: CGFloat = 28

    static func accentColor(_ raw: String?) -> Color {
        LaPlacePalette.resolveColor(raw, defaultHex: LPTheme.listDefaultHex)
    }

    static func priorityColor(_ priority: Int) -> Color {
        switch priority {
        case 5: return LPTheme.danger
        case 3: return LPTheme.warning
        case 1: return LPTheme.info
        default: return Color(nsColor: .tertiaryLabelColor)
        }
    }

    static func priorityLabel(_ priority: Int) -> String {
        switch priority {
        case 5: return "高优先级"
        case 3: return "中优先级"
        case 1: return "低优先级"
        default: return "无优先级"
        }
    }

    static func priorityShortLabel(_ priority: Int) -> String {
        switch priority {
        case 5: return "高"
        case 3: return "中"
        case 1: return "低"
        default: return "无"
        }
    }

    static let colorHexPalette: [String] = LaPlacePalette.accentPresets.map(\.hex)

    static let palette: [Color] = LaPlacePalette.accentPresets.map(\.color)

    static func pastel(_ index: Int) -> (bg: Color, bar: Color) {
        let c = palette[abs(index) % palette.count]
        return (c.opacity(0.13), c)
    }

    static func stickyPaperColor(_ name: String) -> Color {
        switch name {
        case "green":  return Color(laPlaceRGB: 0xE3F5EC)
        case "blue":   return Color(laPlaceRGB: 0xE4EEFD)
        case "purple": return Color(laPlaceRGB: 0xEFEAFE)
        case "pink":   return Color(laPlaceRGB: 0xFCE8EE)
        default:       return Color(laPlaceRGB: 0xFDF5D2)
        }
    }

    static func stickyPaperNSColor(_ name: String) -> NSColor {
        NSColor(stickyPaperColor(name))
    }

    static func countdownColor(_ name: String) -> Color {
        switch name {
        case "amber": return LPTheme.warning
        case "blue":  return LPTheme.info
        case "pink":  return Color(laPlaceRGB: 0xEC4899)
        default:      return Color(laPlaceHex: LPTheme.listDefaultHex)
        }
    }

    static func countdownGradient(_ name: String) -> LinearGradient {
        let base = countdownColor(name)
        return LinearGradient(colors: [base, base.opacity(0.78)], startPoint: .topLeading, endPoint: .bottomTrailing)
    }

    static func listSymbol(_ list: TaskListItem) -> String {
        if let icon = list.icon, isSFSymbolName(icon) { return icon }
        return "list.bullet"
    }

    static func listColor(_ list: TaskListItem) -> Color {
        if let c = list.color, !c.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return Color(laPlaceHex: c, fallback: Color(laPlaceHex: LPTheme.listDefaultHex))
        }
        return Color(laPlaceHex: LPTheme.listDefaultHex)
    }

    static func isSFSymbolName(_ s: String) -> Bool {
        guard !s.isEmpty, s.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == ".") }) else { return false }
        return NSImage(systemSymbolName: s, accessibilityDescription: nil) != nil
    }
}

// MARK: - Thin Color Compatibility Helpers (Forwarding to LaPlaceUI)

extension Color {
    init(hex: UInt32, opacity: Double = 1.0) {
        self.init(laPlaceRGB: Int(hex), opacity: opacity)
    }

    init(hexString: String) {
        self.init(laPlaceHex: hexString, fallback: Color(laPlaceHex: LPTheme.listDefaultHex))
    }
}

// MARK: - Native In-Canvas Workspace Header (Matches Reader macOS Rhythm)

/// Clean in-canvas workspace header used beneath the native macOS 26 unified toolbar.
/// Renders `LPTheme.Typography.title` (or `largeTitle`) + subtitle on the leading edge and
/// contextual view controls on the center/trailing edge with a subtle `0.5pt` ambient hairline.
struct LPWorkspaceHeader<Center: View, Trailing: View>: View {
    let title: String
    var subtitle: String = ""
    var horizontalPadding: CGFloat = LPListTheme.pagePadding
    var showsHairline: Bool = true
    var useLargeTitle: Bool = false
    @ViewBuilder var center: Center
    @ViewBuilder var trailing: Trailing

    @LPAmbient private var ambient

    var body: some View {
        HStack(alignment: .center, spacing: LPTheme.Space.m) {
            VStack(alignment: .leading, spacing: 2) {
                if useLargeTitle {
                    Text(title)
                        .lpLargeTitle()
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                } else {
                    Text(title)
                        .lpTitle()
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                }
                if !subtitle.isEmpty {
                    Text(subtitle)
                        .font(LPTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            .fixedSize(horizontal: true, vertical: false)

            Spacer(minLength: LPTheme.Space.s)

            center

            if Center.self != EmptyView.self {
                Spacer(minLength: LPTheme.Space.s)
            }

            HStack(spacing: LPTheme.Space.s) {
                trailing
            }
        }
        .padding(.horizontal, horizontalPadding)
        .padding(.top, LPTheme.Space.s)
        .padding(.bottom, LPTheme.Space.m)
        .overlay(alignment: .bottom) {
            if showsHairline {
                Rectangle()
                    .fill(ambient.hairline)
                    .frame(height: ambient.hairlineWidth)
            }
        }
    }
}

extension LPWorkspaceHeader where Center == EmptyView {
    init(
        title: String,
        subtitle: String = "",
        horizontalPadding: CGFloat = LPListTheme.pagePadding,
        showsHairline: Bool = true,
        useLargeTitle: Bool = false,
        @ViewBuilder trailing: () -> Trailing
    ) {
        self.title = title
        self.subtitle = subtitle
        self.horizontalPadding = horizontalPadding
        self.showsHairline = showsHairline
        self.useLargeTitle = useLargeTitle
        self.center = EmptyView()
        self.trailing = trailing()
    }
}

extension LPWorkspaceHeader where Center == EmptyView, Trailing == EmptyView {
    init(
        title: String,
        subtitle: String = "",
        horizontalPadding: CGFloat = LPListTheme.pagePadding,
        showsHairline: Bool = true,
        useLargeTitle: Bool = false
    ) {
        self.title = title
        self.subtitle = subtitle
        self.horizontalPadding = horizontalPadding
        self.showsHairline = showsHairline
        self.useLargeTitle = useLargeTitle
        self.center = EmptyView()
        self.trailing = EmptyView()
    }
}

// MARK: - List-Specific Domain Widget: PriorityCheckbox

/// Precision circular task checkbox respecting priority semantics and `@LPAmbient`.
struct PriorityCheckbox: View {
    let priority: Int
    let status: String
    var size: CGFloat = 17
    let action: () -> Void

    @State private var hovering = false
    @LPAmbient private var ambient

    var body: some View {
        Button(action: action) {
            ZStack {
                Circle()
                    .fill(fillColor)
                Circle()
                    .strokeBorder(ringColor, lineWidth: isClosed ? 0 : 1.5)

                if status == "done" {
                    Image(systemName: "checkmark")
                        .font(.system(size: size * 0.52, weight: .bold))
                        .foregroundStyle(ambient.eInk ? (ambient.isDark ? Color.black : Color.white) : Color.white)
                } else if status == "wontdo" {
                    Image(systemName: "minus")
                        .font(.system(size: size * 0.50, weight: .bold))
                        .foregroundStyle(.white)
                } else if hovering {
                    Image(systemName: "checkmark")
                        .font(.system(size: size * 0.48, weight: .semibold))
                        .foregroundStyle(ringColor)
                }
            }
            .frame(width: size, height: size)
            .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .lpAnimation(LPTheme.Motion.hover, value: hovering)
        .accessibilityLabel(status == "done" ? "标记为未完成" : "标记为完成")
    }

    private var isClosed: Bool { status == "done" || status == "wontdo" }

    private var ringColor: Color {
        if priority > 0 { return ambient.tint(LPListTheme.priorityColor(priority)) }
        return hovering ? Color.secondary : Color.primary.opacity(0.28)
    }

    private var fillColor: Color {
        if status == "done" { return ambient.accent }
        if status == "wontdo" { return Color.secondary.opacity(0.45) }
        if priority > 0 {
            let c = ambient.tint(LPListTheme.priorityColor(priority))
            return ambient.eInk ? Color.clear : c.opacity(hovering ? 0.16 : 0.08)
        }
        return hovering ? LPTheme.Surface.hover : .clear
    }
}
