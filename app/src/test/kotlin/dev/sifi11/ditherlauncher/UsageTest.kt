package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.agents.AgentCatalog
import dev.sifi11.ditherlauncher.agents.AgentStream
import dev.sifi11.ditherlauncher.agents.SpendLedger
import dev.sifi11.ditherlauncher.agents.UsageLimit
import dev.sifi11.ditherlauncher.agents.UsageReport
import dev.sifi11.ditherlauncher.agents.UsageReport.Billing
import java.io.File
import java.time.Instant
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageTest {
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    /** Cut down from real output of Claude Code 2.1.353. */
    @Test fun claudePlan() {
        val report = UsageReport.parse(
            "claude",
            """
            {"type":"system","subtype":"init","apiKeySource":"none"}
            {"type":"assistant","message":{"content":[]},"usage_report":{"rate_limits":{"limits":[{"kind":"session","group":"session","percent":5,"resets_at":"2026-12-19T22:50:00+00:00","scope":null},{"kind":"weekly_all","group":"weekly","percent":50,"resets_at":"2026-12-21T19:00:00+00:00","scope":null}],"extra_usage":{"is_enabled":false,"utilization":null}}}}
            {"type":"result","subtype":"success","total_cost_usd":0}
            """.trimIndent(),
        )!!
        assertEquals(Billing.Plan, report.billing)
        assertEquals(
            listOf(UsageLimit("5 hours", 5, at("2026-12-19T22:50:00Z")), UsageLimit("Week", 50, at("2026-12-21T19:00:00Z"))),
            report.limits,
        )
    }

    @Test fun mainLimitsAreTheFiveHourAndWeeklyOnes() {
        val five = UsageLimit("5 hours", 23)
        val week = UsageLimit("Week", 51)
        assertEquals(listOf(five, week), UsageReport(Billing.Plan, limits = listOf(UsageLimit("Week, Opus", 80), week, five)).mainLimits)
        assertEquals(listOf(week), UsageReport(Billing.Plan, limits = listOf(week)).mainLimits)
        assertEquals(emptyList<UsageLimit>(), UsageReport(Billing.PayAsYouGo).mainLimits)
    }

    @Test fun claudeApiKey() {
        val report = UsageReport.parse(
            "claude",
            """
            {"type":"system","subtype":"init","apiKeySource":"ANTHROPIC_API_KEY"}
            {"type":"assistant","message":{"content":[]},"usage_report":null}
            """.trimIndent(),
        )
        assertEquals(UsageReport(Billing.PayAsYouGo), report)
    }

    /** Written from the schema `codex app-server generate-json-schema` prints: there was no signed-in Codex to record. */
    @Test fun codexPlan() {
        val report = UsageReport.parse(
            "codex",
            """
            {"id":1,"result":{"userAgent":"x"}}
            {"id":3,"result":{"rateLimits":{"primary":{"usedPercent":12,"windowDurationMins":300,"resetsAt":1797720600},"secondary":{"usedPercent":40,"windowDurationMins":10080,"resetsAt":null}}}}
            {"id":2,"result":{"account":{"type":"chatgpt","email":null,"planType":"plus"},"requiresOpenaiAuth":true}}
            """.trimIndent(),
        )
        assertEquals(UsageReport(Billing.Plan, "Plus", listOf(UsageLimit("5 hours", 12, 1797720600000), UsageLimit("Week", 40))), report)
    }

    @Test fun codexApiKeyAndSignedOut() {
        assertEquals(UsageReport(Billing.PayAsYouGo), UsageReport.parse("codex", """{"id":2,"result":{"account":{"type":"apiKey"}}}"""))
        assertNull(
            UsageReport.parse(
                "codex",
                """
                {"id":2,"result":{"account":null,"requiresOpenaiAuth":true}}
                {"error":{"code":-32600,"message":"codex account authentication required to read rate limits"},"id":3}
                """.trimIndent(),
            ),
        )
    }

    @Test fun openCodeTodayAndMonth() {
        val report = UsageReport.parse("opencode", "{\n  \"cost\": 0.25\n}\n\n---\n{\n  \"cost\": 3.5\n}\n")
        assertEquals(UsageReport(Billing.PayAsYouGo, spentToday = 0.25, spentMonth = 3.5), report)
        assertNull(UsageReport.parse("opencode", "Error: no server\n\n---\nError: no server\n"))
    }

    /** The costs are from a real conversation's second turn: 0.0029 in total, 0.0002 of it new. */
    @Test fun aResumedTurnCostsOnlyItself() {
        val stream = AgentStream.of("claude")
        stream.feed("""{"type":"system","subtype":"init","apiKeySource":"ANTHROPIC_API_KEY"}""" + "\n")
        stream.feed("""{"type":"result","result":"two","total_cost_usd":0.00289387,"model_usage_since_last_result":{"claude-haiku-5-5":{"costUSD":0.00023235}}}""" + "\n")
        assertTrue(stream.payAsYouGo)
        assertEquals(0.00023235, stream.cost!!, 1e-9)
    }

    @Test fun aPlansTurnsAreNotSpending() {
        val stream = AgentStream.of("claude")
        stream.feed("""{"type":"system","subtype":"init","apiKeySource":"none"}""" + "\n")
        assertFalse(stream.payAsYouGo)
    }

    @Test fun theLedgerAddsUpDaysAndMonthsAndSurvivesSaving() {
        val ledger = SpendLedger()
        ledger.add("claude", 1.0, LocalDate.of(2026, 11, 30))
        ledger.add("claude", 0.5, LocalDate.of(2026, 12, 1))
        ledger.add("claude", 0.25, LocalDate.of(2026, 12, 19))
        ledger.add("claude", 0.25, LocalDate.of(2026, 12, 19))
        val day = LocalDate.of(2026, 12, 19)
        for (l in listOf(ledger, SpendLedger(ledger.toString()))) {
            assertEquals(0.5, l.today("claude", day), 1e-9)
            assertEquals(1.0, l.month("claude", day), 1e-9)
            assertEquals(0.0, l.month("codex", day), 1e-9)
        }
        assertEquals(0.0, SpendLedger("not json").month("claude", day), 1e-9)
    }

    @Test fun everyUsageScriptHasAReader() {
        val agents = AgentCatalog.parse(JSONObject(File("src/main/assets/agents/agents.json").readText()))
        assertEquals(mapOf("claude" to "claude", "codex" to "codex", "opencode" to "opencode"), agents.filter { it.usage != null }.associate { it.id to it.usage!!.format })
    }
}
