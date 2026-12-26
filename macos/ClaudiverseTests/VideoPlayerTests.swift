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
        XCTAssertLessThan(at, 1.9, "paused, not at its end")
        XCTAssertTrue(closed, "the viewer goes too, or the window would open with it next time")
    }

    /// As full screen does it: out of its window and into another at once, and back. It plays on, and stops when it stays out.
    func testPlaysOnInAnotherWindow() async throws {
        var closed = false
        let view = try await open(Self.clip, close: { closed = true })
        _ = try? await view.callAsyncJavaScript("document.querySelector('video').loop = true", arguments: [:], contentWorld: .defaultClient)
        try await until("playing") { await self.ask(view, "v.currentTime") > 0.2 }
        let home = try XCTUnwrap(view.superview)
        let full = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 320, height: 240), styleMask: [.borderless], backing: .buffered, defer: false)
        full.isReleasedWhenClosed = false
        full.orderFrontRegardless()
        for place in [full.contentView!, home] {
            view.removeFromSuperview()
            place.addSubview(view)
            try await Task.sleep(for: .milliseconds(400))
            let paused = await ask(view, "v.paused")
            XCTAssertEqual(paused, 0)
        }
        full.close()
        XCTAssertFalse(closed, "not its window any more")
        view.removeFromSuperview()
        try await until("paused") { await self.ask(view, "v.paused") == 1 }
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

    /// Two seconds of 64 x 48 in VP9, with a silent track in Opus: tests make no noise.
    private static let clip = Data(base64Encoded: """
    GkXfo59ChoEBQveBAULygQRC84EIQoKEd2VibUKHgQRChYECGFOAZwEAAAAAABBaEU2bdLpNu4tTq4QVSalmU6yBoU27i1OrhBZUrmtTrIHWTbuMU6uEElTDZ1OsggGkTbuMU6uEHFO7a1OsghBE7A
    EAAAAAAABZAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAVSalmsCrXsYMPQkBNgIxM
    YXZmNjMuMS4xMDJXQYxMYXZmNjMuMS4xMDJEiYhAn2AAAAAAABZUrmtAyK4BAAAAAAAATteBAXPFiN0d7UwGAjMKnIEAIrWcg3VuZIiBAIaFVl9WUDmDgQEj44OEB3NZQOCQsIFAuoEwmoECVbCEVb
    mBAVXugQDsAQAAAAAAAAIAAK4BAAAAAAAAaNeBAnPFiLNUNmuvrwranIEAIrWcg3VuZIiBAIaGQV9PUFVTVqqDYy6gVruEBMS0AIOBAiPjg4QBMS0A4ZGfgQG1iEDncAAAAAAAYmSBEFXugQBjopNP
    cHVzSGVhZAEBOAGAuwAAAAAAElTDZ0DXc3OfY8CAZ8iZRaOHRU5DT0RFUkSHjExhdmY2My4xLjEwMnNz2WPAi2PFiN0d7UwGAjMKZ8ikRaOHRU5DT0RFUkSHl0xhdmM2My4xLjEwMiBsaWJ2cHgtdn
    A5Z8ihRaOIRFVSQVRJT05Eh5MwMDowMDowMi4wMDAwMDAwMDAAc3PWY8CLY8WIs1Q2a6+vCtpnyKFFo4dFTkNPREVSRIeUTGF2YzYzLjEuMTAyIGxpYm9wdXNnyKFFo4hEVVJBVElPTkSHkzAwOjAw
    OjAyLjAwODAwMDAwMAAfQ7Z1Tb3ngQCji4IAAIAIC+S5oLyEo0NTgQAAgIJJg0IAA/AC9gQ4JBwYQgABsHyx+tty9IB4zUw/+/6D1uj/SeiyRyr1NqQAAH5Nf//+gGE50g8s1o52EfAZG3XBxFU+Uh
    REsctZD1fgwTCXgrhh1dNATo0fR/jfmYVmKsz1aiEbi3M344I1VFFSCq8I1Rq2Q1XMYHiODjp5ezQ/8R5cCBPhWb6BHHa9iLxMiSdPzNiGtJM+JI37xsqjIv/JLFKKCLKnYk1t9cGDe4ZLUlTKqxgs
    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
    CAfGsw7Go4qCA5mACAfGsw7Go4qCA62ACAfGsw7Go4qCA8GACAfGsw7Go4qCA9WACAfGsw7Go4qCA+mACAfGsw7Go8WBA+gAhgBAkoxwU0AAA3AAAHs9BLySiMIQZM5SYDf7/4b2rTKbQpekvmihfW
    6k/JTk/SRM0k/mhZWccHiVvUSpn/cFhgCjioID/YAIB8azDsajioIEEYAIB8azDsajioIEJYAIB8azDsajioIEOYAIB8azDsajioIETYAIB8azDsajioIEYYAIB8azDsaj0IEEZQCGAECSjGRTQAAD
    cAAAejepFtw/z545zlX4Jq7F01+6ultLxJShKGQalNUB3maxtqNLLbepapEWn4rGX3WTg/AK8rYiFd1ogj5IivgAo4qCBHWACAfGsw7Go4qCBImACAfGsw7Go4qCBJ2ACAfGsw7Go4qCBLGACAfGsw
    7Go4qCBMWACAfGsw7Go4qCBNmACAfGsw7Go0E3gQTiAIYAwJLwMRwAAAxwAAB7J9dNxfDZ2fTPv4VHuS5v2+v/2s391jDRU7S/hdLvRWgn8yug1EjGfULLmLTT/an9RrbbI0hXQJoElS/yXYWIqutY
    yWuAGsg9AMb+aw+IIFJ6s20BPTF+8pG666f/Zy12TGLgxl4p3GYYBR10CeEQp0KLGBm/sOgh3x8G3h3FFypBG7Z1f5Aw6/JuyEj+cwPYrZ3805PySc/38kYsc/Oo4wwbZchL7Mp8MrHeIF8cGL0g2H
    czm7m+1sdfjYwfAXqbl4XSzSXVM11L3gq3dFnsRpARC1jkXplnDsKKqYTlbCryG4MIvTnvf4+C1gMsATqv+MyTe6St9/hG/4jLZX7pb2JTCQDSmM+SkEuLDntybMLRmXJtRo9bYzxIiPOAlbz9zijq
    aACjioIE7YAIB8azDsajioIFAYAIB8azDsajioIFFYAIB8azDsajioIFKYAIB8azDsajioIFPYAIB8azDsajioIFUYAIB8azDsajioIFZYAIB8azDsajr4EFXwCGAECSjERTgAADcAAAejehKzAZuR
    aWzgMAkpPanE/YyjG0DIqfRKL4PcAAo4qCBXmACAfGsw7Go4qCBY2ACAfGsw7Go4qCBaGACAfGsw7Go4qCBbWACAfGsw7Go4qCBcmACAfGsw7Go4qCBd2ACAfGsw7Go8uBBdwAhgBAkoxgUoAAA3AA
    AHoze//I8OvbrFdFh1819qOwnWwsNWwkDSuytCmtYyigcef11T9LEXpjznN2SxohAzr5+BS0oZDz0ACjioIF8YAIB8azDsajioIGBYAIB8azDsajioIGGYAIB8azDsajioIGLYAIB8azDsajioIGQY
    AIB8azDsajioIGVYAIB8azDsaj24EGWQCGAECSjEhSoAADcAAAey+wSvfEM/3X2roBEV6S80K/Vz5/QXox+JeCbpuDUmHnoFlTTtER0NkWTrxhMBdCZJMzgplDgHiVwVsGDc7LzaKAh6pa+rNhEACj
    ioIGaYAIB8azDsajioIGfYAIB8azDsajioIGkYAIB8azDsajioIGpYAIB8azDsajioIGuYAIB8azDsajioIGzYAIB8azDsajw4EG1gCGAECSjDhTQAADcAAAejWZDciL36+hUfLnmstFKGv9aGDMRd
    KayLec/mT4D3uXE1BUWL/k8d+pRrSe02z1QACjioIG4YAIB8azDsajioIG9YAIB8azDsajioIHCYAIB8azDsajioIHHYAIB8azDsajioIHMYAIB8azDsajioIHRYAIB8azDsajioIHWYAIB8azDsaj
    zYEHUwCGAECSjFBTIAADcAAAejWKvdD/rUqdVc6A1mMYnl9qMy26ILxfBFsYyBO2fAfZGd0oDEjY/jTLAsUQhDZKiRfj2I1yJc7Pk34Ao4qCB22ACAfGsw7Go4qCB4GACAfGsw7Go4qCB5WACAfGsw
    7Go4qCB6mACAfGsw7Go4qCB72ACAfGsw7GoJahioIH0QAIB8azDsabgQd1ooQAzf5gHFO7a5G7j7OBALeK94EB8YICgfCBEA==
    """, options: .ignoreUnknownCharacters)!
}
