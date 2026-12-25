import ClaudiverseCore
import CryptoKit
import Foundation
import Network
@testable import Claudiverse

/// A machine with an admin helper, or whoever pretends to be one: signs what it is told to.
struct TestMachine {
    let key = P256.Signing.PrivateKey()
    var spki: String { key.publicKey.derRepresentation.base64EncodedString() }
    var id: String { SHA256.hash(data: key.publicKey.derRepresentation).map { String(format: "%02x", $0) }.joined() }

    /// An envelope as the protocol has it. [as] puts another key id on it.
    func seal(_ payload: String, _ kind: String, as id: String? = nil) -> String {
        let signature = try! key.signature(for: Data("cv-admin/v1/\(kind)\0".utf8) + Data(payload.utf8)).derRepresentation.base64EncodedString()
        return #"{"v":1,"payload":"\#(Data(payload.utf8).base64EncodedString())","key_id":"\#(id ?? self.id)","signature":"\#(signature)"}"#
    }

    static func hash(_ payload: String) -> String { SHA256.hash(data: Data(payload.utf8)).map { String(format: "%02x", $0) }.joined() }

    func request(argv: [String] = ["systemctl", "restart", "lorem"], script: String? = nil, changeable: [(Int, String)] = [], why: String = "The service hangs.", created: Int64) -> String {
        func q(_ s: String) -> String { String(decoding: try! JSONSerialization.data(withJSONObject: s, options: [.fragmentsAllowed, .withoutEscapingSlashes]), as: UTF8.self) }
        let files = script.map { #"{"path":\#(q(argv[1])),"sha256":"\#(Self.hash($0))","text":\#(q($0))}"# } ?? ""
        let change = changeable.map { #"{"index":\#($0.0),"path":\#(q($0.1))}"# }.joined(separator: ",")
        return #"{"v":1,"type":"request","host":"claims-to-be","host_key_id":"\#(id)","nonce":"\#(Self.hash(UUID().uuidString))","exe":"/usr/bin/lorem","argv":[\#(argv.map(q).joined(separator: ","))],"cwd":"/","files":[\#(files)],"changeable":[\#(change)],"why":\#(q(why)),"seat":"ipsum","caller":{"uid":501,"pid":4242,"process":"cv-admin"},"timeout_s":60,"no_output":false,"created":\#(created),"expires":\#(created + 600)}"#
    }

    func result(_ hash: String, _ state: String, _ decision: String, device: String, code: Int = 256, started: Int64 = 0, ended: Int64) -> String {
        #"{"v":1,"type":"result","host_key_id":"\#(id)","request_sha256":"\#(hash)","state":"\#(state)","decision":"\#(decision)","device_key_id":"\#(device)","exit_code":\#(code),"time_limit":false,"output_cap":false,"started":\#(started),"ended":\#(ended)}"#
    }
}

/// The server's relay of admin approvals, as docs/reference/server/admin-approvals.md has it, on a port of this Mac's loopback.
final class FakeRelay: @unchecked Sendable {
    private let listener = try! NWListener(using: .tcp, on: .any)
    private let queue = DispatchQueue(label: "fake-relay")
    private var requests: [[String: Any]] = [], results: [[String: Any]] = [], hosts: [[String: Any]] = []
    /// Answers as they came: host id, hash, text.
    private(set) var answers: [(host: String, hash: String, text: String)] = []
    private(set) var paths: [String] = []
    private var code = "accepted"
    private var broken = false
    /// How long a list of results takes, in seconds.
    private var slow = 0.0

    init() {
        listener.newConnectionHandler = { [weak self] c in
            c.start(queue: self?.queue ?? .main)
            self?.read(c, Data())
        }
        let ready = DispatchSemaphore(value: 0)
        listener.stateUpdateHandler = { if case .ready = $0 { ready.signal() } }
        listener.start(queue: queue)
        ready.wait()
    }

    deinit { listener.cancel() }

    var url: String { "http://127.0.0.1:\(listener.port!.rawValue)" }

    func set(_ edit: @escaping (FakeRelay) -> Void) { queue.sync { edit(self) } }
    func add(request envelope: String, hash: String, host: Int = 3, state: String = "open") {
        set { r in r.requests.insert(["id": r.requests.count + 1, "host_id": host, "hash": hash, "state": state, "received_at": "2026-12-25T10:00:00Z", "expires_at": "2026-12-25T10:10:00Z", "changed_at": NSNull(), "envelope": envelope], at: 0) }
    }
    /// A row of a kind the app does not know.
    func addOddRequest() { set { r in r.requests.insert(["id": r.requests.count + 1, "state": 7], at: 0) } }
    func add(result envelope: String, hash: String, host: Int = 3) {
        set { r in r.results.append(["id": r.results.count + 1, "host_id": host, "request_hash": hash, "received_at": "2026-12-25T10:01:00Z", "envelope": envelope]) }
    }
    func add(host id: Int, name: String, key: String) { set { $0.hosts.append(["id": id, "name": name, "online": true, "public_key": key, "key_changed_at": NSNull(), "seen_at": NSNull(), "blocked_until": NSNull()]) } }
    func answerWith(_ code: String) { set { $0.code = code } }
    func fail(_ on: Bool) { set { $0.broken = on } }
    func resultsTake(_ seconds: Double) { set { $0.slow = seconds } }
    func reset() { set { $0.requests = []; $0.results = [] } }
    var sent: [(host: String, hash: String, text: String)] { queue.sync { answers } }
    var asked: [String] { queue.sync { paths } }

    private func read(_ c: NWConnection, _ had: Data) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, done, _ in
            guard let self else { return c.cancel() }
            let all = had + (data ?? Data())
            guard let end = all.range(of: Data("\r\n\r\n".utf8)) else { return done ? c.cancel() : self.read(c, all) }
            let head = String(decoding: all[..<end.lowerBound], as: UTF8.self)
            let length = head.split(separator: "\r\n").first { $0.lowercased().hasPrefix("content-length:") }.flatMap { Int($0.split(separator: ":")[1].trimmingCharacters(in: .whitespaces)) } ?? 0
            let body = all[end.upperBound...]
            guard body.count >= length else { return self.read(c, all) }
            let line = head.split(separator: " ")
            let (status, json) = self.broken ? (500, [:]) : self.reply(String(line[0]), String(line[1]), Data(body))
            let out = try! JSONSerialization.data(withJSONObject: json, options: [.withoutEscapingSlashes])
            let wait = line[1].hasPrefix("/api/admin_results") ? self.slow : 0
            self.queue.asyncAfter(deadline: .now() + wait) { c.send(content: Data("HTTP/1.1 \(status) X\r\nContent-Type: application/json\r\nContent-Length: \(out.count)\r\nConnection: close\r\n\r\n".utf8) + out, completion: .contentProcessed { _ in c.cancel() }) }
        }
    }

    private func reply(_ method: String, _ target: String, _ body: Data) -> (Int, [String: Any]) {
        paths.append("\(method) \(target)")
        let url = URLComponents(string: target)!
        func number(_ n: String) -> Int? { url.queryItems?.first { $0.name == n }?.value.flatMap(Int.init) }
        switch (method, url.path) {
        case ("GET", "/api/admin_requests"):
            let all = url.queryItems?.contains { $0.name == "state" && $0.value == "all" } == true
            let rows = requests.filter { (all || $0["state"] as? String == "open") && ($0["id"] as! Int) < number("before") ?? .max }
            return (200, ["requests": Array(rows.prefix(number("limit") ?? 50))])
        case ("GET", "/api/admin_results"): return (200, ["results": results.filter { ($0["id"] as! Int) > number("after") ?? 0 }, "next_after": 0, "more": false])
        case ("GET", "/api/admin_hosts"): return (200, ["hosts": hosts, "devices": []])
        case ("POST", let p) where p.hasSuffix("/block"):
            requests = requests.filter { "\($0["host_id"]!)" != String(p.split(separator: "/")[2]) }
            return (200, ["hosts": hosts, "devices": []])
        case ("POST", let p) where p.hasSuffix("/answer"):
            let parts = p.split(separator: "/")
            answers.append((String(parts[2]), String(parts[4]), (try! JSONSerialization.jsonObject(with: body) as! [String: String])["answer"]!))
            return (200, ["code": code])
        default: return (404, ["error": "no such route"])
        }
    }
}
