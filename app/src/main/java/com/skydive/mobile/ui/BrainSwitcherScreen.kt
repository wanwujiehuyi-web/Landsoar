package com.skydive.mobile.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skydive.mobile.brain.BrainRegistry
import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.voice.VoiceController
import kotlinx.coroutines.launch

private sealed class BrainTestOutcome {
    data object Idle : BrainTestOutcome()
    data object Testing : BrainTestOutcome()
    data class Success(val latencyMs: Long) : BrainTestOutcome()
    data class Failure(val error: String) : BrainTestOutcome()
}

@Composable
fun BrainSwitcherScreen(
    onShowToast: (String) -> Unit
) {
    val allBrains by SkydiveRuntime.allBrains.collectAsStateWithLifecycle()
    val activeBrain by SkydiveRuntime.activeBrain.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()

    var expandedType by remember { mutableStateOf<BrainProviderType?>(null) }
    val testResults = remember { mutableStateMapOf<BrainProviderType, BrainTestOutcome>() }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(SkydiveColors.ObsidianBg),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Minimalist Header (no bulky 3-bullet box)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "模型大脑",
                    style = MaterialTheme.typography.headlineMedium,
                    color = SkydiveColors.TextPrimary
                )
                Text(
                    text = "当前使用 · ${conciseBrainName(activeBrain)} (${activeBrain.modelId.ifBlank { "default" }})",
                    style = MaterialTheme.typography.bodySmall,
                    color = SkydiveColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Clean Tonal Cards for all 10 BrainProfiles
        items(items = allBrains, key = { it.type.name }) { profile ->
            val isActive = profile.type == activeBrain.type
            val isExpanded = expandedType == profile.type
            val outcome = testResults[profile.type] ?: BrainTestOutcome.Idle

            BrainProfileCard(
                profile = profile,
                isActive = isActive,
                isExpanded = isExpanded,
                testOutcome = outcome,
                onActivate = {
                    val executor = SkydiveRuntime.commandExecutor
                    if (executor != null) {
                        executor.switchBrain(profile.type, profile.modelId)
                    } else {
                        SkydiveRuntime.updateActiveBrain(profile)
                    }
                    VoiceController.current?.clearVoiceBanner()
                    onShowToast("已切换至 ${conciseBrainName(profile)}")
                },
                onToggleExpand = {
                    expandedType = if (isExpanded) null else profile.type
                },
                onSave = { updated ->
                    SkydiveRuntime.updateBrainProfile(updated)
                    VoiceController.current?.clearVoiceBanner()
                    onShowToast("已保存 ${conciseBrainName(updated)} 配置")
                },
                onClearKey = {
                    BrainRegistry.clearApiKey(profile.type)
                    testResults[profile.type] = BrainTestOutcome.Idle
                    VoiceController.current?.clearVoiceBanner()
                    onShowToast("已清空 ${conciseBrainName(profile)} 的密钥")
                },
                onTest = { edited ->
                    SkydiveRuntime.updateBrainProfile(edited)
                    VoiceController.current?.clearVoiceBanner()
                    testResults[profile.type] = BrainTestOutcome.Testing
                    coroutineScope.launch {
                        val res = SkydiveRuntime.testBrain(profile.type)
                        testResults[profile.type] = res.fold(
                            onSuccess = { ms -> BrainTestOutcome.Success(ms) },
                            onFailure = { err ->
                                BrainTestOutcome.Failure(err.message ?: "连接失败")
                            }
                        )
                    }
                }
            )
        }

        item { Spacer(modifier = Modifier.height(10.dp)) }
    }
}

@Composable
private fun BrainProfileCard(
    profile: BrainProfile,
    isActive: Boolean,
    isExpanded: Boolean,
    testOutcome: BrainTestOutcome,
    onActivate: () -> Unit,
    onToggleExpand: () -> Unit,
    onSave: (BrainProfile) -> Unit,
    onClearKey: () -> Unit,
    onTest: (BrainProfile) -> Unit
) {
    val accent = remember(profile.type) { accentForBrain(profile.type) }

    var apiKey by remember(profile.type, profile.apiKey) { mutableStateOf(profile.apiKey) }
    var baseUrl by remember(profile.type, profile.baseUrl) { mutableStateOf(profile.baseUrl) }
    var modelId by remember(profile.type, profile.modelId) { mutableStateOf(profile.modelId) }
    var supportsVision by remember(profile.type, profile.supportsVision) {
        mutableStateOf(profile.supportsVision)
    }
    var showApiKey by remember(profile.type) { mutableStateOf(false) }

    val savedKeyError = remember(profile.type, profile.apiKey) {
        BrainRegistry.validateKeyForProvider(profile.type, profile.apiKey)
    }
    val editKeyError = remember(profile.type, apiKey) {
        BrainRegistry.validateKeyForProvider(profile.type, apiKey)
    }
    val hasValidKeyOrLocal = profile.isLocalOnly ||
        profile.type == BrainProviderType.CUSTOM_OPENAI ||
        (profile.apiKey.isNotBlank() && savedKeyError == null)

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (isActive) SkydiveColors.SurfaceActive else SkydiveColors.SurfaceLow,
        border = BorderStroke(
            width = if (isActive) 1.dp else 0.5.dp,
            color = if (isActive) SkydiveColors.BorderActive else SkydiveColors.Hairline
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onActivate),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.14f))
                ) {
                    Icon(
                        imageVector = when {
                            profile.isLocalOnly -> Icons.Rounded.Bolt
                            profile.type == BrainProviderType.CUSTOM_OPENAI -> Icons.Rounded.Memory
                            else -> Icons.Rounded.Cloud
                        },
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = profile.displayNameZh,
                            style = MaterialTheme.typography.titleMedium,
                            color = SkydiveColors.TextPrimary,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isActive) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(SkydiveColors.AuroraBlue)
                            )
                        }
                    }
                    Text(
                        text = profile.modelId.ifBlank { profile.displayName },
                        style = MaterialTheme.typography.bodySmall,
                        color = SkydiveColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Subtle inline configure toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(SkydiveColors.SurfaceMid)
                        .clickable(onClick = onToggleExpand)
                        .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)
                ) {
                    Text(
                        text = "配置",
                        style = MaterialTheme.typography.labelMedium,
                        color = SkydiveColors.TextSecondary
                    )
                    Icon(
                        imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "展开配置",
                        tint = SkydiveColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Max 2 crisp tonal pills (Status + Capability)
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val (statusLabel, statusColor, statusBg) = when {
                    profile.isLocalOnly -> Triple("离线可用", SkydiveColors.Emerald, SkydiveColors.EmeraldContainer)
                    savedKeyError != null -> Triple("Key不匹配", SkydiveColors.CoralRed, SkydiveColors.RedContainer)
                    hasValidKeyOrLocal -> Triple("已就绪", SkydiveColors.Emerald, SkydiveColors.EmeraldContainer)
                    else -> Triple("待填 Key", SkydiveColors.TextSecondary, SkydiveColors.SurfaceMid)
                }
                TonalTag(text = statusLabel, textColor = statusColor, bgColor = statusBg)

                val capLabel = when {
                    profile.isLocalOnly -> "零延迟 L1"
                    profile.supportsVision -> "支持视觉"
                    else -> "纯节点推理"
                }
                TonalTag(
                    text = capLabel,
                    textColor = SkydiveColors.TextSecondary,
                    bgColor = SkydiveColors.SurfaceMid
                )
            }

            // Expandable Inline Configuration Drawer
            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(thickness = 0.5.dp, color = SkydiveColors.Hairline)

                    Text(
                        text = subtitleForBrain(profile.type),
                        style = MaterialTheme.typography.bodySmall,
                        color = SkydiveColors.TextSecondary
                    )

                    if (!profile.isLocalOnly) {
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            modifier = Modifier.fillMaxWidth(),
                            isError = editKeyError != null,
                            label = { Text("API Key") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            visualTransformation = if (showApiKey) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(onClick = { showApiKey = !showApiKey }) {
                                    Icon(
                                        imageVector = if (showApiKey) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = "显示密钥",
                                        tint = SkydiveColors.TextSecondary
                                    )
                                }
                            },
                            colors = tonalFieldColors()
                        )

                        if (editKeyError != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = SkydiveColors.AmberContainer,
                                border = BorderStroke(0.75.dp, SkydiveColors.Amber.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = editKeyError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFFDE68A),
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("接口地址") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = tonalFieldColors()
                        )
                    }

                    OutlinedTextField(
                        value = modelId,
                        onValueChange = { modelId = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("模型名称") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = tonalFieldColors()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "启用屏幕视觉截图",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SkydiveColors.TextPrimary
                        )
                        Switch(
                            checked = supportsVision,
                            onCheckedChange = { supportsVision = it },
                            enabled = !profile.isLocalOnly,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFF061529),
                                checkedTrackColor = SkydiveColors.AuroraBlue
                            )
                        )
                    }

                    // Test Latency Result
                    when (testOutcome) {
                        BrainTestOutcome.Idle -> Unit
                        BrainTestOutcome.Testing -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = SkydiveColors.AuroraBlue
                                )
                                Text(
                                    text = "正在测试连接…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SkydiveColors.TextSecondary
                                )
                            }
                        }

                        is BrainTestOutcome.Success -> {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = SkydiveColors.EmeraldContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Speed,
                                        contentDescription = null,
                                        tint = SkydiveColors.Emerald,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "连接正常 · ${testOutcome.latencyMs} ms",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = SkydiveColors.Emerald
                                    )
                                }
                            }
                        }

                        is BrainTestOutcome.Failure -> {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = SkydiveColors.RedContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Error,
                                        contentDescription = null,
                                        tint = SkydiveColors.CoralRed,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = testOutcome.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFFECACA)
                                    )
                                }
                            }
                        }
                    }

                    // Action Row: Save, Test, Clear Key
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val editedProfile = profile.copy(
                            apiKey = apiKey.trim(),
                            baseUrl = baseUrl.trim(),
                            modelId = modelId.trim(),
                            supportsVision = supportsVision
                        )
                        Button(
                            onClick = { onSave(editedProfile) },
                            enabled = editKeyError == null,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SkydiveColors.AuroraBlue,
                                contentColor = Color(0xFF061529)
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("保存", fontWeight = FontWeight.SemiBold)
                        }

                        OutlinedButton(
                            onClick = { onTest(editedProfile) },
                            modifier = Modifier.weight(1f),
                            enabled = testOutcome !is BrainTestOutcome.Testing && editKeyError == null,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(0.75.dp, SkydiveColors.BorderStrong)
                        ) {
                            Text("测试", color = SkydiveColors.TextPrimary)
                        }

                        if (!profile.isLocalOnly && (profile.apiKey.isNotBlank() || apiKey.isNotBlank())) {
                            OutlinedButton(
                                onClick = {
                                    apiKey = ""
                                    onClearKey()
                                },
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                border = BorderStroke(0.75.dp, SkydiveColors.CoralRed.copy(alpha = 0.4f))
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "清空 Key",
                                    tint = SkydiveColors.CoralRed,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("清空 Key", color = SkydiveColors.CoralRed, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TonalTag(text: String, textColor: Color, bgColor: Color) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bgColor
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = textColor,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun tonalFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = SkydiveColors.AuroraBlue,
    unfocusedBorderColor = SkydiveColors.Hairline,
    focusedContainerColor = SkydiveColors.ObsidianBg,
    unfocusedContainerColor = SkydiveColors.ObsidianBg,
    focusedTextColor = SkydiveColors.TextPrimary,
    unfocusedTextColor = SkydiveColors.TextPrimary,
    focusedLabelColor = SkydiveColors.AuroraBlue,
    unfocusedLabelColor = SkydiveColors.TextSecondary,
    cursorColor = SkydiveColors.AuroraBlue
)

private fun accentForBrain(type: BrainProviderType): Color = when (type) {
    BrainProviderType.LOCAL_FAST -> SkydiveColors.Emerald
    BrainProviderType.GEMINI -> SkydiveColors.AuroraBlue
    BrainProviderType.DEEPSEEK -> SkydiveColors.AuroraSky
    BrainProviderType.QWEN -> SkydiveColors.AuroraViolet
    BrainProviderType.ZHIPU_GLM -> SkydiveColors.AuroraBlue
    BrainProviderType.DOUBAO_UITARS -> SkydiveColors.Amber
    BrainProviderType.OPENAI -> SkydiveColors.Emerald
    BrainProviderType.ANTHROPIC -> SkydiveColors.AuroraViolet
    BrainProviderType.OPENROUTER -> SkydiveColors.AuroraSky
    BrainProviderType.CUSTOM_OPENAI -> SkydiveColors.TextSecondary
}

private fun subtitleForBrain(type: BrainProviderType): String = when (type) {
    BrainProviderType.LOCAL_FAST -> "离线本地引擎，毫秒级执行高频打开应用、返回与滑动。"
    BrainProviderType.GEMINI -> "高速多模态模型，中英生态通用，适合视觉复杂界面。"
    BrainProviderType.DEEPSEEK -> "高性价比中文推理模型，依托无障碍界面树快速规划。"
    BrainProviderType.QWEN -> "通义千问视觉模型，擅长淘宝、微信、美团等中国应用。"
    BrainProviderType.ZHIPU_GLM -> "智谱 GLM 视觉模型，针对中文手机交互任务优化。"
    BrainProviderType.DOUBAO_UITARS -> "豆包 / UI-TARS 专为手机界面视觉坐标定位设计。"
    BrainProviderType.OPENAI -> "OpenAI GPT 系列，跨语言与全球应用稳定性出色。"
    BrainProviderType.ANTHROPIC -> "Anthropic Claude 擅长严谨长链多步规划与反思。"
    BrainProviderType.OPENROUTER -> "单一密钥聚合全球多模型，支持自由切换模型 ID。"
    BrainProviderType.CUSTOM_OPENAI -> "兼容自定义 OpenAI 接口或局域网 Ollama 私有部署。"
}
