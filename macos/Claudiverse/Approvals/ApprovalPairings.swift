import ClaudiverseCore
import CryptoKit
import Foundation

/**
 * What this Mac keeps for admin approvals: the machines it is paired with, the
 * operator's other devices, and what it has refused. Requests and results are
 * not kept; the server has 30 days of them, and each is checked every time it
 * is shown.
 *
 * Every seat on this Mac runs as the same user and can change this file. So
 * nothing here may ever count as a yes: this Mac can only refuse.
 */
struct ApprovalPairings: Codable, Equatable {
    struct Machine: Codable, Equatable, Identifiable {
        /// The name the operator chose. The one a machine gives itself is only a claim.
        var name: String
        /// Base64, as the protocol writes it.
        var key: String
        /// Earlier keys, each with the time (Unix seconds) it was replaced. What they signed can be read, and is never believed.
        var oldKeys: [OldKey] = []
        /// Which entry of the server's list it was paired from: a hint, to notice another key being offered there.
        var hostId: Int64?
        var id: String { key }
    }

    struct OldKey: Codable, Equatable {
        var key: String
        var until: Int64
    }

    struct Device: Codable, Equatable, Identifiable {
        var name: String
        var key: String
        /// False for a key that may only refuse.
        var canApprove: Bool
        var id: String { key }
    }

    /// A refusal given here: kept before it is sent, so that a crash in between never looks like somebody else's.
    struct Refusal: Codable, Equatable {
        /// The sealed answer, to send the very same one again.
        var answer: String
        /// The refuse key it is signed with, and the machine's key that signed the request.
        var keyId: String
        var hostKeyId: String
        var at: Int64
        /// What the machine said about it. Not signed: only the result tells what happened.
        var code: String?
        var accepted: Bool { code == "accepted" }
    }

    /**
     * The file's format. Any field added later must be optional, or raise this
     * and be filled in by [ApprovalStore.load]: a missing one makes the file
     * unreadable, defaults or not.
     */
    static let format = 1
    var version = Self.format
    var machines: [Machine] = []
    var devices: [Device] = []
    /// By request hash.
    var refusals: [String: Refusal] = [:]
    /// Ids of every refuse key this Mac has had, the present one too: what they refused was refused here.
    var ownKeyIds: [String] = []

    /**
     * The machine a request came from, by the key that signed it, and when that
     * key was replaced, if it was. An old key reads only what says it was made
     * before. That proves nothing, since whoever has the key writes the time.
     */
    func machine(signing keyId: String, created: Int64) -> (machine: Machine, replacedAt: Int64?)? {
        if let m = machines.first(where: { Self.id($0.key) == keyId }) { return (m, nil) }
        for m in machines {
            if let old = m.oldKeys.first(where: { Self.id($0.key) == keyId && created <= $0.until }) { return (m, old.until) }
        }
        return nil
    }

    var machineKeys: [PublicKey] {
        machines.flatMap { [$0.key] + $0.oldKeys.map(\.key) }.compactMap { try? PublicKey.companion.parse(base64: $0) }
    }

    /// The other devices' keys, by what each may do.
    var otherKeys: KeyIds {
        KeyIds(approve: Set(devices.filter(\.canApprove).compactMap { Self.id($0.key) }),
               refuseOnly: Set(devices.filter { !$0.canApprove }.compactMap { Self.id($0.key) }))
    }

    /// This Mac's own keys. It has none that approves.
    func ownKeys(_ current: RefuseKey?) -> KeyIds {
        KeyIds(approve: [], refuseOnly: Set(ownKeyIds + [current?.publicKey.id].compactMap { $0 }))
    }

    /// Pair a machine, or give a paired one its new key: the old one stays, for reading what it signed before.
    mutating func pair(name: String, key: String, hostId: Int64?, replacing old: String? = nil, now: Int64) {
        if let old, let i = machines.firstIndex(where: { $0.key == old }), old != key {
            machines[i].oldKeys.append(OldKey(key: old, until: now))
            machines[i].key = key
            machines[i].name = name
            machines[i].hostId = hostId
        } else if let i = machines.firstIndex(where: { $0.key == key }) {
            machines[i].name = name
            machines[i].hostId = hostId
        } else {
            machines.append(Machine(name: name, key: key, hostId: hostId))
        }
    }

    /// Why [key] may not be taken for a machine, if so. A paired machine's other key comes in only by replacing the old one on purpose.
    func objection(toMachine key: String, hostId: Int64?, replacing old: String? = nil) -> String? {
        if let m = machines.first(where: { $0.key == key }) { return ApprovalWording.alreadyPaired(m.name) }
        if let m = machines.first(where: { $0.oldKeys.contains { $0.key == key } }) { return ApprovalWording.replacedBefore(m.name) }
        if let hostId, let m = machines.first(where: { $0.hostId == hostId && $0.key != old }) { return ApprovalWording.otherKeyForPaired(m.name) }
        return nil
    }

    /// Refusals older than the server's 30 days have nothing left to belong to.
    mutating func forgetOldRefusals(now: Int64) { refusals = refusals.filter { now - $0.value.at < 40 * 86_400 } }

    static func id(_ key: String) -> String? { (try? PublicKey.companion.parse(base64: key))?.id }
}

/// The file it is kept in, readable by the operator's account only.
struct ApprovalStore {
    let folder: URL
    private var file: URL { folder.appendingPathComponent("approvals.json") }
    private var keyFile: URL { folder.appendingPathComponent("refuse.key") }

    init(folder: URL = AppFolder.support) { self.folder = folder }

    enum Failure: LocalizedError {
        case unreadable
        case newer
        case keyUnusable

        var errorDescription: String? {
            switch self {
            case .unreadable: "The file with this Mac's pairings cannot be read. It was left as it is."
            case .newer: "The file with this Mac's pairings is from a newer version of the app. It was left as it is."
            case .keyUnusable: "This Mac's refuse key cannot be used any more. Remove it, and enroll a new one."
            }
        }
    }

    /// Nothing yet is an empty one. A file that cannot be read is an error: starting over would drop every pairing in silence.
    func load() throws -> ApprovalPairings {
        guard FileManager.default.fileExists(atPath: file.path) else { return ApprovalPairings() }
        guard let pairings = try? JSONDecoder().decode(ApprovalPairings.self, from: Data(contentsOf: file)) else { throw Failure.unreadable }
        // Written by a later app: saving it from here would drop what this one does not know.
        guard pairings.version <= ApprovalPairings.format else { throw Failure.newer }
        return pairings
    }

    func save(_ pairings: ApprovalPairings) throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .prettyPrinted]
        try write(encoder.encode(pairings), to: file)
    }

    private func write(_ data: Data, to url: URL) throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        let new = folder.appendingPathComponent(".\(url.lastPathComponent).new")
        try? FileManager.default.removeItem(at: new)
        guard FileManager.default.createFile(atPath: new.path, contents: data, attributes: [.posixPermissions: 0o600]) else { throw CocoaError(.fileWriteUnknown) }
        _ = try FileManager.default.replaceItemAt(url, withItemAt: new)
    }

    // MARK: this Mac's key

    /**
     * This Mac's key, which may only refuse. It is in the Secure Enclave and
     * asks for no fingerprint, so any seat on this Mac can refuse with it,
     * and the machine must never take an approval from it. An approve key
     * does not exist here.
     */
    func refuseKey() throws -> RefuseKey? {
        guard FileManager.default.fileExists(atPath: keyFile.path) else { return nil }
        do { return try RefuseKey(SecureEnclave.P256.Signing.PrivateKey(dataRepresentation: Data(contentsOf: keyFile))) } catch { throw Failure.keyUnusable }
    }

    func makeRefuseKey() throws -> RefuseKey {
        if let key = try refuseKey() { return key }
        let key = try SecureEnclave.P256.Signing.PrivateKey()
        try write(key.dataRepresentation, to: keyFile)
        return try RefuseKey(key)
    }

    func removeRefuseKey() throws { try FileManager.default.removeItem(at: keyFile) }
}

/// Signs refusals. The tests use one that is not in the Secure Enclave.
struct RefuseKey {
    let publicKey: PublicKey
    private let sign: (Data) throws -> Data

    init(_ key: SecureEnclave.P256.Signing.PrivateKey) throws {
        publicKey = try PublicKey.companion.parse(base64: key.publicKey.derRepresentation.base64EncodedString())
        sign = { try key.signature(for: $0).derRepresentation }
    }

    init(_ key: P256.Signing.PrivateKey) throws {
        publicKey = try PublicKey.companion.parse(base64: key.publicKey.derRepresentation.base64EncodedString())
        sign = { try key.signature(for: $0).derRepresentation }
    }

    /// The sealed answer "refuse" to [request], as it is sent.
    func refuse(_ request: AdminRequest) throws -> String {
        let answer = refusal(request: request, key: publicKey)
        return try answer.sealed(signature: sign(answer.dataToSign()))
    }
}
