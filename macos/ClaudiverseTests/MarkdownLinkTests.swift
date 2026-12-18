import Foundation
import XCTest
@testable import Claudiverse

/// Bare links in a message: the link opens the URL as written, and Markdown around it still formats.
final class MarkdownLinkTests: XCTestCase {
    private func links(_ s: AttributedString) -> [String] { s.runs.compactMap { $0.link?.absoluteString } }

    /// A bold link (as Claude writes "**https://…**") is bold and opens the URL without the asterisks; none show.
    func testABoldLinkIsBoldAndOpensTheRightPage() {
        let url = "https://www.npmjs.com/login?next=/login/cli/8605-ipsum"
        let s = MarkdownText.inline("Open **\(url)** to log in")
        XCTAssertEqual(links(s), [url])
        XCTAssertEqual(String(s.characters), "Open \(url) to log in", "no asterisks left over")
        let linkRun = s.runs.first { $0.link != nil }
        XCTAssertEqual(linkRun?.inlinePresentationIntent?.contains(.stronglyEmphasized), true)
    }

    func testItalicAndPunctuationAroundALink() {
        XCTAssertEqual(links(MarkdownText.inline("*https://x.y/a*")), ["https://x.y/a"])
        XCTAssertEqual(links(MarkdownText.inline("See https://x.y/a.")), ["https://x.y/a"])
        XCTAssertEqual(links(MarkdownText.inline("[docs](https://x.y/a)")), ["https://x.y/a"], "a Markdown link as written")
    }
}
