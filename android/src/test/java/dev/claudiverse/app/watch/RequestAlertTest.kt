package dev.claudiverse.app.watch

import dev.claudiverse.core.HumanRequest
import org.junit.Assert.assertEquals
import org.junit.Test

class RequestAlertTest {
    private fun request(seat: String, kind: String?) = HumanRequest(1, 2, seat, "Say yes to the upgrade", "Your bank asks you to", null, null, kind)

    @Test
    fun aSeatSpeaksForItself() = assertEquals(
        RequestAlert("lorem-worker needs you", "Say yes to the upgrade", "Say yes to the upgrade\n\nYour bank asks you to"),
        requestAlert(request("lorem-worker", "seat")),
    )

    /** The page's words are ours, and a seat with the page's name does not get them. */
    @Test
    fun onlyTheServersPageSaysApprovalNeeded() {
        val ours = "A machine asks to run a command as root."
        assertEquals(RequestAlert("Approval needed", ours, ours), requestAlert(request("admin-approvals", "admin_approvals")))
        for (kind in listOf("seat", null)) assertEquals("admin-approvals needs you", requestAlert(request("admin-approvals", kind)).title)
    }
}
