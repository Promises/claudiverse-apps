import AppKit
import ClaudiverseCore
import Observation

/// A video as one message names it. A clip made anew under the same name comes in a new message, and that one must not show the old clip.
struct VideoRef: Hashable {
    let seatId: Int64
    let messageKey: String
    let path: String

    var name: String { SeatVideos.plain(path.split(separator: "/").last.map(String.init) ?? path) }
}

/// A video on this Mac.
struct LocalVideo: Equatable {
    let file: URL
    let name: String

    /// macOS empties caches when it needs the space: then it is fetched again.
    var isHere: Bool { FileManager.default.fileExists(atPath: file.path) }
}

/**
 * Videos that seats name in their messages. None is fetched before the
 * operator asks for it: a clip is megabytes, and most are only mentioned.
 * Files are kept by the server's id, which is that of the content; the least
 * recently opened go when they are too many.
 */
@MainActor
@Observable
final class SeatVideos {
    enum State: Equatable {
        /// The seat's machine is sending it to the server.
        case asked
        /// On its way here, this many bytes in all if the server said.
        case downloading(Int64?)
        case ready(LocalVideo)
        case failed(String)
    }

    private(set) var states: [VideoRef: State] = [:]

    @ObservationIgnored private let api: Api
    @ObservationIgnored private let access: () -> ServerAccess
    @ObservationIgnored private let folder: URL
    @ObservationIgnored private let limit: Int64
    /// Opened less than this many seconds ago it is not dropped: it may be playing in another window.
    @ObservationIgnored private let spare: TimeInterval
    /// Goes up at a sign-out: what was asked for before it is not shown.
    @ObservationIgnored private var session = 0

    init(api: Api, access: @escaping () -> ServerAccess, folder: URL = SeatVideos.cache, limit: Int64 = 500 << 20, spare: TimeInterval = 3_600) {
        self.api = api
        self.access = access
        self.folder = folder
        self.limit = limit
        self.spare = spare
    }

    static let cache = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        .appendingPathComponent(Bundle.main.bundleIdentifier ?? "Claudiverse", isDirectory: true).appendingPathComponent("videos", isDirectory: true)

    /// The video, fetched if it is not here. Nil when that failed ([states] says why) or is under way already.
    func video(_ ref: VideoRef) async -> LocalVideo? {
        switch states[ref] {
        case .asked, .downloading: return nil
        case .ready(let v) where v.isHere:
            Self.opened(v.file)
            return v
        default: break
        }
        let asked = session
        states[ref] = .asked
        do {
            let media = try await api.seatMedia(seatId: ref.seatId, path: ref.path)
            guard asked == session else { return nil }
            guard let ext = Self.extensions[media.mediaType] else { throw Failure("This is not a video that can be shown here.") }
            states[ref] = .downloading(media.size?.int64Value)
            let file = try await fetch(media, ext)
            guard asked == session else {
                try? FileManager.default.removeItem(at: file)
                return nil
            }
            let video = LocalVideo(file: file, name: Self.name(media.name.isEmpty ? ref.name : media.name, ext))
            states[ref] = .ready(video)
            return video
        } catch {
            if asked == session { states[ref] = .failed(Self.words(error)) }
            return nil
        }
    }

    /// Sign-out: whoever signs in next may be somebody else.
    func clear() {
        session += 1
        states = [:]
        try? FileManager.default.removeItem(at: folder)
    }

    // MARK: files

    struct Failure: LocalizedError {
        let errorDescription: String?
        init(_ text: String) { errorDescription = text }
    }

    private static let extensions = ["video/webm": "webm", "video/mp4": "mp4"]

    private func fetch(_ media: SeatMedia, _ ext: String) async throws -> URL {
        let id = String((media.url.split(separator: "/").last ?? "").filter { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") })
        let access = access()
        // Server-relative, and nothing else: the token goes with it.
        guard !id.isEmpty, media.url.hasPrefix("/"), let url = URL(string: access.baseUrl.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + media.url) else { throw URLError(.badURL) }
        let file = folder.appendingPathComponent(id).appendingPathExtension(ext)
        if let size = Self.size(file), media.size == nil || size == media.size?.int64Value {
            Self.opened(file)
            return file
        }
        var request = URLRequest(url: url)
        request.setValue("Bearer \(access.token)", forHTTPHeaderField: "Authorization")
        let (part, response) = try await URLSession.shared.download(for: request)
        defer { try? FileManager.default.removeItem(at: part) }
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) { throw Failure("The download failed (HTTP \(http.statusCode)).") }
        // Kept only when it is whole: a broken download must not pass for the video.
        if let size = media.size?.int64Value, Self.size(part) != size { throw Failure("The download was cut off.") }
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        // Another message can have brought the same clip meanwhile: the bytes are the same.
        if Self.size(file) == nil { try FileManager.default.moveItem(at: part, to: file) }
        dropOldest(keeping: file)
        return file
    }

    private func dropOldest(keeping new: URL) {
        let keys: Set<URLResourceKey> = [.contentModificationDateKey, .fileSizeKey]
        let files = ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: Array(keys))) ?? []).compactMap { f -> (URL, Int64, Date)? in
            guard f.lastPathComponent != new.lastPathComponent, let v = try? f.resourceValues(forKeys: keys) else { return nil }
            return (f, Int64(v.fileSize ?? 0), v.contentModificationDate ?? .distantPast)
        }
        var left = limit - (Self.size(new) ?? 0)
        for (f, size, opened) in files.sorted(by: { $0.2 > $1.2 }) {
            left -= size
            if left < 0, -opened.timeIntervalSinceNow >= spare { try? FileManager.default.removeItem(at: f) }
        }
    }

    private static func size(_ file: URL) -> Int64? { (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? NSNumber)?.int64Value }

    private static func opened(_ file: URL) { try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: file.path) }

    static func words(_ error: Error) -> String { sentence(error.message) }

    /// The server's sentence without the core's "HTTP 404: " before it, and with its full stop: another one follows.
    static func sentence(_ text: String) -> String {
        let t = text.replacingOccurrences(of: #"^HTTP \d{3}: "#, with: "", options: .regularExpression).trimmingCharacters(in: .whitespacesAndNewlines)
        return t.last.map { ".!?".contains($0) } ?? true ? t : t + "."
    }

    /// Without what cannot be seen: a mark that turns the direction makes "gpj.webm" read as another kind of file.
    nonisolated static func plain(_ text: String) -> String {
        String(String.UnicodeScalarView(text.unicodeScalars.filter { ![.format, .control].contains($0.properties.generalCategory) }))
    }

    /// A name for a file of this kind: the seat chose it, so no folders, not hidden, and always with the extension of what it is.
    static func name(_ given: String, _ ext: String) -> String {
        let last = given.components(separatedBy: CharacterSet(charactersIn: "/:\0").union(.newlines)).last ?? ""
        let whole = plain(last)
        var base = (whole.lowercased().hasSuffix("." + ext) ? String(whole.dropLast(ext.count + 1)) : whole).trimmingCharacters(in: CharacterSet(charactersIn: ". "))
        // A character can be many units, of which APFS takes 255; other file systems count bytes, which are more. A number may follow.
        while base.utf8.count > 200 { base.removeLast() }
        return (base.isEmpty ? "video" : base) + "." + ext
    }

    // MARK: elsewhere

    /// A copy in [folder], under a name that is free there; never over a file.
    @discardableResult
    static func copy(_ video: LocalVideo, into folder: URL) throws -> URL {
        let name = URL(fileURLWithPath: video.name), base = name.deletingPathExtension().lastPathComponent
        for n in 1...999 {
            let to = folder.appendingPathComponent(n == 1 ? base : "\(base) \(n)").appendingPathExtension(name.pathExtension)
            do {
                try FileManager.default.copyItem(at: video.file, to: to)
                return to
            } catch CocoaError.fileWriteFileExists { continue }
        }
        throw CocoaError(.fileWriteFileExists)
    }

    /// Nil, or why not.
    static func saveToDownloads(_ video: LocalVideo) -> String? {
        do {
            NSWorkspace.shared.activateFileViewerSelecting([try copy(video, into: FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask)[0])])
            return nil
        } catch { return "Not saved: \(error.localizedDescription)" }
    }
}
