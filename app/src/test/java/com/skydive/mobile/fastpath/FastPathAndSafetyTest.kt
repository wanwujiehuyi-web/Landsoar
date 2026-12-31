package com.skydive.mobile.fastpath

import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.GlobalActionType
import com.skydive.mobile.core.RectBounds
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.UiNode
import com.skydive.mobile.ecosystem.DeepLinkRouter
import com.skydive.mobile.ecosystem.EcosystemKnowledge
import com.skydive.mobile.ecosystem.EcosystemRegistry
import com.skydive.mobile.safety.SafetyGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FastPathAndSafetyTest {

    private lateinit var registry: EcosystemRegistry
    private lateinit var deepLinkRouter: DeepLinkRouter
    private lateinit var engine: FastPathEngine
    private lateinit var safetyGate: SafetyGate

    @Before
    fun setUp() {
        registry = EcosystemRegistry()
        registry.refreshInstalledApps(
            listOf(
                "com.tencent.mm" to "微信",
                "com.eg.android.AlipayGphone" to "支付宝",
                "tv.danmaku.bili" to "哔哩哔哩",
                "com.taobao.taobao" to "淘宝",
                "com.autonavi.minimap" to "高德地图",
                "com.baidu.BaiduMap" to "百度地图",
                "com.xingin.xhs" to "小红书",
                "com.xunmeng.pinduoduo" to "拼多多",
                "com.google.android.youtube" to "YouTube",
                "com.google.android.apps.maps" to "Maps",
                "com.android.settings" to "设置",
                "com.honor.browser" to "浏览器",
                "com.hihonor.camera" to "相机",
                "com.example.customapp" to "极客笔记"
            )
        )
        deepLinkRouter = DeepLinkRouter(registry)
        engine = FastPathEngine(registry, deepLinkRouter)
        safetyGate = SafetyGate(registry)
    }

    // =========================================================================
    // 1. Millisecond-Level L1 Bilingual Commands (ZH, EN, ZH/EN Mixed)
    // =========================================================================

    @Test
    fun globalNavigationCommands_resolveInMilliseconds() {
        val cases = listOf(
            "返回" to GlobalActionType.BACK,
            "go back" to GlobalActionType.BACK,
            "回桌面" to GlobalActionType.HOME,
            "Go home" to GlobalActionType.HOME,
            "最近任务" to GlobalActionType.RECENTS,
            "recents" to GlobalActionType.RECENTS,
            "下拉通知" to GlobalActionType.NOTIFICATIONS,
            "notifications" to GlobalActionType.NOTIFICATIONS,
            "快捷设置" to GlobalActionType.QUICK_SETTINGS,
            "quick settings" to GlobalActionType.QUICK_SETTINGS
        )

        // Warm up regex engine once
        engine.tryResolve("返回", null)

        for ((cmd, expectedType) in cases) {
            val result = engine.tryResolve(cmd, null)
            assertNotNull("Expected L1 resolution for '$cmd'", result)
            assertEquals(FastPathEngine.ROUTE_L1_LOCAL_FAST, result!!.routeSource)
            assertTrue("Expected <15ms latency for '$cmd', got ${result.latencyMs}ms", result.latencyMs < 15L)
            assertEquals(1, result.actions.size)
            assertEquals(AgentAction.GlobalAction(expectedType), result.actions.first())
        }
    }

    @Test
    fun scrollCommands_resolveCorrectDirectionsBilingually() {
        val snapshot = sampleSnapshot()

        val downZh = engine.tryResolve("往下滑", snapshot)
        assertNotNull(downZh)
        val swipeDown = downZh!!.actions.first() as AgentAction.Swipe
        assertTrue("Scroll down should swipe finger upward (startY > endY)", swipeDown.startY > swipeDown.endY)
        assertTrue(downZh.latencyMs < 15L)

        val downEn = engine.tryResolve("scroll down", snapshot)
        assertNotNull(downEn)
        val swipeDownEn = downEn!!.actions.first() as AgentAction.Swipe
        assertTrue(swipeDownEn.startY > swipeDownEn.endY)

        val upZh = engine.tryResolve("往上滑", snapshot)
        assertNotNull(upZh)
        val swipeUp = upZh!!.actions.first() as AgentAction.Swipe
        assertTrue("Scroll up should swipe finger downward (startY < endY)", swipeUp.startY < swipeUp.endY)

        val leftEn = engine.tryResolve("swipe left", snapshot)
        assertNotNull(leftEn)
        val swipeLeft = leftEn!!.actions.first() as AgentAction.Swipe
        assertTrue(swipeLeft.startX > swipeLeft.endX)

        val rightZh = engine.tryResolve("右滑", snapshot)
        assertNotNull(rightZh)
        val swipeRight = rightZh!!.actions.first() as AgentAction.Swipe
        assertTrue(swipeRight.startX < swipeRight.endX)
    }

    @Test
    fun brainHotSwitchCommands_resolveAllProviders() {
        val cases = listOf(
            "切换大脑到 Gemini" to BrainProviderType.GEMINI,
            "切换大脑到 DeepSeek" to BrainProviderType.DEEPSEEK,
            "switch brain to Claude" to BrainProviderType.ANTHROPIC,
            "switch brain to OpenAI" to BrainProviderType.OPENAI,
            "切到通义千问" to BrainProviderType.QWEN,
            "换到智谱" to BrainProviderType.ZHIPU_GLM,
            "切换大脑到豆包" to BrainProviderType.DOUBAO_UITARS,
            "switch brain to local" to BrainProviderType.LOCAL_FAST,
            "切换大脑到本地" to BrainProviderType.LOCAL_FAST,
            "switch brain to ollama" to BrainProviderType.CUSTOM_OPENAI
        )

        for ((cmd, expectedBrain) in cases) {
            val result = engine.tryResolve(cmd, null)
            assertNotNull("Expected L1 brain switch for '$cmd'", result)
            val action = result!!.actions.first() as AgentAction.SwitchBrain
            assertEquals("Brain mismatch for '$cmd'", expectedBrain, action.targetType)
            assertTrue(result.latencyMs < 15L)
        }

        // Explicit model ID override
        val explicit = engine.tryResolve("switch brain to gemini gemini-2.5-pro", null)
        assertNotNull(explicit)
        val switchAction = explicit!!.actions.first() as AgentAction.SwitchBrain
        assertEquals(BrainProviderType.GEMINI, switchAction.targetType)
        assertEquals("gemini-2.5-pro", switchAction.modelId)
    }

    @Test
    fun directTapOrdinalInputAndPopupDismiss_workWithLiveSnapshot() {
        val snapshot = sampleSnapshot()

        // Direct tap Chinese & English & clickable ancestor resolution
        val tapSettings = engine.tryResolve("点击设置", snapshot)
        assertNotNull(tapSettings)
        val tapAction = tapSettings!!.actions.first() as AgentAction.Tap
        assertEquals(200, tapAction.x)
        assertEquals(400, tapAction.y)
        assertTrue(tapSettings.latencyMs < 15L)

        // Clickable ancestor preference (child text is non-clickable inside clickable card)
        val tapCard = engine.tryResolve("tap Profile", snapshot)
        assertNotNull(tapCard)
        val cardAction = tapCard!!.actions.first() as AgentAction.Tap
        assertEquals(640, cardAction.x)
        assertEquals(950, cardAction.y)

        // Ordinal tap
        val firstItem = engine.tryResolve("点第一个", snapshot)
        assertNotNull(firstItem)
        assertTrue(firstItem!!.actions.first() is AgentAction.Tap)

        val secondItemEn = engine.tryResolve("tap second", snapshot)
        assertNotNull(secondItemEn)
        assertTrue(secondItemEn!!.actions.first() is AgentAction.Tap)

        // Direct text input & in-place search when editable node exists
        val inputRes = engine.tryResolve("输入 hello 世界", snapshot)
        assertNotNull(inputRes)
        val inputAction = inputRes!!.actions.first() as AgentAction.InputText
        assertEquals("hello 世界", inputAction.text)
        assertFalse(inputAction.submit)
        assertEquals(5, inputAction.targetNodeIndex)

        val searchRes = engine.tryResolve("搜索 机械键盘", snapshot)
        assertNotNull(searchRes)
        val searchAction = searchRes!!.actions.first() as AgentAction.InputText
        assertEquals("机械键盘", searchAction.text)
        assertTrue(searchAction.submit)

        // Popup / splash ad skip
        val skipRes = engine.tryResolve("跳过广告", snapshot)
        assertNotNull(skipRes)
        val skipTap = skipRes!!.actions.first() as AgentAction.Tap
        assertEquals(1140, skipTap.x)
        assertEquals(140, skipTap.y)

        // Input without an editable node must escalate (return null)
        val noInputSnapshot = snapshot.copy(nodes = snapshot.nodes.filterNot { it.editable })
        assertNull(engine.tryResolve("输入 hello", noInputSnapshot))
    }

    // =========================================================================
    // 2. Multi-Step / Compound Command Escalation (Must Return null in L1)
    // =========================================================================

    @Test
    fun multiStepAndCompoundCommands_escalateToBrain() {
        val complexCommands = listOf(
            "打开B站搜罗翔并播放第一个视频",
            "去美团点一杯瑞幸拿铁",
            "打开微信给妈妈发消息说到家了",
            "打开淘宝搜机械键盘然后买最便宜的",
            "打开淘宝选购一支笔",
            "打开淘宝帮我选购一支红笔",
            "去打开淘宝好吧帮我选购一只红笔",
            "打开淘宝选购购一支笔",
            "search LoFi on YouTube and play the first video",
            "open Chrome and then scroll down",
            "先打开设置，再点蓝牙",
            "order a latte on Meituan",
            "帮我把今天的会议纪要整理发给老板"
        )

        for (cmd in complexCommands) {
            val result = engine.tryResolve(cmd, sampleSnapshot())
            assertNull("Multi-step command '$cmd' must escalate (return null), got $result", result)
            assertNull("Multi-step command '$cmd' with null snapshot must escalate", engine.tryResolve(cmd, null))
        }
    }

    @Test
    fun landsoarForegroundSnapshot_neverSelfTapsOwnTranscriptNodes() {
        val spokenA = "打开淘宝选购一支笔"
        val spokenB = "去打开淘宝好吧帮我选购一只红笔"
        val spokenShort = "打开免打扰"

        val landsoarSnapshot = ScreenSnapshot(
            packageName = "com.landsoar.mobile",
            activityName = "com.skydive.mobile.ui.MainActivity",
            width = 1280,
            height = 2788,
            nodes = listOf(
                UiNode(
                    index = 0,
                    text = spokenA,
                    contentDesc = "",
                    viewId = "tv_live_transcript",
                    className = "android.widget.TextView",
                    bounds = RectBounds(60, 1760, 1220, 1900),
                    clickable = false,
                    editable = false,
                    scrollable = false,
                    packageName = "com.landsoar.mobile"
                ),
                UiNode(
                    index = 1,
                    text = spokenB,
                    contentDesc = "",
                    viewId = "tv_live_transcript_2",
                    className = "android.widget.TextView",
                    bounds = RectBounds(60, 1910, 1220, 2050),
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    packageName = "com.landsoar.mobile"
                ),
                UiNode(
                    index = 2,
                    text = "免打扰",
                    contentDesc = "",
                    viewId = "chip_self",
                    className = "android.widget.TextView",
                    bounds = RectBounds(60, 1500, 400, 1600),
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    packageName = "com.landsoar.mobile"
                ),
                UiNode(
                    index = 3,
                    text = "",
                    contentDesc = "Quick Command Input",
                    viewId = "et_cmd",
                    className = "android.widget.EditText",
                    bounds = RectBounds(60, 1200, 1220, 1340),
                    clickable = true,
                    editable = true,
                    scrollable = false,
                    packageName = "com.landsoar.mobile"
                )
            ),
            screenHash = "landsoar_fg_hash",
            timestampMs = 2_000L
        )

        // Multi-step commands MUST escalate even when Landsoar displays the exact text on screen
        assertNull(engine.tryResolve(spokenA, landsoarSnapshot))
        assertNull(engine.tryResolve(spokenB, landsoarSnapshot))
        // Short UI-toggle / tap / input commands must NEVER self-tap Landsoar's own UI
        assertNull(engine.tryResolve(spokenShort, landsoarSnapshot))
        assertNull(engine.tryResolve("点击免打扰", landsoarSnapshot))
        assertNull(engine.tryResolve("输入 hello", landsoarSnapshot))
        // Direct app launches & global actions STILL work instantly while Landsoar is foreground
        val openTaobao = engine.tryResolve("打开淘宝", landsoarSnapshot)
        assertNotNull(openTaobao)
        assertEquals(
            "com.taobao.taobao",
            (openTaobao!!.actions.first() as AgentAction.LaunchApp).packageName
        )
    }

    // =========================================================================
    // 3. Chinese & Global Ecosystem Catalog, Slang Aliases & Deep Links
    // =========================================================================

    @Test
    fun ecosystemCatalog_has50PlusAppsAndResolvesChineseSlangAliases() {
        assertTrue(
            "Expected >= 50 curated ecosystem apps, found ${EcosystemKnowledge.apps.size}",
            EcosystemKnowledge.apps.size >= 50
        )

        assertEquals("com.tencent.mm", registry.findApp("绿泡泡")?.packageName)
        assertEquals("com.tencent.mm", registry.findApp("wx")?.packageName)
        assertEquals("tv.danmaku.bili", registry.findApp("小破站")?.packageName)
        assertEquals("tv.danmaku.bili", registry.findApp("B站")?.packageName)
        assertEquals("com.xingin.xhs", registry.findApp("红薯")?.packageName)
        assertEquals("com.xingin.xhs", registry.findApp("Little Red Book")?.packageName)
        assertEquals("com.xunmeng.pinduoduo", registry.findApp("并夕夕")?.packageName)
        assertEquals("com.jingdong.app.mall", registry.findApp("jd")?.packageName)
        assertEquals("com.google.android.youtube", registry.findApp("油管")?.packageName)
        assertEquals("org.telegram.messenger", registry.findApp("纸飞机")?.packageName)
        // Dynamic live-installed app discovery
        assertEquals("com.example.customapp", registry.findApp("极客笔记")?.packageName)
        // HONOR browser resolved accurately & Landsoar self-launch alias
        assertEquals("com.honor.browser", registry.findApp("浏览器")?.packageName)
        assertEquals("com.landsoar.mobile", registry.findApp("Landsoar")?.packageName)
        val launchLandsoar = engine.tryResolve("open Landsoar", null)
        assertNotNull(launchLandsoar)
        assertEquals(
            "com.landsoar.mobile",
            (launchLandsoar!!.actions.first() as AgentAction.LaunchApp).packageName
        )

        // Launch via slang alias in L1
        val launchXhs = engine.tryResolve("打开红薯", null)
        assertNotNull(launchXhs)
        val launchAction = launchXhs!!.actions.first() as AgentAction.LaunchApp
        assertEquals("com.xingin.xhs", launchAction.packageName)

        // Brain context hints include package names and UI hints (without third-party deep link URI templates)
        val hints = registry.buildContextHintsForBrain("com.tencent.mm", "帮我去B站搜高数并点赞")
        assertTrue(hints.contains("com.tencent.mm"))
        assertTrue(hints.contains("tv.danmaku.bili"))
        assertTrue(hints.contains("跳过"))
        assertFalse("Brain hints must not encourage third-party URI deep links", hints.contains("bilibili://"))
    }

    @Test
    fun pureHumanHandPolicy_launchesAppsViaLaunchAppAndEscalatesCrossAppSearch() {
        // 1. Single-app launches MUST always emit AgentAction.LaunchApp (for HumanHandLauncher desktop icon tap)
        val singleAppCases = listOf(
            "打开淘宝" to "com.taobao.taobao",
            "打开微信" to "com.tencent.mm",
            "打开B站" to "tv.danmaku.bili",
            "打开设置" to "com.android.settings",
            "Open Chrome" to "com.android.chrome"
        )
        for ((cmd, expectedPkg) in singleAppCases) {
            val res = engine.tryResolve(cmd, null)
            assertNotNull("Expected L1 LaunchApp for '$cmd'", res)
            val action = res!!.actions.first()
            assertTrue("Expected AgentAction.LaunchApp for '$cmd', got $action", action is AgentAction.LaunchApp)
            assertEquals(expectedPkg, (action as AgentAction.LaunchApp).packageName)
            assertTrue(res.latencyMs < 15L)
        }

        // 2. Cross-app search/navigation/utility/settings-subpage goals MUST escalate (return null)
        //    so literally ZERO startActivity() calls occur during voice control — the LLM Brain
        //    opens apps & Settings by tapping desktop icons and navigating like a human hand!
        val escalateCases = listOf(
            "淘宝搜红笔",
            "打开淘宝搜红笔",
            "打开淘宝帮我选购一支红笔",
            "B站搜高数",
            "打开B站搜科技",
            "打开B站 search Kotlin",
            "search LoFi on YouTube",
            "淘宝搜机械键盘",
            "高德导航去北京南站",
            "百度地图导航去北京南站",
            "navigate to Airport in Google Maps",
            "打开网页 github.com",
            "支付宝扫一扫",
            "打开蓝牙设置",
            "open Wi-Fi settings",
            "打开 Wi-Fi 设置"
        )
        for (cmd in escalateCases) {
            val res = engine.tryResolve(cmd, null)
            assertNull("Pure human-hand mode must NOT emit OpenDeepLink for '$cmd', got $res", res)
        }

        // 3. Explicit opt-in enableSystemSettingsDeepLinks = true still resolves android.settings.* shortcuts
        val optInSettingsEngine = FastPathEngine(
            registry,
            DeepLinkRouter(registry, enableThirdPartyDeepLinks = false, enableSystemSettingsDeepLinks = true)
        )
        val bt = optInSettingsEngine.tryResolve("打开蓝牙设置", null)
        assertNotNull(bt)
        val btAction = bt!!.actions.first() as AgentAction.OpenDeepLink
        assertEquals("android.settings.BLUETOOTH_SETTINGS", btAction.uri)
        assertEquals("com.android.settings", btAction.fallbackPackage)

        val wifi = optInSettingsEngine.tryResolve("open Wi-Fi settings", null)
        assertNotNull(wifi)
        val wifiAction = wifi!!.actions.first() as AgentAction.OpenDeepLink
        assertEquals("android.settings.WIFI_SETTINGS", wifiAction.uri)

        // 4. Explicit opt-in DeepLinkRouter(enableThirdPartyDeepLinks = true) still resolves URI templates cleanly
        val optInEngine = FastPathEngine(registry, DeepLinkRouter(registry, enableThirdPartyDeepLinks = true))
        val biliOptIn = optInEngine.tryResolve("B站搜高数", null)
        assertNotNull(biliOptIn)
        assertTrue((biliOptIn!!.actions.first() as AgentAction.OpenDeepLink).uri.startsWith("bilibili://search?keyword="))

        val amapOptIn = optInEngine.tryResolve("高德导航去北京南站", null)
        assertNotNull(amapOptIn)
        assertTrue((amapOptIn!!.actions.first() as AgentAction.OpenDeepLink).uri.startsWith("androidamap://keywordNavi?sourceApplication=landsoar"))

        val baiduOptIn = optInEngine.tryResolve("百度地图导航去北京南站", null)
        assertNotNull(baiduOptIn)
        val baiduUri = (baiduOptIn!!.actions.first() as AgentAction.OpenDeepLink).uri
        assertTrue(baiduUri.startsWith("baidumap://map/direction?") && baiduUri.contains("src=landsoar"))
    }

    // =========================================================================
    // 3B. Multi-OEM Dynamic System App Binding (Xiaomi/Huawei/HONOR/OPPO/vivo/Samsung/Pixel)
    // =========================================================================

    @Test
    fun ecosystemRegistry_dynamicallyBindsSystemAppsAcrossAllMajorOems() {
        // 1. Xiaomi / Redmi (HyperOS / MIUI)
        val xiaomi = EcosystemRegistry()
        xiaomi.refreshInstalledApps(
            listOf(
                "com.android.browser" to "浏览器",
                "com.miui.gallery" to "相册",
                "com.android.camera" to "相机",
                "com.miui.notes" to "笔记",
                "com.android.deskclock" to "时钟",
                "com.miui.calculator" to "计算器",
                "com.xiaomi.market" to "应用商店",
                "com.android.fileexplorer" to "文件管理"
            )
        )
        assertEquals("com.android.browser", xiaomi.findApp("浏览器")?.packageName)
        assertEquals("com.miui.gallery", xiaomi.findApp("相册")?.packageName)
        assertEquals("com.android.camera", xiaomi.findApp("相机")?.packageName)
        assertEquals("com.miui.notes", xiaomi.findApp("笔记")?.packageName)
        assertEquals("com.android.deskclock", xiaomi.findApp("时钟")?.packageName)
        assertEquals("com.miui.calculator", xiaomi.findApp("计算器")?.packageName)
        assertEquals("com.xiaomi.market", xiaomi.findApp("应用商店")?.packageName)
        assertEquals("com.android.fileexplorer", xiaomi.findApp("文件管理")?.packageName)
        assertEquals("Xiaomi HyperOS / MIUI", xiaomi.detectVendorEcosystem())
        assertEquals("com.android.browser", xiaomi.getPreferredBrowserPackage())

        // 2. Huawei (HarmonyOS / EMUI)
        val huawei = EcosystemRegistry()
        huawei.refreshInstalledApps(
            listOf(
                "com.huawei.browser" to "浏览器",
                "com.huawei.photos" to "图库",
                "com.huawei.camera" to "相机",
                "com.huawei.deskclock" to "时钟",
                "com.huawei.notepad" to "备忘录",
                "com.huawei.calculator" to "计算器",
                "com.huawei.appmarket" to "应用市场",
                "com.huawei.hidisk" to "文件管理"
            )
        )
        assertEquals("com.huawei.browser", huawei.findApp("浏览器")?.packageName)
        assertEquals("com.huawei.photos", huawei.findApp("图库")?.packageName)
        assertEquals("com.huawei.camera", huawei.findApp("相机")?.packageName)
        assertEquals("com.huawei.deskclock", huawei.findApp("闹钟")?.packageName)
        assertEquals("com.huawei.notepad", huawei.findApp("备忘录")?.packageName)
        assertEquals("com.huawei.calculator", huawei.findApp("计算器")?.packageName)
        assertEquals("com.huawei.appmarket", huawei.findApp("应用商店")?.packageName)
        assertEquals("com.huawei.hidisk", huawei.findApp("文件管理")?.packageName)
        assertEquals("Huawei HarmonyOS / EMUI", huawei.detectVendorEcosystem())

        // 3. OPPO / OnePlus / Realme (ColorOS / OxygenOS)
        val oppo = EcosystemRegistry()
        oppo.refreshInstalledApps(
            listOf(
                "com.heytap.browser" to "浏览器",
                "com.coloros.gallery3d" to "相册",
                "com.oplus.camera" to "相机",
                "com.coloros.alarmclock" to "时钟",
                "com.coloros.note" to "便签",
                "com.coloros.calculator" to "计算器",
                "com.heytap.market" to "软件商店",
                "com.coloros.filemanager" to "文件管理"
            )
        )
        assertEquals("com.heytap.browser", oppo.findApp("browser")?.packageName)
        assertEquals("com.coloros.gallery3d", oppo.findApp("相册")?.packageName)
        assertEquals("com.oplus.camera", oppo.findApp("camera")?.packageName)
        assertEquals("com.coloros.alarmclock", oppo.findApp("clock")?.packageName)
        assertEquals("com.coloros.note", oppo.findApp("notes")?.packageName)
        assertEquals("com.coloros.calculator", oppo.findApp("计算器")?.packageName)
        assertEquals("com.heytap.market", oppo.findApp("应用商店")?.packageName)
        assertEquals("com.coloros.filemanager", oppo.findApp("files")?.packageName)
        assertEquals("OPPO / OnePlus ColorOS", oppo.detectVendorEcosystem())

        // 4. vivo / iQOO (OriginOS)
        val vivo = EcosystemRegistry()
        vivo.refreshInstalledApps(
            listOf(
                "com.vivo.browser" to "浏览器",
                "com.vivo.gallery" to "相册",
                "com.android.camera" to "相机",
                "com.android.BBKClock" to "闹钟时钟",
                "com.vivo.notes" to "原子笔记",
                "com.bbk.calculator" to "计算器",
                "com.bbk.appstore" to "应用商店",
                "com.android.filemanager" to "文件管理"
            )
        )
        assertEquals("com.vivo.browser", vivo.findApp("浏览器")?.packageName)
        assertEquals("com.vivo.gallery", vivo.findApp("相册")?.packageName)
        assertEquals("com.android.camera", vivo.findApp("相机")?.packageName)
        assertEquals("com.android.BBKClock", vivo.findApp("时钟")?.packageName)
        assertEquals("com.vivo.notes", vivo.findApp("笔记")?.packageName)
        assertEquals("com.bbk.calculator", vivo.findApp("计算器")?.packageName)
        assertEquals("com.bbk.appstore", vivo.findApp("应用商店")?.packageName)
        assertEquals("com.android.filemanager", vivo.findApp("文件管理")?.packageName)
        assertEquals("vivo / iQOO OriginOS", vivo.detectVendorEcosystem())

        // 5. Samsung (One UI)
        val samsung = EcosystemRegistry()
        samsung.refreshInstalledApps(
            listOf(
                "com.sec.android.app.sbrowser" to "Samsung Internet",
                "com.sec.android.gallery3d" to "Gallery",
                "com.sec.android.app.camera" to "Camera",
                "com.sec.android.app.clockpackage" to "Clock",
                "com.samsung.android.app.notes" to "Samsung Notes",
                "com.sec.android.app.popupcalculator" to "Calculator",
                "com.sec.android.app.myfiles" to "My Files",
                "com.sec.android.app.samsungapps" to "Galaxy Store",
                "com.android.vending" to "Google Play Store"
            )
        )
        assertEquals("com.sec.android.app.sbrowser", samsung.findApp("browser")?.packageName)
        assertEquals("com.sec.android.gallery3d", samsung.findApp("gallery")?.packageName)
        assertEquals("com.sec.android.app.camera", samsung.findApp("camera")?.packageName)
        assertEquals("com.sec.android.app.clockpackage", samsung.findApp("clock")?.packageName)
        assertEquals("com.samsung.android.app.notes", samsung.findApp("notes")?.packageName)
        assertEquals("com.sec.android.app.popupcalculator", samsung.findApp("calculator")?.packageName)
        assertEquals("com.sec.android.app.myfiles", samsung.findApp("files")?.packageName)
        assertEquals("com.sec.android.app.samsungapps", samsung.findApp("app store")?.packageName)
        assertEquals("com.android.vending", samsung.findApp("Google Play")?.packageName)
        assertEquals("Samsung One UI", samsung.detectVendorEcosystem())

        // Preferred browser resolves to Samsung Internet on Samsung
        assertEquals("com.sec.android.app.sbrowser", samsung.getPreferredBrowserPackage())
        val samsungOptInWeb = FastPathEngine(samsung, DeepLinkRouter(samsung, enableThirdPartyDeepLinks = true))
            .tryResolve("open github.com", null)
        assertNotNull(samsungOptInWeb)
        assertEquals(
            "com.sec.android.app.sbrowser",
            (samsungOptInWeb!!.actions.first() as AgentAction.OpenDeepLink).fallbackPackage
        )

        // 6. Google Pixel / AOSP
        val pixel = EcosystemRegistry()
        pixel.refreshInstalledApps(
            listOf(
                "com.android.chrome" to "Chrome",
                "com.google.android.apps.photos" to "Photos",
                "com.google.android.GoogleCamera" to "Camera",
                "com.google.android.deskclock" to "Clock",
                "com.google.android.calendar" to "Calendar",
                "com.google.android.calculator" to "Calculator",
                "com.google.android.keep" to "Keep Notes",
                "com.google.android.apps.nbu.files" to "Files",
                "com.android.vending" to "Play Store"
            )
        )
        assertEquals("com.android.chrome", pixel.findApp("browser")?.packageName)
        assertEquals("com.google.android.apps.photos", pixel.findApp("photos")?.packageName)
        assertEquals("com.google.android.GoogleCamera", pixel.findApp("camera")?.packageName)
        assertEquals("com.google.android.deskclock", pixel.findApp("clock")?.packageName)
        assertEquals("com.google.android.calendar", pixel.findApp("calendar")?.packageName)
        assertEquals("com.google.android.calculator", pixel.findApp("calculator")?.packageName)
        assertEquals("com.google.android.keep", pixel.findApp("notes")?.packageName)
        assertEquals("com.google.android.apps.nbu.files", pixel.findApp("files")?.packageName)
        assertEquals("com.android.vending", pixel.findApp("app store")?.packageName)
        assertEquals("Google Pixel / Android", pixel.detectVendorEcosystem())

        // 7. Exotic OEM label binding + generic Android intent fallback when no package matches
        val exotic = EcosystemRegistry()
        exotic.refreshInstalledApps(
            listOf(
                "com.meizu.flyme.camera" to "相机",
                "com.android.settings" to "设置"
            )
        )
        assertEquals("com.meizu.flyme.camera", exotic.findApp("camera")?.packageName)
        val exoticEngine = FastPathEngine(exotic)
        val exoticCam = exoticEngine.tryResolve("打开相机", null)
        assertNotNull(exoticCam)
        assertEquals(
            "com.meizu.flyme.camera",
            (exoticCam!!.actions.first() as AgentAction.LaunchApp).packageName
        )

        // Single-app launch ALWAYS emits LaunchApp so HumanHandLauncher locates the desktop icon by label
        val exoticDialer = exoticEngine.tryResolve("打开电话", null)
        assertNotNull(exoticDialer)
        val dialerAction = exoticDialer!!.actions.first() as AgentAction.LaunchApp
        assertEquals("com.android.dialer", dialerAction.packageName)
    }

    // =========================================================================
    // 4. Bilingual Safety Gate (Command Side, UI Button Side, Secure & Banking)
    // =========================================================================

    @Test
    fun safetyGate_blocksHighRiskChineseAndEnglishCommands() {
        val benignTap = AgentAction.Tap(500, 1200, "Next")
        val snapshot = sampleSnapshot()

        val riskyCommands = listOf(
            "确认支付",
            "帮我立即支付这笔订单",
            "帮我支付",
            "给张三转账500元",
            "发红包给群里",
            "提交订单",
            "删除所有照片",
            "卸载这个应用",
            "恢复出厂设置",
            "退出登录",
            "Confirm payment now",
            "Delete all files",
            "Factory reset the phone",
            "Send money to Bob",
            "Log out of my account"
        )

        for (cmd in riskyCommands) {
            val decision = safetyGate.evaluate(cmd, benignTap, snapshot)
            assertFalse("Command '$cmd' should NOT be auto-allowed", decision.allowed)
            assertTrue("Command '$cmd' MUST require confirmation", decision.requiresConfirmation)
            assertTrue(decision.reason.isNotBlank())
        }
    }

    @Test
    fun safetyGate_blocksHighRiskUiButtonsEvenWhenCommandSoundsBenign() {
        val checkoutSnapshot = ScreenSnapshot(
            packageName = "com.taobao.taobao",
            activityName = "com.taobao.detail.MainActivity",
            width = 1280,
            height = 2788,
            nodes = listOf(
                UiNode(
                    index = 0,
                    text = "立即支付 ¥299.00",
                    contentDesc = "",
                    viewId = "btn_pay",
                    className = "android.widget.Button",
                    bounds = RectBounds(700, 2500, 1220, 2660),
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    packageName = "com.taobao.taobao"
                ),
                UiNode(
                    index = 1,
                    text = "Delete Account",
                    contentDesc = "",
                    viewId = "btn_delete",
                    className = "android.widget.Button",
                    bounds = RectBounds(100, 2100, 600, 2240),
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    packageName = "com.taobao.taobao"
                )
            ),
            screenHash = "checkout_hash",
            timestampMs = 1_000L
        )

        // Benign Chinese command targeting Chinese payment button
        val payDecision = safetyGate.evaluate(
            userCommand = "点右下角那个按钮",
            action = AgentAction.Tap(960, 2580, ""),
            snapshot = checkoutSnapshot
        )
        assertFalse(payDecision.allowed)
        assertTrue(payDecision.requiresConfirmation)

        // Benign English command targeting English delete button
        val deleteDecision = safetyGate.evaluate(
            userCommand = "tap the bottom button",
            action = AgentAction.Tap(350, 2170, ""),
            snapshot = checkoutSnapshot
        )
        assertFalse(deleteDecision.allowed)
        assertTrue(deleteDecision.requiresConfirmation)
    }

    @Test
    fun safetyGate_protectsSecureScreensAndFinancialApps_whileAllowingBenignActions() {
        // 1. FLAG_SECURE screen blocks interactive taps
        val secureSnapshot = sampleSnapshot().copy(isSecureScreen = true)
        val secureTap = safetyGate.evaluate("点下一步", AgentAction.Tap(200, 400, "下一步"), secureSnapshot)
        assertFalse(secureTap.allowed)
        assertTrue(secureTap.requiresConfirmation)

        // Global BACK on secure screen is still allowed so user can escape safely
        val secureBack = safetyGate.evaluate("返回", AgentAction.GlobalAction(GlobalActionType.BACK), secureSnapshot)
        assertTrue(secureBack.allowed)
        assertFalse(secureBack.requiresConfirmation)

        // 2. Financial app (Alipay) blocks direct UI taps, but merely launching Alipay or Alipay Scan is allowed
        val alipaySnapshot = sampleSnapshot().copy(packageName = "com.eg.android.AlipayGphone")
        val alipayTap = safetyGate.evaluate("点一下", AgentAction.Tap(200, 400, "确认"), alipaySnapshot)
        assertFalse(alipayTap.allowed)
        assertTrue(alipayTap.requiresConfirmation)

        val launchAlipay = safetyGate.evaluate(
            "打开支付宝",
            AgentAction.LaunchApp("com.eg.android.AlipayGphone", "支付宝"),
            sampleSnapshot()
        )
        assertTrue("Simply launching Alipay should be allowed", launchAlipay.allowed)
        assertFalse(launchAlipay.requiresConfirmation)

        val alipayScan = safetyGate.evaluate(
            "打开支付宝扫一扫",
            AgentAction.OpenDeepLink("alipays://platformapi/startapp?saId=10000007", "支付宝扫一扫", "com.eg.android.AlipayGphone"),
            sampleSnapshot()
        )
        assertTrue("Opening Alipay QR scanner should be allowed", alipayScan.allowed)

        // Benign QR code / scanner commands and buttons ("付款码", "收款码", "收付款", "扫一扫") must NOT be falsely blocked
        val benignQrCases = listOf(
            "打开付款码" to "付款码",
            "打开支付宝付款码" to "付款码",
            "出示收款码" to "收款码",
            "打开微信收付款" to "收付款",
            "微信扫一扫" to "扫一扫",
            "show pay code" to "Pay Code"
        )
        val wechatHomeSnapshot = sampleSnapshot().copy(packageName = "com.tencent.mm")
        for ((cmd, btnLabel) in benignQrCases) {
            val cmdDec = safetyGate.evaluateCommand(cmd)
            assertTrue("QR/scanner command '$cmd' must be allowed", cmdDec.allowed)
            assertFalse("QR/scanner command '$cmd' must not require confirmation", cmdDec.requiresConfirmation)
            val tapDec = safetyGate.evaluate(cmd, AgentAction.Tap(200, 400, btnLabel), wechatHomeSnapshot)
            assertTrue("Tapping benign QR/scanner button '$btnLabel' must be allowed", tapDec.allowed)
            assertFalse(tapDec.requiresConfirmation)
        }

        // 3. WeChat payment activity triggers confirmation
        val wechatPaySnapshot = sampleSnapshot().copy(
            packageName = "com.tencent.mm",
            activityName = "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI"
        )
        val wechatPayTap = safetyGate.evaluate("点这里", AgentAction.Tap(500, 1000, ""), wechatPaySnapshot)
        assertFalse(wechatPayTap.allowed)
        assertTrue(wechatPayTap.requiresConfirmation)

        // 4. Completely normal tap & benign shopping/browsing commands are allowed without false SafetyGate blocks
        val normalDecision = safetyGate.evaluate("点击设置", AgentAction.Tap(200, 400, "设置"), sampleSnapshot())
        assertTrue(normalDecision.allowed)
        assertFalse(normalDecision.requiresConfirmation)

        val browseShoppingCases = listOf(
            "打开淘宝帮我选购一支红笔",
            "去淘宝买支笔",
            "帮我选一支红色中性笔",
            "help me shop for a red pen on Taobao"
        )
        for (cmd in browseShoppingCases) {
            val cmdDecision = safetyGate.evaluateCommand(cmd)
            assertTrue("Benign shopping command '$cmd' should not be blocked", cmdDecision.allowed)
            assertFalse(cmdDecision.requiresConfirmation)
            val actionDecision = safetyGate.evaluate(cmd, AgentAction.LaunchApp("com.taobao.taobao", "淘宝"), sampleSnapshot())
            assertTrue("Launching Taobao for '$cmd' should not be blocked", actionDecision.allowed)
            assertFalse(actionDecision.requiresConfirmation)
        }
    }

    private fun sampleSnapshot(): ScreenSnapshot = ScreenSnapshot(
        packageName = "com.android.launcher",
        activityName = "com.android.launcher.HomeActivity",
        width = 1280,
        height = 2788,
        nodes = listOf(
            UiNode(
                index = 0,
                text = "跳过 3s",
                contentDesc = "跳过广告",
                viewId = "skip_ad",
                className = "android.widget.TextView",
                bounds = RectBounds(1060, 100, 1220, 180),
                clickable = true,
                editable = false,
                scrollable = false,
                packageName = "com.android.launcher"
            ),
            UiNode(
                index = 1,
                text = "设置",
                contentDesc = "Settings",
                viewId = "btn_settings",
                className = "android.widget.TextView",
                bounds = RectBounds(100, 350, 300, 450),
                clickable = true,
                editable = false,
                scrollable = false,
                packageName = "com.android.launcher"
            ),
            UiNode(
                index = 2,
                text = "第一条推荐视频",
                contentDesc = "",
                viewId = "item_1",
                className = "android.widget.LinearLayout",
                bounds = RectBounds(80, 600, 1200, 780),
                clickable = true,
                editable = false,
                scrollable = false,
                packageName = "com.android.launcher"
            ),
            UiNode(
                index = 3,
                text = "",
                contentDesc = "",
                viewId = "card_profile",
                className = "android.widget.FrameLayout",
                bounds = RectBounds(80, 850, 1200, 1050),
                clickable = true,
                editable = false,
                scrollable = false,
                packageName = "com.android.launcher"
            ),
            UiNode(
                index = 4,
                text = "Profile",
                contentDesc = "",
                viewId = "tv_profile_title",
                className = "android.widget.TextView",
                bounds = RectBounds(120, 900, 400, 980),
                clickable = false,
                editable = false,
                scrollable = false,
                packageName = "com.android.launcher"
            ),
            UiNode(
                index = 5,
                text = "",
                contentDesc = "搜索框",
                viewId = "et_search",
                className = "android.widget.EditText",
                bounds = RectBounds(100, 220, 1180, 310),
                clickable = true,
                editable = true,
                scrollable = false,
                packageName = "com.android.launcher"
            )
        ),
        screenHash = "sample_hash_1",
        timestampMs = 1_000L
    )
}
