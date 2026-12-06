import AppKit
import LaPlaceUI
import SwiftUI

/// Opens sticky notes as always-on-top desktop panels, similar to macOS Stickies.
@MainActor
final class FloatingStickyManager {
    static let shared = FloatingStickyManager()
    private var panels: [String: NSPanel] = [:]

    func open(note: StickyNoteItem, store: AppStore) {
        if let existing = panels[note.id], existing.isVisible {
            existing.makeKeyAndOrderFront(nil)
            return
        }

        let panel = NSPanel(
            contentRect: NSRect(x: 180, y: 260, width: 280, height: 300),
            styleMask: [.titled, .closable, .resizable, .fullSizeContentView, .utilityWindow, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.title = note.title.isEmpty ? "便签" : note.title
        panel.titleVisibility = .hidden
        panel.titlebarAppearsTransparent = true
        panel.level = .floating
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.isFloatingPanel = true
        panel.hidesOnDeactivate = false
        panel.isReleasedWhenClosed = false
        panel.minSize = NSSize(width: 200, height: 160)
        panel.backgroundColor = LPListTheme.stickyPaperNSColor(note.paper_color)

        let rootView = FloatingStickyHost(noteId: note.id)
            .environmentObject(store)
            .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
            .tint(store.accentColor)
        panel.contentView = NSHostingView(rootView: rootView)
        panel.center()
        let offset = CGFloat(panels.values.filter(\.isVisible).count) * 24
        panel.setFrameOrigin(NSPoint(x: panel.frame.origin.x + offset, y: panel.frame.origin.y - offset))
        panel.makeKeyAndOrderFront(nil)
        panels[note.id] = panel
    }
}

private struct FloatingStickyHost: View {
    @EnvironmentObject var store: AppStore
    let noteId: String

    var body: some View {
        if let note = store.data?.stickyNotes.first(where: { $0.id == noteId }) {
            StickyNoteCardView(note: note, isFloatingWindow: true)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ContentUnavailableView("便签已删除", systemImage: "note")
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}
