package com.skydive.mobile.brain

import com.skydive.mobile.agent.AgentOrchestrator
import com.skydive.mobile.agent.TaskMemory
import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.GlobalActionType
import com.skydive.mobile.core.RectBounds
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.core.UiNode
import com.skydive.mobile.core.VoiceMode
import com.skydive.mobile.ecosystem.EcosystemRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrainAndParserTest {

    private fun sampleSnapshot(width: Int = 1280, height: Int = 2788): ScreenSnapshot {
        val nodes = listOf(
            UiNode(
                index = 0,
                text = "搜索视频、番剧或UP主",
                contentDesc = "搜索框",
                viewId = "tv.danmaku.bili:id/search_box",
                className = "android.widget.EditText",
                bounds = RectBounds(100, 120, 1100, 220),
                clickable = true,
                editable = true,
                scrollable = false,
                packageName = "tv.danmaku.bili"
            ),
            UiNode(
                index = 1,
                text = "跳过广告",
                contentDesc = "Skip Ad",
                viewId = "tv.danmaku.bili:id/skip_btn",
                className = "android.widget.TextView",
                bounds = RectBounds(1040, 80, 1240, 160),
                clickable = true,
                editable = false,
                scrollable = false,
                packageName = "tv.danmaku.bili"
            ),
            UiNode(
                index = 2,
                text = "WLAN",
                contentDesc = "Wi-Fi settings",
                viewId = "com.android.settings:id/title",
                className = "android.widget.TextView",
                bounds = RectBounds(80, 500, 600, 620),
                clickable = true,
                editable = false,
                scrollable = false,
                packageName = "com.android.settings"
            )
        )
        return ScreenSnapshot(
            packageName = "tv.danmaku.bili",
            activityName = "tv.danmaku.bili.MainActivityV2",
            width = width,
            height = height,
            nodes = nodes,
            screenHash = "hash_bili_home",
            timestampMs = 1_700_000_000_000L
        )
    }

    // ---- ActionJsonParser tests ----

    @Test
    fun parseRawJsonWithNodeIndexAndChineseReply() {
        val raw = """
            {
              "thought": "先点击搜索框再输入高数",
              "spoken_reply": "好的，正在B站搜索高数",
              "is_complete": false,
              "actions": [
                {"type": "tap", "node_index": 0, "label": "搜索框"},
                {"type": "input_text", "node_index": 0, "text": "高数", "submit": true}
              ]
            }
        """.trimIndent()

        val result = ActionJsonParser.parse(raw, sampleSnapshot(), "GEMINI", 320L)
        assertTrue(result.isSuccess)
        val plan = result.getOrThrow()
        assertEquals("好的，正在B站搜索高数", plan.spokenReply)
        assertEquals("GEMINI", plan.routeSource)
        assertEquals(320L, plan.latencyMs)
        assertFalse(plan.isComplete)
        assertEquals(2, plan.actions.size)

        val tap = plan.actions[0] as AgentAction.Tap
        assertEquals(600, tap.x) // center of [100, 1100]
        assertEquals(170, tap.y) // center of [120, 220]
        assertEquals("搜索框", tap.label)

        val input = plan.actions[1] as AgentAction.InputText
        assertEquals("高数", input.text)
        assertTrue(input.submit)
        assertEquals(0, input.targetNodeIndex)
    }

    @Test
    fun parseMarkdownFencedJsonWithThinkBlockAndTrailingProse() {
        val raw = """
            <think>The user wants to skip the splash ad first, then continue.</think>
            Here is the next action plan:
            ```json
            {
              "thought": "Dismiss ad using node_index 1",
              "spoken_reply": "Skipping the ad now.",
              "is_complete": false,
              "actions": [
                {"type": "tap", "node_index": 1}
              ]
            }
            ```
            Hope that helps!
        """.trimIndent()

        val result = ActionJsonParser.parse(raw, sampleSnapshot(), "DEEPSEEK", 480L)
        assertTrue(result.isSuccess)
        val plan = result.getOrThrow()
        assertEquals("Skipping the ad now.", plan.spokenReply)
        assertEquals(1, plan.actions.size)

        val tap = plan.actions[0] as AgentAction.Tap
        assertEquals(1140, tap.x) // center of [1040, 1240]
        assertEquals(120, tap.y)  // center of [80, 160]
        assertEquals("跳过广告", tap.label)
    }

    @Test
    fun parseRawPixelCoordinatesVsNormalized1000AndUnitCoordinates() {
        val snapshot = sampleSnapshot(width = 1000, height = 2000)

        // 1. Raw pixels
        val pixelRaw = """
            {"thought":"tap pixel","spoken_reply":"Tapping","is_complete":true,"actions":[{"type":"tap","x":640,"y":1400,"label":"Play"}]}
        """.trimIndent()
        val pixelTap = ActionJsonParser.parse(pixelRaw, snapshot, "OPENAI", 200L)
            .getOrThrow().actions.first() as AgentAction.Tap
        assertEquals(640, pixelTap.x)
        assertEquals(1400, pixelTap.y)

        // 2. Normalized 0..1000 via coord_space
        val norm1000Raw = """
            {"coord_space":"normalized_1000","thought":"tap norm","spoken_reply":"点击目标","is_complete":false,"actions":[{"type":"tap","x":500,"y":250,"label":"CenterTop"}]}
        """.trimIndent()
        val normTap = ActionJsonParser.parse(norm1000Raw, snapshot, "DOUBAO_UITARS", 250L)
            .getOrThrow().actions.first() as AgentAction.Tap
        assertEquals(500, normTap.x) // 500/1000 * 1000
        assertEquals(500, normTap.y) // 250/1000 * 2000

        // 3. Fractional 0..1 normalized coordinates
        val unitRaw = """
            {"thought":"unit","spoken_reply":"Done","is_complete":true,"actions":[{"type":"tap","x":0.25,"y":0.5,"label":"Quarter"}]}
        """.trimIndent()
        val unitTap = ActionJsonParser.parse(unitRaw, snapshot, "QWEN", 210L)
            .getOrThrow().actions.first() as AgentAction.Tap
        assertEquals(250, unitTap.x)
        assertEquals(1000, unitTap.y)
    }

    @Test
    fun parseDeepLinkGlobalSwipeAndDoneActions() {
        val raw = """
            {
              "thought": "Launch settings, scroll down, go back, done",
              "spoken_reply": "Opening Wi-Fi settings & scrolling down",
              "is_complete": true,
              "actions": [
                {"type": "open_deep_link", "uri": "android.settings.WIFI_SETTINGS", "label": "Wi-Fi"},
                {"type": "swipe", "direction": "down", "label": "往下滑"},
                {"type": "global_action", "global_type": "BACK"},
                {"type": "done", "label": "Finished"}
              ]
            }
        """.trimIndent()

        val plan = ActionJsonParser.parse(raw, sampleSnapshot(), "ANTHROPIC", 510L).getOrThrow()
        assertTrue(plan.isComplete)
        assertEquals(4, plan.actions.size)
        assertTrue(plan.actions[0] is AgentAction.OpenDeepLink)
        val swipe = plan.actions[1] as AgentAction.Swipe
        assertTrue(swipe.startY > swipe.endY) // scrolling down drags finger upward
        assertEquals(GlobalActionType.BACK, (plan.actions[2] as AgentAction.GlobalAction).type)
        assertTrue(plan.actions[3] is AgentAction.Done)
    }

    @Test
    fun parseGarbageOutputFailsCleanly() {
        val res = ActionJsonParser.parse("Sorry, I cannot comply.", sampleSnapshot(), "OPENAI", 100L)
        assertTrue(res.isFailure)
    }

    // ---- PromptBuilder tests ----

    @Test
    fun promptBuilderIncludesResolutionEcosystemHintsHistoryAndCapsUiTree() {
        val bigNodes = (0 until 130).map { idx ->
            UiNode(
                index = idx,
                text = "Item $idx",
                contentDesc = "",
                viewId = "com.example:id/item_$idx",
                className = "android.widget.TextView",
                bounds = RectBounds(0, idx * 10, 400, idx * 10 + 10),
                clickable = idx % 2 == 0,
                editable = idx == 125,
                scrollable = false,
                packageName = "com.example"
            )
        }
        val snapshot = sampleSnapshot().copy(nodes = bigNodes)
        val systemPrompt = PromptBuilder.buildSystemPrompt(supportsVision = true)
        val userPrompt = PromptBuilder.buildUserPrompt(
            userCommand = "打开B站搜罗翔并播放第一个视频",
            snapshot = snapshot,
            history = listOf("Step 1 [tv.danmaku.bili]: Tap(600,170) => OK"),
            ecosystemHints = "Foreground App: B站 / Bilibili (tv.danmaku.bili)",
            screenshotAttached = true
        )

        assertTrue(systemPrompt.contains("Landsoar"))
        assertTrue(systemPrompt.contains("\"spoken_reply\""))
        assertTrue(systemPrompt.contains("node_index"))
        assertTrue(systemPrompt.contains("HumanHandLauncher"))
        assertTrue(systemPrompt.contains("HUMAN_HAND_ICON_NOT_FOUND"))
        assertTrue(systemPrompt.contains("NEVER output `open_deep_link`"))
        assertFalse(systemPrompt.contains("|open_deep_link|"))
        assertTrue(systemPrompt.contains("ASR-Aware Intent Recovery"))
        assertTrue(systemPrompt.contains("attached screenshot"))

        assertTrue(userPrompt.contains("size=1280x2788"))
        assertTrue(userPrompt.contains("screenshot=true"))
        assertTrue(userPrompt.contains("ECOSYSTEM_HINTS:"))
        assertTrue(userPrompt.contains("STEP_HISTORY:"))
        // Editable node 125 must be preserved by priority scoring despite capping to 80 nodes
        assertTrue(userPrompt.contains("[125]"))
        val serializedLines = PromptBuilder.serializeUiTree(bigNodes, maxNodes = 80).lines()
        assertEquals(80, serializedLines.size)

        assertTrue(PromptBuilder.isMostlyChinese("打开设置里的蓝牙"))
        assertFalse(PromptBuilder.isMostlyChinese("Open Wi-Fi settings"))
        assertTrue(PromptBuilder.isMostlyChinese("打开 WeChat 发消息"))
    }

    // ---- BrainConfigStore & BrainRegistry hot-switching tests ----

    @Test
    fun brainRegistryShipsTenProfilesAndHotSwitchesWithZeroRestart() {
        val store = BrainConfigStore.createInMemory()
        val registry = BrainRegistry(store, syncToRuntime = true)

        val profiles = registry.allProfiles()
        assertEquals(10, profiles.size)
        assertEquals(BrainProviderType.LOCAL_FAST, registry.activeProfile().type)
        assertEquals("https://api.deepseek.com/v1", registry.getProfile(BrainProviderType.DEEPSEEK).baseUrl)
        assertEquals("gemini-2.5-flash", registry.getProfile(BrainProviderType.GEMINI).modelId)
        assertEquals("glm-4v-flash", registry.getProfile(BrainProviderType.ZHIPU_GLM).modelId)
        assertEquals("doubao-1-5-ui-tars-250428", registry.getProfile(BrainProviderType.DOUBAO_UITARS).modelId)
        assertEquals("http://127.0.0.1:11434/v1", registry.getProfile(BrainProviderType.CUSTOM_OPENAI).baseUrl)

        // Hot-switch via Chinese alias
        val switchedDeepSeek = registry.switchBrainByName("深度求索")
        assertNotNull(switchedDeepSeek)
        assertEquals(BrainProviderType.DEEPSEEK, registry.activeProfile().type)
        assertEquals(BrainProviderType.DEEPSEEK, SkydiveRuntime.activeBrain.value.type)
        assertTrue(registry.activeProvider() is OpenAiCompatProvider)

        // Hot-switch to Gemini native provider
        registry.switchBrain(BrainProviderType.GEMINI, modelId = "gemini-2.5-pro")
        assertEquals(BrainProviderType.GEMINI, registry.activeProfile().type)
        assertEquals("gemini-2.5-pro", registry.activeProfile().modelId)
        assertTrue(registry.activeProvider() is GeminiNativeProvider)

        // Hot-switch to Anthropic via alias
        registry.switchBrainByName("Claude")
        assertEquals(BrainProviderType.ANTHROPIC, registry.activeProfile().type)
        assertTrue(registry.activeProvider() is AnthropicProvider)

        // Update credentials and confirm provider rebuilds cleanly
        registry.updateProfileFields(
            type = BrainProviderType.QWEN,
            apiKey = "sk-test-qwen-123",
            modelId = "qwen-vl-plus",
            supportsVision = true
        )
        registry.switchBrainByName("通义千问")
        val qwenProvider = registry.activeProvider()
        assertEquals("sk-test-qwen-123", qwenProvider.profile.apiKey)
        assertEquals("qwen-vl-plus", qwenProvider.profile.modelId)

        // Voice mode persistence
        registry.setVoiceMode(VoiceMode.ENGLISH)
        assertEquals(VoiceMode.ENGLISH, store.getVoiceMode())
    }

    @Test
    fun singleKeyZeroFrictionSetupAutoDetectsProviderAndAudioFallback() {
        val store = BrainConfigStore.createInMemory()
        val registry = BrainRegistry(store, syncToRuntime = true)

        // Prefix detection
        assertEquals(BrainProviderType.GEMINI, BrainRegistry.detectProviderFromKey("AIzaSyDummyGeminiKey123456"))
        assertEquals(BrainProviderType.ANTHROPIC, BrainRegistry.detectProviderFromKey("sk-ant-api03-dummy"))
        assertEquals(BrainProviderType.OPENROUTER, BrainRegistry.detectProviderFromKey("sk-or-v1-dummy"))
        assertEquals(BrainProviderType.OPENAI, BrainRegistry.detectProviderFromKey("sk-proj-dummy123"))
        assertNull(BrainRegistry.detectProviderFromKey("sk-generic-ambiguous"))
        assertNull(BrainRegistry.detectProviderFromKey("   "))

        // Before any key is entered
        assertFalse(registry.hasAnyConfiguredCloudKey())
        assertNull(registry.findBestAudioTranscriptionProfile())

        // Zero-friction single-key setup for DeepSeek -> fills defaults + auto-switches immediately
        val dsProfile = registry.configureWithSingleKey(BrainProviderType.DEEPSEEK, "  sk-ds-test-key  ")
        assertTrue(registry.hasAnyConfiguredCloudKey())
        assertEquals(BrainProviderType.DEEPSEEK, registry.activeProfile().type)
        assertEquals(BrainProviderType.DEEPSEEK, SkydiveRuntime.activeBrain.value.type)
        assertEquals("sk-ds-test-key", dsProfile.apiKey)
        assertEquals("https://api.deepseek.com/v1", dsProfile.baseUrl)
        assertEquals("deepseek-chat", dsProfile.modelId)
        // DeepSeek is not an audio STT provider -> still null until an audio-capable key exists
        assertNull(registry.findBestAudioTranscriptionProfile())

        // Configure Gemini without switching away from DeepSeek -> audio helper finds Gemini automatically!
        registry.configureWithSingleKey(BrainProviderType.GEMINI, "AIzaSyVoiceFallbackKey", autoSwitch = false)
        assertEquals(BrainProviderType.DEEPSEEK, registry.activeProfile().type)
        val audioFallback = registry.findBestAudioTranscriptionProfile()
        assertNotNull(audioFallback)
        assertEquals(BrainProviderType.GEMINI, audioFallback!!.type)
        assertEquals("AIzaSyVoiceFallbackKey", audioFallback.apiKey)

        // Configure Qwen with autoSwitch=true -> active brain is audio-capable Qwen, so audio helper prefers active brain!
        registry.configureWithSingleKey(BrainProviderType.QWEN, "sk-qwen-live-key", autoSwitch = true)
        assertEquals(BrainProviderType.QWEN, registry.activeProfile().type)
        val activeAudio = registry.findBestAudioTranscriptionProfile()
        assertNotNull(activeAudio)
        assertEquals(BrainProviderType.QWEN, activeAudio!!.type)
        assertEquals("qwen-vl-max", activeAudio.modelId)
    }

    @Test
    fun validateKeyForProviderClearApiKeyAndSkipMismatchedAudioProfiles() {
        val store = BrainConfigStore.createInMemory()
        val registry = BrainRegistry(store, syncToRuntime = true)

        // Blank keys do not trigger mismatch errors
        assertNull(BrainRegistry.validateKeyForProvider(BrainProviderType.GEMINI, ""))
        assertNull(BrainRegistry.validateKeyForProvider(BrainProviderType.DEEPSEEK, "   "))

        // Gemini rejects sk- keys and accepts AIza keys
        assertNotNull(BrainRegistry.validateKeyForProvider(BrainProviderType.GEMINI, "sk-deepseek-key-123"))
        assertNotNull(BrainRegistry.validateKeyForProvider(BrainProviderType.GEMINI, "random-non-aiza-key"))
        assertNull(BrainRegistry.validateKeyForProvider(BrainProviderType.GEMINI, "AIzaSyValidGeminiKey999"))

        // Anthropic rejects AIza and sk-or-, accepts sk-ant-
        assertNotNull(BrainRegistry.validateKeyForProvider(BrainProviderType.ANTHROPIC, "AIzaSyGeminiKey"))
        assertNotNull(BrainRegistry.validateKeyForProvider(BrainProviderType.ANTHROPIC, "sk-or-v1-openrouter"))
        assertNull(BrainRegistry.validateKeyForProvider(BrainProviderType.ANTHROPIC, "sk-ant-api03-valid"))

        // DeepSeek accepts sk- keys, rejects AIza / sk-ant- / sk-or- / sk-proj-
        assertNull(BrainRegistry.validateKeyForProvider(BrainProviderType.DEEPSEEK, "sk-deepseek-valid-key"))
        assertNotNull(BrainRegistry.validateKeyForProvider(BrainProviderType.DEEPSEEK, "AIzaSyGeminiKey"))
        assertNotNull(BrainRegistry.validateKeyForProvider(BrainProviderType.DEEPSEEK, "sk-ant-api03-claude"))
        assertNotNull(BrainRegistry.validateKeyForProvider(BrainProviderType.DEEPSEEK, "sk-proj-openai-only"))

        // Simulate the real-device bug: user accidentally saved a DeepSeek `sk-` key under GEMINI,
        // then properly configured DEEPSEEK and switched to DEEPSEEK.
        registry.updateProfileFields(type = BrainProviderType.GEMINI, apiKey = "sk-accidentally-in-gemini")
        registry.configureWithSingleKey(BrainProviderType.DEEPSEEK, "sk-real-deepseek-key", autoSwitch = true)
        assertEquals(BrainProviderType.DEEPSEEK, registry.activeProfile().type)

        // findBestAudioTranscriptionProfile MUST skip the mis-saved `sk-` key inside GEMINI!
        assertNull(registry.findBestAudioTranscriptionProfile())

        // Once a valid Qwen key is also present, audio fallback picks Qwen cleanly while still ignoring bad Gemini key
        registry.configureWithSingleKey(BrainProviderType.QWEN, "sk-valid-qwen-key", autoSwitch = false)
        val audioProfile = registry.findBestAudioTranscriptionProfile()
        assertNotNull(audioProfile)
        assertEquals(BrainProviderType.QWEN, audioProfile!!.type)

        // clearApiKey removes only the key while keeping custom modelId intact and syncing SkydiveRuntime
        registry.updateProfileFields(type = BrainProviderType.GEMINI, modelId = "gemini-2.5-pro")
        val clearedGemini = registry.clearApiKey(BrainProviderType.GEMINI)
        assertEquals("", clearedGemini.apiKey)
        assertEquals("gemini-2.5-pro", clearedGemini.modelId)
        assertEquals("", SkydiveRuntime.allBrains.value.first { it.type == BrainProviderType.GEMINI }.apiKey)

        // Clearing Qwen leaves no audio fallback, while DeepSeek remains active & configured
        registry.clearApiKey(BrainProviderType.QWEN)
        assertNull(registry.findBestAudioTranscriptionProfile())
        assertEquals("sk-real-deepseek-key", registry.activeProfile().apiKey)
        assertTrue(registry.hasAnyConfiguredCloudKey())
    }

    @Test
    fun localFallbackHandlesFuzzyTapAndBilingualGuidance() = runTest {
        val registry = BrainRegistry(BrainConfigStore.createInMemory(), EcosystemRegistry(), syncToRuntime = false)
        val localProvider = registry.activeProvider()
        assertTrue(localProvider is LocalFallbackProvider)

        // Test connection is instant
        assertTrue(localProvider.testConnection().isSuccess)

        // Fuzzy UI tap succeeds locally
        val tapRes = localProvider.planNextStep(
            userCommand = "帮我点击WLAN",
            snapshot = sampleSnapshot(),
            history = emptyList(),
            ecosystemHints = ""
        ).getOrThrow()
        assertEquals(1, tapRes.actions.size)
        assertTrue(tapRes.actions.first() is AgentAction.Tap)

        // Multi-step command produces polite Chinese guidance
        val complexZh = localProvider.planNextStep(
            userCommand = "去美团点一杯瑞幸拿铁然后送到公司",
            snapshot = sampleSnapshot(),
            history = emptyList(),
            ecosystemHints = ""
        ).getOrThrow()
        assertTrue(complexZh.actions.isEmpty())
        assertTrue(complexZh.spokenReply.contains("切换大脑"))

        // Multi-step English command produces polite English guidance
        val complexEn = localProvider.planNextStep(
            userCommand = "Order a latte on delivery app and checkout",
            snapshot = sampleSnapshot(),
            history = emptyList(),
            ecosystemHints = ""
        ).getOrThrow()
        assertTrue(complexEn.actions.isEmpty())
        assertTrue(complexEn.spokenReply.contains("Brains tab"))
    }

    @Test
    fun humanHandPolicyStripsDeepLinksFromPromptAndConvertsHallucinatedThirdPartyDeepLinks() {
        val rawHints = """
            Foreground App: 淘宝 / Taobao (com.taobao.taobao)
            UI Hints: Search bar at top of home page
            Deep Links: search=taobao://s.taobao.com/search?q={query}
            Referenced Apps:
            - 哔哩哔哩/Bilibili pkg=tv.danmaku.bili [installed] deepLinks=search:bilibili://search?keyword={q} | Top search bar
        """.trimIndent()

        val userPrompt = PromptBuilder.buildUserPrompt(
            userCommand = "打开淘宝帮我选购一支红笔",
            snapshot = sampleSnapshot(),
            history = emptyList(),
            ecosystemHints = rawHints,
            screenshotAttached = false
        )
        assertFalse(userPrompt.contains("taobao://"))
        assertFalse(userPrompt.contains("bilibili://"))
        assertFalse(userPrompt.contains("Deep Links:"))
        assertTrue(userPrompt.contains("Search bar at top of home page"))
        assertTrue(userPrompt.contains("tv.danmaku.bili"))

        val registry = EcosystemRegistry()
        // Hallucinated third-party deep link WITHOUT fallbackPackage converts to LaunchApp
        val taobaoConverted = AgentOrchestrator.resolveThirdPartyDeepLinkToLaunchApp(
            AgentAction.OpenDeepLink(uri = "taobao://s.taobao.com/search?q=红笔", label = "淘宝搜索红笔"),
            registry
        )
        assertNotNull(taobaoConverted)
        assertEquals("com.taobao.taobao", taobaoConverted!!.packageName)

        // Hallucinated third-party deep link WITH fallbackPackage converts to LaunchApp
        val customConverted = AgentOrchestrator.resolveThirdPartyDeepLinkToLaunchApp(
            AgentAction.OpenDeepLink(
                uri = "customapp://open",
                label = "Custom",
                fallbackPackage = "com.tencent.mm"
            ),
            registry
        )
        assertNotNull(customConverted)
        assertEquals("com.tencent.mm", customConverted!!.packageName)

        // System settings actions are preserved (not treated as third-party app jump popups)
        val settingsResult = AgentOrchestrator.resolveThirdPartyDeepLinkToLaunchApp(
            AgentAction.OpenDeepLink(
                uri = "android.settings.WIFI_SETTINGS",
                label = "Wi-Fi",
                fallbackPackage = "com.android.settings"
            ),
            registry
        )
        assertNull(settingsResult)
    }

    @Test
    fun taskMemoryDetectsConsecutiveSameScreenLoop() {
        val memory = TaskMemory()
        assertFalse(memory.observeScreen("hash_a"))
        memory.recordStep(1, "hash_a", "com.app", "Tap(100,100)", true)
        assertFalse(memory.observeScreen("hash_a"))
        memory.recordStep(2, "hash_a", "com.app", "Tap(100,100)", true)
        assertTrue(memory.observeScreen("hash_a")) // 2 consecutive unchanged hashes -> loop detected!
        assertFalse(memory.observeScreen("hash_b")) // Screen changed -> loop counter resets
    }
}
