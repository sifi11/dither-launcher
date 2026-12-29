package dev.sifi11.ditherlauncher.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import design.dither.components.DitherSheet
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.SectionHeader
import design.dither.components.tappable
import design.dither.dither.DitherProgressBar
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.agents.AgentSpec
import dev.sifi11.ditherlauncher.agents.UsageReport
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Under the clock: the current agent's 5-hour and weekly limits, or what was spent. Nothing until the agent has answered. */
@Composable
fun HomeUsage(app: DitherApp, onClick: () -> Unit) {
    val spec = app.sessions.current ?: return
    LaunchedEffect(spec.id) { app.refreshUsage() }
    val report = app.usage.reports[spec.id] ?: return
    UsageSummary(report, Modifier.padding(top = 6.dp, end = 8.dp), onClick, name = spec.name)
}

/** An agent's limits or spending, for its row on the Download page. Nothing if it doesn't say. */
@Composable
fun AgentUsage(app: DitherApp, spec: AgentSpec, onClick: () -> Unit) {
    if (spec.usage == null) return
    LaunchedEffect(spec.id) { app.usage.refresh(spec) }
    val report = app.usage.reports[spec.id] ?: return
    UsageSummary(report, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp), onClick)
}

/** A plan's main limits side by side, each with a bar and when it resets, or one line for an API key. */
@Composable
private fun UsageSummary(report: UsageReport, modifier: Modifier, onClick: () -> Unit, name: String? = null) {
    val limits = report.mainLimits
    val spent = if (report.billing == UsageReport.Billing.PayAsYouGo) report.spentMonth?.let { "${dollars(it)} this month" } ?: "Pay as you go" else null
    if (limits.isEmpty() && spent == null) return
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).tappable(onClick, onClickLabel = "Show usage").padding(vertical = 4.dp)) {
        if (name != null || spent != null) {
            Text(listOfNotNull(name, spent).joinToString("  ·  "), style = Dither.type.small, color = Dither.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (limits.isNotEmpty()) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            limits.forEach { limit ->
                Column(Modifier.weight(1f)) {
                    Text("${limit.label}  ·  ${limit.percent}% used", style = Dither.type.small, color = Dither.colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DitherProgressBar({ (limit.percent / 100f).coerceIn(0f, 1f) }, Modifier.padding(vertical = 6.dp).fillMaxWidth())
                    limit.resetsAt?.let {
                        Text("Resets ${moment(it)}", style = Dither.type.small, color = Dither.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Every agent's usage, the ones in use first. Those that aren't installed are named at the end. */
@Composable
fun UsageSheet(app: DitherApp, onDismiss: () -> Unit) {
    val (installed, others) = app.agents.catalog.filter { it.usage != null }.partition { app.agents.installed(it.id) }
    // Kept in place once shown, so the list doesn't shuffle as answers come in.
    val order = remember { app.usage.reports.keys.toSet() }
    DitherSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Usage", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline, color = Dither.colors.text)
            installed.sortedBy { it.id !in order }.forEach { spec ->
                SectionHeader(spec.name)
                UsageDetail(app, spec)
            }
            if (others.isNotEmpty()) {
                SectionHeader("Not installed")
                Text(
                    "Install and sign in to ${others.joinToString { it.name }} to see usage here too.",
                    Modifier.padding(horizontal = 20.dp), style = Dither.type.small, color = Dither.colors.textTertiary,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** One agent's limits with when they reset, or its spending. */
@Composable
fun UsageDetail(app: DitherApp, spec: AgentSpec) {
    val colors = Dither.colors
    val context = LocalContext.current
    LaunchedEffect(spec.id) { app.usage.refresh(spec, maxAge = 60_000) }
    val report = app.usage.reports[spec.id]
    val loading = app.usage.loading[spec.id] == true
    Column(Modifier.padding(horizontal = 20.dp)) {
        if (report == null) {
            Text(
                if (loading) "Asking ${spec.name}…" else "${spec.name} didn't say. It may not be signed in.",
                style = Dither.type.small, color = colors.textSecondary,
            )
            return@Column
        }
        if (report.billing == UsageReport.Billing.Plan) {
            Text(report.plan?.let { "$it plan" } ?: "Subscription", style = Dither.type.small, color = colors.textSecondary)
            if (report.limits.isEmpty()) {
                Text("${spec.name} doesn't say how much of it is used.", Modifier.padding(top = 4.dp), style = Dither.type.small, color = colors.textTertiary)
            }
            report.limits.forEach { limit ->
                Row(Modifier.padding(top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(limit.label, Modifier.weight(1f), style = Dither.type.bodyStrong, color = colors.text)
                    Text(
                        listOfNotNull("${limit.percent}% used", limit.resetsAt?.let { "resets ${moment(it)}" }).joinToString(" · "),
                        style = Dither.type.small, color = colors.textSecondary,
                    )
                }
                DitherProgressBar({ (limit.percent / 100f).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
            }
            return@Column
        }
        Text("Pay as you go", style = Dither.type.small, color = colors.textSecondary)
        val today = report.spentToday
        val month = report.spentMonth
        if (today != null && month != null) {
            Text("${dollars(month)} this month", Modifier.padding(top = 6.dp), style = Dither.type.bodyStrong, color = colors.text)
            Text("${dollars(today)} today", style = Dither.type.body, color = colors.textSecondary)
            Text(
                if (spec.usage?.format == "claude") "An estimate at list prices, for finished tasks started from the launcher. Terminal sessions aren't counted."
                else "${spec.name}'s own estimate, for everything it did on this phone.",
                Modifier.padding(top = 4.dp), style = Dither.type.small, color = colors.textTertiary,
            )
        } else {
            Text("${spec.name} doesn't say what an API key has spent.", Modifier.padding(top = 4.dp), style = Dither.type.small, color = colors.textTertiary)
        }
        spec.usage?.billingUrl?.let { url ->
            Spacer(Modifier.height(10.dp))
            PillButton("See the bill", { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }, compact = true, style = PillStyle.Secondary)
        }
    }
}

private fun dollars(amount: Double) = if (amount > 0 && amount < 0.01) "under $0.01" else "$" + String.format(Locale.US, "%.2f", amount)

/** "16:50" today, "Mon 13:00" within a week, "1 Jan" after that. */
private fun moment(millis: Long): String {
    if (millis - System.currentTimeMillis() > 7 * 24 * 3_600_000L) return SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(millis))
    val day = SimpleDateFormat("yyyyMMdd", Locale.US)
    val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(Date(millis))
    return if (day.format(Date(millis)) == day.format(Date())) time else SimpleDateFormat("EEE", Locale.getDefault()).format(Date(millis)) + " " + time
}
