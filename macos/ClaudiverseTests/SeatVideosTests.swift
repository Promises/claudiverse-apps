import ClaudiverseCore
import Network
import XCTest
@testable import Claudiverse

/// Videos that seats name: fetched once, only when whole, and never kept for whoever signs in next.
@MainActor
final class SeatVideosTests: XCTestCase {
    private let server = MediaServer()
    private var folder: URL!
    private let ref = VideoRef(seatId: 7, messageKey: "m1", path: "~/clips/lorem.webm")

    override func setUp() async throws { folder = FileManager.default.temporaryDirectory.appendingPathComponent("lorem-\(UUID().uuidString)") }
    override func tearDown() async throws { try? FileManager.default.removeItem(at: folder) }

    private func videos(limit: Int64 = 1 << 20, spare: TimeInterval = 0) -> SeatVideos {
        let url = server.url
        return SeatVideos(api: Api(access: { ServerAccess(baseUrl: url, token: "lorem") }), access: { ServerAccess(baseUrl: url, token: "lorem") }, folder: folder, limit: limit, spare: spare)
    }

    private var files: [String] { ((try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []).sorted() }

    func testFetchedOnceAndShown() async throws {
        let v = videos()
        let first = await v.video(ref)
        let video = try XCTUnwrap(first)
        XCTAssertEqual(try Data(contentsOf: video.file), server.bytes)
        XCTAssertEqual(video.name, "lorem.webm")
        XCTAssertEqual(server.asked, ["POST /api/sessions/7/media", "GET /api/files/abc"])
        XCTAssertEqual(server.tokens, ["Bearer lorem", "Bearer lorem"])
        let again = await v.video(ref)
        XCTAssertEqual(again, video)
        XCTAssertEqual(server.asked.count, 2, "here already")
        // The same path in a later message is asked for anew: it can be another clip by now.
        _ = await v.video(VideoRef(seatId: 7, messageKey: "m2", path: ref.path))
        XCTAssertEqual(server.asked.count, 3)
        // macOS emptied the cache.
        try FileManager.default.removeItem(at: video.file)
        let back = await v.video(ref)
        XCTAssertEqual(back?.isHere, true)
    }

    func testWhatIsNotTheVideoIsNotKept() async {
        for (change, words): ((MediaServer) -> Void, String) in [
            ({ $0.size = 999 }, "The download was cut off."),
            ({ $0.type = "image/png" }, "This is not a video that can be shown here."),
            ({ $0.type = "text/html" }, "This is not a video that can be shown here."),
            ({ $0.fileStatus = 404 }, "The download failed (HTTP 404)."),
            ({ $0.refusal = (404, "There is no such file on this machine.") }, "There is no such file on this machine."),
        ] {
            server.reset()
            change(server)
            let v = videos()
            let got = await v.video(ref)
            XCTAssertNil(got)
            XCTAssertEqual(v.states[ref], .failed(words))
            XCTAssertEqual(files, [])
            server.reset()
            let retried = await v.video(ref)
            XCTAssertNotNil(retried, "a click tries again")
            v.clear()
        }
    }

    /// The token goes to the server and nowhere else.
    func testOnlyAPathOfTheServersIsFetched() async {
        let stranger = MediaServer()
        // After "http://host:port" this makes the server's address a user name, and the stranger the host.
        server.file = "@" + stranger.url.dropFirst("http://".count) + "/api/files/abc"
        let v = videos()
        let got = await v.video(ref)
        XCTAssertNil(got)
        XCTAssertEqual(stranger.asked, [])
        XCTAssertEqual(server.asked.count, 1)
    }

    func testASignOutLeavesNothing() async throws {
        let v = videos()
        _ = await v.video(ref)
        XCTAssertEqual(files, ["abc.webm"])
        v.clear()
        XCTAssertEqual(files, [])
        XCTAssertTrue(v.states.isEmpty)
        // Nor what was on its way: asked for, or being downloaded.
        server.delay = 0.4
        for step in [SeatVideos.State.asked, .downloading(5_000)] {
            async let late = v.video(ref)
            while v.states[ref] != step { try await Task.sleep(for: .milliseconds(10)) }
            v.clear()
            let got = await late
            XCTAssertNil(got)
            XCTAssertTrue(v.states.isEmpty)
            XCTAssertEqual(files, [])
        }
    }

    func testTheOldestGoWhenThereAreTooMany() async throws {
        let v = videos(limit: Int64(server.bytes.count) * 2)
        for id in ["a", "b", "c"] {
            server.file = "/api/files/\(id)"
            _ = await v.video(VideoRef(seatId: 7, messageKey: id, path: "x/\(id).webm"))
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertEqual(files, ["b.webm", "c.webm"])
        // One that was just opened may be playing in another window.
        let kept = videos(limit: 1, spare: 60)
        server.file = "/api/files/d"
        _ = await kept.video(VideoRef(seatId: 7, messageKey: "d", path: "x/d.webm"))
        XCTAssertEqual(files, ["b.webm", "c.webm", "d.webm"])
    }

    func testWordsOfAnError() {
        XCTAssertEqual(SeatVideos.sentence("HTTP 404: There is no such file on this machine."), "There is no such file on this machine.")
        XCTAssertEqual(SeatVideos.sentence("Could not connect"), "Could not connect.")
    }

    func testNames() throws {
        for (given, name) in [("lorem.webm", "lorem.webm"), ("Lorem ipsum.WEBM", "Lorem ipsum.webm"), ("../../lorem.app", "lorem.app.webm"), (".hidden", "hidden.webm"), ("", "video.webm"), ("a\nb", "b.webm"), (".webm", "video.webm"), ("lorem\u{202E}gpj.webm", "loremgpj.webm")] {
            XCTAssertEqual(SeatVideos.name(given, "webm"), name, given)
        }
        XCTAssertEqual(VideoRef(seatId: 1, messageKey: "", path: "~/a/lorem\u{202E}gpj.webm").name, "loremgpj.webm")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let from = folder.appendingPathComponent("abc.webm"), to = folder.appendingPathComponent("to")
        try FileManager.default.createDirectory(at: to, withIntermediateDirectories: true)
        try Data("new".utf8).write(to: from)
        try Data("mine".utf8).write(to: to.appendingPathComponent("lorem.webm"))
        XCTAssertEqual(try SeatVideos.copy(LocalVideo(file: from, name: "lorem.webm"), into: to).lastPathComponent, "lorem 2.webm")
        let long = SeatVideos.name(String(repeating: "a\u{301}\u{302}\u{303}", count: 120), "webm")
        for _ in 0..<2 { XCTAssertNoThrow(try SeatVideos.copy(LocalVideo(file: from, name: long), into: to), "one character can be many units") }
        XCTAssertEqual(try String(contentsOf: to.appendingPathComponent("lorem.webm"), encoding: .utf8), "mine", "never over a file")
    }
}

/// The two routes a video comes by, on this Mac's loopback.
private final class MediaServer: @unchecked Sendable {
    let bytes = Data((0..<5_000).map { UInt8($0 % 251) })
    var type = "video/webm", file = "/api/files/abc", size: Int?, fileStatus = 200, refusal: (Int, String)?, delay = 0.0
    private(set) var asked: [String] = [], tokens: [String] = []
    private let listener = try! NWListener(using: .tcp, on: .any)
    private let queue = DispatchQueue(label: "media-server")

    init() {
        let ready = DispatchSemaphore(value: 0)
        listener.newConnectionHandler = { [weak self] c in
            c.start(queue: self?.queue ?? .main)
            self?.read(c, Data())
        }
        listener.stateUpdateHandler = { if case .ready = $0 { ready.signal() } }
        listener.start(queue: queue)
        ready.wait()
    }

    deinit { listener.cancel() }

    var url: String { "http://127.0.0.1:\(listener.port!.rawValue)" }

    func reset() { (type, file, size, fileStatus, refusal, delay) = ("video/webm", "/api/files/abc", nil, 200, nil, 0) }

    private func read(_ c: NWConnection, _ had: Data) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 1 << 16) { [weak self] data, _, done, _ in
            guard let self else { return c.cancel() }
            let all = had + (data ?? Data()), text = String(decoding: all, as: UTF8.self)
            guard let end = text.range(of: "\r\n\r\n") else { return done ? c.cancel() : self.read(c, all) }
            let head = text[..<end.lowerBound].components(separatedBy: "\r\n")
            func header(_ n: String) -> String? { head.first { $0.lowercased().hasPrefix(n + ":") }?.dropFirst(n.count + 1).trimmingCharacters(in: .whitespaces) }
            guard text[end.upperBound...].utf8.count >= Int(header("content-length") ?? "0")! else { return self.read(c, all) }
            let line = head[0].components(separatedBy: " ")
            self.asked.append("\(line[0]) \(line[1])")
            self.tokens.append(header("authorization") ?? "")
            var (status, kind, body) = (self.fileStatus, "application/octet-stream", self.bytes)
            if line[0] == "POST" {
                let json: [String: Any] = self.refusal.map { ["error": $0.1] } ?? ["url": self.file, "media_type": self.type, "size": self.size ?? self.bytes.count, "name": "lorem.webm"]
                (status, kind, body) = (self.refusal?.0 ?? 200, "application/json", try! JSONSerialization.data(withJSONObject: json))
            }
            let out = Data("HTTP/1.1 \(status) X\r\nContent-Type: \(kind)\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n".utf8) + body
            self.queue.asyncAfter(deadline: .now() + self.delay) { c.send(content: out, completion: .contentProcessed { _ in c.cancel() }) }
        }
    }
}
