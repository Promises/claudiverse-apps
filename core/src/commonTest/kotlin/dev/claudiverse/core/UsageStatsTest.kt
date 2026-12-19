package dev.claudiverse.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The capacity bar's layout and words, as the web panel's (web/src/lib/usageStats.ts). */
class UsageStatsTest {

    private fun account(label: String, paidBy: String, usd: Double?, method: String = "measured", units: Double? = null) =
        CapacityAccount(label, paidBy, usd, method, units, currentEstimate = false)

    private fun summary(work: Double, other: Double, projected: Double? = null) =
        UsageSummary(work, other, work + other, 0.0, projected)

    // The live sample Failover sent: work 2767 measured, work-2 2619 plan, personal 1272, temporary 1273.
    private val live = WeekCapacity(listOf(
        account("work", "work", 2767.0), account("work-2", "work", 2619.0, "plan"),
        account("personal", "operator", 1272.0), account("temporary", "operator", 1273.0, "plan"),
    ))

    @Test
    fun widthsAreProportionalToCapacityAndTheOperatorsStartIsMarked() {
        val l = barLayout(live, summary(3932.0, 4484.0))
        val total = 2767.0 + 2619 + 1272 + 1273
        assertEquals(listOf("WORK", "WORK 2", "PERSONAL", "TEMPORARY"), l.segments.map { it.name })
        assertEquals(listOf(2767 / total, 2619 / total, 1272 / total, 1273 / total).map { it * 100 }, l.segments.map { it.widthPct })
        assertEquals(listOf(false, false, true, false), l.segments.map { it.operatorStart })
        assertEquals(5386.0, l.workCapacityUsd)
        assertEquals("$2,767 · measured", l.segments[0].hint)
        assertEquals("$2,619 · by plan", l.segments[1].hint)
        // Fill: work from the left, then the rest, together capped at the whole bar.
        assertEquals(3932 / total * 100, l.workPct, 1e-9)
        assertEquals(100.0, l.workPct + l.otherPct, 1e-9, "8416 of 7931 fills the bar")
        assertEquals(8416 - total, l.overflowUsd, 1e-9)
    }

    @Test
    fun workGoingIntoTheOperatorsSubscriptionsIsSaidOnlyWhenItDoes() {
        val within = barLayout(live, summary(3932.0, 100.0))
        assertNull(workOverSentence(within))
        assertEquals("Work used $3,932 of the work subscriptions' $5,386 (73%)", workCapacitySentence(within, summary(3932.0, 100.0)))
        val over = barLayout(live, summary(6000.0, 100.0))
        assertEquals("Work went $614 into your own subscriptions", workOverSentence(over))
        assertNull(overflowSentence(over), "6100 is within 7931")
    }

    @Test
    fun aPartialWeekProjectsAndAFinishedOneDoesNot() {
        val s = summary(3932.0, 4484.0, projected = 4726.0)
        val l = barLayout(live, s)
        assertEquals("Projected full week: $4,726 (88%)", projectionSentence(l, s, partial = true))
        assertNull(projectionSentence(l, s, partial = false))
    }

    @Test
    fun withNoCapacityKnownTheBarIsDrawnByPlanHatchedAndSaysNothing() {
        val byPlan = WeekCapacity(listOf(
            account("work", "work", null, "unknown", 10.0), account("personal", "operator", null, "unknown", 5.0),
            account("mystery", "operator", null, "unknown", null),
        ))
        val s = summary(100.0, 50.0)
        val l = barLayout(byPlan, s)
        assertFalse(l.scaled)
        assertTrue(l.segments.all { it.hatched })
        assertEquals(listOf(10 / 15.0 * 100, 5 / 15.0 * 100), l.segments.map { it.widthPct })
        assertEquals(listOf("mystery"), l.omitted)
        assertEquals(0.0, l.workPct)
        assertNull(workCapacitySentence(l, s))
        assertNull(workOverSentence(l))
        assertNull(overflowSentence(l))
    }

    @Test
    fun moneyAsTheWebFormatsIt() {
        assertEquals("$2,767", formatUsd(2767.4))
        assertEquals("$1,000,001", formatUsd(1_000_000.6))
        assertEquals("$10", formatUsd(10.0))
        assertEquals("$9.99", formatUsd(9.994))
        assertEquals("$0.05", formatUsd(0.05))
        assertEquals("-$1,234", formatUsd(-1234.0))
        assertEquals("—", formatUsd(null))
        assertEquals("73%", formatPct(0.73))
    }

    @Test
    fun theServersShapeIsRead() {
        val o = Json.parseToJsonElement("""{
            "week":{"start":"2026-12-14","end":"2026-12-21","partial":true,"elapsed_fraction":0.71},
            "previous_week":{"start":"2026-12-07","end":"2026-12-14","partial":false,"elapsed_fraction":1},
            "summary":{"this":{"work_usd":3932.1,"other_usd":4484,"total_usd":8416.1,"api_keys_usd":12,"projected_work_usd":4726,"requests":1},
                       "previous":{"work_usd":3000,"other_usd":2000,"total_usd":5000,"api_keys_usd":0,"projected_work_usd":null}},
            "capacity":{"this":{"accounts":[{"label":"work","paid_by":"work","capacity_usd":2767,"method":"measured","plan":"ultra","plan_units":10,"utilization":0.5,"current_estimate":false}]},
                        "previous":{"accounts":[]}}}""").jsonObject
        val s = UsageStats.from(o)
        assertTrue(s.week.partial)
        assertEquals(4726.0, s.summary.projectedWorkUsd)
        assertNull(s.previousSummary?.projectedWorkUsd)
        assertEquals("work", s.capacity.accounts.single().paidBy)
        assertEquals(10.0, s.capacity.accounts.single().planUnits)
        assertEquals(0, s.previousCapacity?.accounts?.size)
    }

    /** The breakdown behind the bar: the panel the server names, else the API's host on the panel's port. */
    @Test
    fun theStatsPageIsWhereTheServerSaysElseBesideTheApi() {
        assertEquals("http://lorem.example:4080/stats", statsPageUrl("http://lorem.example:4080/", "http://ipsum:4010"))
        assertEquals("https://panel.example/stats", statsPageUrl("https://panel.example", "http://ipsum:4010"))
        assertEquals("http://ipsum.example:4080/stats", statsPageUrl(null, "http://ipsum.example:4010"))
        assertEquals("https://ipsum.example:4080/stats", statsPageUrl("  ", "https://ipsum.example/api?x=1"))
        assertEquals(null, statsPageUrl(null, ""))
        assertEquals(null, statsPageUrl(null, "not a url"))
        val served = UsageStats.from(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"week":{"start":"2026-12-14","end":"2026-12-21"},"summary":{"this":{}},"web_url":"http://lorem.example:4080"}""") as kotlinx.serialization.json.JsonObject)
        assertEquals("http://lorem.example:4080/stats", served.statsPage("http://ipsum:4010"))
        val older = UsageStats.from(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"week":{"start":"2026-12-14","end":"2026-12-21"},"summary":{"this":{}}}""") as kotlinx.serialization.json.JsonObject)
        assertEquals("http://ipsum:4080/stats", older.statsPage("http://ipsum:4010"), "a server before web_url")
    }
}
