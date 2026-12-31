package com.skydive.mobile.ui

import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skydive.mobile.brain.BrainRegistry
import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.core.VoiceMode
import com.skydive.mobile.voice.VoiceController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

private data class QuickSuggestion(
    val label: String,
    val command: String
)

private data class QuickProviderOption(
    val type: BrainProviderType,
    val label: String
)

private val QUICK_PROVIDER_OPTIONS = listOf(
    QuickProviderOption(BrainProviderType.DEEPSEEK, "DeepSeek"),
    QuickProviderOption(BrainProviderType.GEMINI, "Gemini"),
    QuickProviderOption(BrainProviderType.QWEN, "通义千问"),
    QuickProviderOption(BrainProviderType.ZHIPU_GLM, "智谱"),
    QuickProviderOption(BrainProviderType.OPENAI, "OpenAI"),
    QuickProviderOption(BrainProviderType.ANTHROPIC, "Claude"),
    QuickProviderOption(BrainProviderType.DOUBAO_UITARS, "豆包"),
    QuickProviderOption(BrainProviderType.OPENROUTER, "OpenRouter")
)

internal fun conciseBrainName(profile: BrainProfile): String = when (profile.type) {
    BrainProviderType.LOCAL_FAST -> "本地 L1"
    BrainProviderType.GEMINI -> "Gemini"
    BrainProviderType.OPENAI -> "OpenAI"
    BrainProviderType.ANTHROPIC -> "Claude"
    BrainProviderType.DEEPSEEK -> "DeepSeek"
    BrainProviderType.QWEN -> "通义千问"
    BrainProviderType.ZHIPU_GLM -> "智谱 GLM"
    BrainProviderType.DOUBAO_UITARS -> "豆包"
    BrainProviderType.OPENROUTER -> "OpenRouter"
    BrainProviderType.CUSTOM_OPENAI -> "Ollama"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    permissions: DevicePermissionSnapshot,
    onEnsureMicPermission: (() -> Unit) -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    onNavigateToBrains: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val accessibilityConnected by SkydiveRuntime.accessibilityConnected.collectAsStateWithLifecycle()
    val overlayActive by SkydiveRuntime.overlayActive.collectAsStateWithLifecycle()
    val isListening by SkydiveRuntime.isListening.collectAsStateWithLifecycle()
    val isExecuting by SkydiveRuntime.isExecuting.collectAsStateWithLifecycle()
    val continuousListening by SkydiveRuntime.continuousListenEnabled.collectAsStateWithLifecycle()
    val wakeWordEnabled by SkydiveRuntime.wakeWordEnabled.collectAsStateWithLifecycle()
    val wakeWordActive by SkydiveRuntime.wakeWordActive.collectAsStateWithLifecycle()
    val partialTranscript by SkydiveRuntime.partialTranscript.collectAsStateWithLifecycle()
    val activeBrain by SkydiveRuntime.activeBrain.collectAsStateWithLifecycle()
    val allBrains by SkydiveRuntime.allBrains.collectAsStateWithLifecycle()
    val voiceMode by SkydiveRuntime.voiceMode.collectAsStateWithLifecycle()
    val lastLatencyMs by SkydiveRuntime.lastLatencyMs.collectAsStateWithLifecycle()
    val lastRouteSource by SkydiveRuntime.lastRouteSource.collectAsStateWithLifecycle()
    val statusText by SkydiveRuntime.statusText.collectAsStateWithLifecycle()

    val fallbackAudioLevelFlow = remember { MutableStateFlow(0f) }
    val audioLevel by (VoiceController.current?.audioLevel ?: fallbackAudioLevelFlow)
        .collectAsStateWithLifecycle()

    val fallbackBannerFlow = remember { MutableStateFlow<VoiceController.VoiceBannerState?>(null) }
    val voiceBanner by (VoiceController.current?.lastVoiceBanner ?: fallbackBannerFlow)
        .collectAsStateWithLifecycle()

    val hasConfiguredCloudKey = remember(allBrains) {
        allBrains.any {
            !it.isLocalOnly &&
                it.apiKey.isNotBlank() &&
                BrainRegistry.validateKeyForProvider(it.type, it.apiKey) == null
        }
    }

    var showBrainSheet by remember { mutableStateOf(false) }
    var dismissedKeyPrompt by remember { mutableStateOf(false) }
    var commandText by remember { mutableStateOf("") }
    val coroutineScope = rememberCoroutineScope()

    val needsEssentialPermissions = !accessibilityConnected || !permissions.overlayGranted

    val nextSwitchTarget = remember(activeBrain.type) {
        when (activeBrain.type) {
            BrainProviderType.LOCAL_FAST -> "切换大脑到 DeepSeek"
            BrainProviderType.DEEPSEEK -> "切换大脑到 Gemini"
            BrainProviderType.GEMINI -> "切换大脑到 Qwen"
            else -> "切换大脑到本地"
        }
    }

    val suggestions = remember(nextSwitchTarget) {
        listOf(
            QuickSuggestion("打开设置", "打开设置"),
            QuickSuggestion("Open Wi-Fi", "Open Wi-Fi settings"),
            QuickSuggestion("打开B站搜科技", "打开B站搜科技"),
            QuickSuggestion("往下滑", "往下滑"),
            QuickSuggestion("切换大脑", nextSwitchTarget)
        )
    }

    fun submitTextCommand(cmd: String) {
        val cleaned = cmd.trim()
        if (cleaned.isEmpty()) return
        val executor = SkydiveRuntime.commandExecutor
        if (executor == null) {
            onShowToast("引擎初始化中")
        } else {
            executor.submitCommand(cleaned, "ui_text")
        }
    }

    fun cycleVoiceMode() {
        val next = when (voiceMode) {
            VoiceMode.AUTO_BILINGUAL -> VoiceMode.CHINESE
            VoiceMode.CHINESE -> VoiceMode.ENGLISH
            VoiceMode.ENGLISH -> VoiceMode.AUTO_BILINGUAL
        }
        SkydiveRuntime.setVoiceMode(next)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .background(SkydiveColors.ObsidianBg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 1. Minimalist Top Bar: Wordmark + Active Brain Capsule + Compact Overlay Toggle
        HomeTopBar(
            activeBrain = activeBrain,
            hasConfiguredCloudKey = hasConfiguredCloudKey,
            overlayActive = overlayActive,
            onOpenBrainSheet = { showBrainSheet = true },
            onToggleOverlay = { onToggleOverlay(!overlayActive) }
        )

        // 2. Contextual Slim Strips (auto-hide cleanly once configured/granted)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (needsEssentialPermissions) {
                MinimalPermissionStrip(
                    accessibilityConnected = accessibilityConnected,
                    overlayGranted = permissions.overlayGranted,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenAppDetailsSettings = onOpenAppDetailsSettings
                )
            }

            if (!hasConfiguredCloudKey && !dismissedKeyPrompt) {
                CompactQuickKeyPromptPill(
                    onClick = { showBrainSheet = true },
                    onDismiss = { dismissedKeyPrompt = true }
                )
            }
        }

        // 3. Airy Voice-First Hero Stage
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(228.dp)
                    .semantics { contentDescription = "按住或点击说话" }
                    .pointerInput(isListening) {
                        detectTapGestures(
                            onPress = {
                                val downAt = SystemClock.elapsedRealtime()
                                var startedHold = false
                                val holdJob = coroutineScope.launch {
                                    delay(320L)
                                    startedHold = true
                                    onEnsureMicPermission {
                                        VoiceController.current?.startPushToTalk()
                                            ?: SkydiveRuntime.requestVoiceToggle()
                                    }
                                }
                                val released = tryAwaitRelease()
                                holdJob.cancel()
                                if (startedHold) {
                                    VoiceController.current?.releasePushToTalk()
                                } else if (released && (SystemClock.elapsedRealtime() - downAt) < 320L) {
                                    onEnsureMicPermission {
                                        SkydiveRuntime.requestVoiceToggle()
                                    }
                                }
                            }
                        )
                    }
            ) {
                VoiceOrbCanvas(
                    isListening = isListening,
                    isExecuting = isExecuting,
                    audioLevel = audioLevel,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Clean Floating Transcript / Status (zero heavy box border)
            when {
                isListening -> {
                    Text(
                        text = partialTranscript.ifBlank { "正在聆听…" },
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = SkydiveColors.TextPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }

                isExecuting -> {
                    Text(
                        text = statusText.ifBlank { "执行中…" },
                        style = MaterialTheme.typography.bodyLarge,
                        color = SkydiveColors.TextPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = SkydiveColors.RedContainer,
                        border = BorderStroke(0.75.dp, SkydiveColors.CoralRed.copy(alpha = 0.45f)),
                        modifier = Modifier.clickable {
                            VoiceController.current?.cancelAllVoiceAndContinuous()
                            SkydiveRuntime.commandExecutor?.cancelCurrentTask()
                            SkydiveRuntime.updateStatus("已停止")
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = "停止",
                                tint = SkydiveColors.CoralRed,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "停止",
                                style = MaterialTheme.typography.labelLarge,
                                color = SkydiveColors.CoralRed,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                else -> {
                    val primaryHint = when {
                        partialTranscript.isNotBlank() -> partialTranscript
                        wakeWordEnabled -> "说「你好 Landsoar」唤醒 · 或轻点说话"
                        else -> "轻点或按住，说句指令"
                    }
                    Text(
                        text = primaryHint,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.5.sp),
                        color = if (partialTranscript.isNotBlank()) {
                            SkydiveColors.TextPrimary
                        } else {
                            SkydiveColors.TextSecondary
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // Sleek minimal always-on wake word pill (`唤醒 · 你好 Landsoar`)
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (wakeWordEnabled) SkydiveColors.SurfaceMid else SkydiveColors.SurfaceLow,
                        border = BorderStroke(
                            width = 0.75.dp,
                            color = if (wakeWordActive) {
                                SkydiveColors.Emerald.copy(alpha = 0.4f)
                            } else {
                                SkydiveColors.Hairline
                            }
                        ),
                        modifier = Modifier.clickable {
                            if (!wakeWordEnabled) {
                                onEnsureMicPermission {
                                    SkydiveRuntime.setWakeWordEnabled(true)
                                    onShowToast("已开启「你好 Landsoar」语音唤醒")
                                }
                            } else {
                                SkydiveRuntime.setWakeWordEnabled(false)
                                onShowToast("已关闭语音唤醒")
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            wakeWordActive -> SkydiveColors.Emerald
                                            wakeWordEnabled -> SkydiveColors.AuroraBlue
                                            else -> SkydiveColors.TextMuted
                                        }
                                    )
                            )
                            Text(
                                text = "唤醒 · 你好 Landsoar",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (wakeWordEnabled) {
                                    SkydiveColors.TextPrimary
                                } else {
                                    SkydiveColors.TextMuted
                                }
                            )
                        }
                    }

                    if (lastLatencyMs != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val routeShort = if (lastRouteSource.contains("L1", ignoreCase = true)) {
                            "L1"
                        } else {
                            conciseBrainName(activeBrain)
                        }
                        Text(
                            text = "上次 ${lastLatencyMs}ms · $routeShort",
                            style = MaterialTheme.typography.labelSmall,
                            color = SkydiveColors.TextMuted
                        )
                    }
                }
            }

            // Slim non-silent voice error pill (only when last voice event errored)
            val banner = voiceBanner
            if (banner != null && banner.isError && !isListening) {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SkydiveColors.AmberContainer,
                    border = BorderStroke(0.75.dp, SkydiveColors.Amber.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { VoiceController.current?.clearVoiceBanner() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = SkydiveColors.Amber,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = banner.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFDE68A),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 4. Bottom Composer Dock (Single Horizontal Suggestion Strip + Unified Rounded Input Capsule)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(items = suggestions, key = { it.label }) { item ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = SkydiveColors.SurfaceLow,
                        border = BorderStroke(0.5.dp, SkydiveColors.Hairline),
                        modifier = Modifier.clickable { submitTextCommand(item.command) }
                    ) {
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = SkydiveColors.TextSecondary,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            BottomComposerBar(
                value = commandText,
                onValueChange = { commandText = it },
                voiceMode = voiceMode,
                continuousListening = continuousListening,
                onCycleVoiceMode = { cycleVoiceMode() },
                onToggleContinuous = {
                    if (!continuousListening) {
                        onEnsureMicPermission {
                            SkydiveRuntime.setContinuousListen(true)
                        }
                    } else {
                        SkydiveRuntime.setContinuousListen(false)
                    }
                },
                onSubmit = {
                    submitTextCommand(commandText)
                    commandText = ""
                },
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
    }

    // Unified Quick Brain Switcher + 1-Step Quick Key ModalBottomSheet
    if (showBrainSheet) {
        QuickBrainAndKeyBottomSheet(
            activeBrain = activeBrain,
            allBrains = allBrains,
            onDismiss = { showBrainSheet = false },
            onSwitchBrain = { profile ->
                val executor = SkydiveRuntime.commandExecutor
                if (executor != null) {
                    executor.switchBrain(profile.type, profile.modelId)
                } else {
                    SkydiveRuntime.updateActiveBrain(profile)
                }
                VoiceController.current?.clearVoiceBanner()
                showBrainSheet = false
                onShowToast("已切换至 ${conciseBrainName(profile)}")
            },
            onSaveSingleKey = { provider, key ->
                val saved = BrainRegistry.configureWithSingleKey(
                    type = provider,
                    apiKey = key,
                    autoSwitch = true
                )
                dismissedKeyPrompt = false
                VoiceController.current?.clearVoiceBanner()
                VoiceController.current?.refreshEngineStatus()
                showBrainSheet = false
                onShowToast("已启用 ${conciseBrainName(saved)}")
            },
            onOpenAllBrains = {
                showBrainSheet = false
                onNavigateToBrains()
            }
        )
    }
}

@Composable
private fun HomeTopBar(
    activeBrain: BrainProfile,
    hasConfiguredCloudKey: Boolean,
    overlayActive: Boolean,
    onOpenBrainSheet: () -> Unit,
    onToggleOverlay: () -> Unit
) {
    val activeDotColor = when {
        !activeBrain.isLocalOnly &&
            activeBrain.apiKey.isNotBlank() &&
            BrainRegistry.validateKeyForProvider(activeBrain.type, activeBrain.apiKey) == null ->
            SkydiveColors.Emerald
        hasConfiguredCloudKey -> SkydiveColors.AuroraBlue
        else -> SkydiveColors.AuroraBlue
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Landsoar",
            style = MaterialTheme.typography.headlineSmall.copy(
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.4).sp
            ),
            color = SkydiveColors.TextPrimary
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Frosted Active Brain Capsule (tap opens Quick Brain & Key sheet)
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = SkydiveColors.SurfaceMid,
                border = BorderStroke(0.75.dp, SkydiveColors.Hairline),
                modifier = Modifier.clickable(onClick = onOpenBrainSheet)
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(activeDotColor)
                    )
                    Text(
                        text = conciseBrainName(activeBrain),
                        style = MaterialTheme.typography.labelLarge,
                        color = SkydiveColors.TextPrimary,
                        maxLines = 1
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "切换模型",
                        tint = SkydiveColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Compact circular Overlay toggle button
            Surface(
                shape = CircleShape,
                color = if (overlayActive) SkydiveColors.AccentSoft else SkydiveColors.SurfaceMid,
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (overlayActive) SkydiveColors.BorderActive else SkydiveColors.Hairline
                ),
                modifier = Modifier
                    .size(38.dp)
                    .clickable(onClick = onToggleOverlay)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Layers,
                        contentDescription = if (overlayActive) "关闭悬浮球" else "开启悬浮球",
                        tint = if (overlayActive) SkydiveColors.AuroraBlue else SkydiveColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactQuickKeyPromptPill(
    onClick: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = SkydiveColors.SurfaceMid,
        border = BorderStroke(0.75.dp, SkydiveColors.AuroraBlue.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = SkydiveColors.AuroraBlue,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "配置 API Key 解锁多步规划 →",
                    style = MaterialTheme.typography.labelLarge,
                    color = SkydiveColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "暂不配置",
                    tint = SkydiveColors.TextMuted,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun BottomComposerBar(
    value: String,
    onValueChange: (String) -> Unit,
    voiceMode: VoiceMode,
    continuousListening: Boolean,
    onCycleVoiceMode: () -> Unit,
    onToggleContinuous: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val langLabel = when (voiceMode) {
        VoiceMode.AUTO_BILINGUAL -> "中/英"
        VoiceMode.CHINESE -> "中文"
        VoiceMode.ENGLISH -> "EN"
    }
    val hasText = value.isNotBlank()

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = SkydiveColors.ComposerBg,
        border = BorderStroke(0.75.dp, Color(0x17FFFFFF))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Inline Language Cycle Pill
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = SkydiveColors.SurfaceHigh,
                modifier = Modifier.clickable(onClick = onCycleVoiceMode)
            ) {
                Text(
                    text = langLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = SkydiveColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }

            // Inline Hands-Free Toggle Icon
            Surface(
                shape = CircleShape,
                color = if (continuousListening) SkydiveColors.EmeraldContainer else Color.Transparent,
                modifier = Modifier
                    .size(34.dp)
                    .clickable(onClick = onToggleContinuous)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.AllInclusive,
                        contentDescription = if (continuousListening) "关闭连续免提" else "开启连续免提",
                        tint = if (continuousListening) SkydiveColors.Emerald else SkydiveColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Borderless Text Input
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = "输入指令…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SkydiveColors.TextMuted
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = SkydiveColors.TextPrimary
                    ),
                    cursorBrush = SolidColor(SkydiveColors.AuroraBlue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Circular Send Button
            Surface(
                shape = CircleShape,
                color = if (hasText) SkydiveColors.AuroraBlue else SkydiveColors.SurfaceHigh,
                modifier = Modifier
                    .size(36.dp)
                    .clickable(enabled = hasText, onClick = onSubmit)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "发送",
                        tint = if (hasText) SkydiveColors.ObsidianBg else SkydiveColors.TextMuted,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun QuickBrainAndKeyBottomSheet(
    activeBrain: BrainProfile,
    allBrains: List<BrainProfile>,
    onDismiss: () -> Unit,
    onSwitchBrain: (BrainProfile) -> Unit,
    onSaveSingleKey: (BrainProviderType, String) -> Unit,
    onOpenAllBrains: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val quickSwitchCandidates = remember(allBrains, activeBrain) {
        allBrains.filter {
            it.isLocalOnly ||
                it.type == activeBrain.type ||
                (it.apiKey.isNotBlank() && BrainRegistry.validateKeyForProvider(it.type, it.apiKey) == null)
        }.distinctBy { it.type }
    }

    val defaultProvider = remember(activeBrain.type) {
        if (!activeBrain.isLocalOnly && QUICK_PROVIDER_OPTIONS.any { it.type == activeBrain.type }) {
            activeBrain.type
        } else {
            BrainProviderType.DEEPSEEK
        }
    }

    var selectedProvider by remember(defaultProvider) { mutableStateOf(defaultProvider) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var autoDetectedProvider by remember { mutableStateOf<BrainProviderType?>(null) }

    val keyValidationError = remember(selectedProvider, apiKey) {
        BrainRegistry.validateKeyForProvider(selectedProvider, apiKey)
    }
    val showSkSuggestions = remember(selectedProvider, apiKey, keyValidationError) {
        keyValidationError != null &&
            apiKey.trim().startsWith("sk-", ignoreCase = true) &&
            !apiKey.trim().startsWith("sk-ant-", ignoreCase = true) &&
            !apiKey.trim().startsWith("sk-or-", ignoreCase = true)
    }
    val canSave = apiKey.isNotBlank() && keyValidationError == null

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        containerColor = SkydiveColors.SurfaceMid,
        dragHandle = { BottomSheetDefaults.DragHandle(color = SkydiveColors.BorderStrong) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Section 1: 1-Tap Quick Brain Switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "快速切换大脑",
                    style = MaterialTheme.typography.titleMedium,
                    color = SkydiveColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = onOpenAllBrains,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "更多模型配置 →",
                        style = MaterialTheme.typography.labelMedium,
                        color = SkydiveColors.AuroraBlue
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                quickSwitchCandidates.forEach { profile ->
                    val isCurrent = profile.type == activeBrain.type
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isCurrent) SkydiveColors.AccentSoft else SkydiveColors.SurfaceLow,
                        border = BorderStroke(
                            width = if (isCurrent) 1.dp else 0.5.dp,
                            color = if (isCurrent) SkydiveColors.BorderActive else SkydiveColors.Hairline
                        ),
                        modifier = Modifier.clickable { onSwitchBrain(profile) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isCurrent) SkydiveColors.Emerald else SkydiveColors.TextMuted
                                    )
                            )
                            Text(
                                text = conciseBrainName(profile),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isCurrent) SkydiveColors.TextPrimary else SkydiveColors.TextSecondary
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = SkydiveColors.Hairline)

            // Section 2: 1-Step Quick Key Setup
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "粘贴 API Key 一键启用",
                    style = MaterialTheme.typography.titleMedium,
                    color = SkydiveColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "离线中英语音已内置免配，填入任意大模型 Key 即可多步控屏",
                    style = MaterialTheme.typography.bodySmall,
                    color = SkydiveColors.TextSecondary
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                QUICK_PROVIDER_OPTIONS.forEach { option ->
                    val selected = selectedProvider == option.type
                    FilterChip(
                        selected = selected,
                        onClick = { selectedProvider = option.type },
                        label = {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        shape = RoundedCornerShape(999.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SkydiveColors.AccentSoft,
                            selectedLabelColor = SkydiveColors.AuroraBlue,
                            containerColor = SkydiveColors.SurfaceLow,
                            labelColor = SkydiveColors.TextSecondary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = SkydiveColors.Hairline,
                            selectedBorderColor = SkydiveColors.BorderActive
                        )
                    )
                }
            }

            OutlinedTextField(
                value = apiKey,
                onValueChange = { input ->
                    apiKey = input
                    val detected = BrainRegistry.detectProviderFromKey(input)
                    autoDetectedProvider = detected
                    if (detected != null) {
                        selectedProvider = detected
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                isError = keyValidationError != null,
                placeholder = {
                    Text(
                        text = "粘贴 API Key（自动识别 AIza / sk-ant / sk-or）",
                        style = MaterialTheme.typography.bodySmall,
                        color = SkydiveColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                visualTransformation = if (showKey) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = "显示密钥",
                            tint = SkydiveColors.TextSecondary
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (canSave) onSaveSingleKey(selectedProvider, apiKey.trim())
                    }
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = if (keyValidationError != null) SkydiveColors.Amber else SkydiveColors.AuroraBlue,
                    unfocusedBorderColor = if (keyValidationError != null) SkydiveColors.Amber else SkydiveColors.Hairline,
                    focusedContainerColor = SkydiveColors.SurfaceLow,
                    unfocusedContainerColor = SkydiveColors.SurfaceLow,
                    focusedTextColor = SkydiveColors.TextPrimary,
                    unfocusedTextColor = SkydiveColors.TextPrimary,
                    cursorColor = SkydiveColors.AuroraBlue
                )
            )

            AnimatedVisibility(visible = keyValidationError != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SkydiveColors.AmberContainer,
                    border = BorderStroke(0.75.dp, SkydiveColors.Amber.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = keyValidationError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFDE68A)
                        )
                        if (showSkSuggestions) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    BrainProviderType.DEEPSEEK to "改选 DeepSeek",
                                    BrainProviderType.OPENAI to "改选 OpenAI",
                                    BrainProviderType.QWEN to "改选 通义千问"
                                ).forEach { (target, chipText) ->
                                    AssistChip(
                                        onClick = { selectedProvider = target },
                                        shape = RoundedCornerShape(999.dp),
                                        label = {
                                            Text(
                                                text = chipText,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = SkydiveColors.AuroraBlue
                                            )
                                        },
                                        colors = AssistChipDefaults.assistChipColors(
                                            containerColor = SkydiveColors.AccentSoft
                                        ),
                                        border = BorderStroke(0.75.dp, SkydiveColors.BorderActive)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = autoDetectedProvider != null && keyValidationError == null) {
                val detectedLabel = QUICK_PROVIDER_OPTIONS
                    .firstOrNull { it.type == autoDetectedProvider }
                    ?.label
                    ?: autoDetectedProvider?.name.orEmpty()
                Text(
                    text = "已自动识别为 $detectedLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = SkydiveColors.Emerald
                )
            }

            Button(
                onClick = {
                    if (canSave) onSaveSingleKey(selectedProvider, apiKey.trim())
                },
                enabled = canSave,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SkydiveColors.AuroraBlue,
                    contentColor = Color(0xFF061529),
                    disabledContainerColor = SkydiveColors.SurfaceHigh,
                    disabledContentColor = SkydiveColors.TextMuted
                )
            ) {
                Text(
                    text = "保存并启用",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

/**
 * Minimal 1-Tap Permission Strip showing ONLY the 2 essential Android switches
 * (`开启控屏`, `开启悬浮球`). Auto-hides completely once both are granted.
 */
@Composable
private fun MinimalPermissionStrip(
    accessibilityConnected: Boolean,
    overlayGranted: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit
) {
    val oemHint = remember(accessibilityConnected) {
        if (!accessibilityConnected && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            buildOemRestrictedSettingsHint()
        } else {
            null
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            EssentialSwitchPill(
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.AccessibilityNew,
                label = if (accessibilityConnected) "控屏已开启" else "开启控屏",
                granted = accessibilityConnected,
                onClick = onOpenAccessibilitySettings
            )
            EssentialSwitchPill(
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Layers,
                label = if (overlayGranted) "悬浮球已授权" else "开启悬浮球",
                granted = overlayGranted,
                onClick = onOpenOverlaySettings
            )
        }

        if (oemHint != null) {
            Text(
                text = oemHint,
                style = MaterialTheme.typography.bodySmall,
                color = SkydiveColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenAppDetailsSettings)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun EssentialSwitchPill(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    val accent = if (granted) SkydiveColors.Emerald else SkydiveColors.Amber
    Surface(
        modifier = modifier.clickable(enabled = !granted, onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (granted) SkydiveColors.EmeraldContainer else SkydiveColors.AmberContainer,
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun buildOemRestrictedSettingsHint(): String {
    val vendor = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)
    return when {
        vendor.contains("xiaomi") || vendor.contains("redmi") || vendor.contains("poco") ->
            "小米/HyperOS 若提示受限，点此进应用详情 → 允许受限设置"
        vendor.contains("oppo") || vendor.contains("oneplus") || vendor.contains("realme") ->
            "OPPO/一加若开关受限，点此进应用详情右上角 → 允许受限设置"
        vendor.contains("vivo") || vendor.contains("iqoo") ->
            "vivo/OriginOS 若开关置灰，点此进应用详情 → 允许受限设置"
        vendor.contains("honor") ->
            "荣耀若开关置灰，点此进应用详情右上角 → 允许受限设置"
        vendor.contains("huawei") ->
            "华为若开关受限，点此进应用详情 → 允许受限设置"
        vendor.contains("samsung") ->
            "Samsung: If greyed out, tap here → App Info (⋮) → Allow restricted settings"
        else ->
            "Android 13+ 若开关置灰，点此进应用详情右上角 → 允许受限设置"
    }
}
