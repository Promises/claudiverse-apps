package dev.claudiverse.app.watch

import dev.claudiverse.core.HumanRequest
import dev.claudiverse.core.isAdminApprovals

/** What the notification of a request says: [text] on one line, [full] when it is opened out. */
data class RequestAlert(val title: String, val text: String, val full: String)

/**
 * A seat's request in its own words; the server's page for approvals in ours
 * only, whatever came with it: this stands on the lock screen.
 */
fun requestAlert(r: HumanRequest): RequestAlert =
    if (r.isAdminApprovals) RequestAlert("Approval needed", APPROVAL_TEXT, APPROVAL_TEXT)
    else RequestAlert("${r.seatTitle} needs you", r.summary, listOfNotNull(r.summary, r.detail).joinToString("\n\n"))

private const val APPROVAL_TEXT = "A machine asks to run a command as root."
