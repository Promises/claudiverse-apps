import ClaudiverseCore
import SwiftUI

/**
 * The operator's pause of fleets and seats, as the web panel has it. A pause
 * is a FREEZE: the seat keeps running but does no work. Its running turn is
 * interrupted once, its model calls are refused, and what is sent to it is
 * held until it resumes, when it gets what was held. Pausing and resuming is
 * for an app or super sign-in. Wording and state are core's (Pause.kt).
 */

/// Every fleet with its pause: a row each, "Paused since 14:02" and Pause or Resume. On the Pool screen.
struct FleetsPauseSection: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if !model.fleets.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text("Fleets").font(.headline)
                VStack(spacing: 0) {
                    ForEach(Array(model.fleets.enumerated()), id: \.element.fleet) { i, fleet in
                        if i > 0 { Divider() }
                        FleetPauseRow(fleet: fleet)
                    }
                }
                .padding(.horizontal, 12)
                .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 12))
            }
        }
    }
}

/// One fleet: its name and seats, the badge while paused, and the toggle (a pause asks first: it interrupts every seat).
struct FleetPauseRow: View {
    let fleet: Fleet
    @Environment(AppModel.self) private var model
    @State private var confirming = false
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                Text(fleet.fleet).fontWeight(.medium)
                Text(FleetPauseRow.seatCount(seats: fleet.seats.count, slots: fleet.runners.count)).font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            if let label = pauseLabel(fleet: fleet) { PausedBadge(text: label) }
            if model.canChangeSettings {
                PauseToggle(paused: fleet.paused, busy: busy, noun: "fleet") {
                    if fleet.paused { change(false) } else { confirming = true }
                }
            }
        }
        .padding(.vertical, 8)
        .overlay(alignment: .bottomTrailing) {
            if let error { Text(error).font(.caption).foregroundStyle(Theme.bad).offset(y: 12) }
        }
        .confirmationDialog(fleetPauseConfirm(fleet: fleet), isPresented: $confirming) {
            Button("Pause \(fleet.fleet)", role: .destructive) { change(true) }
        } message: {
            Text("Model calls are refused and what is sent is held until the fleet resumes.")
        }
    }

    /// "3 seats", "1 seat · 2 runner slots".
    static func seatCount(seats: Int, slots: Int) -> String {
        let s = "\(seats) seat\(seats == 1 ? "" : "s")"
        return slots > 0 ? "\(s) · \(slots) runner slot\(slots == 1 ? "" : "s")" : s
    }

    private func change(_ paused: Bool) {
        busy = true
        error = nil
        Task {
            do {
                _ = try await model.client.api.setFleetPaused(fleet: fleet.fleet, paused: paused)
                try? await model.client.fleets.refresh()
                await model.refreshSeats()
            } catch {
                self.error = error.message
            }
            busy = false
        }
    }
}

/// A seat's pause in its window's toolbar: the badge while paused, and Pause or Resume unless only its fleet holds it.
struct SeatPauseControl: View {
    let seat: Seat
    @Environment(AppModel.self) private var model
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        HStack(spacing: 6) {
            if let label = pauseLabel(seat: seat) {
                PausedBadge(text: label)
                    .help(seat.pausedByFleetOnly
                        ? "Frozen with its fleet: no model calls, sends held. Resume the fleet \(seat.pausedFleet ?? "") to resume it."
                        : "Frozen: no model calls; what is sent to this seat is held until it resumes.")
            }
            if model.canChangeSettings && seat.canTogglePause {
                PauseToggle(paused: seat.paused, busy: busy, noun: "seat") { change(!seat.paused) }
            }
            if let error { Text(error).font(.caption).foregroundStyle(Theme.bad).lineLimit(1) }
        }
    }

    private func change(_ paused: Bool) {
        busy = true
        error = nil
        Task {
            do {
                _ = try await model.client.api.setSeatPaused(seatId: seat.id, paused: paused)
                await model.refreshSeats()
            } catch {
                self.error = error.message
            }
            busy = false
        }
    }
}

/// "Paused since 14:02": what a paused fleet or seat shows.
struct PausedBadge: View {
    let text: String

    var body: some View {
        Label(text, systemImage: "pause.circle.fill")
            .labelStyle(.titleAndIcon)
            .font(.caption.weight(.semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 8).padding(.vertical, 3)
            .background(Theme.busy, in: Capsule())
    }
}

/// Pause or Resume, saying what each does.
struct PauseToggle: View {
    let paused: Bool
    let busy: Bool
    let noun: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Label(paused ? "Resume" : "Pause", systemImage: paused ? "play.circle" : "pause.circle")
                .labelStyle(.titleAndIcon)
        }
        .disabled(busy)
        .help(paused
            ? "Resume this \(noun): it gets what was held, and a line saying it was paused"
            : "Pause this \(noun): a running turn is interrupted, model calls are refused, sends are held")
    }
}
