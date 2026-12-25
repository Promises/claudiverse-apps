import AppKit
import ClaudiverseCore
import SwiftUI

/// Pairing: the machines this Mac believes, the operator's other devices, and this Mac's own key, which can only refuse.
struct ApprovalPairingView: View {
    let approvals: ApprovalsModel
    @Environment(\.dismiss) private var dismiss
    @State private var adding: Adding?
    @State private var error: String?
    @State private var removing: Removal?

    enum Adding: Identifiable {
        case machine(replacing: ApprovalPairings.Machine?), device
        var id: String { switch self { case .machine(let m): "machine \(m?.key ?? "")"; case .device: "device" } }
    }

    enum Removal { case machine(ApprovalPairings.Machine), device(ApprovalPairings.Device), key }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    if let error { AlarmBox(text: error) }
                    machines(approvals)
                    devices(approvals)
                    ownKey(approvals)
                }
                .padding(20)
            }
            Divider()
            HStack { Spacer(); Button("Done") { dismiss() }.keyboardShortcut(.defaultAction) }.padding(12)
        }
        .frame(width: 640, height: 620)
        .sheet(item: $adding) { AddKeyView(adding: $0, approvals: approvals) }
        .confirmationDialog(removalTitle, isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { r in
            Button("Remove", role: .destructive) { remove(r) }
        } message: { r in Text(removalText(r)) }
    }

    private func machines(_ a: ApprovalsModel) -> some View {
        section("Machines", "This Mac shows only what a paired machine has signed.") {
            ForEach(a.pairings.machines) { m in
                let host = a.hosts.first { $0.id == m.hostId }
                row(m.name, m.key, note: host?.blockedUntil.map { "Hidden until \(ApprovalPairingView.clock($0))" }) {
                    if let host, host.blockedUntil != nil { Button("Show Again") { act { try await a.block(hostId: host.id, minutes: 0) } } }
                    Button("New Key…") { adding = .machine(replacing: m) }
                    Button("Remove…") { removing = .machine(m) }
                }
            }
            Button("Pair a Machine…") { adding = .machine(replacing: nil) }
        }
    }

    private func devices(_ a: ApprovalsModel) -> some View {
        section("Your other devices", "Tell this Mac your phone's keys. Otherwise everything your phone approves is shown here as decided by somebody unknown.") {
            ForEach(a.pairings.devices) { d in
                row(d.name, d.key, note: d.canApprove ? "Can approve" : "Can only refuse") { Button("Remove…") { removing = .device(d) } }
            }
            Button("Add a Device's Key…") { adding = .device }
        }
    }

    private func ownKey(_ a: ApprovalsModel) -> some View {
        section("This Mac's refuse key", "It can only refuse, and asks for no fingerprint: any seat on this Mac could use it to refuse, and none to approve.") {
            if let key = a.refuseKey {
                FingerprintView(keyId: key.publicKey.id)
                let line = ApprovalPairingView.enrollLine(name: ApprovalPairingView.keyName(AppModel.clientName()), key: key.publicKey.base64)
                Text("On each machine, run as root:").foregroundStyle(.secondary)
                Text(verbatim: line).font(.callout.monospaced()).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                Text("It asks for the last eight groups. Type them from this screen. If it says that the key can approve, stop: --refuse-only is missing.").foregroundStyle(.secondary)
                Text(ApprovalWording.setUpSafely).foregroundStyle(.secondary)
                HStack {
                    Button("Copy the Line") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(line, forType: .string) }
                    Button("Offer It to the Machines") { act { try await a.offerRefuseKey(name: ApprovalPairingView.keyName(AppModel.clientName())) } }
                    Spacer()
                    Button("Remove…") { removing = .key }
                }
            } else {
                HStack {
                    Button("Make a Refuse Key") { act { try a.makeRefuseKey(); await a.judge() } }
                    if a.problem != nil { Button("Remove the Old One…") { removing = .key } }
                }
            }
        }
    }

    private func section(_ title: String, _ text: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.title3.weight(.semibold))
            Text(text).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            content()
        }
    }

    private func row(_ name: String, _ key: String, note: String?, @ViewBuilder _ buttons: () -> some View) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: name).fontWeight(.medium)
                Text(verbatim: [note, ApprovalPairings.id(key).map { fingerprintGroups(keyId: $0).prefix(4).joined(separator: " ") + " …" }].compactMap { $0 }.joined(separator: " · "))
                    .font(.callout).foregroundStyle(.secondary)
            }
            Spacer()
            buttons()
        }
        .padding(10)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
    }

    private func act(_ run: @escaping () async throws -> Void) {
        error = nil
        Task { do { try await run() } catch { self.error = error.message } }
    }

    private var removalTitle: String {
        switch removing {
        case .machine(let m): "Remove \(m.name)?"
        case .device(let d): "Remove \(d.name)'s key?"
        case .key, nil: "Remove this Mac's refuse key?"
        }
    }

    private func removalText(_ r: Removal) -> String {
        switch r {
        case .machine: "Its requests are no longer shown here, the old ones included. Your phone is not affected."
        case .device: "What it decides is then shown here as decided by somebody unknown."
        case .key: "Then this Mac cannot refuse. Also remove it on each machine: sudo cv-admind revoke, with its name."
        }
    }

    private func remove(_ r: Removal) {
        let a = approvals
        act {
            switch r {
            case .machine(let m): try a.change { $0.machines.removeAll { $0.key == m.key } }
            case .device(let d): try a.change { $0.devices.removeAll { $0.key == d.key } }
            case .key: try a.removeRefuseKey()
            }
            await a.judge()
        }
    }

    /// "14:02", or "26 Dec 09:05" another day.
    static func clock(_ iso: String) -> String {
        guard let at = parseServerTime(iso: iso)?.int64Value else { return iso }
        return pausedClock(at: at, now: Int64(Date().timeIntervalSince1970 * 1000))
    }

    /// The line for this Mac's key: always with --refuse-only.
    static func enrollLine(name: String, key: String) -> String { "cv-admind enroll --name \(name) --refuse-only \(key)" }

    /// "Lorem-Mac-refuse": 1 to 40 of the characters the machine takes.
    static func keyName(_ mac: String) -> String {
        let clean = String(mac.map { $0.isASCII && ($0.isLetter || $0.isNumber || "._-".contains($0)) ? $0 : "-" }.prefix(33)).trimmingCharacters(in: CharacterSet(charactersIn: "-."))
        return (clean.isEmpty ? "mac" : clean) + "-refuse"
    }
}

/// Take a key: choose or paste it, then compare its fingerprint, then name it. The key is kept only after that.
struct AddKeyView: View {
    let adding: ApprovalPairingView.Adding
    let approvals: ApprovalsModel
    @Environment(\.dismiss) private var dismiss
    @State private var pasted = ""
    /// The key taken, to be compared; none until one is chosen or pasted.
    @State private var key: PublicKey?
    @State private var hostId: Int64?
    @State private var name = ""
    /// No answer until one is given: a refuse-only key taken for more would hide an alarm.
    @State private var canApprove: Bool?
    @State private var same = false
    @State private var error: String?

    private var title: String {
        switch adding {
        case .machine(let old?): "A New Key for \(old.name)"
        case .machine: "Pair a Machine"
        case .device: "Add a Device's Key"
        }
    }

    private var replaced: String? { if case .machine(let old) = adding { old?.key } else { nil } }

    private var isMachine: Bool { if case .machine = adding { true } else { false } }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(verbatim: title).font(.title2.weight(.semibold))
            if let key { compare(key) } else { choose }
            if let error { Text(error).foregroundStyle(Theme.bad) }
            Spacer(minLength: 0)
            HStack {
                Button("Cancel") { dismiss() }.keyboardShortcut(.cancelAction)
                Spacer()
                if key != nil {
                    Button(isMachine ? "Pair" : "Add", action: save)
                        .buttonStyle(.borderedProminent)
                        .disabled(!same || (!isMachine && canApprove == nil) || name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .padding(20)
        .frame(width: 540, height: 470)
        .onAppear { if case .machine(let old?) = adding { name = old.name } }
    }

    @ViewBuilder
    private var choose: some View {
        if isMachine {
            Text("On the machine, as root: cv-admind pair").textSelection(.enabled)
            Text(ApprovalWording.setUpSafely).foregroundStyle(.secondary)
            offered(approvals.hosts.compactMap { h in h.publicKey.flatMap { key in approvals.pairings.machines.contains { $0.key == key } ? nil : (h.name, key, h.id) } })
        } else {
            Text("On the phone, open the approval app and show its keys. It says which one can approve.")
            offered(approvals.offeredDevices.filter { $0.publicKey != approvals.refuseKey?.publicKey.base64 }.map { ($0.name, $0.publicKey, nil) })
        }
        HStack {
            TextField(isMachine ? "Or paste the pairing code" : "Or paste the public key", text: $pasted).textFieldStyle(.roundedBorder)
            Button("Next") { take(pasted, name: nil, host: nil) }.disabled(pasted.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
    }

    @ViewBuilder
    private func offered(_ keys: [(String, String, Int64?)]) -> some View {
        if keys.isEmpty { Text(isMachine ? "The server lists no other machine." : "The server lists none.").foregroundStyle(.secondary) } else {
            Text("The server lists these. It could show a false one, so you compare the fingerprint next.").foregroundStyle(.secondary)
            ScrollView { VStack(alignment: .leading) { ForEach(keys, id: \.1) { k in Button { take(k.1, name: k.0, host: k.2) } label: { Text(verbatim: k.0) } } } }.frame(maxHeight: 120)
        }
    }

    @ViewBuilder
    private func compare(_ key: PublicKey) -> some View {
        FingerprintView(keyId: key.id)
        Text(isMachine ? ApprovalWording.compare : "Compare all 16 groups with the other device's own screen. If one differs, stop.").fixedSize(horizontal: false, vertical: true)
        Toggle("All 16 groups are the same", isOn: $same)
        TextField("Name", text: $name).textFieldStyle(.roundedBorder)
        if !isMachine {
            Picker("This key", selection: $canApprove) {
                Text("can approve").tag(Bool?.some(true))
                Text("can only refuse").tag(Bool?.some(false))
            }
            .pickerStyle(.radioGroup)
        }
        if case .machine(let old?) = adding { Text("The key \(old.name) had until now stays, for reading its older requests.").foregroundStyle(.secondary) }
    }

    private func take(_ text: String, name: String?, host: Int64?) {
        do {
            let parsed = try PublicKey.companion.parse(base64: AddKeyView.key(in: text, isMachine: isMachine))
            // Of a pasted code: the server's entry with the same key, if it lists one.
            let host = host ?? (isMachine ? approvals.hosts.first { $0.publicKey == parsed.base64 }?.id : nil)
            let objection = isMachine ? approvals.pairings.objection(toMachine: parsed.base64, hostId: host, replacing: replaced)
                : parsed.base64 == approvals.refuseKey?.publicKey.base64 ? ApprovalWording.ownKey : nil
            if let objection { error = objection; return }
            key = parsed
            hostId = host
            error = nil
            same = false
            if let name, self.name.isEmpty { self.name = name }
        } catch { self.error = "This is not a \(isMachine ? "pairing code" : "public key"): \(error.message)" }
    }

    /// The key in a pairing code, "cv-admin-host:1:<key>"; a bare key as it is.
    static func key(in text: String, isMachine: Bool) -> String {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let prefix = "cv-admin-host:1:"
        return isMachine && t.hasPrefix(prefix) ? String(t.dropFirst(prefix.count)) : t
    }

    private func save() {
        guard let key, same else { return }
        let a = approvals
        let name = name.trimmingCharacters(in: .whitespaces)
        do {
            if case .machine(let old) = adding {
                let host = hostId ?? old?.hostId
                try a.change { $0.pair(name: name, key: key.base64, hostId: host, replacing: old?.key, now: Int64(Date().timeIntervalSince1970)) }
            } else if let canApprove {
                try a.change { p in
                    p.devices.removeAll { $0.key == key.base64 }
                    p.devices.append(.init(name: name, key: key.base64, canApprove: canApprove))
                }
            }
            Task { await a.judge() }
            dismiss()
        } catch { self.error = error.localizedDescription }
    }
}
