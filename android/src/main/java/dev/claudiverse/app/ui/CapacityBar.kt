package dev.claudiverse.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.claudiverse.core.BarLayout
import dev.claudiverse.core.BarSegment
import dev.claudiverse.core.UsageStats
import dev.claudiverse.core.UsageSummary
import dev.claudiverse.core.WeekCapacity
import dev.claudiverse.core.barLayout
import dev.claudiverse.core.formatUsd
import dev.claudiverse.core.overflowSentence
import dev.claudiverse.core.projectionSentence
import dev.claudiverse.core.workCapacitySentence
import dev.claudiverse.core.workOverSentence

/** The web panel's usage colours: work violet, non-work cyan, a shade for each theme. */
private object UsageColors {
    fun work(dark: Boolean) = if (dark) Color(0xFFA78BFA) else Color(0xFF7C3AED)
    fun other(dark: Boolean) = if (dark) Color(0xFF22D3EE) else Color(0xFF0891B2)
}

/** Tabular figures, so money lines up as the web's tabular-nums. */
private val tabular = TextStyle(fontFeatureSettings = "tnum")

/**
 * This week's subscriptions as one bar, at a glance: each account as wide as
 * its weekly capacity in API list-price dollars, work's first, filled from the
 * left with work's use, then everything else; what work used of its own
 * subscriptions under it. Last week's, smaller, below. A tap opens the web
 * panel's breakdown ([onOpen]); a long press on a segment names it in full.
 */
@Composable
fun CapacityBarCard(stats: UsageStats, onOpen: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            WeekBar("This week", stats.capacity, stats.summary, partial = stats.week.partial, large = true, onOpen = onOpen)
            val prevCapacity = stats.previousCapacity
            val prevSummary = stats.previousSummary
            if (prevCapacity != null && prevSummary != null && prevCapacity.accounts.isNotEmpty())
                WeekBar("Last week", prevCapacity, prevSummary, partial = false, large = false, onOpen = onOpen)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WeekBar(heading: String, capacity: WeekCapacity, summary: UsageSummary, partial: Boolean, large: Boolean, onOpen: () -> Unit) {
    val layout = barLayout(capacity, summary)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val headingColor = MaterialTheme.colorScheme.onSurface
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    var named by remember(layout) { mutableStateOf<BarSegment?>(null) }
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(heading, style = if (large) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium,
            color = if (large) headingColor else muted)
        if (layout.segments.isEmpty()) {
            Text("No subscription has a known capacity this week.", style = MaterialTheme.typography.bodySmall, color = muted)
            return@Column
        }
        // The segment names, each as wide as its segment; the hint only on this week's.
        Row(Modifier.fillMaxWidth()) {
            layout.segments.forEachIndexed { i, s ->
                Column(
                    Modifier.weight(s.widthPct.toFloat().coerceAtLeast(0.01f))
                        .segmentDivider(i, s, headingColor, MaterialTheme.colorScheme.outlineVariant)
                        .padding(start = if (i == 0) 0.dp else 5.dp)
                        .combinedClickable(onClick = onOpen, onLongClick = { named = s }),
                ) {
                    Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (large) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (large) headingColor else muted)
                    if (large) Text(s.hint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall.merge(tabular), color = muted)
                }
            }
        }
        Track(layout, if (large) 40.dp else 20.dp, dark, headingColor)
        named?.let { s -> Text("${s.name}: ${s.hint}", style = MaterialTheme.typography.bodySmall.merge(tabular), color = muted) }
        if (!layout.scaled) Text("Capacity unknown this week: no account has used enough of its week to measure. Drawn by plan.",
            style = MaterialTheme.typography.bodySmall, color = muted)
        Sentences(layout, summary, partial = partial, large = large, dark = dark)
    }
}

/** The track: work's fill from the left, then the rest, under the segments' dividers. */
@Composable
private fun Track(layout: BarLayout, height: Dp, dark: Boolean, headingColor: Color) {
    val divider = MaterialTheme.colorScheme.surface
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        val full = maxWidth
        Box(Modifier.width(full * (layout.workPct / 100).toFloat()).fillMaxHeight().background(UsageColors.work(dark)))
        Box(
            Modifier.offset(x = full * (layout.workPct / 100).toFloat())
                .width(full * (layout.otherPct / 100).toFloat()).fillMaxHeight().background(UsageColors.other(dark)),
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            layout.segments.forEachIndexed { i, s ->
                Box(
                    Modifier.weight(s.widthPct.toFloat().coerceAtLeast(0.01f)).fillMaxHeight()
                        .then(if (s.hatched) Modifier.hatched(MaterialTheme.colorScheme.outline) else Modifier)
                        .segmentDivider(i, s, headingColor, divider),
                )
            }
        }
    }
}

/** What work used of its subscriptions, where it went beyond, the projection, and the legend. */
@Composable
private fun Sentences(layout: BarLayout, summary: UsageSummary, partial: Boolean, large: Boolean, dark: Boolean) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val body = (if (large) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall).merge(tabular)
    val small = MaterialTheme.typography.bodySmall.merge(tabular)
    workCapacitySentence(layout, summary)?.let { Text(it, style = body) }
    workOverSentence(layout)?.let { Text(it, style = body, color = UsageColors.work(dark)) }
    overflowSentence(layout)?.let { Text(it, style = small, color = muted) }
    if (large) projectionSentence(layout, summary, partial)?.let { Text(it, style = small, color = muted) }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Legend(UsageColors.work(dark), "Work ${formatUsd(summary.workUsd)}", small)
        Legend(UsageColors.other(dark), "Non-work ${formatUsd(summary.otherUsd)}", small)
    }
}

@Composable
private fun Legend(color: Color, text: String, style: TextStyle) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(10.dp).background(color))
        Text(text, style = style)
    }
}

/** A 1 dp divider before each segment but the first; 2 dp in the heading colour where the operator's subscriptions start. */
private fun Modifier.segmentDivider(index: Int, s: BarSegment, heading: Color, plain: Color): Modifier =
    if (index == 0) this else drawBehind {
        val w = (if (s.operatorStart) 2.dp else 1.dp).toPx()
        drawLine(if (s.operatorStart) heading else plain, Offset(w / 2, 0f), Offset(w / 2, size.height), strokeWidth = w)
    }

/** Diagonal hatching: a segment sized only by its plan, with no dollars to it. */
private fun Modifier.hatched(color: Color): Modifier = drawBehind {
    val step = 6.dp.toPx()
    var x = -size.height
    while (x < size.width) {
        drawLine(color.copy(alpha = 0.5f), Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = 1.dp.toPx())
        x += step
    }
}
