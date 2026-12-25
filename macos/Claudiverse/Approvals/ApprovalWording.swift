import ClaudiverseCore
import Foundation

/// Every text that warns or explains about admin approvals, in one place: the protocol can still change what must be said.
enum ApprovalWording {
    static let macCannotApprove = "This Mac cannot approve: seats run as the same user here. Decide on your phone."
    static let changeable = "can be changed after you approve"
    static let notChecked = ClaudiverseCore.NOT_CHECKED
    static let compare = "Compare all 16 groups with the machine's own screen, also after pasting. If one differs, stop."
    static func alreadyPaired(_ name: String) -> String { "This is the key \(name) is already paired with." }
    static func otherKeyForPaired(_ name: String) -> String { "\(name) is paired with another key. Unless you set it up anew yourself, somebody may be pretending to be it. If you did, use New Key… beside it." }
    static func replacedBefore(_ name: String) -> String { "This is a key of \(name) that you replaced. If it really is in use again, remove \(name) and pair it anew." }
    static let replacedKey = "Signed with a replaced key"
    /// What its report claims is named as a claim, and only when there is one.
    static func replaced(on date: String, _ standing: Standing) -> String {
        let text = "You replaced this key on \(date). Whoever has it can have made this up"
        return if case .over(let o) = onEnum(of: standing) { "\(text), and the report, which says: \(title(o.result))." } else { "\(text)." }
    }
    static let ownKey = "This is this Mac's own refuse key."
    static let setUpSafely = "Do this from an administrator account in which no seat runs. In a terminal that seats can reach, the password and what the screen shows can be faked."

    /// What an alarm says. Loud ones are shown above everything else about the request.
    static func text(_ alarm: Alarm) -> String {
        switch alarm {
        case .wrongMachine: "Another machine reported on this request. Its report does not count, but that machine may be taken over."
        case .refuseOnlyKeyApproved: "This was approved with a key that may only refuse. Any program near that key could have done it. Remove the key on the machine."
        case .notApprovedHere: "This was approved with this Mac's key, and this Mac never approves. Somebody else used it."
        case .unknownDevice: "This was decided by a device you have not told this Mac about. If it is not yours, somebody acted in your name."
        case .twoResults: "The machine sent two reports that say different things. Believe neither: look at the log on the machine."
        case .falseResult: "A false report came for this request, and no real one. Somebody spoke in the machine's name."
        case .falseResultToo: "A false report came as well. The real one is shown here."
        case .notRefusedHere: "This was refused with this Mac's key, but not from this app. A seat on this Mac can do that. Nothing ran."
        }
    }

    static let serverSaysOver = "The server says it has been answered or is over. No signed report has come yet, so that is not certain."
    static let notReached = "The machine did not confirm the refusal. Send it again, or leave it: a request nobody answers runs nothing."
    static let wrongHash = "The server lists this request under a wrong name, so nothing was sent. It ends by itself if nobody approves it."

    /// What the machine's code for a refusal means. The code is not signed.
    static func refused(code: String) -> String? {
        switch AnswerCode.companion.of(text: code) {
        case .accepted: nil
        case .notPending: "The machine says this is no longer open."
        case .unknownDevice: "The machine does not know this Mac's key. Enroll it there first."
        case .deviceExpired: "This Mac's key is past its end date on the machine."
        case .internal: "The machine could not read its list of devices."
        case .changeableNotConfirmed, .badSignature, .refuseOnly, .malformed: "The machine did not take the refusal (\(code))."
        }
    }

    static func changedKey(_ machine: String) -> String {
        "\(machine) offers another key than the one you paired. If you did not set it up again, somebody may be posing as it. Nothing was changed here."
    }

    static func loose(_ alarm: Alarm) -> String { "A report about a request that is not in the list: \(text(alarm))" }

    /// Where it stands, in a few words.
    static func title(_ standing: Standing) -> String {
        switch onEnum(of: standing) {
        case .open: "Waiting for an answer"
        case .timeOver: "Its time is over"
        case .sent(let s): s.accepted ? "Refused, not confirmed yet" : "Refusal sent, not confirmed"
        case .notConfirmed: "Not confirmed"
        case .over(let o): title(o.result)
        }
    }

    static func title(_ result: AdminResult) -> String {
        switch result.state {
        case .ran: result.timeLimit ? "Stopped at its time limit" : result.exitCode?.int32Value == 0 ? "Ran, exit code 0" : "Ran, exit code \(result.exitCode?.int32Value ?? -1)"
        case .refused: "Refused"
        case .expired: "Expired, nobody answered"
        case .withdrawn: "Withdrawn, the caller went away"
        case .blocked: "Approved, but the machine stopped it before it started"
        case .failed: "Approved, but it could not be started"
        }
    }

    /// The sentence under it, where a few words could be taken for more than is known.
    static func explanation(_ standing: Standing) -> String? {
        switch onEnum(of: standing) {
        case .timeOver: "No report came, so this Mac does not know whether it was decided on another device."
        case .notConfirmed: "No report that counts came, so it is not known what happened. It may have run. The log on the machine has the answer."
        case .over(let o): o.result.outputCap ? "There was more output than the caller got." : nil
        case .open, .sent: nil
        }
    }

    /// How long it took; nothing when the machine's clock went back meanwhile.
    static func duration(_ result: AdminResult) -> String? {
        guard let started = result.started?.int64Value, result.ended >= started else { return nil }
        let s = result.ended - started
        return s < 60 ? "\(s) s" : "\(s / 60) min \(s % 60) s"
    }
}
