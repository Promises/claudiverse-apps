package dev.claudiverse.app.watch

import dev.claudiverse.core.HumanRequest
import org.junit.Assert.assertEquals
import org.junit.Test

class RequestAlertTest {
    private fun request(seat: String) = HumanRequest(1, 2, seat, "Say yes to the upgrade", "Your bank asks you to", null, null)

    @Test
    fun aSeatSpeaksForItself() = assertEquals(
        RequestAlert("lorem-worker needs you", "Say yes to the upgrade", "Say yes to the upgrade\n\nYour bank asks you to"),
        requestAlert(request("lorem-worker")),
    )

    /** Found in review: a seat with the page's title could put its own words under "Approval needed". */
    @Test
    fun nothingASeatWroteStandsUnderApprovalNeeded() {
        val ours = "A machine asks to run a command as root."
        assertEquals(RequestAlert("Approval needed", ours, ours), requestAlert(request("admin-approvals")))
    }
}
