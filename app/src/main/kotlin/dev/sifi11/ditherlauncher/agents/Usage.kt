package dev.sifi11.ditherlauncher.agents

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** How to ask an agent what its account has used: a script, and which reader in [UsageReport] knows its output. */
class UsageSpec(val format: String, val script: String, val billingUrl: String?)

/** One limit of a plan, such as "Week", and how much of it is gone. */
data class UsageLimit(val label: String, val percent: Int, val resetsAt: Long? = null) {
    companion object {
        const val FIVE_HOURS = "5 hours"
        const val WEEK = "Week"
        const val MONTH = "Month"
    }
}

/** What an agent's account has used. A plan has [limits]; an API key has only what was spent. */
data class UsageReport(
    val billing: Billing,
    val plan: String? = null,
    val limits: List<UsageLimit> = emptyList(),
    /** US dollars, from agents that keep count themselves. */
    val spentToday: Double? = null,
    val spentMonth: Double? = null,
) {
    /**
     * The two limits worth showing where there's little room: the plan's 5-hour and weekly ones, whichever
     * it has. A plan with neither, such as one counted by the month or by model, gives its first two.
     */
    val mainLimits get() = listOf(UsageLimit.FIVE_HOURS, UsageLimit.WEEK).mapNotNull { label -> limits.firstOrNull { it.label == label } }
        .ifEmpty { limits.take(2) }

    enum class Billing { Plan, PayAsYouGo }

    companion object {
        const val SEPARATOR = "---"

        /** Reads what a usage script printed, or null if it says nothing about usage (not signed in, offline, too old). */
        fun parse(format: String, output: String): UsageReport? = when (format) {
            "claude" -> claude(events(output))
            "codex" -> codex(events(output))
            "opencode" -> openCode(output)
            "antigravity" -> whole(output)?.let(::antigravity)
            "muse" -> whole(output)?.let(::muse)
            "copilot" -> whole(output)?.let(::copilot)
            "cursor" -> whole(output)?.let(::cursor)
            "grok" -> whole(output)?.let(::grok)
            "pi" -> whole(output)?.let(::pi)
            else -> null
        }

        private fun events(output: String) = output.lineSequence().filter { it.trimStart().startsWith("{") }
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.toList()

        /** The one JSON object in an answer, over however many lines. */
        private fun whole(output: String): JSONObject? {
            val start = output.indexOf('{')
            return if (start < 0) null else runCatching { JSONObject(output.substring(start)) }.getOrNull()
        }

        /** `claude -p --output-format stream-json /usage`, which answers without calling a model. */
        private fun claude(events: List<JSONObject>): UsageReport? {
            val key = events.firstOrNull { it.optString("subtype") == "init" }?.optString("apiKeySource").orEmpty()
            if (key.isNotEmpty() && key != "none") return UsageReport(Billing.PayAsYouGo)
            val limits = events.firstNotNullOfOrNull { it.optJSONObject("usage_report")?.optJSONObject("rate_limits") } ?: return null
            val windows = limits.optJSONArray("limits").objects().filter { it.has("percent") && !it.isNull("percent") }.map { l ->
                val label = when (l.optString("group")) {
                    // Claude calls its 5-hour window a session.
                    "session" -> UsageLimit.FIVE_HOURS
                    "weekly" -> UsageLimit.WEEK
                    else -> l.optString("kind").replace('_', ' ').replaceFirstChar { it.uppercase() }
                }
                val scope = scopeName(l.opt("scope"))
                UsageLimit(if (scope == null) label else "$label, $scope", l.optInt("percent"), time(l.optString("resets_at")))
            }
            val extra = limits.optJSONObject("extra_usage")?.takeIf { it.optBoolean("is_enabled") && !it.isNull("utilization") }
                ?.let { UsageLimit("Extra usage", it.optDouble("utilization", 0.0).toInt()) }
            return (windows + listOfNotNull(extra)).takeIf { it.isNotEmpty() }?.let { UsageReport(Billing.Plan, limits = it) }
        }

        /** The model a limit is for. */
        private fun scopeName(scope: Any?): String? = when (scope) {
            is String -> scope.ifEmpty { null }
            is JSONObject -> listOf("display_name", "name", "model").firstNotNullOfOrNull { k -> if (scope.isNull(k)) null else scopeName(scope.opt(k)) }
            else -> null
        }

        /** `codex app-server`: the answers to account/read (id 2) and account/rateLimits/read (id 3). */
        private fun codex(events: List<JSONObject>): UsageReport? {
            fun answer(id: Int) = events.firstOrNull { it.optInt("id") == id }?.optJSONObject("result")
            val account = answer(2)?.optJSONObject("account") ?: return null
            if (account.optString("type") != "chatgpt") return UsageReport(Billing.PayAsYouGo)
            val limits = answer(3)?.optJSONObject("rateLimits") ?: return null
            val windows = listOf("primary", "secondary").mapNotNull { limits.optJSONObject(it) }.map { w ->
                UsageLimit(window(w.optLong("windowDurationMins")), w.optInt("usedPercent"), seconds(w, "resetsAt"))
            }
            val cap = limits.optJSONObject("individualLimit")?.takeIf { it.optString("limit") != "unlimited" }?.let {
                UsageLimit("Spending limit", 100 - it.optInt("remainingPercent"), seconds(it, "resetsAt"))
            }
            val plan = account.optString("planType").takeIf { it.isNotEmpty() && it != "unknown" }?.replace('_', ' ')?.replaceFirstChar { it.uppercase() }
            return UsageReport(Billing.Plan, plan, windows + listOfNotNull(cap))
        }

        private fun window(minutes: Long) = when {
            minutes == 7L * 24 * 60 -> UsageLimit.WEEK
            minutes <= 0 -> "Limit"
            minutes % (24 * 60) == 0L -> "${minutes / (24 * 60)} days"
            minutes % 60 == 0L -> "${minutes / 60} hours"
            else -> "$minutes min"
        }

        /** `opencode stats --cost --json` for today, then for the month. It counts every session, terminals included. */
        private fun openCode(output: String): UsageReport? {
            val costs = output.split("\n$SEPARATOR\n").map { part ->
                val start = part.indexOf('{')
                if (start < 0) null else runCatching { JSONObject(part.substring(start)).getDouble("cost") }.getOrNull()
            }
            if (costs.size != 2 || costs.any { it == null }) return null
            return UsageReport(Billing.PayAsYouGo, spentToday = costs[0], spentMonth = costs[1])
        }

        /** `agy usage --json`. Groups of models each have a 5-hour and a weekly limit, given as the part that's left. */
        private fun antigravity(o: JSONObject): UsageReport? {
            val groups = o.optJSONObject("command")?.optJSONObject("data")?.optJSONArray("groups").objects()
            val limits = groups.flatMap { group ->
                group.optJSONArray("buckets").objects().mapNotNull { bucket ->
                    val left = bucket.number("remaining_fraction") ?: return@mapNotNull null
                    val window = when (bucket.optString("window")) {
                        "5h" -> UsageLimit.FIVE_HOURS
                        "weekly" -> UsageLimit.WEEK
                        else -> bucket.optString("name").ifEmpty { "Limit" }
                    }
                    val label = if (groups.size > 1) "$window, ${group.optString("name")}" else window
                    UsageLimit(label, used(100 - left * 100), time(bucket.optString("reset_time")))
                }.sortedBy { !it.label.startsWith(UsageLimit.FIVE_HOURS) }
            }
            return plan(limits)
        }

        /** `muse usage --json`. */
        private fun muse(o: JSONObject): UsageReport? {
            val allowance = o.optJSONObject("allowance") ?: return null
            fun limit(key: String, label: (JSONObject) -> String) = allowance.optJSONObject(key)?.let { w ->
                w.number("usedPercent")?.let { UsageLimit(label(w), used(it), w.number("resetsAtMs")?.toLong()) }
            }
            return plan(
                listOfNotNull(
                    limit("window") { w -> w.number("windowDurationMins")?.let { window(it.toLong()) } ?: UsageLimit.FIVE_HOURS },
                    limit("weekly") { UsageLimit.WEEK },
                ),
            )
        }

        /** Copilot's account.getQuota. Chat and completions are usually unlimited; what runs out is the month's allowance. */
        private fun copilot(o: JSONObject): UsageReport? {
            val quotas = o.optJSONObject("quotaSnapshots") ?: return null
            val limits = quotas.keys().asSequence().toList().mapNotNull { name ->
                val quota = quotas.optJSONObject(name)?.takeIf { !it.optBoolean("isUnlimitedEntitlement") } ?: return@mapNotNull null
                val left = quota.number("remainingPercentage") ?: return@mapNotNull null
                val label = if (name == "premium_interactions") UsageLimit.MONTH else name.replace('_', ' ').replaceFirstChar { it.uppercase() }
                UsageLimit(label, used(100 - left), time(quota.optString("resetDate")))
            }
            return UsageReport(Billing.Plan, limits = limits.sortedBy { it.label != UsageLimit.MONTH })
        }

        /** Cursor's GetCurrentPeriodUsage and GetPlanInfo. Times are milliseconds in a string. */
        private fun cursor(o: JSONObject): UsageReport? {
            val usage = o.optJSONObject("usage") ?: return null
            val included = usage.optJSONObject("planUsage") ?: return null
            val info = o.optJSONObject("plan")?.optJSONObject("planInfo")
            val percent = included.number("totalPercentUsed")
                ?: included.number("limit")?.takeIf { it > 0 }?.let { (included.number("includedSpend") ?: 0.0) / it * 100 }
                ?: return null
            val weekly = info?.optString("includedUsagePeriod").orEmpty().endsWith("WEEKLY")
            val resets = (if (weekly) info?.number("includedUsageResetsAt") else null) ?: usage.number("billingCycleEnd")
            val limit = UsageLimit(if (weekly) UsageLimit.WEEK else UsageLimit.MONTH, used(percent), resets?.toLong()?.takeIf { it > 0 })
            return UsageReport(Billing.Plan, info?.optString("planName")?.ifEmpty { null }, listOf(limit))
        }

        /** Grok's _x.ai/billing, or `grok usage --json` from versions with a background service. */
        private fun grok(o: JSONObject): UsageReport? {
            val config = o.optJSONObject("config")
            val period = config?.optJSONObject("currentPeriod")
            val percent = config?.number("creditUsagePercent") ?: o.number("usedPercent") ?: return null
            val kind = (period?.optString("type") ?: o.optString("period")).uppercase()
            val label = when {
                kind.endsWith("WEEKLY") -> UsageLimit.WEEK
                kind.endsWith("MONTHLY") -> UsageLimit.MONTH
                else -> "Limit"
            }
            val resets = period?.optString("end")?.ifEmpty { null } ?: config?.optString("billingPeriodEnd") ?: o.optString("resetsAt")
            val name = listOf("subscription_tier", "plan").firstNotNullOfOrNull { k -> if (o.isNull(k)) null else o.optString(k).ifEmpty { null } }
            return UsageReport(Billing.Plan, name, listOf(UsageLimit(label, used(percent), time(resets))))
        }

        /** The costs in Pi's sessions, added up by usage.mjs. Pi doesn't know the limits of a subscription it's signed in to. */
        private fun pi(o: JSONObject): UsageReport? {
            val month = o.number("month") ?: return null
            if (month == 0.0 && o.optBoolean("subscription")) return UsageReport(Billing.Plan)
            return UsageReport(Billing.PayAsYouGo, spentToday = o.number("today") ?: 0.0, spentMonth = month)
        }

        private fun plan(limits: List<UsageLimit>) = if (limits.isEmpty()) null else UsageReport(Billing.Plan, limits = limits)
        private fun used(percent: Double) = percent.coerceAtLeast(0.0).roundToInt()
        /** A number, or one in a string, or null. */
        private fun JSONObject.number(key: String): Double? = if (isNull(key)) null else optDouble(key).takeIf { it.isFinite() }

        private fun time(iso: String): Long? = runCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
        private fun seconds(o: JSONObject, key: String): Long? = if (o.isNull(key)) null else Instant.ofEpochSecond(o.getLong(key)).toEpochMilli()
        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    }
}

/** Dollars spent per agent per day, for agents that only say what each turn cost. */
class SpendLedger(saved: String = "") {
    private val days = HashMap<String, MutableMap<String, Double>>()

    init {
        runCatching {
            val json = JSONObject(saved)
            json.keys().forEach { agent ->
                val o = json.getJSONObject(agent)
                days[agent] = o.keys().asSequence().associateWith { o.getDouble(it) }.toMutableMap()
            }
        }
    }

    fun add(agent: String, dollars: Double, day: LocalDate) {
        val mine = days.getOrPut(agent) { HashMap() }
        mine[day.toString()] = (mine[day.toString()] ?: 0.0) + dollars
        // Only today and this month are ever shown.
        mine.keys.removeAll { it < day.minusDays(62).toString() }
    }

    fun today(agent: String, day: LocalDate): Double = days[agent]?.get(day.toString()) ?: 0.0
    fun month(agent: String, day: LocalDate): Double = days[agent].orEmpty().filterKeys { it.startsWith(day.toString().take(7)) }.values.sum()

    override fun toString(): String = JSONObject(days.mapValues { JSONObject(it.value as Map<*, *>) } as Map<*, *>).toString()
}

/** Asks agents what their accounts have used, and adds up what tasks cost on an API key. */
class Usage(context: Context, private val linux: Linux, private val agents: Agents, private val scope: CoroutineScope) {
    private val file = File(context.filesDir, "spend.json")
    private val ledger = SpendLedger(runCatching { file.readText() }.getOrDefault(""))
    private val asked = HashMap<String, Long>()
    /** The Agents page asks everyone at once, and a phone can't start nine agents together. */
    private val turns = Semaphore(2)

    /** The last report from each agent, with the launcher's own count filled in where the agent has none. */
    val reports = mutableStateMapOf<String, UsageReport>()
    /** Agents being asked right now. */
    val loading = mutableStateMapOf<String, Boolean>()

    /** Asks again unless the last answer is younger than [maxAge]. Each ask starts the agent, so it isn't free on a phone. */
    fun refresh(spec: AgentSpec, maxAge: Long = 15 * 60_000L) {
        val how = spec.usage ?: return
        val now = System.currentTimeMillis()
        if (!linux.ready || !agents.installed(spec.id) || loading[spec.id] == true || now - (asked[spec.id] ?: 0) < maxAge) return
        asked[spec.id] = now
        loading[spec.id] = true
        scope.launch {
            try {
                val cwd = "${GuestUser.Dither.home}/work"
                linux.paths.host(cwd).mkdirs()
                val result = turns.withPermit {
                    withTimeout(90_000) {
                        linux.guest.run(
                            listOf("/usr/local/lib/dither/run.sh", "/bin/bash", "-c", how.script), cwd = cwd,
                            env = spec.env + mapOf("CI" to "1", "NO_COLOR" to "1"),
                        )
                    }
                }
                val report = UsageReport.parse(how.format, result.output)
                if (report == null) reports.remove(spec.id) else reports[spec.id] = counted(spec.id, report)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                android.util.Log.w("DitherUsage", "${spec.name} took too long to say what it has used")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("DitherUsage", "Couldn't ask ${spec.name} what it has used", e)
            } finally {
                loading.remove(spec.id)
            }
        }
    }

    /** Counts what a finished task cost if it was paid for by the token, then asks the agent where it stands. */
    fun finished(spec: AgentSpec, stream: AgentStream) {
        val cost = stream.cost
        if (stream.payAsYouGo && cost != null && cost > 0) {
            ledger.add(spec.id, cost, LocalDate.now())
            runCatching { file.writeText(ledger.toString()) }
            reports[spec.id]?.let { reports[spec.id] = counted(spec.id, it) }
        }
        // Asking starts the whole agent again. In the background that can wait until someone will see the answer.
        if (DitherApp.instance.foreground) refresh(spec, maxAge = if (DitherApp.instance.settings.batterySaver) 15 * 60_000L else 60_000L) else asked.remove(spec.id)
    }

    private fun counted(id: String, report: UsageReport): UsageReport {
        // Only Claude Code prices its turns; saying $0 for an agent that doesn't would be wrong.
        if (report.billing != UsageReport.Billing.PayAsYouGo || agents.spec(id)?.usage?.format != "claude") return report
        val day = LocalDate.now()
        return report.copy(spentToday = ledger.today(id, day), spentMonth = ledger.month(id, day))
    }
}
