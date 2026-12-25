import ClaudiverseCore
import CryptoKit
import XCTest
@testable import Claudiverse

/// Admin approvals from the relay to the screen: what is believed, what is an alarm, and that this Mac can only refuse.
@MainActor
final class ApprovalsModelTests: XCTestCase {
    private let relay = FakeRelay()
    private let machine = TestMachine(), other = TestMachine(), stranger = TestMachine()
    private let phone = P256.Signing.PrivateKey()
    private var phoneId: String { TestMachine.hash(phone.publicKey.derRepresentation) }
    private let start: Int64 = 1_800_000_000
    private var now: Int64 = 1_800_000_100
    private var folder: URL!

    override func setUp() async throws { folder = FileManager.default.temporaryDirectory.appendingPathComponent("lorem-\(UUID().uuidString)") }
    override func tearDown() async throws { try? FileManager.default.removeItem(at: folder) }

    private func model(paired: Bool = true, key: Bool = true) throws -> ApprovalsModel {
        let url = relay.url
        let m = ApprovalsModel(client: ClaudiverseClient(access: { ServerAccess(baseUrl: url, token: "lorem") }, outboxStore: NoOutbox()), store: ApprovalStore(folder: folder), clock: { [unowned self] in self.now })
        if paired {
            try m.change {
                $0.pair(name: "Lorem box", key: machine.spki, hostId: 3, now: start)
                $0.pair(name: "Ipsum box", key: other.spki, hostId: 4, now: start)
                $0.devices = [.init(name: "phone", key: phone.publicKey.derRepresentation.base64EncodedString(), canApprove: true)]
            }
        }
        if key { try m.makeRefuseKey() }
        return m
    }

    /// Signed and listed; its hash.
    @discardableResult
    private func ask(_ payload: String, by m: TestMachine? = nil, as id: String? = nil, host: Int = 3) -> String {
        relay.add(request: (m ?? machine).seal(payload, "request", as: id), hash: TestMachine.hash(payload), host: host)
        return TestMachine.hash(payload)
    }

    private func standing(_ item: ApprovalItem) -> String {
        guard case .valid(_, let name, let j) = item.content else { return "\(item.content)".components(separatedBy: "(")[0] }
        return ([name, ApprovalWording.title(j.standing)] + j.alarms.map { $0.loud ? "ALARM \($0)" : "note \($0)" }).joined(separator: ", ")
    }

    func testOnlyWhatAPairedMachineSignedIsShown() async throws {
        let m = try model()
        ask(machine.request(created: start))
        ask(stranger.request(created: start), by: stranger)
        ask(machine.request(created: start), by: stranger, as: machine.id)
        relay.add(request: "", hash: "ab")
        await m.refresh()
        XCTAssertEqual(Set(m.items.map(standing)), ["Lorem box, Waiting for an answer", "unpaired", "forged", "unreadable"])
        XCTAssertEqual(m.items.filter(\.isAlarming).map(standing), ["forged"])
        folder = folder.appendingPathComponent("another-mac")
        let unpaired = try model(paired: false)
        await unpaired.refresh()
        XCTAssertTrue(unpaired.items.allSatisfy { if case .valid = $0.content { false } else { true } }, "nothing is shown before pairing")
    }

    /// Done only by the word of the machine that asked, in whichever order things come.
    func testWhatCountsAsDone() async throws {
        let m = try model()
        let h = ask(machine.request(created: start))
        let ran = machine.result(h, "ran", "approve", device: phoneId, code: 0, started: start + 50, ended: start + 60)
        relay.add(result: stranger.seal(ran, "result", as: machine.id), hash: h)
        await m.refresh()
        XCTAssertEqual(m.items.map(standing), ["Lorem box, Waiting for an answer, ALARM falseResult"])
        relay.add(result: other.seal(other.result(h, "ran", "approve", device: phoneId, code: 0, started: start + 50, ended: start + 60), "result"), hash: h, host: 4)
        await m.refresh()
        XCTAssertTrue(standing(m.items[0]).contains("ALARM wrongMachine"), standing(m.items[0]))
        XCTAssertTrue(standing(m.items[0]).contains("Waiting"), standing(m.items[0]))
        relay.add(result: machine.seal(ran, "result"), hash: h)
        await m.refresh()
        XCTAssertTrue(standing(m.items[0]).hasPrefix("Lorem box, Ran, exit code 0, ALARM wrongMachine"), standing(m.items[0]))
        XCTAssertTrue(standing(m.items[0]).contains("note falseResultToo"), standing(m.items[0]))
    }

    func testAnApprovalByAnUnknownDeviceIsLoud() async throws {
        let m = try model()
        let h = ask(machine.request(created: start))
        relay.add(result: machine.seal(machine.result(h, "ran", "approve", device: stranger.id, code: 0, started: start + 1, ended: start + 2), "result"), hash: h)
        await m.refresh()
        XCTAssertEqual(m.items.map(standing), ["Lorem box, Ran, exit code 0, ALARM unknownDevice"])
        XCTAssertEqual(ApprovalCard.color(m.items[0]), Theme.bad, "never green under an alarm")
    }

    /// The refusal the machine gets is for this request, by this Mac's key, and says refuse. It is kept before it is sent.
    func testRefusing() async throws {
        let m = try model()
        let h = ask(machine.request(created: start))
        await m.refresh()
        relay.answerWith("unknown_device")
        await m.refuse(m.items[0])
        XCTAssertEqual(relay.sent.count, 1)
        XCTAssertEqual(relay.sent[0].host, "3")
        XCTAssertEqual(relay.sent[0].hash, h)
        let envelope = try JSONSerialization.jsonObject(with: Data(relay.sent[0].text.utf8)) as! [String: Any]
        let payload = Data(base64Encoded: envelope["payload"] as! String)!
        let own = try XCTUnwrap(m.refuseKey).publicKey
        XCTAssertEqual(String(decoding: payload, as: UTF8.self), #"{"v":1,"type":"answer","request_sha256":"\#(h)","decision":"refuse","confirmed":[],"device_key_id":"\#(own.id)"}"#)
        let public_ = try P256.Signing.PublicKey(derRepresentation: Data(base64Encoded: own.base64)!)
        XCTAssertTrue(public_.isValidSignature(try .init(derRepresentation: Data(base64Encoded: envelope["signature"] as! String)!), for: Data("cv-admin/v1/answer\0".utf8) + payload))
        XCTAssertEqual(m.errors[h], "The machine does not know this Mac's key. Enroll it there first.")
        XCTAssertEqual(m.items.map(standing), ["Lorem box, Refusal sent, not confirmed"])
        // Sent again: the very same answer, also by the app started anew.
        relay.answerWith("accepted")
        let again = try model(paired: false)
        await again.refresh()
        await again.refuse(again.items[0])
        XCTAssertEqual(relay.sent[1].text, relay.sent[0].text)
        XCTAssertEqual(again.items.map(standing), ["Lorem box, Refused, not confirmed yet"])
        // No report ever: not known, for good.
        now = start + 5_000
        await again.judge()
        XCTAssertEqual(again.items.map(standing), ["Lorem box, Not confirmed"])
        relay.add(result: machine.seal(machine.result(h, "refused", "refuse", device: own.id, ended: start + 200), "result"), hash: h)
        await again.refresh()
        XCTAssertEqual(again.items.map(standing), ["Lorem box, Refused"], "our own refusal is no alarm")
    }

    func testNothingIsSentUnderAnotherHash() async throws {
        let m = try model()
        relay.add(request: machine.seal(machine.request(created: start), "request"), hash: String(repeating: "ab", count: 32))
        await m.refresh()
        XCTAssertTrue(m.items[0].wrongHash && m.items[0].isAlarming)
        await m.refuse(m.items[0])
        XCTAssertEqual(relay.sent.count, 0)
    }

    /// A machine paired again: its old key reads what it signed before, and nothing after.
    func testAnOldKeyIsForOldRequestsOnly() async throws {
        let m = try model()
        try m.change { $0.pair(name: "Lorem box", key: stranger.spki, hostId: 3, replacing: machine.spki, now: start + 50) }
        ask(machine.request(created: start))
        ask(machine.request(created: start + 60))
        ask(stranger.request(created: start + 60), by: stranger)
        await m.refresh()
        XCTAssertEqual(m.items.map(standing).sorted(), ["Lorem box, Waiting for an answer", "Lorem box, Waiting for an answer", "unpaired"])
        let old = try XCTUnwrap(m.items.first { $0.replacedAt != nil })
        XCTAssertFalse(old.isOpen, "its holder can write any time into it")
        await m.refuse(old)
        XCTAssertEqual(relay.sent.count, 0)
        // Nor does a report signed with it make anything look done.
        let h = ask(machine.request(why: "made up later", created: start + 1))
        relay.add(result: machine.seal(machine.result(h, "ran", "approve", device: phoneId, code: 0, started: start + 2, ended: start + 3), "result"), hash: h)
        await m.refresh()
        let made = try XCTUnwrap(m.items.first { standing($0).contains("Ran") })
        XCTAssertNotNil(made.replacedAt)
        XCTAssertEqual(ApprovalCard.color(made), Theme.muted)
        func notice(_ i: ApprovalItem) -> String { if case .valid(_, _, let j) = i.content { ApprovalWording.replaced(on: "1 Jan", j.standing) } else { "" } }
        XCTAssertEqual(notice(made), "You replaced this key on 1 Jan. Whoever has it can have made this up, and the report, which says: Ran, exit code 0.")
        XCTAssertEqual(notice(old), "You replaced this key on 1 Jan. Whoever has it can have made this up.", "no report, so none is spoken of")
        XCTAssertEqual(m.pairings.objection(toMachine: machine.spki, hostId: nil), ApprovalWording.replacedBefore("Lorem box"))
        relay.add(host: 3, name: "lorem", key: machine.spki)
        await m.refresh()
        XCTAssertEqual(m.changedKeys.map(\.machine.name), ["Lorem box"], "another key than the paired one is offered")
    }

    /// A second key for a paired machine comes in only through "New Key…" beside it.
    func testAPairedMachinesOtherKeyIsNotTakenAsANewMachine() throws {
        let p = try model().pairings
        XCTAssertNil(p.objection(toMachine: stranger.spki, hostId: 9))
        XCTAssertNil(p.objection(toMachine: stranger.spki, hostId: nil))
        XCTAssertEqual(p.objection(toMachine: stranger.spki, hostId: 3), ApprovalWording.otherKeyForPaired("Lorem box"))
        XCTAssertNil(p.objection(toMachine: stranger.spki, hostId: 3, replacing: machine.spki))
        XCTAssertEqual(p.objection(toMachine: other.spki, hostId: 3, replacing: machine.spki), ApprovalWording.alreadyPaired("Ipsum box"))
    }

    /// The window and the server's event both ask for a read; a result is handed out once.
    func testOverlappingReadsLoseNothing() async throws {
        let m = try model()
        let h = ask(machine.request(created: start))
        await m.refresh()
        relay.add(result: machine.seal(machine.result(h, "ran", "approve", device: stranger.id, code: 0, started: start + 1, ended: start + 2), "result"), hash: h)
        relay.resultsTake(0.4)
        async let first: Void = m.refresh()
        try await Task.sleep(for: .milliseconds(150))
        await m.refresh()
        await first
        XCTAssertEqual(m.items.map(standing), ["Lorem box, Ran, exit code 0, ALARM unknownDevice"])
        // Nor does a sign-out in the middle keep anything, or hide what comes after it.
        relay.add(result: machine.seal("{}", "result"), hash: h)
        let cut = Task { await m.refresh() }
        try await Task.sleep(for: .milliseconds(150))
        m.clear()
        await cut.value
        XCTAssertTrue(m.items.isEmpty)
        relay.resultsTake(0)
        await m.refresh()
        XCTAssertTrue(m.items.map(standing)[0].contains("ALARM unknownDevice"), "\(m.items.map(standing))")
    }

    /// Hidden only once the machine took the refusal, and its report is then no news.
    func testRefusingAndHiding() async throws {
        let m = try model()
        let h = ask(machine.request(created: start))
        await m.refresh()
        relay.answerWith("unknown_device")
        await m.refuseAndHide(m.items[0], minutes: 60)
        XCTAssertFalse(relay.asked.contains { $0.contains("/block") })
        let still = try XCTUnwrap(m.items.first)
        XCTAssertNotNil(m.errors[h])
        relay.answerWith("accepted")
        await m.refuseAndHide(still, minutes: 60)
        XCTAssertTrue(relay.asked.contains("POST /api/admin_hosts/3/block"))
        XCTAssertTrue(m.items.isEmpty)
        relay.add(result: machine.seal(machine.result(h, "refused", "refuse", device: m.refuseKey!.publicKey.id, ended: start + 200), "result"), hash: h)
        await m.refresh()
        XCTAssertEqual(m.loose, [])
        relay.add(result: machine.seal(machine.result(String(repeating: "cd", count: 32), "refused", "refuse", device: m.refuseKey!.publicKey.id, ended: start + 200), "result"), hash: "cd")
        await m.refresh()
        XCTAssertEqual(m.loose, [.notRefusedHere], "one this app did not give is still told")
    }

    /// A lost or replaced refuse key: refused anew with the new one, and the old one's refusals stay this Mac's.
    func testAnotherRefuseKey() async throws {
        let m = try model()
        let h = ask(machine.request(created: start))
        await m.refresh()
        relay.answerWith("unknown_device")
        await m.refuse(m.items[0])
        let first = try XCTUnwrap(m.refuseKey).publicKey.id
        try Data("lorem".utf8).write(to: folder.appendingPathComponent("refuse.key"))
        let moved = try model(paired: false, key: false)
        XCTAssertNil(moved.refuseKey)
        XCTAssertNotNil(moved.problem)
        relay.add(result: machine.seal(machine.result(h, "refused", "refuse", device: first, ended: start + 200), "result"), hash: h)
        await moved.refresh()
        XCTAssertEqual(moved.items.map(standing), ["Lorem box, Refused"], "no unknown device")
        try moved.removeRefuseKey()
        try moved.makeRefuseKey()
        let second = try XCTUnwrap(moved.refuseKey).publicKey.id
        await moved.refuse(moved.items[0])
        XCTAssertTrue(relay.sent[0].text.contains(first))
        XCTAssertTrue(relay.sent[1].text.contains(second), "signed anew")
        await moved.judge()
        XCTAssertEqual(moved.items.map(standing), ["Lorem box, Refused"])
    }

    func testAFailedReadIsNotNothing() async throws {
        let m = try model()
        relay.fail(true)
        await m.refresh()
        XCTAssertTrue(m.readFailed)
        relay.fail(false)
        for i in 0..<230 {
            ask(machine.request(created: start + Int64(i % 90)))
            if i == 200 { relay.addOddRequest() }
        }
        await m.refresh()
        XCTAssertFalse(m.readFailed)
        XCTAssertEqual(m.items.count, 230, "every page the first time")
        // Another server after a sign-out: nothing of the first one is left, and its few results are read.
        m.clear()
        XCTAssertTrue(m.items.isEmpty)
    }

    /// A file that cannot be read is said so and left alone: starting over would drop the pairings in silence.
    func testABrokenFileIsNotWrittenOver() throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appendingPathComponent("approvals.json")
        try Data("{ lorem".utf8).write(to: file)
        let m = try model(paired: false, key: false)
        XCTAssertNotNil(m.problem)
        XCTAssertThrowsError(try m.change { $0.pair(name: "x", key: machine.spki, hostId: nil, now: 0) })
        XCTAssertEqual(try String(contentsOf: file, encoding: .utf8), "{ lorem")
    }

    /// The file as the first release writes it. When this fails, every paired Mac would lose its pairings: keep reading it.
    func testTheFirstFormatStaysReadable() throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appendingPathComponent("approvals.json")
        let first = #"{"version":1,"machines":[{"name":"Lorem box","key":"k","oldKeys":[{"key":"o","until":5}],"hostId":3}],"devices":[{"name":"phone","key":"p","canApprove":true}],"refusals":{"ab":{"answer":"a","keyId":"i","hostKeyId":"h","at":7,"code":"accepted"}},"ownKeyIds":["i"]}"#
        try Data(first.utf8).write(to: file)
        let p = try ApprovalStore(folder: folder).load()
        XCTAssertEqual(p, ApprovalPairings(machines: [.init(name: "Lorem box", key: "k", oldKeys: [.init(key: "o", until: 5)], hostId: 3)], devices: [.init(name: "phone", key: "p", canApprove: true)],
                                           refusals: ["ab": .init(answer: "a", keyId: "i", hostKeyId: "h", at: 7, code: "accepted")], ownKeyIds: ["i"]))
        // A later app's file is neither used nor written over.
        let later = first.replacingOccurrences(of: #""version":1"#, with: #""version":2,"lorem":1"#)
        try Data(later.utf8).write(to: file)
        let m = try model(paired: false, key: false)
        XCTAssertNotNil(m.problem)
        XCTAssertThrowsError(try m.change { $0.devices = [] })
        XCTAssertEqual(try String(contentsOf: file, encoding: .utf8), later)
    }

    func testFilesAreForTheOperatorOnly() throws {
        _ = try model()
        for name in ["approvals.json", "refuse.key"] {
            let mode = try FileManager.default.attributesOfItem(atPath: folder.appendingPathComponent(name).path)[.posixPermissions] as? Int
            XCTAssertEqual(mode, 0o600, name)
        }
    }

    func testPairingTexts() {
        XCTAssertEqual(AddKeyView.key(in: " cv-admin-host:1:MFkw\n", isMachine: true), "MFkw")
        XCTAssertEqual(ApprovalPairingView.keyName("Lorem's MacBook Pro"), "Lorem-s-MacBook-Pro-refuse")
        XCTAssertEqual(ApprovalPairingView.keyName("æøå"), "mac-refuse")
        XCTAssertLessThanOrEqual(ApprovalPairingView.keyName(String(repeating: "a", count: 90)).count, 40)
        XCTAssertTrue(ApprovalPairingView.enrollLine(name: "x-refuse", key: "K").contains(" --refuse-only "))
    }
}

private extension TestMachine {
    static func hash(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
}

final class NoOutbox: OutboxStore {
    func load() -> String? { nil }
    func save(json: String) {}
}
