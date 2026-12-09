import XCTest
@testable import Claudiverse

/// Chart labels never overprint: line ends spread apart, labels above the plot in rows.
final class ChartLabelsTests: XCTestCase {
    /// Two lines ending at the same height (personal and temporary at 99%) get labels a gap apart; one alone stays put.
    func testLineEndsSpreadApart() {
        let out = ChartLabels.spread([20, 20, 120], gap: 15, in: 6...194)
        XCTAssertEqual(abs(out[0] - out[1]), 15, accuracy: 0.001)
        XCTAssertEqual(out[2], 120, "one alone keeps its place")
        XCTAssertEqual(ChartLabels.spread([50], gap: 15, in: 6...194), [50])
    }

    /// Near an edge they spread inward, and keep their order top to bottom.
    func testAtTheEdgeTheySpreadInward() {
        let out = ChartLabels.spread([7, 6, 8], gap: 15, in: 6...194)
        XCTAssertEqual(out.sorted(), [6, 21, 36])
        XCTAssertEqual(out[1], 6, "the topmost point keeps the top label")
        let bottom = ChartLabels.spread([194, 193], gap: 15, in: 6...194)
        XCTAssertEqual(bottom.sorted(), [179, 194])
    }

    /// With no room for the gap, they share what there is evenly rather than leave the plot.
    func testTooManyShareTheRoom() {
        let out = ChartLabels.spread([10, 10, 10, 10], gap: 15, in: 0...30)
        XCTAssertEqual(out.sorted(), [0, 10, 20, 30])
    }

    /// Resets apart share a row; two close together take two.
    func testResetLabelsTakeRowsOnlyWhenTheyClash() {
        XCTAssertEqual(ChartLabels.rows([10...80, 300...370, 330...400], gap: 8), [0, 0, 1])
        XCTAssertEqual(ChartLabels.rows([10...80, 85...150], gap: 8), [0, 1], "closer than the gap")
        XCTAssertEqual(ChartLabels.rows([10...80, 90...150], gap: 8), [0, 0])
    }

    /// A reset label ends at its rule, or starts at the plot's edge when it would run past it.
    func testAResetLabelEndsAtItsRule() {
        let s = ChartLabels.resetSpan(text: "personal resets", at: 400, from: 30)
        XCTAssertEqual(s.upperBound, 397, accuracy: 0.5)
        XCTAssertGreaterThan(s.upperBound - s.lowerBound, 40)
        XCTAssertEqual(ChartLabels.resetSpan(text: "personal resets", at: 35, from: 30).lowerBound, 30)
    }
}
