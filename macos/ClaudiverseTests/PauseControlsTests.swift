import ClaudiverseCore
import XCTest
@testable import Claudiverse

/// Fleet and seat pause on the Mac: what the rows say, and that a seat held only by its fleet has no Resume of its own.
final class PauseControlsTests: XCTestCase {
    private func seat(paused: Bool, reason: String?, fleet: String?) -> Seat {
        Seat(id: 7, title: "lorem-w1", displayTitle: nil, status: "running", activity: "idle", type: nil, model: nil, lastActivityAt: nil,
             host: nil, fleet: fleet, origin: "manual", canNotify: false, workingDirectory: nil, insertedAt: nil, mode: nil,
             claudeSessionId: nil, clientVersion: nil, conversationId: nil, access: nil, accessExplicit: false, notifyGrant: nil,
             notifyUntil: nil, profileId: nil, isProtected: false, backgroundRunning: 0,
             paused: paused, pausedReason: reason, pausedSince: nil, pausedFleet: reason == "fleet" ? fleet : nil, kind: nil)
    }

    func testAFleetRowCountsItsSeatsAndSlots() {
        XCTAssertEqual(FleetPauseRow.seatCount(seats: 1, slots: 0), "1 seat")
        XCTAssertEqual(FleetPauseRow.seatCount(seats: 3, slots: 2), "3 seats · 2 runner slots")
        XCTAssertEqual(FleetPauseRow.seatCount(seats: 0, slots: 1), "0 seats · 1 runner slot")
    }

    /// Paused through its fleet: the badge names the fleet, and only the fleet resumes it. Its own pause: its own Resume.
    func testOnlyTheFleetResumesASeatItHolds() {
        let held = seat(paused: true, reason: "fleet", fleet: "ipsum")
        XCTAssertTrue(held.pausedByFleetOnly)
        XCTAssertFalse(held.canTogglePause)
        XCTAssertEqual(pauseLabel(seat: held), "Paused (fleet ipsum)")
        let own = seat(paused: true, reason: "seat", fleet: "ipsum")
        XCTAssertTrue(own.canTogglePause)
        XCTAssertEqual(pauseLabel(seat: own), "Paused")
        XCTAssertNil(pauseLabel(seat: seat(paused: false, reason: nil, fleet: "ipsum")))
        XCTAssertTrue(seat(paused: false, reason: nil, fleet: "ipsum").canTogglePause)
    }
}
