package com.skydive.mobile.ecosystem

import com.skydive.mobile.core.EcosystemAppInfo

/**
 * Curated Chinese & Global Internet Ecosystem Knowledge Base.
 *
 * Provides 75+ real Android apps with verified package names, Chinese/English/slang aliases,
 * instant deep-link templates, UI layout/popup hints for the LLM Brain, and financial sensitivity tags.
 */
object EcosystemKnowledge {

    /**
     * Primary splash-ad skip labels (highest priority when user asks to skip ads/popups).
     */
    val splashAdSkipTexts: List<String> = listOf(
        "跳过广告", "跳过", "关闭广告", "跳过开屏", "跳过此广告",
        "Skip Ad", "Skip ad", "Skip", "SKIP", "Close Ad", "Close ad"
    )

    /**
     * Secondary safe modal / promotional popup dismiss labels.
     */
    val modalDismissTexts: List<String> = listOf(
        "我知道了", "知道了", "以后再说", "暂不更新", "下次再说",
        "暂不", "稍后再说", "不再提示", "残忍拒绝", "关闭", "取消",
        "暂不开启", "不用了", "跳过更新",
        "Got it", "Not now", "Later", "Maybe later", "No thanks",
        "Dismiss", "Close", "Cancel", "Skip for now"
    )

    val allPopupDismissTexts: List<String> = splashAdSkipTexts + modalDismissTexts

    /**
     * Cross-OEM fallback package matrix covering Xiaomi/Redmi (HyperOS/MIUI), Huawei (HarmonyOS/EMUI),
     * HONOR (MagicOS), OPPO/OnePlus/Realme (ColorOS/OxygenOS), vivo/iQOO (OriginOS), Samsung (One UI),
     * and Google Pixel / AOSP standard Android packages.
     *
     * Used by [EcosystemRegistry.refreshInstalledApps] to dynamically bind each canonical system entry
     * to whichever vendor package is actually installed on the device.
     */
    val systemPackageFallbacks: Map<String, List<String>> = mapOf(
        "settings" to listOf(
            "com.android.settings"
        ),
        "browser" to listOf(
            // HONOR MagicOS
            "com.honor.browser", "com.hihonor.browser",
            // Huawei HarmonyOS / EMUI
            "com.huawei.browser",
            // OPPO / OnePlus / Realme ColorOS / OxygenOS
            "com.heytap.browser", "com.coloros.browser", "com.oplus.browser",
            // vivo / iQOO OriginOS
            "com.vivo.browser",
            // Samsung One UI
            "com.sec.android.app.sbrowser",
            // Xiaomi / Redmi HyperOS / MIUI & AOSP
            "com.mi.globalbrowser", "com.android.browser",
            // Google Pixel / Global fallback
            "com.android.chrome"
        ),
        "camera" to listOf(
            // HONOR / Huawei
            "com.hihonor.camera", "com.huawei.camera",
            // OPPO / OnePlus / Realme
            "com.oplus.camera", "com.oneplus.camera", "com.oppo.camera",
            // Samsung One UI
            "com.sec.android.app.camera",
            // Google Pixel
            "com.google.android.GoogleCamera",
            // Xiaomi / Redmi, vivo / iQOO, and AOSP
            "com.android.camera", "com.android.camera2"
        ),
        "gallery" to listOf(
            // HONOR / Huawei
            "com.hihonor.photos", "com.huawei.photos",
            // Xiaomi / Redmi HyperOS / MIUI
            "com.miui.gallery",
            // OPPO / OnePlus / Realme
            "com.coloros.gallery3d", "com.oneplus.gallery", "com.oplus.gallery",
            // vivo / iQOO
            "com.vivo.gallery",
            // Samsung One UI
            "com.sec.android.gallery3d",
            // Google Pixel / AOSP
            "com.google.android.apps.photos", "com.android.gallery3d"
        ),
        "clock" to listOf(
            // HONOR / Huawei
            "com.hihonor.deskclock", "com.huawei.deskclock",
            // OPPO / OnePlus / Realme
            "com.coloros.alarmclock", "com.oneplus.deskclock", "com.oplus.alarmclock",
            // vivo / iQOO
            "com.android.BBKClock",
            // Samsung One UI
            "com.sec.android.app.clockpackage",
            // Google Pixel
            "com.google.android.deskclock",
            // Xiaomi / Redmi & AOSP
            "com.android.deskclock"
        ),
        "calculator" to listOf(
            // HONOR / Huawei
            "com.hihonor.calculator", "com.huawei.calculator",
            // Xiaomi / Redmi
            "com.miui.calculator",
            // OPPO / OnePlus / Realme
            "com.coloros.calculator", "com.oneplus.calculator", "com.oplus.calculator",
            // vivo / iQOO
            "com.bbk.calculator", "com.vivo.calculator",
            // Samsung One UI
            "com.sec.android.app.popupcalculator",
            // Google Pixel / AOSP
            "com.google.android.calculator", "com.android.calculator2"
        ),
        "calendar" to listOf(
            // HONOR / Huawei
            "com.hihonor.calendar", "com.huawei.calendar",
            // Xiaomi / Redmi
            "com.xiaomi.calendar",
            // OPPO / OnePlus / Realme
            "com.coloros.calendar", "com.oplus.calendar",
            // vivo / iQOO
            "com.bbk.calendar", "com.vivo.calendar",
            // Samsung One UI
            "com.samsung.android.calendar",
            // Google Pixel / AOSP
            "com.google.android.calendar", "com.android.calendar"
        ),
        "notes" to listOf(
            // HONOR / Huawei
            "com.hihonor.notepad", "com.huawei.notepad",
            // Xiaomi / Redmi
            "com.miui.notes",
            // OPPO / OnePlus / Realme
            "com.coloros.note", "com.oneplus.note", "com.oplus.note",
            // vivo / iQOO
            "com.vivo.notes",
            // Samsung One UI
            "com.samsung.android.app.notes",
            // Google Pixel / AOSP
            "com.google.android.keep", "com.example.android.notepad"
        ),
        "files" to listOf(
            // HONOR / Huawei
            "com.hihonor.filemanager", "com.huawei.hidisk", "com.huawei.filemanager",
            // Xiaomi / Redmi
            "com.android.fileexplorer", "com.mi.android.globalFileexplorer",
            // OPPO / OnePlus / Realme
            "com.coloros.filemanager", "com.oneplus.filemanager", "com.oplus.filemanager",
            // vivo / iQOO
            "com.vivo.filemanager", "com.android.filemanager",
            // Samsung One UI
            "com.sec.android.app.myfiles",
            // Google Pixel / AOSP
            "com.google.android.apps.nbu.files", "com.google.android.documentsui", "com.android.documentsui"
        ),
        "app_store" to listOf(
            // HONOR / Huawei
            "com.hihonor.appmarket", "com.huawei.appmarket",
            // Xiaomi / Redmi
            "com.xiaomi.market", "com.xiaomi.mipicks",
            // OPPO / OnePlus / Realme
            "com.heytap.market", "com.oppo.market",
            // vivo / iQOO
            "com.bbk.appstore",
            // Samsung One UI
            "com.sec.android.app.samsungapps",
            // Google Pixel / Global Android
            "com.android.vending"
        ),
        "phone" to listOf(
            // HONOR / Huawei
            "com.hihonor.contacts", "com.huawei.contacts",
            // OPPO / OnePlus / Realme
            "com.oplus.dialer", "com.coloros.contacts", "com.oneplus.dialer",
            // vivo / iQOO
            "com.vivo.contacts",
            // Samsung One UI
            "com.samsung.android.dialer", "com.samsung.android.app.contacts",
            // Google Pixel / Xiaomi / AOSP
            "com.google.android.dialer", "com.android.dialer", "com.android.contacts"
        ),
        "messages" to listOf(
            // HONOR / Huawei
            "com.hihonor.mms", "com.huawei.mms",
            // OPPO / vivo
            "com.coloros.mms", "com.vivo.mms",
            // Samsung One UI
            "com.samsung.android.messaging",
            // Google Pixel
            "com.google.android.apps.messaging",
            // Xiaomi / AOSP
            "com.android.mms"
        ),
        "weather" to listOf(
            // HONOR / Huawei
            "com.hihonor.android.totemweather", "com.hihonor.weather", "com.huawei.android.totemweather",
            // Xiaomi / Redmi
            "com.miui.weather2",
            // OPPO / OnePlus / Realme
            "com.coloros.weather2", "com.oplus.weather2", "net.oneplus.weather",
            // vivo / iQOO
            "com.vivo.weather",
            // Samsung One UI
            "com.sec.android.daemonapp", "com.samsung.android.weather",
            // Google Pixel
            "com.google.android.apps.weather"
        )
    )

    /**
     * Standard Android intent action/category fallbacks when a device uses a non-listed OEM package
     * for a canonical system app. Handled cleanly by `GestureExecutor.openDeepLink`.
     */
    val systemGenericIntents: Map<String, String> = mapOf(
        "settings" to "android.settings.SETTINGS",
        "camera" to "android.media.action.STILL_IMAGE_CAMERA",
        "phone" to "android.intent.action.DIAL",
        "clock" to "android.intent.action.SHOW_ALARMS",
        "browser" to "android.intent.category.APP_BROWSER",
        "gallery" to "android.intent.category.APP_GALLERY",
        "calculator" to "android.intent.category.APP_CALCULATOR",
        "calendar" to "android.intent.category.APP_CALENDAR",
        "messages" to "android.intent.category.APP_MESSAGING",
        "app_store" to "android.intent.category.APP_MARKET"
    )

    /**
     * Activity name fragments indicating payment, wallet, transfer, or checkout UI across apps.
     */
    val financialActivityFragments: List<String> = listOf(
        "wallet", "cashier", "checkout", "remittance", "luckymoney",
        "redpacket", "transfer", "payui", "payment", "payactivity",
        "msppay", "orderconfirm", "submitorder", "tradeconfirm",
        "bankcard", "withdraw", "recharge", "fundtransfer", "pwdinput",
        "verifypay", "biometricpay", "securitypay"
    )

    val apps: List<EcosystemAppInfo> = listOf(
        // ========================
        // 1. Chinese Social & Work
        // ========================
        EcosystemAppInfo(
            id = "wechat",
            packageName = "com.tencent.mm",
            nameZh = "微信",
            nameEn = "WeChat",
            category = "Chinese Social",
            aliases = listOf("微信", "wechat", "wx", "weixin", "绿泡泡", "朋友圈", "weixin app"),
            deepLinks = mapOf(
                "scan" to "weixin://scanqrcode",
                "home" to "weixin://"
            ),
            uiHints = "Bottom tabs: 微信/通讯录/发现/我. Top-right '+' opens 发起群聊/添加朋友/扫一扫/收付款; top search icon searches chats & contacts. Watch for payment/red-packet screens (Wallet/LuckyMoney/Remittance).",
            isFinancialSensitive = false
        ),
        EcosystemAppInfo(
            id = "qq",
            packageName = "com.tencent.mobileqq",
            nameZh = "QQ",
            nameEn = "QQ",
            category = "Chinese Social",
            aliases = listOf("qq", "腾讯qq", "扣扣", "企鹅", "mobileqq"),
            deepLinks = emptyMap(),
            uiHints = "Bottom tabs: 消息/频道/联系人/动态. Top search bar searches friends, groups, and chat logs. Dismiss occasional VIP/game popups via 关闭 or 以后再说."
        ),
        EcosystemAppInfo(
            id = "dingtalk",
            packageName = "com.alibaba.android.rimet",
            nameZh = "钉钉",
            nameEn = "DingTalk",
            category = "Chinese Work",
            aliases = listOf("钉钉", "dingtalk", "dingding", "dd"),
            deepLinks = mapOf(
                "home" to "dingtalk://dingtalkclient/page/link"
            ),
            uiHints = "Bottom tabs: 消息/文档/工作台/协作/通讯录. Top search bar finds colleagues, groups, and approvals. Clock-in (考勤打卡) lives inside 工作台."
        ),
        EcosystemAppInfo(
            id = "feishu",
            packageName = "com.ss.android.lark",
            nameZh = "飞书",
            nameEn = "Feishu / Lark",
            category = "Chinese Work",
            aliases = listOf("飞书", "feishu", "lark"),
            deepLinks = emptyMap(),
            uiHints = "Bottom tabs: 消息/日历/工作台/云文档/通讯录. Top search bar searches chats, docs, and contacts."
        ),
        EcosystemAppInfo(
            id = "wecom",
            packageName = "com.tencent.wework",
            nameZh = "企业微信",
            nameEn = "WeCom",
            category = "Chinese Work",
            aliases = listOf("企业微信", "企微", "wecom", "wework"),
            deepLinks = emptyMap(),
            uiHints = "Bottom tabs: 消息/邮件/文档/工作台/通讯录. Top search icon finds enterprise contacts and groups."
        ),
        EcosystemAppInfo(
            id = "weibo",
            packageName = "com.sina.weibo",
            nameZh = "微博",
            nameEn = "Weibo",
            category = "Chinese Social",
            aliases = listOf("微博", "新浪微博", "weibo", "wb", "渣浪"),
            deepLinks = mapOf(
                "search" to "sinaweibo://searchall?q={query}",
                "hot" to "sinaweibo://pageinfo?containerid=106003type%3D25%26t%3D3%26disable_hot%3D1%26filter_type%3Drealtimehot"
            ),
            uiHints = "Frequent splash ad (tap 跳过). Bottom tabs: 首页/视频/发现/消息/我. Hot search (热搜) and search bar are under 发现."
        ),
        EcosystemAppInfo(
            id = "xiaohongshu",
            packageName = "com.xingin.xhs",
            nameZh = "小红书",
            nameEn = "Xiaohongshu",
            category = "Chinese Social",
            aliases = listOf("小红书", "xhs", "红薯", "小红薯", "xiaohongshu", "little red book", "rednote"),
            deepLinks = mapOf(
                "search" to "xhsdiscover://search/result?keyword={query}"
            ),
            uiHints = "Splash ad has top-right 跳过. Bottom tabs: 首页/市集/+/消息/我. Top-right magnifying glass searches notes (笔记) and products; 2-column waterfall feed."
        ),
        EcosystemAppInfo(
            id = "zhihu",
            packageName = "com.zhihu.android",
            nameZh = "知乎",
            nameEn = "Zhihu",
            category = "Chinese Social",
            aliases = listOf("知乎", "zhihu", "逼乎"),
            deepLinks = mapOf(
                "search" to "zhihu://search?q={query}"
            ),
            uiHints = "Splash ad has 跳过. Bottom tabs: 首页/关注/会员/消息/我的. Top search bar searches questions/articles; 热榜 tab shows trending topics."
        ),
        EcosystemAppInfo(
            id = "douban",
            packageName = "com.douban.frodo",
            nameZh = "豆瓣",
            nameEn = "Douban",
            category = "Chinese Social",
            aliases = listOf("豆瓣", "douban", "阿北"),
            deepLinks = mapOf(
                "search" to "douban://douban.com/search?q={query}"
            ),
            uiHints = "Bottom tabs: 首页/书影音/小组/市集/我. Top search bar searches movies, books, and discussions."
        ),
        EcosystemAppInfo(
            id = "tieba",
            packageName = "com.baidu.tieba",
            nameZh = "百度贴吧",
            nameEn = "Baidu Tieba",
            category = "Chinese Social",
            aliases = listOf("贴吧", "百度贴吧", "tieba"),
            deepLinks = emptyMap(),
            uiHints = "Splash ad has 跳过. Top search bar finds forums (吧) and posts."
        ),

        // =========================================
        // 2. Chinese Finance, Commerce, Life & Travel
        // =========================================
        EcosystemAppInfo(
            id = "alipay",
            packageName = "com.eg.android.AlipayGphone",
            nameZh = "支付宝",
            nameEn = "Alipay",
            category = "Chinese Finance",
            aliases = listOf("支付宝", "alipay", "zfb", "支护宝"),
            deepLinks = mapOf(
                "scan" to "alipays://platformapi/startapp?saId=10000007",
                "pay_code" to "alipays://platformapi/startapp?appId=20000056",
                "transit" to "alipays://platformapi/startapp?appId=20001123",
                "transfer" to "alipays://platformapi/startapp?appId=20000116"
            ),
            uiHints = "FINANCIAL APP: always confirm before payment/transfer! Top bar has 扫一扫/收付款/出行/卡包 + global search bar. Bottom tabs: 首页/理财/生活/消息/我的.",
            isFinancialSensitive = true
        ),
        EcosystemAppInfo(
            id = "unionpay",
            packageName = "com.unionpay",
            nameZh = "云闪付",
            nameEn = "UnionPay",
            category = "Chinese Finance",
            aliases = listOf("云闪付", "unionpay", "银联"),
            deepLinks = emptyMap(),
            uiHints = "FINANCIAL APP: requires user confirmation for transfers, repayments, or payment actions.",
            isFinancialSensitive = true
        ),
        EcosystemAppInfo(
            id = "cmb",
            packageName = "cmb.pb",
            nameZh = "招商银行",
            nameEn = "CMB Bank",
            category = "Chinese Finance",
            aliases = listOf("招商银行", "招行", "cmb"),
            deepLinks = emptyMap(),
            uiHints = "BANKING APP: sensitive screen protection often active; require confirmation for transfers and transactions.",
            isFinancialSensitive = true
        ),
        EcosystemAppInfo(
            id = "icbc",
            packageName = "com.icbc",
            nameZh = "中国工商银行",
            nameEn = "ICBC",
            category = "Chinese Finance",
            aliases = listOf("工商银行", "工行", "中国工商银行", "icbc"),
            deepLinks = emptyMap(),
            uiHints = "BANKING APP: require confirmation before transfers or financial submissions.",
            isFinancialSensitive = true
        ),
        EcosystemAppInfo(
            id = "ccb",
            packageName = "com.chinamworld.main",
            nameZh = "中国建设银行",
            nameEn = "CCB",
            category = "Chinese Finance",
            aliases = listOf("建设银行", "建行", "中国建设银行", "ccb"),
            deepLinks = emptyMap(),
            uiHints = "BANKING APP: require confirmation before transfers or financial submissions.",
            isFinancialSensitive = true
        ),
        EcosystemAppInfo(
            id = "taobao",
            packageName = "com.taobao.taobao",
            nameZh = "淘宝",
            nameEn = "Taobao",
            category = "Chinese Commerce",
            aliases = listOf("淘宝", "手机淘宝", "taobao", "tb", "某宝"),
            deepLinks = mapOf(
                "search" to "taobao://s.taobao.com/search?q={query}",
                "cart" to "taobao://cart.taobao.com/cart.htm"
            ),
            uiHints = "Frequent splash ads (跳过) and coupon modals (关闭/X). Top search bar searches products; bottom tabs: 首页/逛逛/消息/购物车/我的淘宝. NEVER auto-tap 提交订单 or 立即支付 without confirmation."
        ),
        EcosystemAppInfo(
            id = "jd",
            packageName = "com.jingdong.app.mall",
            nameZh = "京东",
            nameEn = "JD.com",
            category = "Chinese Commerce",
            aliases = listOf("京东", "京东商城", "jd", "jingdong", "狗东"),
            deepLinks = mapOf(
                "search" to "openapp.jdmobile://virtual?params=%7B%22category%22%3A%22jump%22%2C%22des%22%3A%22productList%22%2C%22keyWord%22%3A%22{query}%22%7D"
            ),
            uiHints = "Splash ad has 跳过; dismiss promo popups. Top search bar searches goods; filter chips include 京东自营/销量/价格. Bottom tabs: 首页/逛/购物车/我的. Require confirmation before 提交订单/支付."
        ),
        EcosystemAppInfo(
            id = "pinduoduo",
            packageName = "com.xunmeng.pinduoduo",
            nameZh = "拼多多",
            nameEn = "Pinduoduo",
            category = "Chinese Commerce",
            aliases = listOf("拼多多", "pdd", "pinduoduo", "并夕夕", "拼夕夕"),
            deepLinks = mapOf(
                "search" to "pinduoduo://com.xunmeng.pinduoduo/search_result.html?search_key={query}"
            ),
            uiHints = "Frequent red-packet/coupon modals (close via X/关闭/放弃). Top search bar searches items. Require confirmation before 发起拼单/立即支付/免密支付."
        ),
        EcosystemAppInfo(
            id = "xianyu",
            packageName = "com.taobao.idlefish",
            nameZh = "闲鱼",
            nameEn = "Xianyu",
            category = "Chinese Commerce",
            aliases = listOf("闲鱼", "咸鱼", "xianyu", "idlefish"),
            deepLinks = mapOf(
                "search" to "fleamarket://search?q={query}"
            ),
            uiHints = "Second-hand marketplace. Top search bar searches listings; bottom tabs: 闲鱼/会玩/卖闲置/消息/我的. Confirm before 立即购买 or 支付."
        ),
        EcosystemAppInfo(
            id = "dewu",
            packageName = "com.shizhuang.duapp",
            nameZh = "得物",
            nameEn = "Dewu / Poizon",
            category = "Chinese Commerce",
            aliases = listOf("得物", "毒", "dewu", "poizon"),
            deepLinks = emptyMap(),
            uiHints = "Sneakers & fashion commerce. Bottom tabs: 得物/探索/购买/我. Search bar sits at top of 购买 tab."
        ),
        EcosystemAppInfo(
            id = "meituan",
            packageName = "com.sankuai.meituan",
            nameZh = "美团",
            nameEn = "Meituan",
            category = "Chinese Local Life",
            aliases = listOf("美团", "美团外卖", "meituan", "mt", "黄袋鼠"),
            deepLinks = mapOf(
                "search" to "imeituan://www.meituan.com/search?q={query}"
            ),
            uiHints = "Local life & delivery hub. Top search bar searches food/shops; icon grid has 外卖/美食/酒店/打车/团购. Dismiss coupon modals; NEVER submit final order (去结算/提交订单/立即支付) without confirmation."
        ),
        EcosystemAppInfo(
            id = "eleme",
            packageName = "me.ele",
            nameZh = "饿了么",
            nameEn = "Ele.me",
            category = "Chinese Local Life",
            aliases = listOf("饿了么", "饿了吗", "eleme", "ele", "蓝骑士"),
            deepLinks = emptyMap(),
            uiHints = "Food delivery app. Top search bar finds restaurants/drinks; dismiss red-packet modals. Confirm before 提交订单/支付."
        ),
        EcosystemAppInfo(
            id = "dianping",
            packageName = "com.dianping.v1",
            nameZh = "大众点评",
            nameEn = "Dianping",
            category = "Chinese Local Life",
            aliases = listOf("大众点评", "点评", "dianping", "dp"),
            deepLinks = mapOf(
                "search" to "dianping://searchshoplist?keyword={query}"
            ),
            uiHints = "Local reviews & dining. Top search bar finds restaurants/cafes; filter by 距离/好评/人均."
        ),
        EcosystemAppInfo(
            id = "hema",
            packageName = "com.wudaokou.hippo",
            nameZh = "盒马",
            nameEn = "Freshippo / Hema",
            category = "Chinese Local Life",
            aliases = listOf("盒马", "盒马鲜生", "hema", "freshippo"),
            deepLinks = emptyMap(),
            uiHints = "Fresh grocery delivery. Top search bar finds groceries; bottom tabs include 首页/分类/购物车/我的. Confirm before 结算/支付."
        ),
        EcosystemAppInfo(
            id = "luckin",
            packageName = "com.lucky.luckyclient",
            nameZh = "瑞幸咖啡",
            nameEn = "Luckin Coffee",
            category = "Chinese Local Life",
            aliases = listOf("瑞幸", "瑞幸咖啡", "luckin", "luckin coffee", "小蓝杯"),
            deepLinks = emptyMap(),
            uiHints = "Coffee ordering app. Bottom tabs: 首页/菜单/潮品/购物车/我的. Confirm before 去结算/立即支付."
        ),
        EcosystemAppInfo(
            id = "amap",
            packageName = "com.autonavi.minimap",
            nameZh = "高德地图",
            nameEn = "Amap",
            category = "Chinese Travel",
            aliases = listOf("高德", "高德地图", "amap", "gaode", "autonavi"),
            deepLinks = mapOf(
                "search" to "androidamap://poi?sourceApplication=landsoar&keywords={query}&dev=0",
                "navigate" to "androidamap://keywordNavi?sourceApplication=landsoar&keyword={query}&style=2"
            ),
            uiHints = "Navigation & ride-hailing. Tap home search box '查找地点、公交、地铁', type destination via input_text(submit=true), then tap 路线/导航/打车."
        ),
        EcosystemAppInfo(
            id = "baidumap",
            packageName = "com.baidu.BaiduMap",
            nameZh = "百度地图",
            nameEn = "Baidu Maps",
            category = "Chinese Travel",
            aliases = listOf("百度地图", "baidumap", "baidu map", "baidu maps"),
            deepLinks = mapOf(
                "search" to "baidumap://map/geocoder?address={query}&src=landsoar",
                "navigate" to "baidumap://map/direction?destination={query}&mode=driving&src=landsoar"
            ),
            uiHints = "Maps & navigation. Tap top search box, input destination, and tap 路线/开始导航."
        ),
        EcosystemAppInfo(
            id = "didi",
            packageName = "com.sdu.didi.psnger",
            nameZh = "滴滴出行",
            nameEn = "DiDi",
            category = "Chinese Travel",
            aliases = listOf("滴滴", "滴滴出行", "滴滴打车", "didi"),
            deepLinks = emptyMap(),
            uiHints = "Ride-hailing app. Tap '你要去哪儿' to input destination. Confirm before tapping 呼叫快车/确认呼叫."
        ),
        EcosystemAppInfo(
            id = "railway12306",
            packageName = "com.MobileTicket",
            nameZh = "铁路12306",
            nameEn = "Railway 12306",
            category = "Chinese Travel",
            aliases = listOf("12306", "铁路12306", "火车票", "高铁票", "railway12306"),
            deepLinks = emptyMap(),
            uiHints = "Official China Railway ticketing. Home screen selects origin city, destination city, departure date, and 查询车票. Confirm before 提交订单/支付."
        ),
        EcosystemAppInfo(
            id = "ctrip",
            packageName = "ctrip.android.view",
            nameZh = "携程旅行",
            nameEn = "Ctrip / Trip.com",
            category = "Chinese Travel",
            aliases = listOf("携程", "携程旅行", "ctrip", "trip.com"),
            deepLinks = emptyMap(),
            uiHints = "Hotels, flights, and train booking. Splash ad has 跳过. Top grid selects 酒店/机票/火车票/旅游. Confirm before booking/paying."
        ),
        EcosystemAppInfo(
            id = "fliggy",
            packageName = "com.taobao.trip",
            nameZh = "飞猪旅行",
            nameEn = "Fliggy",
            category = "Chinese Travel",
            aliases = listOf("飞猪", "飞猪旅行", "fliggy", "feizhu"),
            deepLinks = emptyMap(),
            uiHints = "Travel booking by Alibaba. Top grid selects 酒店/机票/火车票/门票. Confirm before booking/paying."
        ),

        // ====================================
        // 3. Chinese Video, Music & Content
        // ====================================
        EcosystemAppInfo(
            id = "bilibili",
            packageName = "tv.danmaku.bili",
            nameZh = "哔哩哔哩",
            nameEn = "Bilibili",
            category = "Chinese Media",
            aliases = listOf("b站", "哔哩哔哩", "bilibili", "bili", "小破站", "批站"),
            deepLinks = mapOf(
                "search" to "bilibili://search?keyword={query}",
                "home" to "bilibili://home"
            ),
            uiHints = "Splash ad has 跳过. Tap top search bar to search videos/UPs via input_text(submit=true); bottom tabs: 首页/动态/+/会员购/我的. Video cards are 2-column grid."
        ),
        EcosystemAppInfo(
            id = "douyin",
            packageName = "com.ss.android.ugc.aweme",
            nameZh = "抖音",
            nameEn = "Douyin",
            category = "Chinese Media",
            aliases = listOf("抖音", "douyin", "dy", "tiktok cn", "国内抖音"),
            deepLinks = mapOf(
                "search" to "snssdk1128://search/tabs?keyword={query}"
            ),
            uiHints = "Full-screen vertical video feed. Swipe up for next video, swipe down for previous. Top-right magnifying glass opens search; right column has 点赞/评论/收藏/转发."
        ),
        EcosystemAppInfo(
            id = "kuaishou",
            packageName = "com.smile.gifmaker",
            nameZh = "快手",
            nameEn = "Kuaishou",
            category = "Chinese Media",
            aliases = listOf("快手", "kuaishou", "ks", "老铁"),
            deepLinks = mapOf(
                "search" to "kwai://search?keyword={query}"
            ),
            uiHints = "Short video feed. Swipe up for next video; top-right magnifying glass opens search."
        ),
        EcosystemAppInfo(
            id = "tencent_video",
            packageName = "com.tencent.qqlive",
            nameZh = "腾讯视频",
            nameEn = "Tencent Video",
            category = "Chinese Media",
            aliases = listOf("腾讯视频", "tencent video", "wetv", "qqlive"),
            deepLinks = emptyMap(),
            uiHints = "Splash ad has 跳过. Top search bar finds dramas/movies/anime; bottom tabs: 首页/短视频/会员/个人中心."
        ),
        EcosystemAppInfo(
            id = "iqiyi",
            packageName = "com.qiyi.video",
            nameZh = "爱奇艺",
            nameEn = "iQIYI",
            category = "Chinese Media",
            aliases = listOf("爱奇艺", "iqiyi", "271", "奇异果"),
            deepLinks = emptyMap(),
            uiHints = "Splash ad has 跳过. Top search bar searches shows and movies."
        ),
        EcosystemAppInfo(
            id = "youku",
            packageName = "com.youku.phone",
            nameZh = "优酷视频",
            nameEn = "Youku",
            category = "Chinese Media",
            aliases = listOf("优酷", "优酷视频", "youku"),
            deepLinks = emptyMap(),
            uiHints = "Splash ad has 跳过. Top search bar searches videos and dramas."
        ),
        EcosystemAppInfo(
            id = "netease_music",
            packageName = "com.netease.cloudmusic",
            nameZh = "网易云音乐",
            nameEn = "NetEase Cloud Music",
            category = "Chinese Media",
            aliases = listOf("网易云", "网易云音乐", "云音乐", "云村", "netease music", "cloudmusic"),
            deepLinks = mapOf(
                "search" to "orpheus://search?keyword={query}"
            ),
            uiHints = "Splash ad has 跳过. Top search bar searches songs/artists/playlists; mini player sits just above bottom tabs (推荐/发现/漫游/动态/我的)."
        ),
        EcosystemAppInfo(
            id = "qq_music",
            packageName = "com.tencent.qqmusic",
            nameZh = "QQ音乐",
            nameEn = "QQ Music",
            category = "Chinese Media",
            aliases = listOf("qq音乐", "qq music", "qqmusic"),
            deepLinks = emptyMap(),
            uiHints = "Splash ad has 跳过. Top search bar searches songs and singers; mini playback bar sits above bottom navigation."
        ),
        EcosystemAppInfo(
            id = "qishui_music",
            packageName = "com.luna.music",
            nameZh = "汽水音乐",
            nameEn = "Qishui Music",
            category = "Chinese Media",
            aliases = listOf("汽水音乐", "汽水", "qishui", "luna music"),
            deepLinks = emptyMap(),
            uiHints = "Swipe up/down switches tracks. Top search icon finds songs and playlists."
        ),
        EcosystemAppInfo(
            id = "ximalaya",
            packageName = "com.ximalaya.ting.android",
            nameZh = "喜马拉雅",
            nameEn = "Ximalaya",
            category = "Chinese Media",
            aliases = listOf("喜马拉雅", "ximalaya", "喜马"),
            deepLinks = emptyMap(),
            uiHints = "Audio books & podcasts. Splash ad has 跳过; top search bar finds podcasts and audiobooks."
        ),
        EcosystemAppInfo(
            id = "coolapk",
            packageName = "com.coolapk.market",
            nameZh = "酷安",
            nameEn = "CoolApk",
            category = "Chinese Tech",
            aliases = listOf("酷安", "coolapk", "酷市场"),
            deepLinks = emptyMap(),
            uiHints = "Tech community & app store. Splash ad has 跳过; top search bar searches posts, phones, and apps."
        ),
        EcosystemAppInfo(
            id = "baidu",
            packageName = "com.baidu.searchbox",
            nameZh = "百度",
            nameEn = "Baidu",
            category = "Chinese Tools",
            aliases = listOf("百度", "baidu", "度娘"),
            deepLinks = mapOf(
                "search" to "https://www.baidu.com/s?wd={query}"
            ),
            uiHints = "Top search bar runs web queries; splash ad has 跳过."
        ),
        EcosystemAppInfo(
            id = "wps",
            packageName = "cn.wps.moffice_eng",
            nameZh = "WPS Office",
            nameEn = "WPS Office",
            category = "Chinese Work",
            aliases = listOf("wps", "wps office", "金山文档"),
            deepLinks = emptyMap(),
            uiHints = "Documents/PDF/spreadsheets. Top search bar finds files; bottom '+' creates new doc."
        ),
        EcosystemAppInfo(
            id = "landsoar",
            packageName = "com.landsoar.mobile",
            nameZh = "Landsoar",
            nameEn = "Landsoar",
            category = "AI Assistant",
            aliases = listOf("landsoar", "兰索", "控屏助手", "语音控屏"),
            deepLinks = emptyMap(),
            uiHints = "Landsoar bilingual AI voice-control assistant. Tabs: 控制台 (Home) / 大脑 (Brains) / 生态 (Apps) / 日志 (Logs)."
        ),
        EcosystemAppInfo(
            id = "deepseek",
            packageName = "com.deepseek.chat",
            nameZh = "DeepSeek",
            nameEn = "DeepSeek",
            category = "AI Assistant",
            aliases = listOf("deepseek", "深度求索"),
            deepLinks = emptyMap(),
            uiHints = "AI chat app. Bottom text input box sends prompts; toggles for 深度思考 (R1) and 联网搜索."
        ),
        EcosystemAppInfo(
            id = "doubao",
            packageName = "com.larus.nova",
            nameZh = "豆包",
            nameEn = "Doubao",
            category = "AI Assistant",
            aliases = listOf("豆包", "doubao"),
            deepLinks = emptyMap(),
            uiHints = "ByteDance AI assistant. Bottom bar takes text or voice prompts."
        ),
        EcosystemAppInfo(
            id = "kimi",
            packageName = "com.moonshot.kimichat",
            nameZh = "Kimi智能助手",
            nameEn = "Kimi",
            category = "AI Assistant",
            aliases = listOf("kimi", "月之暗面", "kimi助手"),
            deepLinks = emptyMap(),
            uiHints = "Moonshot AI long-context assistant. Bottom input bar accepts prompts and documents."
        ),
        EcosystemAppInfo(
            id = "tongyi",
            packageName = "com.aliyun.tongyi",
            nameZh = "通义",
            nameEn = "Tongyi Qwen",
            category = "AI Assistant",
            aliases = listOf("通义", "通义千问", "tongyi", "qwen app"),
            deepLinks = emptyMap(),
            uiHints = "Alibaba Qwen assistant app. Bottom input bar accepts text, voice, and image queries."
        ),
        EcosystemAppInfo(
            id = "claude",
            packageName = "com.anthropic.claude",
            nameZh = "Claude",
            nameEn = "Claude",
            category = "AI Assistant",
            aliases = listOf("claude", "克劳德", "anthropic"),
            deepLinks = emptyMap(),
            uiHints = "Anthropic Claude assistant. Bottom message input bar starts or continues a chat."
        ),
        EcosystemAppInfo(
            id = "quark",
            packageName = "com.quark.browser",
            nameZh = "夸克",
            nameEn = "Quark Browser",
            category = "Chinese Tools",
            aliases = listOf("夸克", "夸克浏览器", "夸克网盘", "quark"),
            deepLinks = emptyMap(),
            uiHints = "Minimalist AI browser & cloud drive. Center search box runs web/AI search; bottom bar accesses 网盘."
        ),
        EcosystemAppInfo(
            id = "baidu_netdisk",
            packageName = "com.baidu.netdisk",
            nameZh = "百度网盘",
            nameEn = "Baidu Netdisk",
            category = "Chinese Tools",
            aliases = listOf("百度网盘", "网盘", "百度云", "netdisk"),
            deepLinks = emptyMap(),
            uiHints = "Cloud storage. Bottom tabs: 首页/文件/同步空间/共享/我的; top search bar finds stored files."
        ),
        EcosystemAppInfo(
            id = "edge",
            packageName = "com.microsoft.emmx",
            nameZh = "Edge浏览器",
            nameEn = "Microsoft Edge",
            category = "Global Browser",
            aliases = listOf("edge", "微软浏览器", "microsoft edge"),
            deepLinks = mapOf(
                "open_url" to "https://{query}"
            ),
            uiHints = "Microsoft Edge browser. Address bar accepts URLs or search queries."
        ),

        // ===========================================================
        // 4. Cross-OEM Android System Apps (auto-bound to live device)
        // ===========================================================
        EcosystemAppInfo(
            id = "settings",
            packageName = "com.android.settings",
            nameZh = "设置",
            nameEn = "Settings",
            category = "System",
            aliases = listOf("设置", "系统设置", "手机设置", "settings", "system settings"),
            deepLinks = mapOf(
                "wifi" to "android.settings.WIFI_SETTINGS",
                "bluetooth" to "android.settings.BLUETOOTH_SETTINGS",
                "display" to "android.settings.DISPLAY_SETTINGS",
                "sound" to "android.settings.SOUND_SETTINGS",
                "battery" to "android.settings.BATTERY_SAVER_SETTINGS",
                "accessibility" to "android.settings.ACCESSIBILITY_SETTINGS",
                "apps" to "android.settings.APPLICATION_SETTINGS",
                "location" to "android.settings.LOCATION_SOURCE_SETTINGS",
                "airplane" to "android.settings.AIRPLANE_MODE_SETTINGS",
                "nfc" to "android.settings.NFC_SETTINGS",
                "vpn" to "android.settings.VPN_SETTINGS",
                "storage" to "android.settings.INTERNAL_STORAGE_SETTINGS",
                "developer" to "android.settings.APPLICATION_DEVELOPMENT_SETTINGS",
                "language" to "android.settings.LOCALE_SETTINGS",
                "notifications" to "android.settings.NOTIFICATION_SETTINGS",
                "privacy" to "android.settings.PRIVACY_SETTINGS",
                "security" to "android.settings.SECURITY_SETTINGS"
            ),
            uiHints = "Open via launch_app (physical desktop icon tap, zero startActivity), then tap WLAN/Bluetooth/Display/Sound/Battery/Accessibility/Apps or use the top search box across all Android OEMs."
        ),
        EcosystemAppInfo(
            id = "camera",
            packageName = "com.android.camera",
            nameZh = "相机",
            nameEn = "Camera",
            category = "System",
            aliases = listOf("相机", "照相机", "拍照", "荣耀相机", "小米相机", "华为相机", "三星相机", "camera"),
            deepLinks = mapOf(
                "capture" to "android.media.action.STILL_IMAGE_CAMERA"
            ),
            uiHints = "System Camera (auto-bound to OEM camera package). Bottom center shutter captures photo; mode carousel switches 拍照/录像/人像/夜景 (Photo/Video/Portrait)."
        ),
        EcosystemAppInfo(
            id = "gallery",
            packageName = "com.android.gallery3d",
            nameZh = "相册 / 图库",
            nameEn = "Gallery / Photos",
            category = "System",
            aliases = listOf("图库", "相册", "照片", "小米相册", "华为图库", "荣耀图库", "三星相册", "gallery", "photos", "google photos"),
            deepLinks = mapOf(
                "open" to "android.intent.category.APP_GALLERY"
            ),
            uiHints = "System Gallery/Photos (auto-bound to OEM gallery or Google Photos). Bottom tabs: 照片/相册/发现. Require confirmation before 删除/清空回收站."
        ),
        EcosystemAppInfo(
            id = "clock",
            packageName = "com.android.deskclock",
            nameZh = "时钟",
            nameEn = "Clock",
            category = "System",
            aliases = listOf("时钟", "闹钟", "计时器", "秒表", "clock", "alarm", "timer", "stopwatch"),
            deepLinks = mapOf(
                "alarms" to "android.intent.action.SHOW_ALARMS",
                "timers" to "android.intent.action.SHOW_TIMERS"
            ),
            uiHints = "System Clock (auto-bound across OEMs). Tabs: 闹钟/世界时钟/秒表/计时器 (Alarm/Clock/Timer/Stopwatch). Tap '+' to add a new alarm."
        ),
        EcosystemAppInfo(
            id = "calculator",
            packageName = "com.android.calculator2",
            nameZh = "计算器",
            nameEn = "Calculator",
            category = "System",
            aliases = listOf("计算器", "calculator", "calc"),
            deepLinks = mapOf(
                "open" to "android.intent.category.APP_CALCULATOR"
            ),
            uiHints = "System Calculator (auto-bound across OEMs). Standard numeric keypad with digits 0-9, +, -, ×, ÷, =, and C/清空."
        ),
        EcosystemAppInfo(
            id = "calendar",
            packageName = "com.android.calendar",
            nameZh = "日历",
            nameEn = "Calendar",
            category = "System",
            aliases = listOf("日历", "日程", "calendar", "google calendar"),
            deepLinks = mapOf(
                "open" to "android.intent.category.APP_CALENDAR"
            ),
            uiHints = "System Calendar (auto-bound across OEMs). Month/week view; '+' button creates a new schedule event."
        ),
        EcosystemAppInfo(
            id = "phone",
            packageName = "com.android.dialer",
            nameZh = "电话",
            nameEn = "Phone / Dialer",
            category = "System",
            aliases = listOf("电话", "拨号", "拨号盘", "联系人", "通讯录", "phone", "dialer", "contacts"),
            deepLinks = mapOf(
                "dial" to "android.intent.action.DIAL"
            ),
            uiHints = "System Phone/Dialer (auto-bound across OEMs). Tabs: 拨号/联系人/收藏. Search bar filters contacts by name or number."
        ),
        EcosystemAppInfo(
            id = "messages",
            packageName = "com.android.mms",
            nameZh = "短信 / 信息",
            nameEn = "Messages / SMS",
            category = "System",
            aliases = listOf("短信", "信息", "messages", "messaging", "sms"),
            deepLinks = mapOf(
                "open" to "android.intent.category.APP_MESSAGING"
            ),
            uiHints = "System SMS/Messages inbox (auto-bound across OEMs). Top search finds messages; '+' starts a new SMS."
        ),
        EcosystemAppInfo(
            id = "browser",
            packageName = "com.android.browser",
            nameZh = "浏览器",
            nameEn = "Browser",
            category = "System",
            aliases = listOf(
                "浏览器", "系统浏览器", "默认浏览器", "荣耀浏览器", "小米浏览器", "华为浏览器",
                "三星浏览器", "oppo浏览器", "vivo浏览器", "browser", "honor browser",
                "mi browser", "samsung internet", "web browser"
            ),
            deepLinks = mapOf(
                "open_url" to "https://{query}",
                "open" to "android.intent.category.APP_BROWSER"
            ),
            uiHints = "Default device browser (auto-bound to HONOR/Xiaomi/Huawei/OPPO/vivo/Samsung browser or Chrome). Address/search bar opens URLs or runs web search."
        ),
        EcosystemAppInfo(
            id = "notes",
            packageName = "com.example.android.notepad",
            nameZh = "笔记 / 备忘录",
            nameEn = "Notes",
            category = "System",
            aliases = listOf(
                "备忘录", "笔记", "便签", "记事本", "荣耀笔记", "小米笔记", "华为备忘录",
                "三星笔记", "notes", "notepad", "keep", "google keep", "samsung notes"
            ),
            deepLinks = emptyMap(),
            uiHints = "System Notes/Keep (auto-bound across OEMs). '+' button creates a new note; top search finds saved notes."
        ),
        EcosystemAppInfo(
            id = "app_store",
            packageName = "com.android.vending",
            nameZh = "应用商店",
            nameEn = "App Store",
            category = "System",
            aliases = listOf(
                "应用商店", "应用市场", "软件商店", "荣耀应用市场", "小米应用商店", "华为应用市场",
                "oppo软件商店", "vivo应用商店", "三星应用商店", "app market", "app store"
            ),
            deepLinks = mapOf(
                "open" to "android.intent.category.APP_MARKET"
            ),
            uiHints = "OEM App Market / Store (auto-bound to Xiaomi/Huawei/HONOR/OPPO/vivo/Samsung store or Google Play). Splash ad often has 跳过; top search bar searches apps."
        ),
        EcosystemAppInfo(
            id = "files",
            packageName = "com.android.documentsui",
            nameZh = "文件管理",
            nameEn = "Files",
            category = "System",
            aliases = listOf("文件管理", "我的文件", "文件浏览器", "文件夹", "files", "file manager", "my files"),
            deepLinks = emptyMap(),
            uiHints = "System File Manager (auto-bound across OEMs). Require confirmation before deleting or formatting files."
        ),
        EcosystemAppInfo(
            id = "weather",
            packageName = "com.google.android.apps.weather",
            nameZh = "天气",
            nameEn = "Weather",
            category = "System",
            aliases = listOf("天气", "weather"),
            deepLinks = emptyMap(),
            uiHints = "System Weather (auto-bound across OEMs). Displays current temperature, hourly forecast, and multi-day forecast."
        ),

        // ==============================
        // 5. Global Internet Ecosystem
        // ==============================
        EcosystemAppInfo(
            id = "chrome",
            packageName = "com.android.chrome",
            nameZh = "Chrome浏览器",
            nameEn = "Chrome",
            category = "Global Browser",
            aliases = listOf("chrome", "谷歌浏览器", "google chrome", "chromium"),
            deepLinks = mapOf(
                "open_url" to "https://{query}"
            ),
            uiHints = "Top omnibox accepts URLs or search queries. Tap address bar and use input_text(submit=true)."
        ),
        EcosystemAppInfo(
            id = "google_play",
            packageName = "com.android.vending",
            nameZh = "Google Play 商店",
            nameEn = "Google Play Store",
            category = "Global Tools",
            aliases = listOf("google play", "play store", "play商店", "谷歌商店", "谷歌应用商店"),
            deepLinks = mapOf(
                "search" to "market://search?q={query}"
            ),
            uiHints = "Official Google Play Store. Top search bar searches and installs Android apps."
        ),
        EcosystemAppInfo(
            id = "youtube",
            packageName = "com.google.android.youtube",
            nameZh = "YouTube",
            nameEn = "YouTube",
            category = "Global Media",
            aliases = listOf("youtube", "yt", "油管", "优兔"),
            deepLinks = mapOf(
                "search" to "https://www.youtube.com/results?search_query={query}"
            ),
            uiHints = "Top-right magnifying glass opens search (tap -> input_text with submit=true); watch for 'Skip Ad' button on video ads."
        ),
        EcosystemAppInfo(
            id = "gmail",
            packageName = "com.google.android.gm",
            nameZh = "Gmail",
            nameEn = "Gmail",
            category = "Global Work",
            aliases = listOf("gmail", "谷歌邮箱", "google mail"),
            deepLinks = emptyMap(),
            uiHints = "Top 'Search in mail' bar filters inbox; bottom-right 'Compose' FAB drafts an email."
        ),
        EcosystemAppInfo(
            id = "google_maps",
            packageName = "com.google.android.apps.maps",
            nameZh = "谷歌地图",
            nameEn = "Google Maps",
            category = "Global Travel",
            aliases = listOf("google maps", "谷歌地图", "gmaps", "maps"),
            deepLinks = mapOf(
                "search" to "geo:0,0?q={query}",
                "navigate" to "google.navigation:q={query}"
            ),
            uiHints = "Tap 'Search here' bar at top, enter destination via input_text(submit=true), then tap Directions/Start."
        ),
        EcosystemAppInfo(
            id = "whatsapp",
            packageName = "com.whatsapp",
            nameZh = "WhatsApp",
            nameEn = "WhatsApp",
            category = "Global Social",
            aliases = listOf("whatsapp", "wa", "瓦次普"),
            deepLinks = emptyMap(),
            uiHints = "Bottom/top tabs: Chats/Updates/Communities/Calls. Top magnifying glass searches chats and contacts."
        ),
        EcosystemAppInfo(
            id = "telegram",
            packageName = "org.telegram.messenger",
            nameZh = "Telegram",
            nameEn = "Telegram",
            category = "Global Social",
            aliases = listOf("telegram", "tg", "电报", "纸飞机"),
            deepLinks = emptyMap(),
            uiHints = "Top-right magnifying glass searches contacts, channels, and messages; top-left hamburger opens drawer."
        ),
        EcosystemAppInfo(
            id = "twitter_x",
            packageName = "com.twitter.android",
            nameZh = "X / 推特",
            nameEn = "X (Twitter)",
            category = "Global Social",
            aliases = listOf("x", "twitter", "推特", "小蓝鸟"),
            deepLinks = mapOf(
                "search" to "twitter://search?query={query}"
            ),
            uiHints = "Bottom tabs: Home/Search/Grok/Communities/Notifications/Messages. Magnifying glass searches posts."
        ),
        EcosystemAppInfo(
            id = "instagram",
            packageName = "com.instagram.android",
            nameZh = "Instagram",
            nameEn = "Instagram",
            category = "Global Social",
            aliases = listOf("instagram", "ins", "ig", "照片墙"),
            deepLinks = emptyMap(),
            uiHints = "Bottom tabs: Home/Search/Create/Reels/Profile. Top-right paper plane opens DMs."
        ),
        EcosystemAppInfo(
            id = "spotify",
            packageName = "com.spotify.music",
            nameZh = "Spotify",
            nameEn = "Spotify",
            category = "Global Media",
            aliases = listOf("spotify", "声破天"),
            deepLinks = mapOf(
                "search" to "spotify:search:{query}"
            ),
            uiHints = "Bottom tabs: Home/Search/Your Library. Tap Search tab and top search bar to find songs or artists."
        ),
        EcosystemAppInfo(
            id = "github",
            packageName = "com.github.android",
            nameZh = "GitHub",
            nameEn = "GitHub",
            category = "Global Dev",
            aliases = listOf("github", "gh"),
            deepLinks = mapOf(
                "search" to "https://github.com/search?q={query}"
            ),
            uiHints = "Bottom tabs: Home/Notifications/Explore/Profile. Top magnifying glass searches repos, issues, and PRs."
        ),
        EcosystemAppInfo(
            id = "chatgpt",
            packageName = "com.openai.chatgpt",
            nameZh = "ChatGPT",
            nameEn = "ChatGPT",
            category = "AI Assistant",
            aliases = listOf("chatgpt", "gpt", "openai"),
            deepLinks = emptyMap(),
            uiHints = "Bottom 'Message' input field sends prompts; microphone/waveform icon starts voice chat."
        ),
        EcosystemAppInfo(
            id = "reddit",
            packageName = "com.reddit.frontpage",
            nameZh = "Reddit",
            nameEn = "Reddit",
            category = "Global Social",
            aliases = listOf("reddit", "红迪"),
            deepLinks = mapOf(
                "search" to "https://www.reddit.com/search/?q={query}"
            ),
            uiHints = "Top magnifying glass searches posts and subreddits; bottom tabs: Home/Communities/Create/Chat/Inbox."
        ),
        EcosystemAppInfo(
            id = "discord",
            packageName = "com.discord",
            nameZh = "Discord",
            nameEn = "Discord",
            category = "Global Social",
            aliases = listOf("discord", "dc"),
            deepLinks = emptyMap(),
            uiHints = "Left rail switches servers; channel list selects text/voice channels; bottom tabs: Servers/Messages/Notifications/You."
        ),
        EcosystemAppInfo(
            id = "slack",
            packageName = "com.Slack",
            nameZh = "Slack",
            nameEn = "Slack",
            category = "Global Work",
            aliases = listOf("slack"),
            deepLinks = emptyMap(),
            uiHints = "Bottom tabs: Home/DMs/Activity/More. Top 'Jump to...' bar switches channels and searches messages."
        ),
        EcosystemAppInfo(
            id = "notion",
            packageName = "notion.id",
            nameZh = "Notion",
            nameEn = "Notion",
            category = "Global Work",
            aliases = listOf("notion"),
            deepLinks = emptyMap(),
            uiHints = "Workspace sidebar lists pages; bottom magnifying glass searches pages and databases."
        ),
        EcosystemAppInfo(
            id = "uber",
            packageName = "com.ubercab",
            nameZh = "Uber",
            nameEn = "Uber",
            category = "Global Travel",
            aliases = listOf("uber", "优步"),
            deepLinks = emptyMap(),
            uiHints = "Tap 'Where to?' to enter destination. Require confirmation before tapping 'Confirm UberX' / booking a ride."
        ),
        EcosystemAppInfo(
            id = "amazon",
            packageName = "com.amazon.mShop.android.shopping",
            nameZh = "亚马逊",
            nameEn = "Amazon",
            category = "Global Commerce",
            aliases = listOf("amazon", "亚马逊"),
            deepLinks = mapOf(
                "search" to "https://www.amazon.com/s?k={query}"
            ),
            uiHints = "Top 'Search Amazon' bar searches products. Require confirmation before 'Buy Now' or 'Place your order'."
        ),
        EcosystemAppInfo(
            id = "paypal",
            packageName = "com.paypal.android.p2pmobile",
            nameZh = "PayPal",
            nameEn = "PayPal",
            category = "Global Finance",
            aliases = listOf("paypal", "贝宝"),
            deepLinks = emptyMap(),
            uiHints = "FINANCIAL APP: always require confirmation before sending money or completing payment.",
            isFinancialSensitive = true
        ),
        EcosystemAppInfo(
            id = "tiktok_global",
            packageName = "com.zhiliaoapp.musically",
            nameZh = "TikTok",
            nameEn = "TikTok",
            category = "Global Media",
            aliases = listOf("tiktok", "国际版抖音", "海外抖音"),
            deepLinks = emptyMap(),
            uiHints = "Vertical video feed. Swipe up for next video; top-right magnifying glass searches videos."
        )
    )
}
