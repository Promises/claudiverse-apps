import ClaudiverseCore
import SwiftUI

/**
 * Machines asking to run one command as root: what waits, what became of the
 * rest, and every alarm about it. This Mac shows, checks and refuses. It does
 * not approve: seats run as the same user here, so only the phone can say yes.
 */
struct ApprovalsView: View {
    @Environment(AppModel.self) private var model
    @State private var pairing = false
    @State private var shown = 40

    var body: some View {
        let approvals = model.approvals
        Group {
            if model.phase != .signedIn { ContentUnavailableView("Not signed in", systemImage: "lock.shield") } else { list(approvals) }
        }
        .toolbar { Button { pairing = true } label: { Label("Machines and Devices", systemImage: "desktopcomputer.and.macbook") }.disabled(model.phase != .signedIn) }
        .sheet(isPresented: $pairing) { ApprovalPairingView(approvals: approvals) }
        // Time alone changes where a request stands; the lists are read again by the model.
        .task(id: model.phase == .signedIn) {
            guard model.phase == .signedIn else { return }
            await approvals.refresh()
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(10))
                await approvals.judge()
            }
        }
    }

    private func list(_ approvals: ApprovalsModel) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                if let problem = approvals.problem { AlarmBox(text: problem) }
                ForEach(approvals.changedKeys, id: \.machine.key) { AlarmBox(text: ApprovalWording.changedKey($0.machine.name)) }
                ForEach(Array(approvals.loose.enumerated()), id: \.offset) { _, alarm in
                    if alarm.loud { AlarmBox(text: ApprovalWording.loose(alarm)) } else { Text(ApprovalWording.loose(alarm)).foregroundStyle(.secondary) }
                }
                if approvals.readFailed || model.approvalsRead == .failed {
                    HStack {
                        Label("The server could not be read. Something may be waiting that is not shown.", systemImage: "exclamationmark.triangle").foregroundStyle(Theme.bad)
                        Spacer()
                        Button("Try Again") { Task { await approvals.refresh() } }
                    }
                }
                if approvals.pairings.machines.isEmpty { notPaired }
                if approvals.items.isEmpty && !approvals.readFailed && model.approvalsRead == .read {
                    Text("Nothing waits for an approval.").foregroundStyle(.secondary)
                }
                ForEach(approvals.items.prefix(shown)) { item in
                    ApprovalCard(item: item, canRefuse: approvals.refuseKey != nil && approvals.problem == nil,
                                 sending: hash(item).map(approvals.sending.contains) ?? false, error: hash(item).flatMap { approvals.errors[$0] },
                                 refuse: { Task { await approvals.refuse(item) } },
                                 refuseAndBlock: { Task { await approvals.refuseAndHide(item, minutes: 60) } },
                                 pair: { pairing = true })
                }
                if approvals.items.count > shown { Button("Show Older") { shown += 40 } }
            }
            .padding(20)
        }
    }

    private func hash(_ item: ApprovalItem) -> String? { if case .valid(let r, _, _) = item.content { r.hash_ } else { nil } }

    private var notPaired: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Not paired with any machine").font(.headline)
            Text("Pair a machine to see what it asks for. Until then this Mac cannot tell a real request from a false one, and shows neither.").foregroundStyle(.secondary)
            Button("Machines and Devices…") { pairing = true }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 12))
    }
}

/// In the main window's toolbar while something waits: opens the approvals.
struct ApprovalsButton: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if model.approvalsPage != nil || !model.approvalsOpen.isEmpty {
            Button { model.showApprovals() } label: { Label("Admin approvals", systemImage: "exclamationmark.shield.fill") }
                .foregroundStyle(Theme.attention)
                .help("A machine asks to run a command as root")
        }
    }
}

/// The same in the menu bar panel.
struct ApprovalsRow: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if model.approvalsPage != nil || !model.approvalsOpen.isEmpty {
            Button { model.showApprovals() } label: {
                Label("A machine asks to run a command as root", systemImage: "exclamationmark.shield.fill")
                    .foregroundStyle(Theme.attention)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }
}
