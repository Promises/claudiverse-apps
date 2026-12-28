import SwiftUI
import WebKit
import XCTest
@testable import Claudiverse

/// The web view as a video player: it plays webm, which macOS's own player does not, and it stops when it is closed.
@MainActor
final class VideoPlayerTests: XCTestCase {
    private var folder: URL!
    private var window: NSWindow!

    override func setUp() async throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent("lorem-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 320, height: 240), styleMask: [.borderless], backing: .buffered, defer: false)
        window.isReleasedWhenClosed = false
        // Before the windows of other apps: WebKit pauses a clip in one that is covered.
        window.level = .floating
    }

    override func tearDown() async throws {
        window.close()
        try? FileManager.default.removeItem(at: folder)
    }

    private func find(_ v: NSView?) -> PlayerWebView? { (v as? PlayerWebView) ?? v?.subviews.lazy.compactMap { self.find($0) }.first }

    private func until(_ what: String, _ f: () async -> Bool) async throws {
        for _ in 0..<100 {
            if await f() { return }
            try await Task.sleep(for: .milliseconds(100))
        }
        XCTFail("never: \(what)")
    }

    private func ask(_ view: WKWebView, _ js: String) async -> Double {
        (try? await view.callAsyncJavaScript("const v = document.querySelector('video'); return Number(\(js))", arguments: [:], contentWorld: .defaultClient) as? Double) ?? -1
    }

    private func open(_ data: Data, close: @escaping () -> Void = {}, failed: @escaping () -> Void = {}) async throws -> PlayerWebView {
        let file = folder.appendingPathComponent("abc.webm")
        try data.write(to: file)
        window.contentView = NSHostingView(rootView: VideoPlayerView(file: file, close: close, failed: failed).frame(width: 320, height: 240))
        window.orderFrontRegardless()
        try await until("the player") { self.find(self.window.contentView) != nil }
        return find(window.contentView)!
    }

    func testPlaysPausesAndStops() async throws {
        let view = try await open(Self.clip, failed: { XCTFail("not played") })
        try await until("playing") { await self.ask(view, "v.currentTime") > 0.2 }
        let width = await ask(view, "v.videoWidth")
        XCTAssertEqual(width, 64)
        func space() { view.keyDown(with: NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: [], timestamp: 0, windowNumber: window.windowNumber, context: nil, characters: " ", charactersIgnoringModifiers: " ", isARepeat: false, keyCode: 49)!) }
        space()
        try await until("paused") { await self.ask(view, "v.paused") == 1 }
        space()
        try await until("going on") { await self.ask(view, "v.paused") == 0 }
        window.contentView = NSView()
        try await until("gone") { await self.ask(view, "v === null") == 1 }
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: folder.path), ["abc.webm"], "its page goes with it")
    }

    /// The app lives on in the menu bar when its windows are closed, and AppKit keeps a closed window's views.
    func testStopsWithItsWindow() async throws {
        var closed = false
        let view = try await open(Self.clip, close: { closed = true })
        try await until("playing") { await self.ask(view, "v.currentTime") > 0.2 }
        window.close()
        try await until("paused") { await self.ask(view, "v.paused") == 1 }
        let at = await ask(view, "v.currentTime")
        XCTAssertLessThan(at, 5.5, "paused, not at its end")
        XCTAssertTrue(closed, "the viewer goes too, or the window would open with it next time")
    }

    /**
     * Full screen takes the player out of its window and puts it into another
     * at once: that must not stop it, and staying out must. Asked of the player
     * alone, since much else can pause a playing clip.
     */
    func testOnlyStayingOutOfAWindowStopsIt() async throws {
        let view = CountingPlayer(frame: NSRect(x: 0, y: 0, width: 320, height: 240), configuration: WKWebViewConfiguration())
        var closed = 0
        view.close = { closed += 1 }
        let full = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 320, height: 240), styleMask: [.borderless], backing: .buffered, defer: false)
        full.isReleasedWhenClosed = false
        let home = try XCTUnwrap(window.contentView), other = try XCTUnwrap(full.contentView)
        home.addSubview(view)
        for place in [other, home] {
            view.removeFromSuperview()
            place.addSubview(view)
            await turn()
            XCTAssertEqual(view.stops, 0)
        }
        full.close()
        XCTAssertEqual([view.stops, closed], [0, 0], "not its window any more")
        window.close()
        XCTAssertEqual([view.stops, closed], [1, 1])
        view.removeFromSuperview()
        await turn()
        XCTAssertEqual(view.stops, 2)
    }

    /// What waits on the main queue has run.
    private func turn() async { await withCheckedContinuation { c in DispatchQueue.main.async { DispatchQueue.main.async { c.resume() } } } }

    private final class CountingPlayer: PlayerWebView {
        var stops = 0
        override func pauseAllMediaPlayback(completionHandler: (() -> Void)? = nil) {
            stops += 1
            super.pauseAllMediaPlayback(completionHandler: completionHandler)
        }
    }

    /// Its window closed while the page still loads: the viewer goes with it, so nothing begins afterwards.
    func testClosedBeforeItLoadedItDoesNotPlay() async throws {
        let file = folder.appendingPathComponent("abc.webm")
        try Self.clip.write(to: file)
        let state = SignedIn()
        window.contentView = NSHostingView(rootView: Root(state: state))
        window.orderFrontRegardless()
        try await until("the viewer") { state.viewer != nil }
        let viewer = try XCTUnwrap(state.viewer)
        viewer.play(LocalVideo(file: file, name: "lorem.webm"))
        var found: PlayerWebView?
        while found == nil {
            window.contentView?.layoutSubtreeIfNeeded()
            found = find(window.contentView)
            if found == nil { await Task.yield() }
        }
        let view = try XCTUnwrap(found)
        XCTAssertTrue(view.isLoading)
        window.close()
        XCTAssertNil(viewer.video)
        for _ in 0..<10 {
            try await Task.sleep(for: .milliseconds(100))
            let plays = await ask(view, "v !== null && !v.paused")
            XCTAssertNotEqual(plays, 1)
        }
    }

    /// Over the sign-in screen there is neither a video nor a picture.
    func testASignOutClosesTheViewer() async throws {
        let file = folder.appendingPathComponent("abc.webm")
        try Self.clip.write(to: file)
        let state = SignedIn()
        window.contentView = NSHostingView(rootView: Root(state: state))
        window.orderFrontRegardless()
        try await until("the viewer") { state.viewer != nil }
        let viewer = try XCTUnwrap(state.viewer)
        viewer.play(LocalVideo(file: file, name: "lorem.webm"))
        try await until("the player") { self.find(self.window.contentView) != nil }
        let view = find(window.contentView)!
        try await until("playing") { await self.ask(view, "v.currentTime") > 0.2 }
        state.phase = .signedOut
        try await until("closed") { viewer.video == nil && self.find(self.window.contentView) == nil }
        try await until("silent") { await self.ask(view, "v === null || v.paused") == 1 }
    }

    @Observable final class SignedIn {
        var phase = AppModel.Phase.signedIn
        @ObservationIgnored var viewer: ImageViewerModel?
    }

    private struct Root: View {
        let state: SignedIn
        var body: some View { Inner(state: state).frame(width: 320, height: 240).modifier(ImageViewerHost(phase: state.phase)) }
    }

    private struct Inner: View {
        let state: SignedIn
        @Environment(ImageViewerModel.self) private var viewer
        var body: some View { Color.clear.onAppear { state.viewer = viewer } }
    }

    func testAFileThatIsNoVideoIsSaid() async throws {
        var said = false
        _ = try await open(Data("<script>lorem</script>".utf8), failed: { said = true })
        try await until("said") { said }
    }

    /// The page of the player runs no scripts of its own: only ours, from outside it.
    func testThePageRunsNoScripts() async throws {
        let view = try await open(Self.clip)
        XCTAssertFalse(view.configuration.defaultWebpagePreferences.allowsContentJavaScript)
        XCTAssertFalse(view.configuration.websiteDataStore.isPersistent)
        XCTAssertFalse(VideoPlayerView.page("abc.webm").contains("<script"))
    }

    /**
     * Six seconds of 64 x 48 in VP9, without a sound track, not even a silent
     * one: that opens this Mac's audio output, and headphones that are not worn
     * answer with a pause of their own.
     */
    private static let clip = Data(base64Encoded: """
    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
    ggG18IED
    """, options: .ignoreUnknownCharacters)!
}
