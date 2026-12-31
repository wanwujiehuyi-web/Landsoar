package com.skydive.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skydive.mobile.core.ExecutionLogEntry
import com.skydive.mobile.core.SkydiveRuntime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ExecutionLogScreen(
    onShowToast: (String) -> Unit
) {
    val logs by SkydiveRuntime.logs.collectAsStateWithLifecycle()

    val l1AvgMs = remember(logs) {
        val l1Logs = logs.filter { it.routeSource.contains("L1", ignoreCase = true) }
        if (l1Logs.isEmpty()) null else l1Logs.map { it.latencyMs }.average().toLong()
    }
    val successCount = remember(logs) { logs.count { it.success } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SkydiveColors.ObsidianBg)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Minimal Header + Quiet Clear Action
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "执行日志",
                style = MaterialTheme.typography.headlineMedium,
                color = SkydiveColors.TextPrimary
            )

            TextButton(
                onClick = {
                    SkydiveRuntime.clearLogs()
                    onShowToast("已清空日志")
                },
                enabled = logs.isNotEmpty()
            ) {
                Text(
                    text = "清空",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (logs.isNotEmpty()) SkydiveColors.TextSecondary else SkydiveColors.TextMuted
                )
            }
        }

        // Minimalist 3-Stat Strip (zero slash clutter)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatTile(
                modifier = Modifier.weight(1f),
                label = "指令",
                value = "${logs.size}",
                valueColor = SkydiveColors.TextPrimary
            )
            StatTile(
                modifier = Modifier.weight(1f),
                label = "成功",
                value = "$successCount",
                valueColor = SkydiveColors.Emerald
            )
            StatTile(
                modifier = Modifier.weight(1f),
                label = "L1 均耗",
                value = if (l1AvgMs != null) "${l1AvgMs} ms" else "--",
                valueColor = SkydiveColors.AuroraBlue
            )
        }

        // Timeline Feed
        if (logs.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SkydiveColors.SurfaceLow,
                border = BorderStroke(0.5.dp, SkydiveColors.Hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = SkydiveColors.TextMuted,
                        modifier = Modifier.size(32.dp)
                    )
                    Text(
                        text = "暂无执行记录",
                        style = MaterialTheme.typography.titleSmall,
                        color = SkydiveColors.TextPrimary
                    )
                    Text(
                        text = "在主页说出或输入任意指令，执行链路与耗时将实时记录在此。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SkydiveColors.TextSecondary
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(items = logs, key = { it.id }) { entry ->
                    TimelineLogCard(entry = entry)
                }
            }
        }
    }
}

@Composable
private fun StatTile(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    valueColor: Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = SkydiveColors.SurfaceLow,
        border = BorderStroke(0.5.dp, SkydiveColors.Hairline)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = SkydiveColors.TextMuted
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = valueColor,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun TimelineLogCard(entry: ExecutionLogEntry) {
    val timeStr = remember(entry.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(entry.timestampMs))
    }
    val isL1 = entry.routeSource.contains("L1", ignoreCase = true)
    val isVoiceAsr = entry.routeSource.contains("VOICE", ignoreCase = true)
    val isSafetyBlocked = entry.routeSource.contains("SAFETY", ignoreCase = true) ||
        (!entry.success && (
            entry.detail.contains("安全", ignoreCase = true) ||
                entry.detail.contains("confirm", ignoreCase = true) ||
                entry.detail.contains("safety", ignoreCase = true) ||
                entry.detail.contains("拦截", ignoreCase = true) ||
                entry.detail.contains("拒绝", ignoreCase = true) ||
                entry.actionsSummary.contains("NeedConfirmation", ignoreCase = true)
            ))

    val accentBarColor = when {
        isSafetyBlocked -> SkydiveColors.Amber
        entry.success -> SkydiveColors.Emerald
        else -> SkydiveColors.CoralRed
    }

    val routeDisplay = when {
        isL1 -> "L1 极速"
        isSafetyBlocked -> "安全确认"
        isVoiceAsr -> "语音"
        entry.routeSource.contains("BRAIN_SWITCH", ignoreCase = true) -> "切脑"
        else -> entry.routeSource
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SkydiveColors.SurfaceLow,
        border = BorderStroke(0.5.dp, SkydiveColors.Hairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            // Sleek 3dp left vertical accent bar (no full colored card outline)
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(accentBarColor)
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = timeStr,
                            style = MaterialTheme.typography.labelSmall,
                            color = SkydiveColors.TextMuted
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = SkydiveColors.SurfaceMid
                        ) {
                            Text(
                                text = routeDisplay,
                                style = MaterialTheme.typography.labelSmall,
                                color = SkydiveColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${entry.latencyMs} ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (entry.latencyMs < 50L) SkydiveColors.Emerald else SkydiveColors.TextSecondary
                        )
                        Text(
                            text = when {
                                isSafetyBlocked -> "已拦截"
                                entry.success -> "成功"
                                else -> "失败"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = accentBarColor
                        )
                    }
                }

                Text(
                    text = entry.command,
                    style = MaterialTheme.typography.titleSmall,
                    color = SkydiveColors.TextPrimary,
                    fontWeight = FontWeight.Medium
                )

                if (entry.actionsSummary.isNotBlank() || entry.detail.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SkydiveColors.ObsidianBg)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (entry.actionsSummary.isNotBlank()) {
                            Text(
                                text = entry.actionsSummary,
                                style = MaterialTheme.typography.labelSmall,
                                color = SkydiveColors.AuroraBlue
                            )
                        }
                        if (entry.detail.isNotBlank()) {
                            Text(
                                text = entry.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = SkydiveColors.TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}
