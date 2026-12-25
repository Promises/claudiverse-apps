import ClaudiverseCore
import SwiftUI

/// One request: alarms above everything, then where it stands, then exactly what it asks.
struct ApprovalCard: View {
    let item: ApprovalItem
    let canRefuse: Bool
    var sending = false
    var error: String?
    var refuse: () -> Void = {}
    var refuseAndBlock: () -> Void = {}
    var pair: () -> Void = {}
    @State private var expanded = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            switch item.content {
            case .valid(let request, let machine, let judgement): valid(request, machine, judgement)
            case .unpaired:
                title("A machine this Mac is not paired with", detail: age)
                Text("Nothing of the request is shown, since nobody can say who made it.").foregroundStyle(.secondary)
                if item.isOpen { Button("Pair a Machine…", action: pair) }
            case .forged:
                AlarmBox(text: "This names a machine you are paired with, but that machine did not sign it. Somebody changed or invented it.")
                title("A false request", detail: age)
            case .unreadable:
                title("A request that cannot be read", detail: age)
                Text("It does not follow the protocol: a fault, or another version on the machine. It cannot be approved.").foregroundStyle(.secondary)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 12))
        .overlay { if item.isAlarming { RoundedRectangle(cornerRadius: 12).strokeBorder(Theme.bad, lineWidth: 1.5) } }
    }

    private var age: String { "asked \(relativeTime(iso: item.row.receivedAt))" }

    private func title(_ text: String, detail: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(verbatim: text).font(.headline)
            Text(verbatim: detail).font(.callout).foregroundStyle(.secondary)
        }
    }

    @ViewBuilder
    private func valid(_ request: AdminRequest, _ machine: String, _ judgement: Judgement) -> some View {
        ForEach(Array(judgement.alarms.enumerated()), id: \.offset) { _, alarm in
            if alarm.loud { AlarmBox(text: ApprovalWording.text(alarm)) } else { Label(ApprovalWording.text(alarm), systemImage: "info.circle").foregroundStyle(.secondary) }
        }
        if item.wrongHash { AlarmBox(text: ApprovalWording.wrongHash) }
        HStack(alignment: .firstTextBaseline) {
            title(machine, detail: [age, item.isOpen ? item.row.timeLeft() : nil].compactMap { $0 }.joined(separator: " · "))
            Spacer()
            Pill(text: item.replacedAt == nil ? ApprovalWording.title(judgement.standing) : ApprovalWording.replacedKey, color: ApprovalCard.color(item))
        }
        if let at = item.replacedAt {
            Label {
                Text(verbatim: ApprovalWording.replaced(on: Date(timeIntervalSince1970: TimeInterval(at)).formatted(date: .abbreviated, time: .shortened), judgement.standing))
                    .fixedSize(horizontal: false, vertical: true)
            } icon: { Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Theme.attention) }
        } else {
            // Not for a replaced key: nothing its reports say is a fact.
            if let text = ApprovalWording.explanation(judgement.standing) { Text(text).foregroundStyle(.secondary) }
            if case .over(let o) = onEnum(of: judgement.standing), let took = ApprovalWording.duration(o.result) { Text("Took \(took)").foregroundStyle(.secondary) }
        }
        if item.isOpen, item.row.state != "open" { Text(ApprovalWording.serverSaysOver).foregroundStyle(.secondary) }
        if item.isOpen { RequestDetail(request: request) } else {
            DisclosureGroup("What it asked for", isExpanded: $expanded) { if expanded { RequestDetail(request: request).padding(.top, 8) } }
        }
        if let error { Text(error).foregroundStyle(Theme.bad) }
        if case .sent(let s) = onEnum(of: judgement.standing), !s.accepted, canRefuse, item.replacedAt == nil {
            Button("Send Again", action: refuse).disabled(sending)
        } else if item.isOpen {
            HStack {
                Text(ApprovalWording.macCannotApprove).font(.callout).foregroundStyle(.secondary)
                Spacer()
                if canRefuse && !item.wrongHash {
                    Button("Refuse and Hide for 1 Hour", action: refuseAndBlock).help("Refuse, and neither list nor announce this machine's requests for an hour")
                    Button("Refuse", role: .destructive, action: refuse).buttonStyle(.borderedProminent).tint(Theme.bad)
                }
            }
            .disabled(sending)
        }
    }

    static func color(_ item: ApprovalItem) -> Color {
        guard case .valid(_, _, let j) = item.content, item.replacedAt == nil else { return Theme.muted }
        return switch onEnum(of: j.standing) {
        case .open: Theme.busy
        case .over(let o): j.alarms.contains(where: \.loud) ? Theme.bad : o.result.state == .ran && o.result.exitCode?.int32Value == 0 ? Theme.good : Theme.muted
        case .notConfirmed: Theme.bad
        case .timeOver, .sent: Theme.muted
        }
    }
}

struct AlarmBox: View {
    let text: String

    var body: some View {
        Label { Text(verbatim: text).fontWeight(.semibold).fixedSize(horizontal: false, vertical: true) } icon: { Image(systemName: "exclamationmark.octagon.fill") }
            .foregroundStyle(.white)
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.bad, in: RoundedRectangle(cornerRadius: 8))
    }
}

/// All a machine signed about what it asks. The command stands apart from what its caller claims.
struct RequestDetail: View {
    let request: AdminRequest

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(RequestDetail.count(request)).font(.callout).foregroundStyle(.secondary)
            if !request.changeable.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(request.changeable, id: \.index) { c in
                        Text("Argument \(c.index) \(ApprovalWording.changeable):").fontWeight(.semibold).foregroundStyle(Theme.attention)
                        CommandText(quoted: c.path)
                    }
                }
                .padding(10)
                .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(Theme.attention.opacity(0.7)))
            }
            field("Runs") { CommandText(quoted: request.exe) }
            field("Arguments") { CommandText(arguments: request.argv, marked: Set(request.changeable.map { Int($0.index) })) }
            if let script = request.script { field("Script, as argument \(RequestDetail.argument(of: script, in: request))") { CommandText(script: script.text) } }
            field("In the folder") { CommandText(quoted: request.cwd) }
            Text("Stopped after \(request.timeoutS) seconds." + (request.noOutput ? " The caller gets only the exit code, no output." : "")).foregroundStyle(.secondary)
            Text(ApprovalWording.notChecked).font(.callout).foregroundStyle(.secondary)
            Divider()
            field("The caller says why") { CommandText(quoted: request.why) }
            if !request.seat.isEmpty { field("The caller calls itself") { CommandText(quoted: request.seat) } }
            field("Asked by user \(request.caller.uid), process \(request.caller.pid), which calls itself") { CommandText(quoted: request.caller.process) }
        }
        .padding(12)
        .background(Color(nsColor: .textBackgroundColor).opacity(0.6), in: RoundedRectangle(cornerRadius: 8))
    }

    private func field(_ name: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(verbatim: name).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
            content()
        }
    }

    static func argument(of script: AdminScript, in request: AdminRequest) -> Int { request.argv.firstIndex(of: script.path) ?? 0 }

    /// "3 arguments, and a script of 12 lines".
    static func count(_ r: AdminRequest) -> String {
        let args = r.argv.count == 1 ? "1 argument" : "\(r.argv.count) arguments"
        guard let script = r.script else { return args }
        let n = displayScript(text: script.text).count
        return "\(args), and a script of \(n) line\(n == 1 ? "" : "s")"
    }
}
