package id.churma.maganghubcompanion.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import id.churma.maganghubcompanion.data.model.SchedulerConcern
import id.churma.maganghubcompanion.data.model.SchedulerRunEvent
import id.churma.maganghubcompanion.data.model.SchedulerRunOutcome
import id.churma.maganghubcompanion.data.model.SchedulerRunTimeline

/**
 * Kartu jalur scheduler untuk tampilan potret: rentang beberapa jam terakhir hari ini.
 */
@Composable
fun SchedulerTimelineCard(
    events: List<SchedulerRunEvent>,
    nextTriggerMillis: Long,
    lastMentorCheckMillis: Long,
    mentorTtlMillis: Long,
    mentorReminderEnabled: Boolean,
    startHour: Int,
    endHour: Int,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val nowMillis = System.currentTimeMillis()
    val window = SchedulerRunTimeline.windowBoundsMinutes(startHour, endHour)

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Jalur pengecekan hari ini",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Tiap totol satu putaran otomatis. Kosong berarti dilewati, cincin adalah alarm berikutnya.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onExpand) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInFull,
                        contentDescription = "Perbesar jalur jadi 24 jam"
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            SchedulerTimelineRows(
                events = events,
                nextTriggerMillis = nextTriggerMillis,
                lastMentorCheckMillis = lastMentorCheckMillis,
                mentorTtlMillis = mentorTtlMillis,
                mentorReminderEnabled = mentorReminderEnabled,
                windowStartMinute = window.first,
                windowEndMinute = window.last,
                nowMillis = nowMillis,
                railHeight = 18.dp
            )

            Spacer(modifier = Modifier.height(4.dp))
            SchedulerTimelineAxisLabels(
                windowStartMinute = window.first,
                windowEndMinute = window.last
            )
            Spacer(modifier = Modifier.height(6.dp))
            SchedulerTimelineLegend()
        }
    }
}

/**
 * Tampilan penuh satu hari (00:00 sampai 24:00), dipakai saat kartu diperbesar.
 */
@Composable
fun SchedulerTimelineFullScreen(
    events: List<SchedulerRunEvent>,
    nextTriggerMillis: Long,
    lastMentorCheckMillis: Long,
    mentorTtlMillis: Long,
    mentorReminderEnabled: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val nowMillis = System.currentTimeMillis()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Jalur pengecekan 00:00 - 24:00",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Tombol kembali menutup tampilan ini dan mengembalikan orientasi.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Tutup tampilan penuh"
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            SchedulerTimelineRows(
                events = events,
                nextTriggerMillis = nextTriggerMillis,
                lastMentorCheckMillis = lastMentorCheckMillis,
                mentorTtlMillis = mentorTtlMillis,
                mentorReminderEnabled = mentorReminderEnabled,
                windowStartMinute = 0,
                windowEndMinute = SchedulerRunTimeline.MINUTES_PER_DAY,
                nowMillis = nowMillis,
                railHeight = 26.dp
            )

            Spacer(modifier = Modifier.height(6.dp))
            SchedulerTimelineAxisLabels(
                windowStartMinute = 0,
                windowEndMinute = SchedulerRunTimeline.MINUTES_PER_DAY
            )
            Spacer(modifier = Modifier.height(14.dp))
            SchedulerTimelineLegend()
            Spacer(modifier = Modifier.height(12.dp))

            val plannedMillis = nextTriggerMillis.takeIf { it > nowMillis }
            if (plannedMillis != null) {
                val isToday = SchedulerRunTimeline.isSameWibDay(plannedMillis, nowMillis)
                val dayLabel = if (isToday) "" else "besok "
                // Garis hanya menggambar hari ini, jadi trigger besok disebut apa adanya.
                val markerNote = if (isToday) "" else " (di luar garis hari ini)"
                Text(
                    text = "Alarm berikutnya: $dayLabel${SchedulerRunTimeline.clockLabel(plannedMillis)} WIB$markerNote",
                    style = MaterialTheme.typography.labelMedium
                )
            } else {
                Text(
                    text = "Tidak ada alarm aktif. Aktifkan pengingat agar jadwal berjalan.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SchedulerTimelineRows(
    events: List<SchedulerRunEvent>,
    nextTriggerMillis: Long,
    lastMentorCheckMillis: Long,
    mentorTtlMillis: Long,
    mentorReminderEnabled: Boolean,
    windowStartMinute: Int,
    windowEndMinute: Int,
    nowMillis: Long,
    railHeight: Dp
) {
    val todayEvents = SchedulerRunTimeline.todayEvents(events, nowMillis)
    val railColor = MaterialTheme.colorScheme.outlineVariant
    val nowColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val futureTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.06f)

    val nowFraction = SchedulerRunTimeline.fractionWithinWindow(
        timestampMillis = nowMillis,
        windowStartMinute = windowStartMinute,
        windowEndMinute = windowEndMinute
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SchedulerConcern.values().forEach { concern ->
            val concernEvents = todayEvents.filter { it.concern == concern }
            val clusters = SchedulerRunTimeline.clusterEvents(concernEvents)
            val plannedMillis = SchedulerRunTimeline.nextTriggerFor(
                concern = concern,
                armedTriggerMillis = nextTriggerMillis,
                lastMentorCheckMillis = lastMentorCheckMillis,
                mentorTtlMillis = mentorTtlMillis
            )
                ?.takeIf { it > nowMillis }
                ?.takeIf { SchedulerRunTimeline.isSameWibDay(it, nowMillis) }
                ?.takeIf { concern != SchedulerConcern.PENDING_MENTOR || mentorReminderEnabled }
            val plannedFraction = plannedMillis?.let {
                SchedulerRunTimeline.fractionWithinWindow(
                    timestampMillis = it,
                    windowStartMinute = windowStartMinute,
                    windowEndMinute = windowEndMinute
                )
            }
            val descriptions = clusters.map { cluster ->
                val countSuffix = if (cluster.count > 1) " (${cluster.count} kali)" else ""
                "${SchedulerRunTimeline.clockLabel(cluster.centerMillis)} " +
                    "${SchedulerRunTimeline.descriptionFor(cluster.outcome)}$countSuffix"
            }
            val summary = if (descriptions.isEmpty()) {
                "${concern.label}: belum ada catatan hari ini"
            } else {
                "${concern.label}: ${descriptions.joinToString(", ")}"
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { contentDescription = summary },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = concern.label,
                    modifier = Modifier.width(56.dp),
                    style = MaterialTheme.typography.labelMedium
                )
                SchedulerTimelineRail(
                    markerFractions = clusters.mapNotNull { cluster ->
                        SchedulerRunTimeline.fractionWithinWindow(
                            timestampMillis = cluster.centerMillis,
                            windowStartMinute = windowStartMinute,
                            windowEndMinute = windowEndMinute
                        )?.let { fraction -> fraction to cluster.outcome }
                    },
                    plannedFraction = plannedFraction,
                    nowFraction = nowFraction,
                    railHeight = railHeight,
                    railColor = railColor,
                    nowColor = nowColor,
                    futureTint = futureTint,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun SchedulerTimelineRail(
    markerFractions: List<Pair<Float, SchedulerRunOutcome>>,
    plannedFraction: Float?,
    nowFraction: Float?,
    railHeight: Dp,
    railColor: Color,
    nowColor: Color,
    futureTint: Color,
    modifier: Modifier = Modifier
) {
    val outlineColor = MaterialTheme.colorScheme.outline
    val markerColors = markerFractions.map { (fraction, outcome) ->
        fraction to outcomeColor(outcome)
    }

    Canvas(modifier = modifier.height(railHeight)) {
        val centerY = size.height / 2f
        val edgeInset = 4.5.dp.toPx()
        // Rel digambar di dalam inset selebar radius titik, dan semua penanda memakai skala
        // yang sama, supaya titik di ujung tidak terpotong tanpa menggeser posisinya.
        val railStart = edgeInset
        val railEnd = (size.width - edgeInset).coerceAtLeast(railStart)
        fun xFor(fraction: Float): Float = railStart + (railEnd - railStart) * fraction

        drawLine(
            color = railColor,
            start = Offset(railStart, centerY),
            end = Offset(railEnd, centerY),
            strokeWidth = 2.dp.toPx()
        )

        nowFraction?.let { fraction ->
            val x = xFor(fraction)
            drawRect(
                color = futureTint,
                topLeft = Offset(x, 0f),
                size = Size((size.width - x).coerceAtLeast(0f), size.height)
            )
            drawLine(
                color = nowColor,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 1.dp.toPx()
            )
        }

        markerColors.forEach { (fraction, color) ->
            drawCircle(
                color = color,
                radius = 4.5.dp.toPx(),
                center = Offset(xFor(fraction), centerY)
            )
        }

        plannedFraction?.let { fraction ->
            drawCircle(
                color = outlineColor,
                radius = 4.dp.toPx(),
                center = Offset(xFor(fraction), centerY),
                style = Stroke(width = 1.5.dp.toPx())
            )
        }
    }
}

@Composable
private fun SchedulerTimelineAxisLabels(
    windowStartMinute: Int,
    windowEndMinute: Int
) {
    val middleMinute = (windowStartMinute + windowEndMinute) / 2
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = minuteLabel(windowStartMinute),
            modifier = Modifier.width(56.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = minuteLabel(middleMinute),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = minuteLabel(windowEndMinute),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SchedulerTimelineLegend() {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        LegendItem(SchedulerRunOutcome.RAN)
        LegendItem(SchedulerRunOutcome.SKIPPED_SETTLED)
        LegendItem(SchedulerRunOutcome.REFRESHED)
        LegendItem(SchedulerRunOutcome.FAILED_NETWORK)
        PlannedLegendItem()
    }
}

@Composable
private fun PlannedLegendItem() {
    val ringColor = MaterialTheme.colorScheme.outline
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.width(10.dp).height(10.dp)) {
            val strokeWidth = 1.5.dp.toPx()
            drawCircle(
                color = ringColor,
                radius = (size.minDimension / 2f) - (strokeWidth / 2f),
                style = Stroke(width = strokeWidth)
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = "alarm berikutnya",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LegendItem(outcome: SchedulerRunOutcome) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = SchedulerRunTimeline.glyphFor(outcome),
            color = outcomeColor(outcome),
            style = MaterialTheme.typography.labelMedium
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = SchedulerRunTimeline.descriptionFor(outcome),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun outcomeColor(outcome: SchedulerRunOutcome): Color = when {
    outcome.isFailure -> MaterialTheme.colorScheme.error
    outcome == SchedulerRunOutcome.REFRESHED -> MaterialTheme.colorScheme.tertiary
    outcome.isSkipped -> MaterialTheme.colorScheme.outline
    else -> MaterialTheme.colorScheme.primary
}

private fun minuteLabel(minuteOfDay: Int): String {
    val normalized = minuteOfDay.coerceIn(0, SchedulerRunTimeline.MINUTES_PER_DAY)
    val hour = normalized / 60
    val minute = normalized % 60
    return if (minute == 0) {
        String.format(Locale.US, "%02d:00", hour)
    } else {
        String.format(Locale.US, "%02d:%02d", hour, minute)
    }
}
