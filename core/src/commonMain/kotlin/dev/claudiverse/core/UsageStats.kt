package dev.claudiverse.core

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * A week's Anthropic use against the subscriptions' weekly capacity, in API
 * list-price dollars (what the calls would cost at API prices, not what a
 * subscription bills), as GET /api/usage/stats has it. The web panel's
 * /stats page and capacity bar draw the same.
 */
data class UsageStats(
    val week: UsageWeek,
    val previousWeek: UsageWeek?,
    val summary: UsageSummary,
    val previousSummary: UsageSummary?,
    val capacity: WeekCapacity,
    val previousCapacity: WeekCapacity?,
    /** The web panel's base URL, no trailing slash (server 65ec98a, its WEB_URL); null where the deployment has none. */
    val webUrl: String? = null,
) {
    /** The web panel's /stats, for the breakdown behind the bar ([statsPageUrl]). */
    fun statsPage(apiBaseUrl: String): String? = statsPageUrl(webUrl, apiBaseUrl)

    companion object {
        fun from(o: JsonObject): UsageStats {
            val summary = o.obj("summary")
            val capacity = o.obj("capacity")
            return UsageStats(
                week = UsageWeek.from(o.obj("week") ?: throw ApiException("Server sent no week")),
                previousWeek = o.obj("previous_week")?.let(UsageWeek::from),
                summary = UsageSummary.from(summary?.obj("this") ?: throw ApiException("Server sent no summary")),
                previousSummary = summary.obj("previous")?.let(UsageSummary::from),
                capacity = WeekCapacity.from(capacity?.obj("this")),
                previousCapacity = capacity?.obj("previous")?.let(WeekCapacity::from),
                webUrl = o.str("web_url")?.takeIf { it.isNotBlank() },
            )
        }
    }
}

/**
 * The web panel's /stats page: [webUrl] + "/stats" where the server says
 * where its panel is; otherwise the API's host on the panel's usual port
 * (4080), as this deployment runs it. Null for an API address with no host.
 */
fun statsPageUrl(webUrl: String?, apiBaseUrl: String): String? {
    webUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { return "$it/stats" }
    val api = runCatching { Url(apiBaseUrl.trim()) }.getOrNull()?.takeIf { it.host.isNotEmpty() && apiBaseUrl.contains("://") } ?: return null
    return URLBuilder(protocol = api.protocol, host = api.host, port = WEB_PANEL_PORT, pathSegments = listOf("stats")).buildString()
}

/** Where the web panel listens beside the API when the server does not say ([statsPageUrl]). */
const val WEB_PANEL_PORT = 4080

/** Monday to the next Monday ([end], exclusive) in the operator's zone; [partial] while it is not over. */
data class UsageWeek(val start: String, val end: String, val partial: Boolean, val elapsedFraction: Double?) {
    companion object {
        fun from(o: JsonObject) = UsageWeek(o.text("start"), o.text("end"), o.flag("partial"), o.double("elapsed_fraction"))
    }
}

/** A week's use: work's and everything else's, and a partial week's work use projected to the whole week. */
data class UsageSummary(
    val workUsd: Double,
    val otherUsd: Double,
    val totalUsd: Double,
    /** What API keys (no weekly capacity) served. */
    val apiKeysUsd: Double,
    /** A partial week's work use at its pace so far, for the whole week; null when the week is over. */
    val projectedWorkUsd: Double?,
) {
    companion object {
        fun from(o: JsonObject) = UsageSummary(
            workUsd = o.double("work_usd") ?: 0.0,
            otherUsd = o.double("other_usd") ?: 0.0,
            totalUsd = o.double("total_usd") ?: 0.0,
            apiKeysUsd = o.double("api_keys_usd") ?: 0.0,
            projectedWorkUsd = o.double("projected_work_usd"),
        )
    }
}

/**
 * A subscription account's weekly capacity in dollars. "measured": from its
 * own use over its utilization; "plan": sized from the measured accounts by
 * its plan; "unknown": neither.
 */
data class CapacityAccount(
    val label: String,
    /** "work" or "operator". */
    val paidBy: String,
    val capacityUsd: Double?,
    val method: String,
    val planUnits: Double?,
    /** A past week without a reading of its own, shown with today's value. */
    val currentEstimate: Boolean,
) {
    companion object {
        fun from(o: JsonObject) = CapacityAccount(
            label = o.text("label"),
            paidBy = o.str("paid_by") ?: "operator",
            capacityUsd = o.double("capacity_usd"),
            method = o.str("method") ?: "unknown",
            planUnits = o.double("plan_units"),
            currentEstimate = o.flag("current_estimate"),
        )
    }
}

/** The subscriptions of a week, in bar order: work's first, then the operator's. */
data class WeekCapacity(val accounts: List<CapacityAccount>) {
    companion object {
        fun from(o: JsonObject?) = WeekCapacity(o?.array("accounts").objects().map(CapacityAccount::from))
    }
}

/** One account on the bar. [widthPct] is its share of the bar, 0-100. */
data class BarSegment(
    val label: String,
    /** "work-2" → "WORK 2". */
    val name: String,
    val paidBy: String,
    val method: String,
    val capacityUsd: Double?,
    val widthPct: Double,
    /** Drawn hatched: sized only by its plan, with no dollars to it. */
    val hatched: Boolean,
    val currentEstimate: Boolean,
    /** The first of the operator's subscriptions: where work's capacity ends. */
    val operatorStart: Boolean,
) {
    /** "$2,767 · measured", as under its label. */
    val hint: String get() = listOfNotNull(
        capacityUsd?.let(::formatUsd),
        when (method) { "measured" -> "measured"; "plan" -> "by plan"; else -> "unknown" },
        "current estimate".takeIf { currentEstimate },
    ).joinToString(" · ")
}

data class BarLayout(
    val segments: List<BarSegment>,
    /** Accounts with neither a capacity nor a plan: not drawn. */
    val omitted: List<String>,
    /** The bar has a dollar scale (some account's capacity is known). */
    val scaled: Boolean,
    val totalCapacityUsd: Double,
    val workCapacityUsd: Double,
    /** The fill, 0-100 of the bar: work's use from the left, then the rest. */
    val workPct: Double,
    val otherPct: Double,
    /** Use beyond every subscription's capacity (API keys served it). */
    val overflowUsd: Double,
    /** Work's use beyond the work subscriptions' capacity. */
    val workOverUsd: Double,
)

/** An account label as the bar shows it: "work-2" → "WORK 2". */
fun segmentName(label: String): String = label.replace(Regex("[-_]+"), " ").uppercase()

/**
 * The capacity bar of a week, as the web panel's barLayout: the subscriptions
 * end to end, each as wide as its weekly capacity, and the week's use filled
 * from the left, work first, capped at the whole bar. An account of unknown
 * capacity is drawn at its plan's size, hatched, only when no account has a
 * dollar figure (nothing to scale against); without a plan either, it is
 * left out.
 */
fun barLayout(capacity: WeekCapacity, summary: UsageSummary): BarLayout {
    val known = capacity.accounts.filter { (it.capacityUsd ?: 0.0) > 0 }
    val scaled = known.isNotEmpty()
    val drawn = if (scaled) known else capacity.accounts.filter { (it.planUnits ?: 0.0) > 0 }
    fun size(a: CapacityAccount) = (if (scaled) a.capacityUsd else a.planUnits) ?: 0.0
    val total = drawn.sumOf(::size)
    val firstOperator = drawn.firstOrNull { it.paidBy == "operator" }
    val segments = drawn.map { a ->
        BarSegment(
            label = a.label,
            name = segmentName(a.label),
            paidBy = a.paidBy,
            method = a.method,
            capacityUsd = a.capacityUsd,
            widthPct = if (total > 0) size(a) / total * 100 else 0.0,
            hatched = !scaled,
            currentEstimate = a.currentEstimate,
            operatorStart = a === firstOperator && a !== drawn.first(),
        )
    }
    val totalCapacity = if (scaled) total else 0.0
    val workCapacity = if (scaled) drawn.filter { it.paidBy == "work" }.sumOf(::size) else 0.0
    val used = summary.workUsd + summary.otherUsd
    fun toPct(usd: Double) = if (totalCapacity > 0) min(usd / totalCapacity, 1.0) * 100 else 0.0
    val workPct = toPct(summary.workUsd)
    return BarLayout(
        segments = segments,
        omitted = capacity.accounts.filter { a -> drawn.none { it === a } }.map { it.label },
        scaled = scaled,
        totalCapacityUsd = totalCapacity,
        workCapacityUsd = workCapacity,
        workPct = workPct,
        otherPct = toPct(used) - workPct,
        overflowUsd = if (scaled) max(0.0, used - totalCapacity) else 0.0,
        workOverUsd = if (scaled && workCapacity > 0) max(0.0, summary.workUsd - workCapacity) else 0.0,
    )
}

/** "Work used $3,932 of the work subscriptions' $5,386 (73%)"; null with no work capacity to compare against. */
fun workCapacitySentence(layout: BarLayout, summary: UsageSummary): String? {
    if (layout.workCapacityUsd <= 0) return null
    return "Work used ${formatUsd(summary.workUsd)} of the work subscriptions' ${formatUsd(layout.workCapacityUsd)} " +
        "(${formatPct(summary.workUsd / layout.workCapacityUsd)})"
}

/** "Work went $N into your own subscriptions"; null while work stays within its own. */
fun workOverSentence(layout: BarLayout): String? =
    layout.workOverUsd.takeIf { it > 0 }?.let { "Work went ${formatUsd(it)} into your own subscriptions" }

/** "$N beyond every subscription's capacity (API keys covered it)"; null within capacity. */
fun overflowSentence(layout: BarLayout): String? =
    layout.overflowUsd.takeIf { it > 0 }?.let { "${formatUsd(it)} beyond every subscription's capacity (API keys covered it)" }

/** A partial week's "Projected full week: $P (Q%)"; null for a finished week or without work capacity. */
fun projectionSentence(layout: BarLayout, summary: UsageSummary, partial: Boolean): String? {
    val p = summary.projectedWorkUsd ?: return null
    if (!partial || layout.workCapacityUsd <= 0) return null
    return "Projected full week: ${formatUsd(p)} (${formatPct(p / layout.workCapacityUsd)})"
}

/** Dollars as the web shows them: no decimals from $10 up, else two; thousands grouped. "—" for no number. */
fun formatUsd(n: Double?): String {
    if (n == null || n.isNaN()) return "—"
    val digits = if (abs(n) >= 10) 0 else 2
    val scale = if (digits == 0) 1L else 100L
    val units = (abs(n) * scale).roundToLong()
    val whole = (units / scale).toString().reversed().chunked(3).joinToString(",").reversed()
    val cents = if (digits == 0) "" else "." + (units % scale).toString().padStart(2, '0')
    return (if (n < 0 && units != 0L) "-$" else "$") + whole + cents
}

/** A fraction (0.42) as a whole percent ("42%"); "—" for no number. */
fun formatPct(fraction: Double?): String {
    if (fraction == null || fraction.isNaN()) return "—"
    return "${(fraction * 100).roundToLong()}%"
}
