import ClaudiverseCore
import SwiftUI

/**
 * Machines asking to run one command as root. This Mac shows that they ask,
 * and does not approve: seats run as the same user here, so only the phone
 * can say yes. Nothing in the server's list is checked, so it names neither
 * the machine nor the command.
 */
struct ApprovalsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if model.phase != .signedIn {
            ContentUnavailableView("Not signed in", systemImage: "lock.shield")
        } else {
            ApprovalsList(open: model.approvalsOpen, read: model.approvalsRead) { Task { try? await model.client.approvals.refresh() } }
        }
    }
}

/// The list as the server has it. An empty one that could not be read never looks like "nothing waits".
struct ApprovalsList: View {
    let open: [RelayedRequest]
    let read: ApprovalsRead
    let retry: () -> Void

    var body: some View {
        if !open.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                if read == .failed { failed }
                Text("Approving is not possible yet. A request that nobody answers runs nothing, and ends by itself.").foregroundStyle(.secondary)
                ScrollView {
                    VStack(spacing: 8) { ForEach(open, id: \.id) { row($0) } }
                }
            }
            .padding(20)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        } else {
            switch read {
            case .read:
                ContentUnavailableView("Nothing waits for an approval", systemImage: "checkmark.shield",
                                       description: Text("When a machine asks to run a command as root, it shows here and on your phone."))
            case .failed:
                ContentUnavailableView {
                    Label("The list could not be read", systemImage: "exclamationmark.triangle")
                } description: {
                    Text("Something may be waiting. Look on your phone, or try again.")
                } actions: {
                    Button("Try Again", action: retry)
                }
            default:
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
    }

    private var failed: some View {
        HStack {
            Label("The list could not be read again, so it may be old.", systemImage: "exclamationmark.triangle").foregroundStyle(Theme.bad)
            Spacer()
            Button("Try Again", action: retry)
        }
    }

    private func row(_ r: RelayedRequest) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Image(systemName: "exclamationmark.shield").foregroundStyle(Theme.attention)
            VStack(alignment: .leading, spacing: 2) {
                Text("A machine asks for an approval").fontWeight(.medium)
                Text(ApprovalsList.detail(r, now: Int64(Date().timeIntervalSince1970 * 1000))).font(.callout).foregroundStyle(.secondary)
            }
            Spacer()
        }
        .padding(12)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 10))
    }

    /// "Asked 2m ago · about 7 min left", by the server's word.
    static func detail(_ r: RelayedRequest, now: Int64) -> String {
        ["Asked \(relativeTime(iso: r.receivedAt))", r.timeLeft(now: now)].filter { !$0.isEmpty }.joined(separator: " · ")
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
