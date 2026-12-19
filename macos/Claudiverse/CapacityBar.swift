import ClaudiverseCore
import SwiftUI

/**
 * The week at a glance, at the top of the Pool screen, as the web panel's
 * capacity bar: the subscriptions end to end, each as wide as its weekly
 * capacity in API list-price dollars (work-paid first), filled from the left
 * with the week's work use, then everything else. Last week's, smaller, under
 * it. A click opens the web panel's /stats for the breakdown. The layout and
 * wording are core's (barLayout and its sentences), shared with Android.
 */
struct CapacitySection: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @State private var stats: UsageStats?
    @State private var error: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Subscription capacity").font(.headline)
            if let stats {
                VStack(alignment: .leading, spacing: 14) {
                    CapacityBar(capacity: stats.capacity, summary: stats.summary, partial: stats.week.partial)
                    if let capacity = stats.previousCapacity, let summary = stats.previousSummary, !capacity.accounts.isEmpty {
                        CapacityBar(capacity: capacity, summary: summary, partial: false, small: true, heading: "Last week")
                    }
                }
                .contentShape(Rectangle())
                // The panel the server names (web_url), else beside the API: core's statsPage.
                .onTapGesture { if let url = stats.statsPage(apiBaseUrl: model.serverURL).flatMap(URL.init(string:)) { openURL(url) } }
                .help("Open the week's breakdown in the web panel: fleets, seats, accounts")
            } else if let error {
                Text(error).font(.callout).foregroundStyle(.secondary)
            } else {
                ProgressView().controlSize(.small)
            }
        }
        .task {
            while !Task.isCancelled {
                await load()
                try? await Task.sleep(for: .seconds(60))
            }
        }
    }

    private func load() async {
        do {
            stats = try await model.client.api.usageStats(week: nil)
            error = nil
        } catch {
            if Task.isCancelled || error is CancellationError { return }
            // Keep a bar already shown; say why only when there is none.
            if stats == nil {
                self.error = error.httpStatus == 404 ? "This server keeps no usage stats yet." : "Usage stats not read: \(error.message)"
            }
        }
    }
}

/// One week's bar: segment labels over the track, then what the week came to.
struct CapacityBar: View {
    let capacity: WeekCapacity
    let summary: UsageSummary
    /// The week is not over: the projection shows.
    let partial: Bool
    /// Last week's: thinner, without the segments' figures or the projection.
    var small = false
    var heading: String?

    static let workColor = Color(light: 0x7C3AED, dark: 0xA78BFA)
    static let otherColor = Color(light: 0x0891B2, dark: 0x22D3EE)

    private var trackHeight: CGFloat { small ? 10 : 18 }
    private var labelsHeight: CGFloat { small ? 15 : 30 }

    var body: some View {
        let layout = barLayout(capacity: capacity, summary: summary)
        VStack(alignment: .leading, spacing: 6) {
            if let heading { Text(heading).font(.callout.weight(.medium)).foregroundStyle(.secondary) }
            if layout.segments.isEmpty {
                Text("No subscription has a known capacity this week.").font(.callout).foregroundStyle(.secondary)
            } else {
                GeometryReader { geo in
                    VStack(alignment: .leading, spacing: 3) {
                        labels(layout, width: geo.size.width)
                        track(layout, width: geo.size.width)
                    }
                }
                .frame(height: labelsHeight + 3 + trackHeight)
            }
            if !layout.scaled && !layout.segments.isEmpty {
                note("Capacity unknown this week: no account has used enough of its week to measure. Drawn by plan.")
            }
            if let s = workCapacitySentence(layout: layout, summary: summary) { Text(s).font(small ? .callout : .body) }
            if let s = workOverSentence(layout: layout) { Text(s).font(.callout.weight(.medium)).foregroundStyle(Theme.bad) }
            if let s = overflowSentence(layout: layout) { note(s) }
            if !small, let s = projectionSentence(layout: layout, summary: summary, partial: partial) { note(s) }
            if !small, summary.apiKeysUsd > 0 { note("API keys served \(formatUsd(n: KotlinDouble(value: summary.apiKeysUsd)))") }
            if !small, !layout.omitted.isEmpty { note("Not drawn (capacity and plan unknown): \(layout.omitted.joined(separator: ", "))") }
            legend
        }
        .monospacedDigit()
    }

    private func labels(_ layout: BarLayout, width: CGFloat) -> some View {
        HStack(spacing: 0) {
            ForEach(layout.segments, id: \.label) { s in
                VStack(alignment: .leading, spacing: 1) {
                    Text(s.name).font(.caption.weight(.semibold)).lineLimit(1).truncationMode(.tail)
                    if !small { Text(s.hint).font(.caption2).foregroundStyle(.secondary).lineLimit(1).truncationMode(.tail) }
                }
                .padding(.leading, 4)
                .frame(width: width * s.widthPct / 100, alignment: .leading)
                .help("\(s.name): \(s.hint)")
            }
        }
    }

    private func track(_ layout: BarLayout, width: CGFloat) -> some View {
        ZStack(alignment: .leading) {
            Rectangle().fill(.quaternary)
            ForEach(Self.hatchedSpans(layout.segments), id: \.start) { span in
                Hatching().stroke(.secondary.opacity(0.35), lineWidth: 1)
                    .frame(width: width * span.width / 100)
                    .offset(x: width * span.start / 100)
            }
            Rectangle().fill(Self.workColor).frame(width: width * layout.workPct / 100)
            Rectangle().fill(Self.otherColor).frame(width: width * layout.otherPct / 100).offset(x: width * layout.workPct / 100)
            ForEach(Self.dividers(layout.segments), id: \.at) { d in
                // 1 pt between accounts; 2 pt in the text colour where the operator's own begin.
                Rectangle().fill(d.operatorStart ? Color.primary : Color(nsColor: .windowBackgroundColor))
                    .frame(width: d.operatorStart ? 2 : 1)
                    .offset(x: width * d.at / 100 - (d.operatorStart ? 1 : 0.5))
            }
        }
        .frame(width: width, height: trackHeight)
        .clipShape(RoundedRectangle(cornerRadius: 4))
    }

    private var legend: some View {
        HStack(spacing: 14) {
            swatch(Self.workColor, "Work \(formatUsd(n: KotlinDouble(value: summary.workUsd)))")
            swatch(Self.otherColor, "Non-work \(formatUsd(n: KotlinDouble(value: summary.otherUsd)))")
        }
        .font(.caption)
    }

    private func swatch(_ color: Color, _ text: String) -> some View {
        HStack(spacing: 5) {
            RoundedRectangle(cornerRadius: 2).fill(color).frame(width: 10, height: 10)
            Text(text)
        }
    }

    private func note(_ text: String) -> some View {
        Text(text).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
    }

    /// Where the segments meet, in percent of the bar, and whether the operator's own subscriptions start there.
    static func dividers(_ segments: [BarSegment]) -> [(at: Double, operatorStart: Bool)] {
        var at = 0.0
        var out: [(at: Double, operatorStart: Bool)] = []
        for (i, s) in segments.enumerated() {
            if i > 0 { out.append((at, s.operatorStart)) }
            at += s.widthPct
        }
        return out
    }

    /// The spans of segments drawn by plan alone (no dollars), in percent of the bar.
    static func hatchedSpans(_ segments: [BarSegment]) -> [(start: Double, width: Double)] {
        var at = 0.0
        var out: [(start: Double, width: Double)] = []
        for s in segments {
            if s.hatched { out.append((at, s.widthPct)) }
            at += s.widthPct
        }
        return out
    }
}

/// Diagonal stripes across its rect: a segment sized by its plan, not by dollars.
private struct Hatching: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path()
        var x = rect.minX - rect.height
        while x < rect.maxX {
            p.move(to: CGPoint(x: x, y: rect.maxY))
            p.addLine(to: CGPoint(x: x + rect.height, y: rect.minY))
            x += 6
        }
        return p
    }
}
