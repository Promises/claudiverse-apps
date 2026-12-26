import AppKit
import ClaudiverseCore
import SwiftUI
import WebKit

/// The videos a message names, under its text: a click fetches one and plays it over the window.
struct VideoRows: View {
    let refs: [VideoRef]

    var body: some View {
        VStack(alignment: .leading, spacing: 6) { ForEach(refs, id: \.self) { VideoRow(ref: $0) } }
    }
}

private struct VideoRow: View {
    let ref: VideoRef
    @Environment(AppModel.self) private var model
    @Environment(ImageViewerModel.self) private var viewer: ImageViewerModel?
    /// Whether the row is still shown when its video comes, up to a minute later: it does not pop up over another seat.
    @State private var shown = Shown()

    var body: some View {
        let state = model.videos.states[ref]
        Button(action: play) {
            HStack(spacing: 8) {
                switch state {
                case .asked, .downloading: ProgressView().controlSize(.small).frame(width: 22)
                default: Image(systemName: "play.circle.fill").font(.title2).foregroundStyle(Theme.accent).frame(width: 22)
                }
                VStack(alignment: .leading, spacing: 1) {
                    Text(verbatim: ref.name).lineLimit(1).truncationMode(.middle)
                    Text(verbatim: Self.detail(state)).font(.caption).foregroundStyle(Self.failed(state) ? Theme.bad : .secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.horizontal, 10).padding(.vertical, 7)
            .background(.quaternary.opacity(0.6), in: RoundedRectangle(cornerRadius: 8))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .help(ref.path)
        .onAppear { shown.now = true }
        .onDisappear { shown.now = false }
        .contextMenu {
            if case .ready(let v) = state, v.isHere {
                Button("Save to Downloads") { _ = SeatVideos.saveToDownloads(v) }
            }
        }
    }

    private func play() {
        Task { if let video = await model.videos.video(ref), shown.now { viewer?.play(video) } }
    }

    private final class Shown { var now = false }

    private static func failed(_ s: SeatVideos.State?) -> Bool { if case .failed = s { true } else { false } }

    static func detail(_ s: SeatVideos.State?) -> String {
        switch s {
        case nil, .ready: "Click to play"
        case .asked: "Getting it from the machine…"
        case .downloading(let size): size.map { "Downloading \(ByteCountFormatter.string(fromByteCount: $0, countStyle: .file))…" } ?? "Downloading…"
        case .failed(let why): "\(why) Click to try again."
        }
    }
}

/// One video over the window, on the image viewer's backdrop. Space pauses, Esc or a click beside it closes.
struct VideoViewer: View {
    let video: LocalVideo
    let close: () -> Void
    @State private var problem: String?

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 14) {
                Text(verbatim: video.name).font(.callout.weight(.medium)).lineLimit(1).truncationMode(.middle)
                Spacer()
                if let problem { Text(verbatim: problem).font(.callout).foregroundStyle(Theme.busy) }
                Button { problem = SeatVideos.saveToDownloads(video) } label: { Image(systemName: "arrow.down.to.line") }.help("Save to Downloads")
                Button(action: close) { Image(systemName: "xmark") }.keyboardShortcut(.cancelAction).help("Close (Esc)")
            }
            .buttonStyle(.borderless)
            .font(.title3)
            .foregroundStyle(.white)
            .padding(.horizontal, 18).padding(.vertical, 14)
            VideoPlayerView(file: video.file, close: close) { problem = "This Mac cannot play this video. You can still save it." }
                .padding(.horizontal, 24).padding(.bottom, 24)
        }
        .background { Color.black.opacity(0.9).ignoresSafeArea().onTapGesture(perform: close) }
        .environment(\.colorScheme, .dark)
        .transition(.opacity)
    }
}

/**
 * macOS's own player opens no webm; its web view does (VP8, VP9), so that one
 * plays them all. The file is a seat's: it is decoded in the web view's own
 * sandboxed process, on a page of ours that runs no scripts, stores nothing
 * and may read only the folder of fetched videos.
 */
struct VideoPlayerView: NSViewRepresentable {
    let file: URL
    var close: () -> Void = {}
    var failed: () -> Void = {}

    func makeCoordinator() -> Coordinator { Coordinator(failed: failed) }

    func makeNSView(context: Context) -> PlayerWebView {
        let c = WKWebViewConfiguration()
        c.websiteDataStore = .nonPersistent()
        c.mediaTypesRequiringUserActionForPlayback = []
        c.defaultWebpagePreferences.allowsContentJavaScript = false
        c.preferences.isElementFullscreenEnabled = true
        // Ours, in a world of its own: it runs although the page's scripts are off.
        c.userContentController.addUserScript(WKUserScript(source: Self.script, injectionTime: .atDocumentEnd, forMainFrameOnly: true, in: .defaultClient))
        c.userContentController.add(context.coordinator, contentWorld: .defaultClient, name: "failed")
        let view = PlayerWebView(frame: .zero, configuration: c)
        view.underPageBackgroundColor = .black
        view.navigationDelegate = context.coordinator
        view.close = close
        load(view, context.coordinator)
        return view
    }

    func updateNSView(_ view: PlayerWebView, context: Context) {}

    static func dismantleNSView(_ view: PlayerWebView, coordinator: Coordinator) {
        // Off the screen it would play on, and be heard.
        view.pauseAllMediaPlayback {}
        view.closeAllMediaPresentations {}
        // It goes now: asked whether the empty page may load, it would never answer, and the video would stay.
        view.navigationDelegate = nil
        view.configuration.userContentController.removeAllScriptMessageHandlers()
        view.stopLoading()
        view.loadHTMLString("", baseURL: nil)
        if let page = coordinator.page { try? FileManager.default.removeItem(at: page) }
    }

    private func load(_ view: PlayerWebView, _ coordinator: Coordinator) {
        // The page lies beside the video: that is the one place a page from a file may read from.
        // One page for each player: two windows can play the same clip.
        let page = file.deletingLastPathComponent().appendingPathComponent("\(UUID().uuidString).html")
        coordinator.page = page
        do {
            try Data(Self.page(file.lastPathComponent).utf8).write(to: page)
            view.loadFileURL(page, allowingReadAccessTo: file.deletingLastPathComponent())
        } catch { DispatchQueue.main.async(execute: failed) }
    }

    static func page(_ name: String) -> String {
        """
        <!doctype html><meta charset="utf-8"><title>Video</title>
        <style>html,body{margin:0;height:100%;overflow:hidden;background:#000}video{display:block;width:100%;height:100%;object-fit:contain;outline:none}</style>
        <video src="\(name)" controls autoplay playsinline></video>
        """
    }

    private static let script = """
    const v = document.querySelector('video');
    const tell = () => webkit.messageHandlers.failed.postMessage('');
    v.addEventListener('error', tell);
    if (v.error) tell();
    """

    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
        let failed: () -> Void
        var page: URL?
        init(failed: @escaping () -> Void) { self.failed = failed }

        func userContentController(_ c: WKUserContentController, didReceive message: WKScriptMessage) { failed() }
        /// The page leads nowhere, and is not to be led anywhere.
        func webView(_ view: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
            guard let url = action.request.url else { return .cancel }
            return url.isFileURL || url.absoluteString == "about:blank" ? .allow : .cancel
        }
        func webView(_ view: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { failed() }
        func webViewWebContentProcessDidTerminate(_ view: WKWebView) { failed() }
    }
}

final class PlayerWebView: WKWebView {
    var close: () -> Void = {}

    private var closing: NSObjectProtocol?

    /// Keys go to the video, not to the text field behind it. And it stops with its window: that one can close
    /// and keep its views, and a video with sound would be heard from the menu bar.
    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        closing.map(NotificationCenter.default.removeObserver)
        closing = nil
        guard let window else {
            // Full screen takes it out of one window and puts it in another at once: only when it stays out does it stop.
            DispatchQueue.main.async { [weak self] in
                if let self, self.window == nil { self.pauseAllMediaPlayback {} }
            }
            return
        }
        closing = NotificationCenter.default.addObserver(forName: NSWindow.willCloseNotification, object: window, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.pauseAllMediaPlayback {}
                self?.close()
            }
        }
        DispatchQueue.main.async { window.makeFirstResponder(self) }
    }

    override func keyDown(with event: NSEvent) {
        switch event.charactersIgnoringModifiers {
        case " ": evaluateJavaScript("{ const v = document.querySelector('video'); v.paused ? v.play() : v.pause() }", in: nil, in: .defaultClient)
        case "\u{1b}": close()
        default: super.keyDown(with: event)
        }
    }

    /// The web view's own menu offers to reload the page and to download the file under its id.
    override func willOpenMenu(_ menu: NSMenu, with event: NSEvent) { menu.removeAllItems() }
}
