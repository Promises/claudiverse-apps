import ClaudiverseCore
import XCTest
@testable import Claudiverse

/// The Pool screen's capacity bar: core's layout drawn as the web draws it, with the live week's figures.
final class CapacityBarTests: XCTestCase {
    private func account(_ label: String, _ paidBy: String, _ usd: Double?, _ method: String = "measured", units: Double = 5) -> CapacityAccount {
        CapacityAccount(label: label, paidBy: paidBy, capacityUsd: usd.map { KotlinDouble(value: $0) }, method: method,
                        planUnits: KotlinDouble(value: units), currentEstimate: false)
    }

    /// As the server had it on 19 Dec: work first, then the operator's own.
    private var week: WeekCapacity {
        WeekCapacity(accounts: [account("work", "work", 2767.02), account("work-2", "work", 2619.15, "plan"),
                                account("personal", "operator", 1272.36), account("temporary", "operator", 1272.85)])
    }

    private func summary(work: Double, other: Double) -> UsageSummary {
        UsageSummary(workUsd: work, otherUsd: other, totalUsd: work + other, apiKeysUsd: 0, projectedWorkUsd: nil)
    }

    /// Each account as wide as its capacity; the fill is work's use, then the rest, of all of it.
    func testWidthsFollowCapacity() {
        let layout = barLayout(capacity: week, summary: summary(work: 3931.61, other: 2000))
        let total = 2767.02 + 2619.15 + 1272.36 + 1272.85
        XCTAssertEqual(layout.segments.map(\.widthPct), [2767.02, 2619.15, 1272.36, 1272.85].map { $0 / total * 100 }, accuracy: 1e-9)
        XCTAssertEqual(layout.workPct, 3931.61 / total * 100, accuracy: 1e-9)
        XCTAssertEqual(layout.otherPct, 2000 / total * 100, accuracy: 1e-9)
        XCTAssertEqual(layout.segments.map(\.name), ["WORK", "WORK 2", "PERSONAL", "TEMPORARY"])
        XCTAssertEqual(layout.segments[1].hint, "$2,619 · by plan")
    }

    /// "Work went … into your own subscriptions" only once work passes the work subscriptions' capacity.
    func testWorkOverOnlyPastWorkCapacity() {
        XCTAssertNil(workOverSentence(layout: barLayout(capacity: week, summary: summary(work: 3931.61, other: 4484.09))))
        let over = barLayout(capacity: week, summary: summary(work: 6000, other: 0))
        XCTAssertEqual(workOverSentence(layout: over), "Work went $614 into your own subscriptions")
        XCTAssertEqual(workCapacitySentence(layout: over, summary: summary(work: 6000, other: 0)),
                       "Work used $6,000 of the work subscriptions' $5,386 (111%)")
    }

    /// Dividers where accounts meet, the heavy one where the operator's own begin.
    func testDividersMarkWhereTheOperatorsOwnBegin() {
        let segments = barLayout(capacity: week, summary: summary(work: 0, other: 0)).segments
        let d = CapacityBar.dividers(segments)
        XCTAssertEqual(d.map(\.operatorStart), [false, true, false])
        XCTAssertEqual(d[1].at, segments[0].widthPct + segments[1].widthPct, accuracy: 1e-9)
    }

    /// With no dollars known, segments are drawn by plan, hatched, and there is no sentence.
    func testUnknownCapacityIsDrawnByPlanHatched() {
        let unknown = WeekCapacity(accounts: [account("work", "work", nil, "unknown", units: 10), account("personal", "operator", nil, "unknown", units: 5)])
        let layout = barLayout(capacity: unknown, summary: summary(work: 100, other: 0))
        XCTAssertFalse(layout.scaled)
        XCTAssertEqual(CapacityBar.hatchedSpans(layout.segments).map(\.width), [200.0 / 3, 100.0 / 3], accuracy: 1e-9)
        XCTAssertNil(workCapacitySentence(layout: layout, summary: summary(work: 100, other: 0)))
    }
}

private func XCTAssertEqual(_ a: [Double], _ b: [Double], accuracy: Double, file: StaticString = #filePath, line: UInt = #line) {
    XCTAssertEqual(a.count, b.count, file: file, line: line)
    for (x, y) in zip(a, b) { XCTAssertEqual(x, y, accuracy: accuracy, file: file, line: line) }
}
