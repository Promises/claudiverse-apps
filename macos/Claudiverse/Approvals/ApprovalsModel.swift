import ClaudiverseCore
import Foundation
import Observation

/**
 * The admin approvals on this Mac: reads the relay's lists, checks and judges
 * what is in them, and refuses. It never approves, and has no key that could.
 */
@MainActor
@Observable
final class ApprovalsModel {
    /// Everything the server lists, opened and judged, what waits first.
    private(set) var items: [ApprovalItem] = []
    /// Alarms of results whose request the server does not list, a blocked machine's for example.
    private(set) var loose: [Alarm] = []
    private(set) var hosts: [AdminHost] = []
    private(set) var offeredDevices: [OfferedDeviceKey] = []
    private(set) var pairings = ApprovalPairings()
    private(set) var refuseKey: RefuseKey?
    /// Why this Mac's own file or key cannot be used. Nothing is written over it.
    private(set) var problem: String?
    /// The last read failed: what is shown may be old, and something may be missing.
    private(set) var readFailed = false
    /// What went wrong with a refusal, by request hash.
    private(set) var errors: [String: String] = [:]
    private(set) var sending: Set<String> = []

    @ObservationIgnored private let client: ClaudiverseClient
    @ObservationIgnored private let store: ApprovalStore
    @ObservationIgnored private let clock: () -> Int64
    @ObservationIgnored private var rows: [Int64: RelayedRequest] = [:]
    @ObservationIgnored private var results: [RelayedResult] = []
    @ObservationIgnored private var readHistory = false
    /// Read all results again: at first, and after an error, which may have lost some.
    @ObservationIgnored private var resultsFromStart = true
    @ObservationIgnored private var usable = false
    /// Goes up at every sign-out: what was asked for before it is not kept.
    @ObservationIgnored private var session = 0
    @ObservationIgnored private var judging = 0
    @ObservationIgnored private var reading: Task<Void, Never>?
    @ObservationIgnored private var again = false

    init(client: ClaudiverseClient, store: ApprovalStore = ApprovalStore(), clock: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970) }) {
        self.client = client
        self.store = store
        self.clock = clock
        do {
            pairings = try store.load()
            usable = true
            refuseKey = try store.refuseKey()
        } catch { problem = error.localizedDescription }
    }

    /// Machines that offer the server another key than the one they were paired with.
    var changedKeys: [(machine: ApprovalPairings.Machine, offered: String)] {
        pairings.machines.compactMap { m in
            guard let key = hosts.first(where: { $0.id == m.hostId })?.publicKey, key != m.key else { return nil }
            return (m, key)
        }
    }

    // MARK: reading

    /**
     * Read again, and judge again. One read at a time: a result is handed out
     * once, so a read that is overtaken must not lose it. Whoever asks during a
     * read waits for the next one. Not the caller's own task, so that a window
     * that closes does not cut it off.
     */
    func refresh() async {
        if let reading {
            again = true
            return await reading.value
        }
        let asked = session
        let read = Task {
            repeat {
                again = false
                await self.read()
            } while again && asked == session
            if asked == session { reading = nil }
        }
        reading = read
        await read.value
    }

    /// The first time the server's whole 30 days, later its newest page.
    private func read() async {
        let asked = session
        var failed = false
        do {
            var page = try await client.api.adminRequests(all: true, before: nil, limit: 100)
            var fresh = page.requests
            while !readHistory, let older = page.older, fresh.count < 2_000 {
                page = try await client.api.adminRequests(all: true, before: older, limit: 100)
                fresh += page.requests
            }
            guard asked == session else { return }
            fresh.forEach { rows[$0.id] = $0 }
            readHistory = true
        } catch {
            if Task.isCancelled || error is CancellationError { return }
            failed = true
        }
        do {
            let new = try await client.approvals.takeResults(fromStart: resultsFromStart)
            guard asked == session else {
                resultsFromStart = true
                return
            }
            resultsFromStart = false
            // Only an exact repeat is one: a false result can look like the real one in everything but its signature.
            let known = Set(results.map { Self.exact($0) })
            results += new.filter { !known.contains(Self.exact($0)) }
        } catch {
            resultsFromStart = true
            if Task.isCancelled || error is CancellationError { return }
            failed = true
        }
        do {
            let all = try await client.api.adminHosts()
            guard asked == session else { return }
            hosts = all.hosts
            offeredDevices = all.devices
        } catch {
            if Task.isCancelled || error is CancellationError { return }
            failed = true
        }
        readFailed = failed
        await judge()
    }

    private nonisolated static func exact(_ r: RelayedResult) -> String { "\(r.hostId) \(r.requestHash) \(r.envelope)" }

    /// Judge what is known, as of now: time alone changes where a request stands.
    func judge() async {
        judging += 1
        let (rows, results, pairings, own, now, mine) = (Array(rows.values), results, pairings, pairings.ownKeys(refuseKey), clock(), judging)
        let judged = await Task.detached { () -> ([ApprovalItem], [Alarm]) in
            let items = rows.map { ApprovalItem.make($0, results: results, pairings: pairings, own: own, now: now) }
            var known = Set<String>()
            for i in items { if case .valid(let r, _, _) = i.content { known.insert(r.hash_) } }
            let keys = pairings.machineKeys
            let loose = results.filter { !known.contains($0.requestHash) }.compactMap { alarmWithoutRequest(result: $0.envelope, keys: keys, own: own, others: pairings.otherKeys, refused: pairings.refusals.mapValues(\.hostKeyId)) }
            return (ApprovalItem.ordered(items), loose)
        }.value
        guard mine == judging else { return }
        (items, loose) = judged
        // A refusal nobody confirmed: a report may have been missed, so read them all again next time.
        if items.contains(where: { if case .valid(_, _, let j) = $0.content, case .notConfirmed = onEnum(of: j.standing) { true } else { false } }) { resultsFromStart = true }
    }

    /// Sign-out: commands and scripts of this server are not kept for whoever signs in next. Pairings stay.
    func clear() {
        session += 1
        judging += 1
        reading?.cancel()
        reading = nil
        again = false
        rows = [:]
        results = []
        items = []
        loose = []
        hosts = []
        offeredDevices = []
        errors = [:]
        readHistory = false
        resultsFromStart = true
        readFailed = false
    }

    // MARK: refusing

    /// Refuse a request, or send the same refusal again when nobody confirmed it.
    func refuse(_ item: ApprovalItem) async {
        guard case .valid(let request, _, _) = item.content, item.replacedAt == nil, let key = refuseKey, usable, !sending.contains(request.hash_) else { return }
        let hash = request.hash_
        sending.insert(hash)
        defer { sending.remove(hash) }
        errors[hash] = nil
        do {
            var refusal: ApprovalPairings.Refusal
            // The very same answer again, unless this Mac has another key by now.
            if let given = pairings.refusals[hash], given.keyId == key.publicKey.id { refusal = given } else {
                refusal = ApprovalPairings.Refusal(answer: try key.refuse(request), keyId: key.publicKey.id, hostKeyId: request.hostKeyId, at: clock())
                // Kept before it is sent, so that a crash in between never looks like somebody else's refusal.
                try change { $0.refusals[hash] = refusal; $0.forgetOldRefusals(now: self.clock()) }
            }
            await judge()
            switch onEnum(of: try await client.approvals.deliver(request: item.row, hash: hash, answer: refusal.answer)) {
            case .said(let s):
                try change { $0.refusals[hash]?.code = s.code }
                if s.code != "accepted" { errors[hash] = ApprovalWording.refused(code: s.code) }
            case .notConfirmed: errors[hash] = ApprovalWording.notReached
            case .wrongHash: errors[hash] = ApprovalWording.wrongHash
            }
        } catch {
            errors[hash] = error.message
        }
        await judge()
    }

    /// Refuse, and hide the machine only once it has taken the refusal: a hidden request would take its error with it.
    func refuseAndHide(_ item: ApprovalItem, minutes: Int32) async {
        await refuse(item)
        guard case .valid(let request, _, _) = item.content, pairings.refusals[request.hash_]?.accepted == true else { return }
        do { try await block(hostId: item.row.hostId, minutes: minutes) } catch { errors[request.hash_] = "Refused, but not hidden: \(error.message)" }
    }

    /// Hide a machine's requests for some minutes; 0 lifts it.
    func block(hostId: Int64, minutes: Int32) async throws {
        _ = try await client.api.blockAdminHost(hostId: hostId, minutes: minutes)
        if minutes > 0 { rows = rows.filter { $0.value.hostId != hostId || $0.value.state != "open" } }
        await refresh()
    }

    // MARK: pairing

    /// Change what this Mac keeps: written first, shown after. Never over a file that could not be read.
    func change(_ edit: (inout ApprovalPairings) -> Void) throws {
        guard usable else { throw ApprovalStore.Failure.unreadable }
        var next = pairings
        edit(&next)
        try store.save(next)
        pairings = next
    }

    func makeRefuseKey() throws {
        guard usable else { throw ApprovalStore.Failure.unreadable }
        let key = try store.makeRefuseKey()
        // Its id is kept apart from it: without the key this Mac must still know what it refused itself.
        do { try change { $0.ownKeyIds.append(key.publicKey.id) } } catch {
            try? store.removeRefuseKey()
            throw error
        }
        refuseKey = key
        problem = nil
    }

    func removeRefuseKey() throws {
        try store.removeRefuseKey()
        refuseKey = nil
        problem = nil
    }

    func offerRefuseKey(name: String) async throws {
        guard let key = refuseKey else { return }
        offeredDevices = try await client.api.offerDeviceKey(publicKey: key.publicKey.base64, name: name)
    }
}
