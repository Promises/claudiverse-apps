package dev.claudiverse.core

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The operator's pause of a fleet or a seat: a FREEZE. The seat keeps
 * running but does no work: its running turn is interrupted once, its model
 * calls are refused, and what is sent to it (sends, pings, scheduled prompts)
 * is held until it resumes, when it gets what was held. A paused fleet's
 * runner slots claim nothing.
 */
data class FleetPause(val fleet: String, val paused: Boolean, val pausedSince: String?, val pausedBy: String?) {
    companion object {
        fun from(o: JsonObject) = FleetPause(o.requireStr("fleet"), o.flag("paused"), o.str("paused_since"), o.str("paused_by"))
    }
}

/** A seat paused only through its fleet: it has no Resume of its own; the fleet is what resumes it. */
val Seat.pausedByFleetOnly: Boolean get() = paused && pausedReason == "fleet"

/** The seat's own Pause or Resume is offered: not while it is paused only through its fleet. */
val Seat.canTogglePause: Boolean get() = !pausedByFleetOnly

/**
 * A paused seat's badge, as the web's: "Paused since 14:02", or "Paused
 * (fleet runejs) since 14:02" when its fleet's pause holds it; null when it
 * is not paused.
 */
fun pauseLabel(seat: Seat, now: Long = nowEpochMs(), zone: TimeZone = TimeZone.currentSystemDefault()): String? =
    pauseLabel(seat.paused, seat.pausedReason, seat.pausedSince, seat.pausedFleet, now, zone)

/** A paused fleet's badge: "Paused since 14:02"; null when it is not paused. */
fun pauseLabel(fleet: Fleet, now: Long = nowEpochMs(), zone: TimeZone = TimeZone.currentSystemDefault()): String? =
    pauseLabel(fleet.paused, "fleet", fleet.pausedSince, null, now, zone)

fun pauseLabel(paused: Boolean, reason: String?, since: String?, fleet: String?, now: Long, zone: TimeZone): String? {
    if (!paused) return null
    val at = parseServerTime(since)?.let { " since " + pausedClock(it, now, zone) }.orEmpty()
    return if (reason == "fleet" && !fleet.isNullOrBlank()) "Paused (fleet $fleet)$at" else "Paused$at"
}

/** "14:02" today, "19 Dec 14:02" another day, in [zone]. */
@OptIn(ExperimentalTime::class)
fun pausedClock(at: Long, now: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String {
    val t = Instant.fromEpochMilliseconds(at).toLocalDateTime(zone)
    val hm = "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"
    if (t.date == Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date) return hm
    return "${t.day} ${t.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} $hm"
}

/** The confirm before pausing a whole fleet: "Pause 3 seats in runejs? Running turns are interrupted." */
fun fleetPauseConfirm(fleet: Fleet): String {
    val n = fleet.seats.size
    return "Pause $n seat${if (n == 1) "" else "s"} in ${fleet.fleet}? Running turns are interrupted."
}

/** A send held because its seat is paused: "Held: <the server's reason>". Not an error, and not busy. */
fun heldNotice(reason: String?): String = "Held: " + (reason?.trim()?.takeIf { it.isNotEmpty() } ?: "the seat is paused; it gets this when it resumes")

@OptIn(ExperimentalTime::class)
private fun nowEpochMs(): Long = Clock.System.now().toEpochMilliseconds()
