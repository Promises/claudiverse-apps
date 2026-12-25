import ClaudiverseCore
import XCTest
@testable import Claudiverse

/// The server's page for admin approvals hangs on a session that is no seat: it must not show as one that asks.
final class ApprovalsPageTests: XCTestCase {
    private func request(_ id: Int64, _ title: String, kind: String? = nil) -> HumanRequest {
        HumanRequest(id: id, sessionId: id * 10, seatTitle: title, summary: "lorem", detail: nil, insertedAt: nil, updatedAt: nil, kind: kind)
    }

    func testThePageIsNoSeatThatAsks() {
        let (seats, page) = AppModel.split([request(1, "admin-approvals", kind: "seat"), request(2, "lorem", kind: "admin_approvals"), request(3, "ipsum-seat")])
        XCTAssertEqual(Set(seats.keys), [10, 30], "by the server's mark, not by a title any seat could take")
        XCTAssertEqual(page?.id, 2)
        XCTAssertNil(AppModel.split([request(1, "lorem-seat")]).approvals)
    }

    /// By the server's word: how long ago it asked and what is left, and nothing else about it.
    func testARowSaysOnlyWhenAndHowLong() {
        let r = RelayedRequest(id: 1, hostId: 2, hash: "ab", state: "open", receivedAt: "2026-12-25T10:00:00Z",
                               expiresAt: "2026-12-25T10:10:00Z", changedAt: nil, envelope: "lorem-secret")
        let text = ApprovalsList.detail(r, now: 1_798_193_000_000)
        XCTAssertTrue(text.hasPrefix("Asked "), text)
        XCTAssertTrue(text.hasSuffix(" min left") || text.hasSuffix("its time is over"), text)
        XCTAssertFalse(text.contains("lorem"))
    }
}
