package com.skydive.mobile.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.PendingConfirmationState
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.voice.VoiceController
import kotlinx.coroutines.launch

enum class SkydiveTab(
    val routeKey: String,
    val label: String,
    val icon: ImageVector
) {
    HOME("home", "主页", Icons.Rounded.GraphicEq),
    BRAINS("brains", "大脑", Icons.Rounded.Psychology),
    APPS("apps", "应用", Icons.Rounded.Apps),
    LOGS("logs", "日志", Icons.Rounded.Terminal)
}

data class DevicePermissionSnapshot(
    val micGranted: Boolean,
    val notificationsGranted: Boolean,
    val overlayGranted: Boolean
)

class MainActivity : ComponentActivity() {

    private var requestedTabState = mutableStateOf<SkydiveTab?>(null)
    private var permissionSnapshotState = mutableStateOf(
        DevicePermissionSnapshot(
            micGranted = false,
            notificationsGranted = true,
            overlayGranted = false
        )
    )

    private var pendingAfterMicGranted: (() -> Unit)? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        refreshPermissions()
        VoiceController.current?.refreshEngineStatus()
        val micNowGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        val action = pendingAfterMicGranted
        pendingAfterMicGranted = null
        if (micNowGranted) {
            action?.invoke()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )

        parseTabExtra(intent)
        refreshPermissions()
        handleMicPermissionIntentIfNeeded(intent)

        setContent {
            SkydiveTheme {
                SkydiveMainApp(
                    requestedTab = requestedTabState.value,
                    onConsumeRequestedTab = { requestedTabState.value = null },
                    permissions = permissionSnapshotState.value,
                    onRefreshPermissions = { refreshPermissions() },
                    onEnsureMicPermission = { onGranted -> ensureMicPermissionAndRun(onGranted) },
                    onToggleOverlay = { enable -> handleOverlayToggle(enable) },
                    onOpenAccessibilitySettings = { openAccessibilitySettings() },
                    onOpenOverlaySettings = { openOverlaySettings() },
                    onOpenAppDetailsSettings = { openAppDetailsSettings() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseTabExtra(intent)
        handleMicPermissionIntentIfNeeded(intent)
    }

    private fun handleMicPermissionIntentIfNeeded(intent: Intent?) {
        if (intent?.getBooleanExtra("request_mic", false) == true) {
            intent.removeExtra("request_mic")
            ensureMicPermissionAndRun {
                SkydiveRuntime.requestVoiceToggle()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        VoiceController.current?.refreshEngineStatus()
    }

    private fun parseTabExtra(intent: Intent?) {
        val tabStr = intent?.getStringExtra("tab")?.trim()?.lowercase() ?: return
        val tab = when (tabStr) {
            "home", "dashboard" -> SkydiveTab.HOME
            "brains", "brain" -> SkydiveTab.BRAINS
            "apps", "ecosystem" -> SkydiveTab.APPS
            "logs", "log" -> SkydiveTab.LOGS
            else -> null
        }
        if (tab != null) {
            requestedTabState.value = tab
        }
    }

    private fun refreshPermissions() {
        val mic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val overlay = runCatching { Settings.canDrawOverlays(this) }.getOrDefault(false)

        permissionSnapshotState.value = DevicePermissionSnapshot(
            micGranted = mic,
            notificationsGranted = notif,
            overlayGranted = overlay
        )
    }

    /**
     * Requests RECORD_AUDIO transparently on first voice tap and runs [onGranted]
     * immediately once granted — zero upfront permission popups on cold start.
     */
    private fun ensureMicPermissionAndRun(onGranted: () -> Unit) {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            onGranted()
            return
        }
        pendingAfterMicGranted = onGranted
        permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
    }

    private fun handleOverlayToggle(enable: Boolean) {
        if (enable) {
            val canDraw = runCatching { Settings.canDrawOverlays(this) }.getOrDefault(false)
            if (!canDraw) {
                SkydiveRuntime.updateStatus("请先开启悬浮球权限")
                openOverlaySettings()
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
            SkydiveRuntime.requestStartOverlay(this)
        } else {
            SkydiveRuntime.requestStopOverlay(this)
        }
    }

    private fun openAccessibilitySettings() {
        launchFirstResolvableIntent(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
    }

    private fun openOverlaySettings() {
        launchFirstResolvableIntent(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_SETTINGS)
        )
    }

    private fun openAppDetailsSettings() {
        launchFirstResolvableIntent(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_SETTINGS)
        )
    }

    /**
     * Cross-OEM safe settings jump helper (MIUI/HyperOS, HarmonyOS, MagicOS, ColorOS,
     * OriginOS, One UI, Pixel/AOSP): tries intents in order until one launches cleanly.
     */
    private fun launchFirstResolvableIntent(vararg intents: Intent) {
        for (raw in intents) {
            val intent = Intent(raw).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val launched = runCatching {
                startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) return
        }
    }
}

@Composable
private fun SkydiveMainApp(
    requestedTab: SkydiveTab?,
    onConsumeRequestedTab: () -> Unit,
    permissions: DevicePermissionSnapshot,
    onRefreshPermissions: () -> Unit,
    onEnsureMicPermission: (() -> Unit) -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(SkydiveTab.HOME) }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    val pendingConfirmation by SkydiveRuntime.pendingConfirmation.collectAsStateWithLifecycle()

    LaunchedEffect(requestedTab) {
        if (requestedTab != null) {
            selectedTab = requestedTab
            onConsumeRequestedTab()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshPermissions()
                SkydiveRuntime.onRefreshEcosystemApps?.invoke()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(SkydiveColors.ObsidianBg),
        containerColor = SkydiveColors.ObsidianBg,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = SkydiveColors.SurfaceMid,
                    contentColor = SkydiveColors.TextPrimary,
                    shape = RoundedCornerShape(16.dp)
                )
            }
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = SkydiveColors.Hairline
                )
                NavigationBar(
                    containerColor = SkydiveColors.NavBarBg,
                    tonalElevation = 0.dp
                ) {
                    SkydiveTab.entries.forEach { tab ->
                        val isSelected = selectedTab == tab
                        NavigationBarItem(
                            selected = isSelected,
                            onClick = { selectedTab = tab },
                            icon = {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    modifier = Modifier.size(22.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = SkydiveColors.AuroraBlue,
                                selectedTextColor = SkydiveColors.TextPrimary,
                                indicatorColor = Color(0x1F60A5FA),
                                unselectedIconColor = SkydiveColors.TextMuted,
                                unselectedTextColor = SkydiveColors.TextMuted
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(SkydiveColors.ObsidianBg)
        ) {
            when (selectedTab) {
                SkydiveTab.HOME -> DashboardScreen(
                    permissions = permissions,
                    onEnsureMicPermission = onEnsureMicPermission,
                    onToggleOverlay = onToggleOverlay,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenAppDetailsSettings = onOpenAppDetailsSettings,
                    onNavigateToBrains = { selectedTab = SkydiveTab.BRAINS },
                    onShowToast = { msg ->
                        coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                    }
                )

                SkydiveTab.BRAINS -> BrainSwitcherScreen(
                    onShowToast = { msg ->
                        coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                    }
                )

                SkydiveTab.APPS -> EcosystemCatalogScreen(
                    onLaunchFallback = { pkg ->
                        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
                        if (launchIntent != null) {
                            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(launchIntent) }
                            true
                        } else {
                            false
                        }
                    },
                    onShowToast = { msg ->
                        coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                    }
                )

                SkydiveTab.LOGS -> ExecutionLogScreen(
                    onShowToast = { msg ->
                        coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                    }
                )
            }
        }
    }

    pendingConfirmation?.let { confirmation ->
        GlobalSafetyConfirmationDialog(state = confirmation)
    }
}

@Composable
private fun GlobalSafetyConfirmationDialog(
    state: PendingConfirmationState
) {
    AlertDialog(
        onDismissRequest = {
            state.onReject()
            SkydiveRuntime.setPendingConfirmation(null)
        },
        shape = RoundedCornerShape(24.dp),
        containerColor = SkydiveColors.SurfaceMid,
        icon = {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SkydiveColors.AmberContainer,
                border = BorderStroke(0.75.dp, SkydiveColors.Amber.copy(alpha = 0.35f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = "安全确认",
                    tint = SkydiveColors.Amber,
                    modifier = Modifier
                        .padding(10.dp)
                        .size(26.dp)
                )
            }
        },
        title = {
            Text(
                text = "安全确认",
                style = MaterialTheme.typography.titleLarge,
                color = SkydiveColors.TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = state.reason,
                    style = MaterialTheme.typography.bodyLarge,
                    color = SkydiveColors.TextPrimary
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SkydiveColors.ObsidianBg,
                    border = BorderStroke(0.5.dp, SkydiveColors.Hairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "待执行操作",
                            style = MaterialTheme.typography.labelMedium,
                            color = SkydiveColors.TextMuted
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = describeActionForSafetyDialog(state.action),
                            style = MaterialTheme.typography.bodyMedium,
                            color = SkydiveColors.AuroraBlue
                        )
                    }
                }
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = {
                    state.onReject()
                    SkydiveRuntime.setPendingConfirmation(null)
                },
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(0.75.dp, SkydiveColors.BorderStrong)
            ) {
                Text("取消", color = SkydiveColors.TextPrimary)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    state.onApprove()
                    SkydiveRuntime.setPendingConfirmation(null)
                },
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SkydiveColors.Emerald,
                    contentColor = Color(0xFF042218)
                )
            ) {
                Text("确认继续", fontWeight = FontWeight.SemiBold)
            }
        }
    )
}

private fun describeActionForSafetyDialog(action: AgentAction): String = when (action) {
    is AgentAction.Tap -> "点击 (${action.x}, ${action.y}) ${action.label}".trim()
    is AgentAction.LongPress -> "长按 (${action.x}, ${action.y}) ${action.label}".trim()
    is AgentAction.Swipe -> "滑动 (${action.startX},${action.startY}) → (${action.endX},${action.endY}) ${action.label}".trim()
    is AgentAction.InputText -> "输入文字：\"${action.text}\""
    is AgentAction.LaunchApp -> "打开应用：${action.appName}"
    is AgentAction.OpenDeepLink -> "跳转页面：${action.label}"
    is AgentAction.GlobalAction -> "系统操作：${action.type.name}"
    is AgentAction.Wait -> "等待 ${action.durationMs}ms"
    is AgentAction.Speak -> "语音播报：${action.text}"
    is AgentAction.SwitchBrain -> "切换大脑 → ${action.targetType.name}"
    is AgentAction.Done -> "任务完成：${action.summary}"
    is AgentAction.NeedConfirmation -> "二次确认：${action.reason}"
}
