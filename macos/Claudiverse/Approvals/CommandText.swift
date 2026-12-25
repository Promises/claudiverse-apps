import AppKit
import ClaudiverseCore
import SwiftUI

/**
 * Strings of a request, drawn so that what is seen is what runs: the
 * approval module's runs and rows, in its font, each row as it is. Never
 * joined, trimmed, shortened or read as Markdown. A long one goes on in the
 * next row with the module's mark.
 */
struct CommandText: View {
    /// Each with the number in front of it, if any.
    let lines: [(label: String?, runs: [ShownRun])]
    /// Numbers of lines to mark: arguments that can be changed after the approval.
    var marked: Set<Int> = []
    @State private var width: CGFloat = 0

    /// An argument, a path or a claim: between its quotes.
    init(quoted text: String) { lines = [(nil, displayQuoted(s: text))] }

    /// Arguments, one to a line, numbered from 0.
    init(arguments: [String], marked: Set<Int> = []) {
        self.marked = marked
        lines = arguments.enumerated().map { ("\($0.offset)", displayQuoted(s: $0.element)) }
    }

    /// A script, its lines numbered from 1, each with its end mark.
    init(script: String) { lines = displayScript(text: script).enumerated().map { ("\($0.offset + 1)", $0.element) } }

    static let size: CGFloat = 12.5
    static let font: NSFont = {
        if let url = Bundle.main.url(forResource: "JetBrainsMonoNL-Regular", withExtension: "ttf") { CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil) }
        return NSFont(name: "JetBrainsMonoNL-Regular", size: size) ?? .monospacedSystemFont(ofSize: size, weight: .regular)
    }()
    static let charWidth: CGFloat = ("0" as NSString).size(withAttributes: [.font: font]).width

    private var labelWidth: CGFloat { lines.contains { $0.label != nil } ? CGFloat(String(lines.count).count + 2) * Self.charWidth : 0 }

    var body: some View {
        let columns = Self.columns(width - labelWidth)
        LazyVStack(alignment: .leading, spacing: 1) {
            ForEach(Array(lines.enumerated()), id: \.offset) { i, line in
                HStack(alignment: .top, spacing: 0) {
                    if let label = line.label {
                        Text(verbatim: label).foregroundStyle(marked.contains(i) ? AnyShapeStyle(Theme.attention) : AnyShapeStyle(.tertiary)).frame(width: labelWidth - 2 * Self.charWidth, alignment: .trailing).padding(.trailing, 2 * Self.charWidth)
                    }
                    VStack(alignment: .leading, spacing: 1) {
                        ForEach(Array(wrap(runs: line.runs, columns: columns).enumerated()), id: \.offset) { _, row in
                            Text(Self.attributed(row)).lineLimit(1).fixedSize()
                        }
                    }
                }
                .background(marked.contains(i) ? Theme.attention.opacity(0.18) : .clear)
            }
        }
        .font(Font(Self.font))
        // One direction, whatever the system's: the command has no other.
        .environment(\.layoutDirection, .leftToRight)
        .frame(maxWidth: .infinity, alignment: .leading)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    }

    /// As many characters as fit; never fewer than the module can wrap to.
    static func columns(_ width: CGFloat) -> Int32 { max(MIN_COLUMNS, Int32(min(max(width, 0) / charWidth, 400))) }

    static func attributed(_ row: [ShownRun]) -> AttributedString {
        row.reduce(into: AttributedString()) { text, run in
            var part = AttributedString(run.text)
            switch run.kind {
            case .plain: break
            // Easily taken for the plain letter.
            case .letter: part.foregroundColor = Theme.info
            case .escape: part.foregroundColor = Theme.bad
            case .mark: part.foregroundColor = Theme.muted
            }
            text += part
        }
    }
}

/// A key's fingerprint in 16 groups of four, in four rows, for comparing by eye.
struct FingerprintView: View {
    let keyId: String

    var body: some View {
        let groups = fingerprintGroups(keyId: keyId)
        Grid(alignment: .leading, horizontalSpacing: 18, verticalSpacing: 6) {
            ForEach(0..<4, id: \.self) { row in
                GridRow { ForEach(groups.dropFirst(row * 4).prefix(4), id: \.self) { Text(verbatim: $0) } }
            }
        }
        .font(Font(NSFont(name: CommandText.font.fontName, size: 16) ?? CommandText.font))
        .textSelection(.enabled)
        .padding(12)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
    }
}
