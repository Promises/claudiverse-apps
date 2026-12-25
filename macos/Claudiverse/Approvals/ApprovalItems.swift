import ClaudiverseCore
import Foundation

/// One request from the server's list, opened, checked and judged. Made anew each time it is shown.
struct ApprovalItem: Identifiable {
    enum Content {
        /// Signed by a paired machine: the only case in which anything of the request is shown.
        case valid(AdminRequest, machine: String, judgement: Judgement)
        /// Not from a paired machine, or signed with a key that was replaced before the request was made.
        case unpaired
        case forged
        case unreadable(String)
    }

    let row: RelayedRequest
    let content: Content
    /// The server lists it under another hash than its own: nothing can be sent for it.
    var wrongHash = false
    /// When the key that signed it was replaced: whoever has that key can have made it up, its report too.
    var replacedAt: Int64?

    var id: Int64 { row.id }

    var isOpen: Bool {
        switch content {
        case .valid(_, _, let j): if replacedAt == nil, case .open = onEnum(of: j.standing) { true } else { false }
        case .unpaired, .forged, .unreadable: row.state == "open"
        }
    }

    /// Something the operator must be told loudly.
    var isAlarming: Bool {
        switch content {
        case .valid(_, _, let j): wrongHash || j.alarms.contains(where: \.loud)
        case .forged: true
        case .unpaired, .unreadable: false
        }
    }

    static func make(_ row: RelayedRequest, results: [RelayedResult], pairings: ApprovalPairings, own: KeyIds, now: Int64) -> ApprovalItem {
        let keys = pairings.machineKeys
        switch onEnum(of: openRequestText(envelope: row.envelope, keys: keys)) {
        case .unknownKey: return ApprovalItem(row: row, content: .unpaired)
        case .badSignature: return ApprovalItem(row: row, content: .forged)
        case .unreadable(let u): return ApprovalItem(row: row, content: .unreadable(u.why))
        case .valid(let v):
            let request = v.request
            guard let (machine, replacedAt) = pairings.machine(signing: request.hostKeyId, created: request.created) else { return ApprovalItem(row: row, content: .unpaired) }
            let refusal = pairings.refusals[request.hash_]
            // By the hash alone, whichever machine sent it: judging is what tells them apart.
            let texts = results.filter { $0.requestHash == request.hash_ }.map(\.envelope)
            let judgement = judgeTexts(request: request, refused: refusal != nil, accepted: refusal?.accepted ?? false, results: texts, keys: keys,
                                       own: own, others: pairings.otherKeys, now: now)
            return ApprovalItem(row: row, content: .valid(request, machine: machine.name, judgement: judgement), wrongHash: row.hash_ != request.hash_, replacedAt: replacedAt)
        }
    }

    /// What waits first, then alarms, then the rest, each newest first.
    static func ordered(_ items: [ApprovalItem]) -> [ApprovalItem] {
        func rank(_ i: ApprovalItem) -> Int { i.isOpen ? 0 : i.isAlarming ? 1 : 2 }
        return items.sorted { (rank($0), -$0.row.id) < (rank($1), -$1.row.id) }
    }
}
