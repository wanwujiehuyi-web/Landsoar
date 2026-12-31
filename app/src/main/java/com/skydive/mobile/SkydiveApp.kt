package com.skydive.mobile

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.skydive.mobile.agent.AgentOrchestrator
import com.skydive.mobile.brain.BrainConfigStore
import com.skydive.mobile.brain.BrainRegistry
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.ecosystem.EcosystemRegistry
import com.skydive.mobile.fastpath.FastPathEngine
import com.skydive.mobile.overlay.OverlayManagerService
import com.skydive.mobile.safety.SafetyGate
import com.skydive.mobile.voice.VoiceController

/**
 * Application entrypoint and dependency wiring root for Skydive Mobile.
 */
class SkydiveApp : Application() {

    lateinit var ecosystemRegistry: EcosystemRegistry
        private set
    lateinit var brainConfigStore: BrainConfigStore
        private set
    lateinit var brainRegistry: BrainRegistry
        private set
    lateinit var fastPathEngine: FastPathEngine
        private set
    lateinit var safetyGate: SafetyGate
        private set
    lateinit var agentOrchestrator: AgentOrchestrator
        private set
    lateinit var voiceController: VoiceController
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        SkydiveRuntime.init(this)
        Log.i(TAG, "Initializing SkydiveApp (API ${Build.VERSION.SDK_INT})")

        wireComponents()
    }

    private fun wireComponents() {
        // 1. Overlay lifecycle hooks
        SkydiveRuntime.onStartOverlayRequested = { ctx ->
            startOverlayServiceSafe(ctx)
        }
        SkydiveRuntime.onStopOverlayRequested = { ctx ->
            stopOverlayServiceSafe(ctx)
        }

        // 2. Ecosystem catalog + FastPath + Safety Gate
        ecosystemRegistry = EcosystemRegistry.instance
        fastPathEngine = FastPathEngine(ecosystemRegistry)
        safetyGate = SafetyGate(ecosystemRegistry)

        // 3. Hot-swappable Multi-LLM Brain store & registry (binds onUpdateBrainProfile, onTestBrain, onVoiceModeChanged)
        brainConfigStore = BrainConfigStore(this)
        brainRegistry = BrainRegistry(
            configStore = brainConfigStore,
            ecosystemRegistry = ecosystemRegistry,
            syncToRuntime = true
        )

        // 4. Autonomous Agent Orchestrator (binds SkydiveRuntime.commandExecutor & ecosystem refresh hooks)
        agentOrchestrator = AgentOrchestrator(
            context = this,
            brainRegistry = brainRegistry,
            fastPathEngine = fastPathEngine,
            ecosystemRegistry = ecosystemRegistry,
            safetyGate = safetyGate
        )

        // 5. Bilingual Voice Controller (instantiated after BrainRegistry so onVoiceModeChanged chains cleanly)
        voiceController = VoiceController(this)

        Log.i(
            TAG,
            "SkydiveApp wired cleanly: activeBrain=${brainRegistry.activeProfile().type}, " +
                "knownApps=${ecosystemRegistry.getAllKnownApps().size}"
        )
    }

    fun queryInstalledLauncherApps(): List<Pair<String, String>> {
        return try {
            val pm = packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    mainIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }
            resolved.mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                pkg to label
            }.distinctBy { it.first }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to query installed apps: ${t.message}")
            emptyList()
        }
    }

    private fun startOverlayServiceSafe(ctx: Context) {
        try {
            OverlayManagerService.start(ctx)
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to start OverlayManagerService: ${t.message}", t)
            SkydiveRuntime.updateStatus("悬浮窗服务启动失败: ${t.message}")
        }
    }

    private fun stopOverlayServiceSafe(ctx: Context) {
        try {
            OverlayManagerService.stop(ctx)
            SkydiveRuntime.updateOverlayActive(false)
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to stop OverlayManagerService: ${t.message}", t)
        }
    }

    companion object {
        private const val TAG = "SkydiveApp"

        @Volatile
        var instance: SkydiveApp? = null
            private set
    }
}
