import AppKit
import ClaudiverseCore
import Foundation
import UserNotifications

/**
 * A notification when a seat asks for the operator, once per request: a
 * request the operator has already been told about is not told again, and
 * one that is resolved takes its notification with it. Clicking one opens
 * the seat.
 */
@MainActor
@Observable
final class Notifier: NSObject, UNUserNotificationCenterDelegate {
    @ObservationIgnored var onOpen: ((Int64) -> Void)?
    /// A Trello write request's notification was clicked.
    @ObservationIgnored var onOpenTrello: (() -> Void)?
    /// The notification that a machine asks for an approval was clicked.
    @ObservationIgnored var onOpenApprovals: (() -> Void)?
    /// False when macOS has notifications for this app switched off; nil until known.
    private(set) var allowed: Bool?
    /// What each seat was last notified for: its request id and when the request last changed.
    @ObservationIgnored private var told: [Int64: String] = [:]
    @ObservationIgnored private var first = true
    /// The same for Trello write requests, by request id.
    @ObservationIgnored private var toldTrello: [Int64: String] = [:]
    @ObservationIgnored private var firstTrello = true
    /// The same for the page that a machine asks for an approval; there is one at most.
    @ObservationIgnored private var toldApprovals: String?
    @ObservationIgnored private var firstApprovals = true
    @ObservationIgnored private var seatsAsking = 0
    @ObservationIgnored private var trelloAsking = 0

    override init() {
        super.init()
        UNUserNotificationCenter.current().delegate = self
        Self.installSound()
    }

    func requestPermission() {
        let center = UNUserNotificationCenter.current()
        center.requestAuthorization(options: [.alert, .sound, .badge]) { [weak self] granted, error in
            center.getNotificationSettings { settings in
                log.notice("notifications: granted=\(granted) authorization=\(settings.authorizationStatus.rawValue) alerts=\(settings.alertSetting.rawValue) error=\(error?.localizedDescription ?? "none", privacy: .public)")
                let on = settings.authorizationStatus == .authorized && settings.alertSetting == .enabled
                Task { @MainActor in self?.allowed = on }
            }
        }
    }

    /// Read the setting again: the operator may have changed it in System Settings meanwhile.
    func recheck() {
        UNUserNotificationCenter.current().getNotificationSettings { [weak self] settings in
            let on = settings.authorizationStatus == .authorized && settings.alertSetting == .enabled
            Task { @MainActor in self?.allowed = on }
        }
    }

    /// System Settings › Notifications, at this app.
    static func openSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension?id=\(Bundle.main.bundleIdentifier ?? "")") {
            NSWorkspace.shared.open(url)
        }
    }

    /// The open requests now. The first read only records them: requests already open at launch were seen elsewhere.
    func update(_ open: [Int64: HumanRequest]) {
        let center = UNUserNotificationCenter.current()
        for (seat, request) in open {
            let stamp = "\(request.id)@\(request.updatedAt ?? "")"
            if told[seat] == stamp { continue }
            told[seat] = stamp
            if first { continue }
            let content = UNMutableNotificationContent()
            content.title = request.seatTitle
            content.body = request.summary
            content.sound = Self.sound
            content.userInfo = ["seat": seat]
            center.add(UNNotificationRequest(identifier: id(seat), content: content, trigger: nil)) { error in
                log.notice("notification for seat \(seat): \(error?.localizedDescription ?? "posted", privacy: .public)")
            }
        }
        let gone = told.keys.filter { open[$0] == nil }
        gone.forEach { told[$0] = nil }
        center.removeDeliveredNotifications(withIdentifiers: gone.map(id))
        first = false
        seatsAsking = open.count
        updateBadge()
    }

    /**
     * Open Trello write requests now, as for seats: a notification once per
     * request (and again when the seat asks again), none for those already
     * open at launch, and one decided or gone takes its notification with it.
     */
    func updateTrello(_ open: [TrelloWriteRequest]) {
        let center = UNUserNotificationCenter.current()
        for r in open {
            let stamp = r.updatedAt ?? r.insertedAt ?? ""
            if toldTrello[r.id] == stamp { continue }
            toldTrello[r.id] = stamp
            if firstTrello { continue }
            let content = UNMutableNotificationContent()
            content.title = "Trello write access"
            content.body = r.prompt + (r.reason.map { ": \($0)" } ?? "")
            content.sound = Self.sound
            content.userInfo = ["trello": r.id]
            center.add(UNNotificationRequest(identifier: trelloId(r.id), content: content, trigger: nil)) { error in
                log.notice("notification for trello request \(r.id): \(error?.localizedDescription ?? "posted", privacy: .public)")
            }
        }
        let ids = Set(open.map(\.id))
        let gone = toldTrello.keys.filter { !ids.contains($0) }
        gone.forEach { toldTrello[$0] = nil }
        center.removeDeliveredNotifications(withIdentifiers: gone.map(trelloId))
        firstTrello = false
        trelloAsking = open.count
        updateBadge()
    }

    /**
     * A machine asks for an admin approval. The words are ours and fixed:
     * nothing the server or a seat wrote belongs on a lock screen here.
     */
    func updateApprovals(_ page: HumanRequest?) {
        let center = UNUserNotificationCenter.current()
        let stamp = page.map { "\($0.id)@\($0.updatedAt ?? "")" }
        if let stamp, stamp != toldApprovals, !firstApprovals {
            let content = UNMutableNotificationContent()
            content.title = "Admin approval"
            content.body = "A machine asks to run a command as root."
            content.sound = Self.sound
            content.userInfo = ["approvals": true]
            center.add(UNNotificationRequest(identifier: Self.approvalsId, content: content, trigger: nil)) { error in
                log.notice("notification for an admin approval: \(error?.localizedDescription ?? "posted", privacy: .public)")
            }
        }
        if stamp == nil { center.removeDeliveredNotifications(withIdentifiers: [Self.approvalsId]) }
        toldApprovals = stamp
        firstApprovals = false
        updateBadge()
    }

    private static let approvalsId = "admin-approvals"

    private func updateBadge() {
        let n = seatsAsking + trelloAsking + (toldApprovals == nil ? 0 : 1)
        NSApplication.shared.dockTile.badgeLabel = n == 0 ? nil : "\(n)"
    }

    private func trelloId(_ id: Int64) -> String { "trello-\(id)" }

    /// The poke's name in ~/Library/Sounds: the app's own, so it cannot clash with another app's sound.
    private static let soundFile = "Claudiverse Poke.caf"

    /// "You were poked": a seat asking for the operator. See [installSound].
    static let sound = UNNotificationSound(named: UNNotificationSoundName(soundFile))

    /**
     * Put the poke where Notification Center finds it. It looks a sound up
     * among the system's and the user's sounds (~/Library/Sounds), not in the
     * app's bundle: from the bundle alone it logged "not in the collections"
     * and played the default sound. Copied from the bundle (Sounds/poke.caf;
     * CAF, since a notification sound cannot be MP3) when missing or changed.
     */
    static func installSound() {
        guard let source = Bundle.main.url(forResource: "poke", withExtension: "caf") else { return }
        let fm = FileManager.default
        let folder = fm.homeDirectoryForCurrentUser.appendingPathComponent("Library/Sounds", isDirectory: true)
        let target = folder.appendingPathComponent(soundFile)
        if fm.contentsEqual(atPath: source.path, andPath: target.path) { return }
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            if fm.fileExists(atPath: target.path) { try fm.removeItem(at: target) }
            try fm.copyItem(at: source, to: target)
        } catch {
            log.error("notification sound not installed: \(error.localizedDescription, privacy: .public)")
        }
    }

    private func id(_ seat: Int64) -> String { "seat-\(seat)" }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        let info = response.notification.request.content.userInfo
        if info["trello"] != nil {
            await MainActor.run { onOpenTrello?() }
            return
        }
        if info["approvals"] != nil {
            await MainActor.run { onOpenApprovals?() }
            return
        }
        guard let seat = info["seat"] as? Int64 else { return }
        await MainActor.run { onOpen?(seat) }
    }

    /// Shown even while the app is in front: the seat may not be the one on screen.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }
}
