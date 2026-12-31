package com.skydive.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skydive.mobile.core.EcosystemAppInfo
import com.skydive.mobile.core.SkydiveRuntime

@Composable
fun EcosystemCatalogScreen(
    onLaunchFallback: (String) -> Boolean,
    onShowToast: (String) -> Unit
) {
    val ecosystemApps by SkydiveRuntime.ecosystemApps.collectAsStateWithLifecycle()
    val installedPackages by SkydiveRuntime.installedPackageNames.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    var installedOnly by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        SkydiveRuntime.onRefreshEcosystemApps?.invoke()
    }

    val categories = remember(ecosystemApps) {
        ecosystemApps.map { it.category }.filter { it.isNotBlank() }.distinct()
    }

    val installedCount = remember(ecosystemApps, installedPackages) {
        ecosystemApps.count { it.packageName in installedPackages }
    }

    val filteredApps = remember(ecosystemApps, installedPackages, searchQuery, installedOnly, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        ecosystemApps
            .filter { app ->
                val matchesInstalled = !installedOnly || (app.packageName in installedPackages)
                val matchesCat = selectedCategory == null || app.category == selectedCategory
                val matchesQuery = q.isEmpty() ||
                    app.nameZh.lowercase().contains(q) ||
                    app.nameEn.lowercase().contains(q) ||
                    app.packageName.lowercase().contains(q) ||
                    app.category.lowercase().contains(q) ||
                    app.aliases.any { it.lowercase().contains(q) }
                matchesInstalled && matchesCat && matchesQuery
            }
            .sortedByDescending { it.packageName in installedPackages }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SkydiveColors.ObsidianBg)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Clean Minimalist Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "生态应用",
                    style = MaterialTheme.typography.headlineMedium,
                    color = SkydiveColors.TextPrimary
                )
                Text(
                    text = "已安装 $installedCount / ${ecosystemApps.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = SkydiveColors.TextSecondary
                )
            }
            IconButton(
                onClick = {
                    SkydiveRuntime.onRefreshEcosystemApps?.invoke()
                    onShowToast("已刷新应用列表")
                }
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "刷新",
                    tint = SkydiveColors.TextSecondary
                )
            }
        }

        // Pill-Shaped Tonal Search Bar
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = SkydiveColors.ComposerBg,
            border = BorderStroke(0.75.dp, SkydiveColors.Hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = SkydiveColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "搜索应用名称或别名（如 小破站、绿泡泡）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SkydiveColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = SkydiveColors.TextPrimary
                        ),
                        cursorBrush = SolidColor(SkydiveColors.AuroraBlue),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清空",
                        tint = SkydiveColors.TextMuted,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { searchQuery = "" }
                    )
                }
            }
        }

        // Clean Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = selectedCategory == null && !installedOnly,
                onClick = {
                    installedOnly = false
                    selectedCategory = null
                },
                shape = RoundedCornerShape(999.dp),
                label = { Text("全部", style = MaterialTheme.typography.labelMedium) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = SkydiveColors.AccentSoft,
                    selectedLabelColor = SkydiveColors.AuroraBlue,
                    containerColor = SkydiveColors.SurfaceLow,
                    labelColor = SkydiveColors.TextSecondary
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selectedCategory == null && !installedOnly,
                    borderColor = SkydiveColors.Hairline,
                    selectedBorderColor = SkydiveColors.BorderActive
                )
            )
            FilterChip(
                selected = installedOnly,
                onClick = { installedOnly = !installedOnly },
                shape = RoundedCornerShape(999.dp),
                label = { Text("已安装 ($installedCount)", style = MaterialTheme.typography.labelMedium) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = SkydiveColors.EmeraldContainer,
                    selectedLabelColor = SkydiveColors.Emerald,
                    containerColor = SkydiveColors.SurfaceLow,
                    labelColor = SkydiveColors.TextSecondary
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = installedOnly,
                    borderColor = SkydiveColors.Hairline,
                    selectedBorderColor = SkydiveColors.Emerald.copy(alpha = 0.45f)
                )
            )
            categories.forEach { cat ->
                val active = selectedCategory == cat
                FilterChip(
                    selected = active,
                    onClick = { selectedCategory = if (active) null else cat },
                    shape = RoundedCornerShape(999.dp),
                    label = { Text(cat, style = MaterialTheme.typography.labelMedium) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SkydiveColors.AccentSoft,
                        selectedLabelColor = SkydiveColors.AuroraBlue,
                        containerColor = SkydiveColors.SurfaceLow,
                        labelColor = SkydiveColors.TextSecondary
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = active,
                        borderColor = SkydiveColors.Hairline,
                        selectedBorderColor = SkydiveColors.BorderActive
                    )
                )
            }
        }

        // Airy App Catalog List
        if (filteredApps.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SkydiveColors.SurfaceLow,
                border = BorderStroke(0.5.dp, SkydiveColors.Hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Apps,
                        contentDescription = null,
                        tint = SkydiveColors.TextMuted,
                        modifier = Modifier.size(30.dp)
                    )
                    Text(
                        text = if (ecosystemApps.isEmpty()) "正在加载应用目录…" else "未找到匹配应用",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SkydiveColors.TextSecondary
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(items = filteredApps, key = { "${it.id}-${it.packageName}" }) { app ->
                    val isInstalled = app.packageName in installedPackages
                    EcosystemAppCard(
                        app = app,
                        isInstalled = isInstalled,
                        onLaunch = {
                            val executor = SkydiveRuntime.commandExecutor
                            if (executor != null && SkydiveRuntime.accessibilityConnected.value) {
                                executor.submitCommand("打开${app.nameZh}", "ecosystem_ui")
                                onShowToast("正在打开 ${app.nameZh}")
                            } else if (onLaunchFallback(app.packageName)) {
                                onShowToast("已打开 ${app.nameZh}")
                            } else if (executor != null) {
                                executor.submitCommand("打开${app.nameZh}", "ecosystem_ui")
                            } else {
                                onShowToast("${app.nameZh} 未安装")
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun EcosystemAppCard(
    app: EcosystemAppInfo,
    isInstalled: Boolean,
    onLaunch: () -> Unit
) {
    val canOpen = isInstalled || app.packageName == "com.android.settings"

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SkydiveColors.SurfaceLow,
        border = BorderStroke(0.5.dp, SkydiveColors.Hairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        if (isInstalled) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(SkydiveColors.Emerald)
                            )
                        }
                        Text(
                            text = app.nameZh,
                            style = MaterialTheme.typography.titleMedium,
                            color = SkydiveColors.TextPrimary,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (app.nameEn.isNotBlank() && !app.nameEn.equals(app.nameZh, ignoreCase = true)) {
                            Text(
                                text = app.nameEn,
                                style = MaterialTheme.typography.bodySmall,
                                color = SkydiveColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (app.isFinancialSensitive) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = "金融安全保护",
                                tint = SkydiveColors.Amber,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }

                    if (app.aliases.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = app.aliases.take(5).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = SkydiveColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.size(10.dp))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (canOpen) SkydiveColors.AccentSoft else SkydiveColors.SurfaceMid,
                    modifier = Modifier.clickable(enabled = canOpen, onClick = onLaunch)
                ) {
                    Text(
                        text = if (canOpen) "打开" else "未安装",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (canOpen) SkydiveColors.AuroraBlue else SkydiveColors.TextMuted,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}
