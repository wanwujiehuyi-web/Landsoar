package com.skydive.mobile.ecosystem

import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.EcosystemAppInfo
import com.skydive.mobile.fastpath.BilingualGrammar
import java.net.URLEncoder
import java.util.Locale

data class DeepLinkResolution(
    val action: AgentAction.OpenDeepLink,
    val spokenReply: String,
    val thought: String,
    val targetApp: EcosystemAppInfo? = null
)

/**
 * Resolves single-intent cross-ecosystem commands into instant Android deep-link / settings intents
 * with zero LLM round-trip.
 */
class DeepLinkRouter(
    private val ecosystemRegistry: EcosystemRegistry = EcosystemRegistry.instance,
    private val enableThirdPartyDeepLinks: Boolean = false,
    private val enableSystemSettingsDeepLinks: Boolean = false
) {

    fun resolve(rawCommand: String): DeepLinkResolution? {
        val command = rawCommand.trim().trimEnd('。', '！', '!', '?', '？', '.', ',')
        if (command.isEmpty()) return null

        // Never truncate multi-step / compound instructions in L1 deep-link routing.
        if (BilingualGrammar.isCompoundCommand(command)) return null

        // Pure human-hand policy (default): even Android Settings sub-pages are gated off
        // so literally ZERO startActivity() calls occur during voice control. Commands like
        // "打开蓝牙设置" / "open Wi-Fi settings" escalate to the LLM Brain to open Settings
        // by tapping the desktop icon and navigating like a human hand.
        if (enableSystemSettingsDeepLinks) {
            resolveSettingsShortcut(command)?.let { return it }
        }

        // Disable third-party cross-app URI scheme jumps by default (taobao://, bilibili://,
        // androidamap://, alipays://, weixin://, https://, etc.) to avoid OEM jump popups.
        if (!enableThirdPartyDeepLinks) return null

        // Opt-in legacy third-party deep-link shortcuts (disabled by default)
        resolveUtilityShortcut(command)?.let { return it }
        resolveNavigation(command)?.let { return it }
        resolveWebUrl(command)?.let { return it }
        resolveInAppSearch(command)?.let { return it }

        return null
    }

    private fun resolveSettingsShortcut(command: String): DeepLinkResolution? {
        val lower = command.lowercase(Locale.ROOT)
        // Must clearly be an open/go-to/show settings style command (avoid matching questions like "why is wifi slow")
        val hasTrigger = SETTINGS_TRIGGER_ZH.containsMatchIn(command) ||
            SETTINGS_TRIGGER_EN.containsMatchIn(lower) ||
            EXACT_SETTINGS_SHORTCUT_REGEX.matches(lower)
        if (!hasTrigger) return null

        for (rule in SETTINGS_RULES) {
            if (rule.pattern.containsMatchIn(lower)) {
                val isZh = containsCjk(command)
                val reply = if (isZh) "已打开${rule.labelZh}" else "Opened ${rule.labelEn}"
                return DeepLinkResolution(
                    action = AgentAction.OpenDeepLink(
                        uri = rule.actionUri,
                        label = if (isZh) rule.labelZh else rule.labelEn,
                        fallbackPackage = "com.android.settings"
                    ),
                    spokenReply = reply,
                    thought = "L1 deep-link to system settings: ${rule.actionUri}",
                    targetApp = ecosystemRegistry.findByPackage("com.android.settings")
                )
            }
        }
        return null
    }

    private fun resolveUtilityShortcut(command: String): DeepLinkResolution? {
        val lower = command.lowercase(Locale.ROOT)
        val isZh = containsCjk(command)

        // Alipay scan
        if (ALIPAY_SCAN_REGEX.containsMatchIn(lower)) {
            val app = ecosystemRegistry.findApp("alipay")
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = "alipays://platformapi/startapp?saId=10000007",
                    label = if (isZh) "支付宝扫一扫" else "Alipay Scan",
                    fallbackPackage = app?.packageName ?: "com.eg.android.AlipayGphone"
                ),
                spokenReply = if (isZh) "正在打开支付宝扫一扫" else "Opening Alipay Scanner",
                thought = "L1 Alipay scan deep link",
                targetApp = app
            )
        }

        // Alipay pay code
        if (ALIPAY_PAYCODE_REGEX.containsMatchIn(lower)) {
            val app = ecosystemRegistry.findApp("alipay")
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = "alipays://platformapi/startapp?appId=20000056",
                    label = if (isZh) "支付宝付款码" else "Alipay Pay Code",
                    fallbackPackage = app?.packageName ?: "com.eg.android.AlipayGphone"
                ),
                spokenReply = if (isZh) "正在打开支付宝付款码" else "Opening Alipay Pay Code",
                thought = "L1 Alipay pay code deep link",
                targetApp = app
            )
        }

        // Alipay transit code
        if (ALIPAY_TRANSIT_REGEX.containsMatchIn(lower)) {
            val app = ecosystemRegistry.findApp("alipay")
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = "alipays://platformapi/startapp?appId=20001123",
                    label = if (isZh) "支付宝乘车码" else "Alipay Transit Code",
                    fallbackPackage = app?.packageName ?: "com.eg.android.AlipayGphone"
                ),
                spokenReply = if (isZh) "正在打开乘车码" else "Opening Alipay Transit Code",
                thought = "L1 Alipay transit deep link",
                targetApp = app
            )
        }

        // WeChat scan
        if (WECHAT_SCAN_REGEX.containsMatchIn(lower)) {
            val app = ecosystemRegistry.findApp("wechat")
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = "weixin://scanqrcode",
                    label = if (isZh) "微信扫一扫" else "WeChat Scan",
                    fallbackPackage = app?.packageName ?: "com.tencent.mm"
                ),
                spokenReply = if (isZh) "正在打开微信扫一扫" else "Opening WeChat Scanner",
                thought = "L1 WeChat scan deep link",
                targetApp = app
            )
        }

        return null
    }

    private fun resolveNavigation(command: String): DeepLinkResolution? {
        // 1. Chinese navigation patterns: "高德导航去北京南站", "用百度地图导航到天安门", "导航去虹桥机场"
        ZH_NAV_REGEX.matchEntire(command)?.let { match ->
            val appHint = match.groupValues[1].trim()
            val destination = match.groupValues[2].trim()
            if (destination.isEmpty()) return null
            val mapApp = selectNavigationApp(appHint, preferChinese = true)
            val template = mapApp.deepLinks["navigate"] ?: return null
            val uri = fillTemplate(template, destination)
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = uri,
                    label = "${mapApp.nameZh}导航：$destination",
                    fallbackPackage = mapApp.packageName
                ),
                spokenReply = "正在用${mapApp.nameZh}导航去$destination",
                thought = "L1 navigation deep link via ${mapApp.id} to $destination",
                targetApp = mapApp
            )
        }

        // 2. English: "navigate to Airport in Google Maps" / "directions to downtown with Amap"
        EN_NAV_POST_APP_REGEX.matchEntire(command)?.let { match ->
            val destination = match.groupValues[1].trim()
            val appHint = match.groupValues[2].trim()
            if (destination.isEmpty()) return null
            val mapApp = selectNavigationApp(appHint, preferChinese = false)
            val template = mapApp.deepLinks["navigate"] ?: return null
            val uri = fillTemplate(template, destination)
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = uri,
                    label = "Navigate to $destination (${mapApp.nameEn})",
                    fallbackPackage = mapApp.packageName
                ),
                spokenReply = "Navigating to $destination in ${mapApp.nameEn}",
                thought = "L1 navigation deep link via ${mapApp.id} to $destination",
                targetApp = mapApp
            )
        }

        // 3. English: "Google Maps navigate to Airport" / "Amap navigate to Beijing South"
        EN_NAV_PRE_APP_REGEX.matchEntire(command)?.let { match ->
            val appHint = match.groupValues[1].trim()
            val destination = match.groupValues[2].trim()
            if (destination.isEmpty()) return null
            val mapApp = selectNavigationApp(appHint, preferChinese = false)
            val template = mapApp.deepLinks["navigate"] ?: return null
            val uri = fillTemplate(template, destination)
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = uri,
                    label = "Navigate to $destination (${mapApp.nameEn})",
                    fallbackPackage = mapApp.packageName
                ),
                spokenReply = "Navigating to $destination in ${mapApp.nameEn}",
                thought = "L1 navigation deep link via ${mapApp.id} to $destination",
                targetApp = mapApp
            )
        }

        // 4. English generic: "navigate to Airport" / "directions to downtown"
        EN_NAV_GENERIC_REGEX.matchEntire(command)?.let { match ->
            val destination = match.groupValues[1].trim()
            if (destination.isEmpty()) return null
            val mapApp = selectNavigationApp("", preferChinese = false)
            val template = mapApp.deepLinks["navigate"] ?: return null
            val uri = fillTemplate(template, destination)
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = uri,
                    label = "Navigate to $destination (${mapApp.nameEn})",
                    fallbackPackage = mapApp.packageName
                ),
                spokenReply = "Navigating to $destination in ${mapApp.nameEn}",
                thought = "L1 generic navigation deep link via ${mapApp.id} to $destination",
                targetApp = mapApp
            )
        }

        return null
    }

    private fun resolveWebUrl(command: String): DeepLinkResolution? {
        WEB_URL_REGEX.matchEntire(command)?.let { match ->
            val rawUrl = match.groupValues[1].trim()
            if (!DOMAIN_OR_URL_REGEX.matches(rawUrl)) return null
            val normalizedUrl = if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) {
                rawUrl
            } else {
                "https://$rawUrl"
            }
            val browserPkg = ecosystemRegistry.getPreferredBrowserPackage()
            val isZh = containsCjk(command)
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = normalizedUrl,
                    label = rawUrl,
                    fallbackPackage = browserPkg
                ),
                spokenReply = if (isZh) "正在打开网页 $rawUrl" else "Opening $rawUrl",
                thought = "L1 direct web URL deep link: $normalizedUrl"
            )
        }
        return null
    }

    private fun resolveInAppSearch(command: String): DeepLinkResolution? {
        // 1. Chinese / Mixed: "(打开|在|用|去)? <App> (里|上|中)? (搜索|搜一下|搜|查一下|查|找一下|找) <Query>"
        ZH_APP_SEARCH_REGEX.matchEntire(command)?.let { match ->
            val appQuery = match.groupValues[1].trim()
            val searchQuery = match.groupValues[2].trim()
            if (appQuery.isEmpty() || searchQuery.isEmpty()) return null
            val app = ecosystemRegistry.findApp(appQuery) ?: return null
            val template = app.deepLinks["search"] ?: return null
            val uri = fillTemplate(template, searchQuery)
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = uri,
                    label = "${app.nameZh}搜索：$searchQuery",
                    fallbackPackage = app.packageName
                ),
                spokenReply = "正在用${app.nameZh}搜索$searchQuery",
                thought = "L1 search deep link in ${app.id} for '$searchQuery'",
                targetApp = app
            )
        }

        // 2. English: "search (for) <Query> on/in <App>"
        EN_SEARCH_ON_APP_REGEX.matchEntire(command)?.let { match ->
            val searchQuery = match.groupValues[1].trim()
            val appQuery = match.groupValues[2].trim()
            if (appQuery.isEmpty() || searchQuery.isEmpty()) return null
            val app = ecosystemRegistry.findApp(appQuery) ?: return null
            val template = app.deepLinks["search"] ?: return null
            val uri = fillTemplate(template, searchQuery)
            val isZh = containsCjk(command)
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = uri,
                    label = if (isZh) "${app.nameZh}搜索：$searchQuery" else "Search $searchQuery on ${app.nameEn}",
                    fallbackPackage = app.packageName
                ),
                spokenReply = if (isZh) "正在用${app.nameZh}搜索$searchQuery" else "Searching $searchQuery on ${app.nameEn}",
                thought = "L1 search deep link in ${app.id} for '$searchQuery'",
                targetApp = app
            )
        }

        // 3. English: "(open) <App> (and) search (for) <Query>"
        EN_APP_SEARCH_REGEX.matchEntire(command)?.let { match ->
            val appQuery = match.groupValues[1].trim()
            val searchQuery = match.groupValues[2].trim()
            if (appQuery.isEmpty() || searchQuery.isEmpty()) return null
            val app = ecosystemRegistry.findApp(appQuery) ?: return null
            val template = app.deepLinks["search"] ?: return null
            val uri = fillTemplate(template, searchQuery)
            val isZh = containsCjk(command)
            return DeepLinkResolution(
                action = AgentAction.OpenDeepLink(
                    uri = uri,
                    label = if (isZh) "${app.nameZh}搜索：$searchQuery" else "Search $searchQuery on ${app.nameEn}",
                    fallbackPackage = app.packageName
                ),
                spokenReply = if (isZh) "正在用${app.nameZh}搜索$searchQuery" else "Searching $searchQuery on ${app.nameEn}",
                thought = "L1 search deep link in ${app.id} for '$searchQuery'",
                targetApp = app
            )
        }

        return null
    }

    private fun selectNavigationApp(appHint: String, preferChinese: Boolean): EcosystemAppInfo {
        if (appHint.isNotBlank()) {
            val matched = ecosystemRegistry.findApp(appHint)
            if (matched != null && matched.deepLinks.containsKey("navigate")) {
                return matched
            }
            // Handle short prefixes like "百度导航" -> "百度地图" or "谷歌导航" -> "谷歌地图"
            val mapQualified = ecosystemRegistry.findApp("${appHint}地图")
            if (mapQualified != null && mapQualified.deepLinks.containsKey("navigate")) {
                return mapQualified
            }
        }
        val order = if (preferChinese) {
            listOf("amap", "baidumap", "google_maps")
        } else {
            listOf("google_maps", "amap", "baidumap")
        }
        val candidates = order.mapNotNull { ecosystemRegistry.findApp(it) }
        return candidates.firstOrNull { ecosystemRegistry.isInstalled(it.packageName) }
            ?: candidates.first()
    }

    private fun fillTemplate(template: String, query: String): String {
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        return template.replace("{query}", encoded)
    }

    private fun containsCjk(text: String): Boolean = text.any { it in '\u4E00'..'\u9FFF' }

    private data class SettingsRule(
        val pattern: Regex,
        val actionUri: String,
        val labelZh: String,
        val labelEn: String
    )

    companion object {
        private val SETTINGS_TRIGGER_ZH = Regex("^(?:请|帮我|麻烦)?(?:打开|进入|去|查看|跳转|调出|开启)")
        private val SETTINGS_TRIGGER_EN = Regex("^(?:please\\s+)?(?:open|go\\s+to|show|launch)\\s+")
        private val EXACT_SETTINGS_SHORTCUT_REGEX = Regex(
            "^(?:wi-?fi|wlan|bluetooth|display|sound|battery|accessibility|nfc|vpn|蓝牙|无线网|无线网络|无障碍|开发者选项|飞行模式)(?:\\s*settings?|设置)?$"
        )

        private val SETTINGS_RULES = listOf(
            SettingsRule(
                Regex("(?:wi-?fi|wlan|无线网|无线网络)"),
                "android.settings.WIFI_SETTINGS",
                "Wi-Fi 设置",
                "Wi-Fi Settings"
            ),
            SettingsRule(
                Regex("(?:bluetooth|蓝牙)"),
                "android.settings.BLUETOOTH_SETTINGS",
                "蓝牙设置",
                "Bluetooth Settings"
            ),
            SettingsRule(
                Regex("(?:accessibility|无障碍|辅助功能)"),
                "android.settings.ACCESSIBILITY_SETTINGS",
                "无障碍设置",
                "Accessibility Settings"
            ),
            SettingsRule(
                Regex("(?:display|brightness|screen\\s+settings|显示|亮度|屏幕设置)"),
                "android.settings.DISPLAY_SETTINGS",
                "显示与亮度设置",
                "Display Settings"
            ),
            SettingsRule(
                Regex("(?:sound|volume|ringtone|声音|音量|铃声)"),
                "android.settings.SOUND_SETTINGS",
                "声音与振动设置",
                "Sound Settings"
            ),
            SettingsRule(
                Regex("(?:battery|power\\s+sav|电池|电量|省电)"),
                "android.settings.BATTERY_SAVER_SETTINGS",
                "电池设置",
                "Battery Settings"
            ),
            SettingsRule(
                Regex("(?:app(?:lication)?s?\\s+settings|manage\\s+apps|应用管理|应用设置)"),
                "android.settings.APPLICATION_SETTINGS",
                "应用管理",
                "App Settings"
            ),
            SettingsRule(
                Regex("(?:location|gps|定位|位置服务|位置信息)"),
                "android.settings.LOCATION_SOURCE_SETTINGS",
                "定位服务设置",
                "Location Settings"
            ),
            SettingsRule(
                Regex("(?:airplane|flight\\s+mode|飞行模式)"),
                "android.settings.AIRPLANE_MODE_SETTINGS",
                "飞行模式设置",
                "Airplane Mode Settings"
            ),
            SettingsRule(
                Regex("\\bnfc\\b|近场通信"),
                "android.settings.NFC_SETTINGS",
                "NFC 设置",
                "NFC Settings"
            ),
            SettingsRule(
                Regex("\\bvpn\\b"),
                "android.settings.VPN_SETTINGS",
                "VPN 设置",
                "VPN Settings"
            ),
            SettingsRule(
                Regex("(?:storage|存储空间|存储设置)"),
                "android.settings.INTERNAL_STORAGE_SETTINGS",
                "存储设置",
                "Storage Settings"
            ),
            SettingsRule(
                Regex("(?:developer\\s+options?|开发者选项)"),
                "android.settings.APPLICATION_DEVELOPMENT_SETTINGS",
                "开发者选项",
                "Developer Options"
            ),
            SettingsRule(
                Regex("(?:language\\s+settings?|locale|语言设置|系统语言)"),
                "android.settings.LOCALE_SETTINGS",
                "语言设置",
                "Language Settings"
            ),
            SettingsRule(
                Regex("(?:notification\\s+settings?|通知设置|通知管理)"),
                "android.settings.NOTIFICATION_SETTINGS",
                "通知设置",
                "Notification Settings"
            ),
            SettingsRule(
                Regex("(?:privacy\\s+settings?|隐私设置|隐私权限)"),
                "android.settings.PRIVACY_SETTINGS",
                "隐私设置",
                "Privacy Settings"
            ),
            SettingsRule(
                Regex("(?:security\\s+settings?|安全设置|安全与隐私)"),
                "android.settings.SECURITY_SETTINGS",
                "安全设置",
                "Security Settings"
            )
        )

        private val ALIPAY_SCAN_REGEX = Regex("(?:支付宝|alipay|zfb).*(?:扫一扫|扫码|scan)|(?:扫一扫|scan).*(?:支付宝|alipay)")
        private val ALIPAY_PAYCODE_REGEX = Regex("(?:支付宝|alipay|zfb).*(?:付款码|收付款|pay\\s*code)|^(?:请|帮我)?(?:打开|出示)?付款码$")
        private val ALIPAY_TRANSIT_REGEX = Regex("(?:支付宝|alipay|zfb)?.*(?:乘车码|地铁码|公交码|transit\\s*code)")
        private val WECHAT_SCAN_REGEX = Regex("(?:微信|wechat|wx).*(?:扫一扫|扫码|scan)|(?:扫一扫|scan).*(?:微信|wechat)")

        private val ZH_NAV_REGEX = Regex(
            "^(?:请|帮我|麻烦)?(?:打开|用|在)?\\s*([\\u4E00-\\u9FFFA-Za-z0-9\\s]{0,16}?)\\s*(?:导航|路线|指路|带我去)(?:去|到|往)?\\s*(.+)$"
        )

        private val EN_NAV_POST_APP_REGEX = Regex(
            "^(?:please\\s+)?(?:navigate|directions|route|take\\s+me)\\s+to\\s+(.+?)\\s+(?:in|on|with|using)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val EN_NAV_PRE_APP_REGEX = Regex(
            "^(?:please\\s+)?(?:open\\s+|use\\s+)?(.+?)\\s+(?:to\\s+)?(?:navigate|directions)\\s+to\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val EN_NAV_GENERIC_REGEX = Regex(
            "^(?:please\\s+)?(?:navigate|directions|route|take\\s+me)\\s+to\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val WEB_URL_REGEX = Regex(
            "^(?:请|帮我)?(?:打开网页|打开网站|打开链接|访问|浏览|open\\s+website|open\\s+url|open\\s+site|browse|open)\\s+((?:https?://)?[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)+(?:/[^\\s]*)?)$",
            RegexOption.IGNORE_CASE
        )

        private val DOMAIN_OR_URL_REGEX = Regex(
            "^(?:https?://)?[a-zA-Z0-9-]+(?:\\.[a-zA-Z]{2,})(?:\\.[a-zA-Z]{2,})?(?:/[^\\s]*)?$",
            RegexOption.IGNORE_CASE
        )

        private val ZH_APP_SEARCH_REGEX = Regex(
            "^(?:请|帮我|麻烦)?(?:打开|启动|在|用|去|进|进入)?\\s*([\\u4E00-\\u9FFFA-Za-z0-9\\s]{1,20}?)\\s*(?:里|里面|中|上)?(?:搜索|搜一下|搜一搜|搜|查一下|查一查|查|找一下|找|\\s+search\\s+(?:for\\s+)?)\\s*(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val EN_SEARCH_ON_APP_REGEX = Regex(
            "^(?:please\\s+)?(?:search|find|look\\s+up)\\s+(?:for\\s+)?(.+?)\\s+(?:on|in)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val EN_APP_SEARCH_REGEX = Regex(
            "^(?:please\\s+)?(?:open\\s+)?([A-Za-z0-9\\u4E00-\\u9FFF][A-Za-z0-9\\u4E00-\\u9FFF\\s]{0,18}?)\\s+(?:and\\s+)?(?:search|find)\\s+(?:for\\s+)?(.+)$",
            RegexOption.IGNORE_CASE
        )
    }
}
