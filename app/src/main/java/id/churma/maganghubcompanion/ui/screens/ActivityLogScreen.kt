package id.churma.maganghubcompanion.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.churma.maganghubcompanion.BuildConfig
import id.churma.maganghubcompanion.data.model.ActivityLogCategory
import id.churma.maganghubcompanion.data.model.ActivityLogEntry
import id.churma.maganghubcompanion.data.model.ActivityLogFilter
import id.churma.maganghubcompanion.data.model.ActivityLogFormatter
import id.churma.maganghubcompanion.data.model.ActivityLogLevel
import id.churma.maganghubcompanion.data.model.SchedulerRunEvent
import id.churma.maganghubcompanion.ui.components.SchedulerTimelineCard
import id.churma.maganghubcompanion.ui.components.SchedulerTimelineFullScreen
import id.churma.maganghubcompanion.ui.theme.KemnakerSky

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityLogScreen(
    logs: List<ActivityLogEntry>,
    schedulerRuns: List<SchedulerRunEvent>,
    nextTriggerMillis: Long,
    lastMentorCheckMillis: Long,
    mentorTtlMillis: Long,
    mentorReminderEnabled: Boolean,
    windowStartHour: Int,
    windowEndHour: Int,
    onBack: () -> Unit,
    onClearLogs: () -> Unit,
    onRefreshTimeline: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isRawMode by remember { mutableStateOf(false) }
    var selectedFilter by remember { mutableStateOf(ActivityLogFilter.ALL) }
    var showClearDialog by remember { mutableStateOf(false) }
    var isTimelineExpanded by rememberSaveable { mutableStateOf(false) }

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val clipboardManager = LocalClipboardManager.current
    val isDark = MaterialTheme.colorScheme.background.red < 0.2f

    // Menutup tampilan penuh juga membaca ulang jadwal alarm: rotasi menjalankan ulang
    // Activity dan menjadwalkan alarm baru dengan jitter yang berbeda.
    val collapseTimeline = {
        isTimelineExpanded = false
        onRefreshTimeline()
    }

    BackHandler(enabled = !isTimelineExpanded, onBack = onBack)
    BackHandler(enabled = isTimelineExpanded) { collapseTimeline() }

    // Layar penuh jalur 24 jam dipaksa landscape; penutupan mengembalikan orientasi bebas.
    LaunchedEffect(isTimelineExpanded) {
        activity?.requestedOrientation = if (isTimelineExpanded) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    val filteredLogs = remember(logs, selectedFilter) {
        ActivityLogFormatter.filter(logs, selectedFilter)
    }
    val rawLogText = remember(filteredLogs) {
        ActivityLogFormatter.formatRawLogs(filteredLogs, BuildConfig.VERSION_NAME)
    }
    val groupedLogs = remember(filteredLogs) {
        ActivityLogFormatter.groupLogsByDateLabel(filteredLogs, System.currentTimeMillis())
    }

    val cardBorderColor = if (isDark) Color(0xFF283548) else Color(0xFFE2E8F0)
    val cardBorder = BorderStroke(1.dp, cardBorderColor)

    if (isTimelineExpanded) {
        SchedulerTimelineFullScreen(
            events = schedulerRuns,
            nextTriggerMillis = nextTriggerMillis,
            lastMentorCheckMillis = lastMentorCheckMillis,
            mentorTtlMillis = mentorTtlMillis,
            mentorReminderEnabled = mentorReminderEnabled,
            onDismiss = collapseTimeline,
            modifier = modifier
        )
        return
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Kembali",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
                Text(
                    text = "Log aktivitas",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { showClearDialog = true },
                    enabled = logs.isNotEmpty()
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Hapus log",
                        tint = if (logs.isNotEmpty()) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        }
                    )
                }
            }

            // Subtitle
            Text(
                text = "Riwayat 7 hari terakhir. Log hanya tersimpan di HP ini.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Jalur pengecekan scheduler hari ini
            SchedulerTimelineCard(
                events = schedulerRuns,
                nextTriggerMillis = nextTriggerMillis,
                lastMentorCheckMillis = lastMentorCheckMillis,
                mentorTtlMillis = mentorTtlMillis,
                mentorReminderEnabled = mentorReminderEnabled,
                startHour = windowStartHour,
                endHour = windowEndHour,
                onExpand = { isTimelineExpanded = true }
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Segmented Toggle: Daftar | Teks mentah
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(cardBorder, RoundedCornerShape(12.dp))
                    .padding(4.dp)
            ) {
                SegmentedLogTab(
                    label = "Daftar",
                    selected = !isRawMode,
                    onClick = { isRawMode = false },
                    isDark = isDark,
                    modifier = Modifier.weight(1f)
                )
                SegmentedLogTab(
                    label = "Teks mentah",
                    selected = isRawMode,
                    onClick = { isRawMode = true },
                    isDark = isDark,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Filter Chips
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ActivityLogFilter.entries.forEach { filterOption ->
                    val isSelected = selectedFilter == filterOption
                    val bgColor = if (isSelected) {
                        if (isDark) Color(0xFFDCE7FE) else Color(0xFF0F172A)
                    } else {
                        MaterialTheme.colorScheme.surface
                    }
                    val textColor = if (isSelected) {
                        if (isDark) Color(0xFF0F172A) else Color.White
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(bgColor)
                            .then(
                                if (!isSelected) Modifier.border(cardBorder, RoundedCornerShape(10.dp))
                                else Modifier
                            )
                            .clickable { selectedFilter = filterOption }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = filterOption.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Main Content
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (isRawMode) {
                    Card(
                        modifier = Modifier.fillMaxSize(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isDark) Color(0xFF0B1220) else Color(0xFFF8FAFC)
                        ),
                        border = cardBorder
                    ) {
                        SelectionContainer {
                            Text(
                                text = rawLogText,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(14.dp)
                            )
                        }
                    }
                } else if (filteredLogs.isEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxSize(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = cardBorder
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Belum ada aktivitas tercatat",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Card(
                        modifier = Modifier.fillMaxSize(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = cardBorder
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            groupedLogs.forEach { (dateLabel, entries) ->
                                item(key = "header_$dateLabel") {
                                    Text(
                                        text = dateLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.8.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(
                                            start = 16.dp,
                                            end = 16.dp,
                                            top = 12.dp,
                                            bottom = 6.dp
                                        )
                                    )
                                }
                                itemsIndexed(
                                    items = entries,
                                    key = { index, item -> "${dateLabel}_${item.timestampMillis}_${item.eventCode}_$index" }
                                ) { index, entry ->
                                    ActivityLogRow(entry = entry, isDark = isDark)
                                    if (index < entries.lastIndex) {
                                        HorizontalDivider(
                                            color = cardBorderColor.copy(alpha = 0.6f),
                                            thickness = 1.dp,
                                            modifier = Modifier.padding(horizontal = 16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Bottom Action Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(rawLogText))
                        Toast.makeText(context, "Log disalin ke clipboard", Toast.LENGTH_SHORT).show()
                    },
                    enabled = filteredLogs.isNotEmpty(),
                    shape = RoundedCornerShape(12.dp),
                    border = cardBorder,
                    modifier = Modifier.weight(1f).height(46.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Salin log", fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Log Aktivitas MagangHub Companion")
                            putExtra(Intent.EXTRA_TEXT, rawLogText)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Bagikan log aktivitas"))
                    },
                    enabled = filteredLogs.isNotEmpty(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = KemnakerSky,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.weight(1f).height(46.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Bagikan log", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Hapus log aktivitas?") },
            text = { Text("Seluruh riwayat aktivitas dan jejak jalur pengecekan di perangkat ini akan dihapus.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearLogs()
                    }
                ) {
                    Text("Hapus", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Batal")
                }
            }
        )
    }
}

@Composable
private fun SegmentedLogTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    val bgColor = if (selected) {
        if (isDark) Color(0xFFDCE7FE) else Color(0xFF0F172A)
    } else {
        Color.Transparent
    }
    val textColor = if (selected) {
        if (isDark) Color(0xFF0F172A) else Color.White
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = textColor
        )
    }
}

@Composable
private fun ActivityLogRow(
    entry: ActivityLogEntry,
    isDark: Boolean
) {
    val isError = entry.level == ActivityLogLevel.ERROR || entry.category == ActivityLogCategory.ERROR
    val (icon, iconBg, iconTint) = when {
        isError -> Triple(
            Icons.Outlined.WarningAmber,
            if (isDark) Color(0xFF3F1D24) else Color(0xFFFEE2E2),
            if (isDark) Color(0xFFFCA5A5) else Color(0xFFDC2626)
        )
        entry.category == ActivityLogCategory.STATUS_CHECK -> Triple(
            Icons.Rounded.Refresh,
            if (isDark) Color(0xFF133342) else Color(0xFFE0F2FE),
            if (isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
        )
        else -> Triple(
            Icons.Outlined.Notifications,
            if (isDark) Color(0xFFDCE7FE) else Color(0xFFEEF2FF),
            if (isDark) Color(0xFF1E3A8A) else Color(0xFF4338CA)
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isError) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (isDark) Color(0xFF4C1D24) else Color(0xFFFEE2E2))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "Error",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isDark) Color(0xFFFCA5A5) else Color(0xFFB91C1C)
                        )
                    }
                }
            }
            if (entry.subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = entry.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Text(
            text = ActivityLogFormatter.formatTime(entry.timestampMillis),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
