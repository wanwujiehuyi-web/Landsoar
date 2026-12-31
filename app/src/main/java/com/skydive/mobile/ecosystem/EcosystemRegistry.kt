package com.skydive.mobile.ecosystem

import com.skydive.mobile.core.EcosystemAppInfo
import com.skydive.mobile.fastpath.AppAliasIndex

/**
 * Live Chinese & Global Internet Ecosystem Registry.
 *
 * Merges the curated [EcosystemKnowledge] catalog with real apps discovered on the device
 * via `PackageManager` (`refreshInstalledApps`), resolving OEM package variants (such as
 * HONOR MagicOS system packages) and producing compact, high-signal context hints for the LLM Brain.
 */
class EcosystemRegistry(
    private val baseCatalog: List<EcosystemAppInfo> = EcosystemKnowledge.apps
) {

    @Volatile
    private var installedPackagesMap: Map<String, String> = emptyMap()

    @Volatile
    private var resolvedCuratedApps: List<EcosystemAppInfo> = baseCatalog

    @Volatile
    private var dynamicInstalledApps: List<EcosystemAppInfo> = emptyList()

    private val aliasIndex = AppAliasIndex()

    init {
        aliasIndex.rebuild(resolvedCuratedApps, emptyList())
        if (defaultInstance == null) {
            defaultInstance = this
        }
    }

    /**
     * Merges live installed device apps (`Pair(packageName, displayLabel)`) into the registry.
     * Safe to call repeatedly from any thread.
     */
    fun refreshInstalledApps(installed: List<Pair<String, String>>) {
        val pkgToLabel = LinkedHashMap<String, String>(installed.size)
        for ((first, second) in installed) {
            val f = first.trim()
            val s = second.trim()
            if (f.isEmpty() && s.isEmpty()) continue
            val (pkg, label) = if (!looksLikePackageName(f) && looksLikePackageName(s)) {
                s to f
            } else {
                f to s
            }
            if (pkg.isNotEmpty()) {
                pkgToLabel[pkg] = label.ifEmpty { pkg }
            }
        }

        // Dynamically bind each canonical system app (Browser/Camera/Gallery/Clock/Calendar/Calculator/
        // Notes/Files/Store/Dialer/SMS/Weather) to whichever OEM package is actually installed on this device.
        val nonSystemCuratedPackages = baseCatalog
            .filter { it.id !in EcosystemKnowledge.systemPackageFallbacks }
            .mapTo(HashSet()) { it.packageName }

        val updatedCurated = baseCatalog.map { app ->
            val fallbacks = EcosystemKnowledge.systemPackageFallbacks[app.id]
            val resolvedPkg = if (!fallbacks.isNullOrEmpty()) {
                // 1. Prefer the highest-priority vendor package actually installed on the device
                fallbacks.firstOrNull { pkgToLabel.containsKey(it) }
                    ?: app.packageName.takeIf { pkgToLabel.containsKey(it) }
                    // 2. Exotic-ROM fallback: match any unclaimed installed package whose exact launcher label matches an alias
                    ?: findSystemPackageByExactLabel(app, pkgToLabel, nonSystemCuratedPackages)
                    ?: app.packageName
            } else {
                app.packageName
            }

            val installedLabel = pkgToLabel[resolvedPkg]
            val mergedAliases = if (
                installedLabel != null &&
                installedLabel != resolvedPkg &&
                app.aliases.none { it.equals(installedLabel, ignoreCase = true) }
            ) {
                app.aliases + installedLabel
            } else {
                app.aliases
            }

            if (resolvedPkg == app.packageName && mergedAliases === app.aliases) {
                app
            } else {
                app.copy(packageName = resolvedPkg, aliases = mergedAliases)
            }
        }

        val knownPackages = updatedCurated.mapTo(HashSet(updatedCurated.size * 2)) { it.packageName }
        val extras = ArrayList<EcosystemAppInfo>()
        for ((pkg, label) in pkgToLabel) {
            if (pkg in knownPackages) continue
            // Skip headless internal Android packages with no human-readable label
            if (label.isBlank() || label == pkg) continue
            extras.add(
                EcosystemAppInfo(
                    id = "installed_$pkg",
                    packageName = pkg,
                    nameZh = label,
                    nameEn = label,
                    category = "Device Installed",
                    aliases = listOf(label),
                    deepLinks = emptyMap(),
                    uiHints = "Installed app on device ($label / $pkg).",
                    isFinancialSensitive = isLikelyFinancialPackage(pkg, label)
                )
            )
        }

        installedPackagesMap = pkgToLabel
        resolvedCuratedApps = updatedCurated
        dynamicInstalledApps = extras
        aliasIndex.rebuild(updatedCurated, extras)
    }

    /**
     * Finds the best matching app across Chinese/English names, slang aliases,
     * package names, and live installed app labels.
     */
    fun findApp(query: String): EcosystemAppInfo? {
        return aliasIndex.lookup(query, installedPackagesMap.keys)
    }

    fun findByPackage(packageName: String): EcosystemAppInfo? {
        return aliasIndex.findByPackage(packageName)
    }

    fun isInstalled(packageName: String): Boolean {
        return installedPackagesMap.containsKey(packageName)
    }

    fun getInstalledPackages(): Set<String> = installedPackagesMap.keys

    /**
     * Returns installed apps present on this device (curated ecosystem apps first,
     * followed by additional user-facing installed apps).
     */
    fun getInstalledEcosystemApps(): List<EcosystemAppInfo> {
        val installed = installedPackagesMap.keys
        val installedCurated = resolvedCuratedApps.filter { it.packageName in installed }
        return installedCurated + dynamicInstalledApps
    }

    /**
     * Returns the full curated Chinese & Global ecosystem catalog (with package names
     * adapted to the live device when installed).
     */
    fun getAllKnownApps(): List<EcosystemAppInfo> = resolvedCuratedApps

    /**
     * Searches curated & installed apps for UI filtering (EcosystemCatalogScreen).
     */
    fun searchApps(query: String): List<EcosystemAppInfo> {
        val q = AppAliasIndex.normalizeCompact(query)
        val combined = resolvedCuratedApps + dynamicInstalledApps
        if (q.isEmpty()) return resolvedCuratedApps
        return combined.filter { app ->
            AppAliasIndex.normalizeCompact(app.nameZh).contains(q) ||
                AppAliasIndex.normalizeCompact(app.nameEn).contains(q) ||
                AppAliasIndex.normalizeCompact(app.category).contains(q) ||
                app.packageName.lowercase().contains(q) ||
                app.aliases.any { AppAliasIndex.normalizeCompact(it).contains(q) }
        }
    }

    fun isFinancialPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        findByPackage(packageName)?.let { return it.isFinancialSensitive }
        return isLikelyFinancialPackage(packageName, "")
    }

    /**
     * Returns true if [text] mentions any curated app name/alias (used by L1 to detect
     * app-plus-goal phrases like "淘宝选购一支笔" that should escalate to the LLM Brain).
     */
    fun containsKnownAppMention(text: String): Boolean {
        if (text.isBlank()) return false
        return aliasIndex.findMentionedApps(text, installedPackagesMap.keys, limit = 1).isNotEmpty()
    }

    /**
     * Returns the dynamically bound installed browser package for this device
     * (Xiaomi/Huawei/HONOR/OPPO/vivo/Samsung/Pixel Chrome/Edge/Quark), falling back to Chrome.
     */
    fun getPreferredBrowserPackage(): String {
        val candidates = listOfNotNull(
            resolvedCuratedApps.firstOrNull { it.id == "browser" }?.packageName,
            "com.android.chrome",
            "com.microsoft.emmx",
            "com.quark.browser"
        )
        return candidates.firstOrNull { isInstalled(it) }
            ?: candidates.firstOrNull()
            ?: "com.android.chrome"
    }

    /**
     * Detects the Android OEM ecosystem from installed packages so the LLM Brain understands
     * device-specific system UI patterns (HyperOS, HarmonyOS, MagicOS, ColorOS, OriginOS, One UI, AOSP/Pixel).
     */
    fun detectVendorEcosystem(): String {
        val pkgs = installedPackagesMap.keys
        if (pkgs.isEmpty()) return "Android"
        return when {
            pkgs.any { it.startsWith("com.hihonor.") || it == "com.honor.browser" } -> "HONOR MagicOS"
            pkgs.any { it.startsWith("com.miui.") || it.startsWith("com.xiaomi.") } -> "Xiaomi HyperOS / MIUI"
            pkgs.any { it.startsWith("com.huawei.") } -> "Huawei HarmonyOS / EMUI"
            pkgs.any { it.startsWith("com.coloros.") || it.startsWith("com.oplus.") || it.startsWith("com.heytap.") } -> "OPPO / OnePlus ColorOS"
            pkgs.any { it.startsWith("com.vivo.") || it.startsWith("com.bbk.") || it == "com.android.BBKClock" } -> "vivo / iQOO OriginOS"
            pkgs.any { it.startsWith("com.sec.android.") || it.startsWith("com.samsung.android.") } -> "Samsung One UI"
            pkgs.any { it.startsWith("com.google.android.GoogleCamera") || it.startsWith("com.google.android.apps.nbu.files") } -> "Google Pixel / Android"
            else -> "Android"
        }
    }

    /**
     * Produces a concise, high-signal ecosystem context block for injection into the LLM Brain prompt.
     * Helps the Brain recognize app package names, deep links, UI layout conventions, and popups.
     */
    fun buildContextHintsForBrain(foregroundPackage: String, userCommand: String): String {
        val sb = StringBuilder(512)
        val vendor = detectVendorEcosystem()
        if (vendor != "Android") {
            sb.append("Device Ecosystem: ").append(vendor).append('\n')
        }
        val fgApp = findByPackage(foregroundPackage)
        if (fgApp != null) {
            sb.append("Foreground App: ")
                .append(fgApp.nameZh).append(" / ").append(fgApp.nameEn)
                .append(" (").append(fgApp.packageName).append(")")
            if (fgApp.isFinancialSensitive) {
                sb.append(" [FINANCIAL_SENSITIVE]")
            }
            sb.append("\nUI Hints: ").append(fgApp.uiHints).append('\n')
        } else if (foregroundPackage.isNotBlank()) {
            val installedLabel = installedPackagesMap[foregroundPackage]
            sb.append("Foreground Package: ").append(foregroundPackage)
            if (installedLabel != null && installedLabel != foregroundPackage) {
                sb.append(" (").append(installedLabel).append(')')
            }
            sb.append('\n')
        }

        val mentioned = aliasIndex.findMentionedApps(userCommand, installedPackagesMap.keys, limit = 3)
            .filter { it.packageName != foregroundPackage }
        if (mentioned.isNotEmpty()) {
            sb.append("Referenced Apps (open via launch_app ONLY, never open_deep_link):\n")
            for (app in mentioned) {
                val installedTag = if (isInstalled(app.packageName)) "installed" else "catalog"
                sb.append("- ").append(app.nameZh).append('/').append(app.nameEn)
                    .append(" pkg=").append(app.packageName)
                    .append(" [").append(installedTag).append(']')
                    .append(" | ").append(app.uiHints).append('\n')
            }
        }

        sb.append("Human-Hand Operation: Use launch_app (physical desktop icon tap, zero OS jump popups). Inside apps, dismiss splash ads/popups by tapping 跳过/跳过广告/关闭/我知道了/以后再说/Skip/Dismiss, then tap search box, input_text(submit=true), scroll, and tap results.")
        return sb.toString().trim()
    }

    private fun findSystemPackageByExactLabel(
        app: EcosystemAppInfo,
        pkgToLabel: Map<String, String>,
        reservedNonSystemPackages: Set<String>
    ): String? {
        val aliasNorms = (listOf(app.nameZh, app.nameEn) + app.aliases)
            .map { AppAliasIndex.normalizeCompact(it) }
            .filter { it.length >= 2 }
            .toSet()
        for ((pkg, label) in pkgToLabel) {
            if (pkg in reservedNonSystemPackages) continue
            val normLabel = AppAliasIndex.normalizeCompact(label)
            if (normLabel.isNotEmpty() && normLabel in aliasNorms) {
                return pkg
            }
        }
        return null
    }

    private fun looksLikePackageName(value: String): Boolean {
        if (!value.contains('.') || value.contains(' ')) return false
        return value.all { it.isLetterOrDigit() || it == '.' || it == '_' }
    }

    private fun isLikelyFinancialPackage(pkg: String, label: String): Boolean {
        val lowerPkg = pkg.lowercase()
        val lowerLabel = label.lowercase()
        return lowerPkg.contains("alipay") ||
            lowerPkg.contains("unionpay") ||
            lowerPkg.contains("paypal") ||
            lowerPkg.contains("bank") ||
            lowerPkg.contains("wallet") ||
            lowerLabel.contains("银行") ||
            lowerLabel.contains("支付") ||
            lowerLabel.contains("钱包") ||
            lowerLabel.contains("bank")
    }

    companion object {
        @Volatile
        private var defaultInstance: EcosystemRegistry? = null

        val instance: EcosystemRegistry
            get() = defaultInstance ?: synchronized(this) {
                defaultInstance ?: EcosystemRegistry().also { defaultInstance = it }
            }

        fun setInstance(registry: EcosystemRegistry) {
            defaultInstance = registry
        }
    }
}
