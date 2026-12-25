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
}
