package com.skydive.mobile.safety

import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.SafetyDecision
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.ecosystem.EcosystemKnowledge
import com.skydive.mobile.ecosystem.EcosystemRegistry
import com.skydive.mobile.fastpath.UiTargetMatcher
import java.util.Locale

/**
 * Bilingual (Chinese + English) Safety Gate protecting users from unintended payments,
 * transfers, order submissions, destructive deletions, uninstalls, logouts, and actions
 * inside sensitive banking or FLAG_SECURE screens.
 */
class SafetyGate(
    private val ecosystemRegistry: EcosystemRegistry = EcosystemRegistry.instance,
    private val uiTargetMatcher: UiTargetMatcher = UiTargetMatcher()
) {

    /**
     * Evaluates whether [action] triggered by [userCommand] on [snapshot] may execute automatically
     * or must pause for explicit user confirmation.
     */
    fun evaluate(
        userCommand: String,
        action: AgentAction,
        snapshot: ScreenSnapshot?
    ): SafetyDecision {
        // Explicit confirmation request always pauses for user consent
        if (action is AgentAction.NeedConfirmation) {
            return SafetyDecision(
                allowed = false,
                requiresConfirmation = true,
                reason = action.reason.ifBlank {
                    "此操作需要您的确认 / This action requires your confirmation."
                }
            )
        }

        // Passive / safe navigation / meta actions do not mutate sensitive state
        when (action) {
            is AgentAction.GlobalAction,
            is AgentAction.Wait,
            is AgentAction.Speak,
            is AgentAction.Done,
            is AgentAction.SwitchBrain -> {
                return SafetyDecision(allowed = true, requiresConfirmation = false, reason = "")
            }
            else -> Unit
        }

        // 1. Check user command for high-risk ZH/EN intent keywords
        findCommandRisk(userCommand)?.let { risk ->
            return SafetyDecision(
                allowed = false,
                requiresConfirmation = true,
                reason = "检测到高风险指令（${risk.categoryZh}：「${risk.matched}」），请确认是否执行 / High-risk command detected (${risk.categoryEn}: '${risk.matched}'). Please confirm."
            )
        }

        // 2. Check action payload / target UI nodes at tap coordinates for high-risk buttons
        findActionAndUiRisk(action, snapshot)?.let { risk ->
            return SafetyDecision(
                allowed = false,
                requiresConfirmation = true,
                reason = "目标操作涉及高风险按钮（${risk.categoryZh}：「${risk.matched}」），请确认 / Target UI control is high-risk (${risk.categoryEn}: '${risk.matched}'). Please confirm."
            )
        }

        // 3. Protect FLAG_SECURE / privacy-protected screens (passwords, OTP, banking PINs)
        if (snapshot?.isSecureScreen == true && isMutatingAction(action)) {
            return SafetyDecision(
                allowed = false,
                requiresConfirmation = true,
                reason = "当前处于安全加密页面（如密码/支付界面），自动操作已暂停，请确认 / Secure screen detected (password/payment). Please confirm before continuing."
            )
        }

        // 4. Protect financial payment activities and sensitive banking/payment apps on interactive mutations
        if (snapshot != null && isDirectUiInteraction(action)) {
            val lowerActivity = snapshot.activityName.lowercase(Locale.ROOT)
            val matchedActivityFrag = EcosystemKnowledge.financialActivityFragments
                .firstOrNull { lowerActivity.contains(it) }
            if (matchedActivityFrag != null) {
                return SafetyDecision(
                    allowed = false,
                    requiresConfirmation = true,
                    reason = "检测到金融/支付页面（${snapshot.activityName}），请确认操作 / Financial or checkout screen detected (${snapshot.activityName}). Please confirm."
                )
            }

            if (ecosystemRegistry.isFinancialPackage(snapshot.packageName)) {
                val app = ecosystemRegistry.findByPackage(snapshot.packageName)
                val appLabel = app?.let { "${it.nameZh}/${it.nameEn}" } ?: snapshot.packageName
                return SafetyDecision(
                    allowed = false,
                    requiresConfirmation = true,
                    reason = "当前位于金融敏感应用（$appLabel），交互操作需人工确认 / Active app ($appLabel) is financially sensitive. Please confirm."
                )
            }
        }

        return SafetyDecision(allowed = true, requiresConfirmation = false, reason = "")
    }

    /**
     * Quick command-only risk inspection useful for pre-flight guards before planning.
     */
    fun evaluateCommand(userCommand: String): SafetyDecision {
        findCommandRisk(userCommand)?.let { risk ->
            return SafetyDecision(
                allowed = false,
                requiresConfirmation = true,
                reason = "检测到高风险指令（${risk.categoryZh}：「${risk.matched}」），请确认是否执行 / High-risk command detected (${risk.categoryEn}: '${risk.matched}'). Please confirm."
            )
        }
        return SafetyDecision(allowed = true, requiresConfirmation = false, reason = "")
    }

    private fun isMutatingAction(action: AgentAction): Boolean = when (action) {
        is AgentAction.Tap,
        is AgentAction.LongPress,
        is AgentAction.InputText,
        is AgentAction.Swipe,
        is AgentAction.OpenDeepLink -> true
        else -> false
    }

    private fun isDirectUiInteraction(action: AgentAction): Boolean = when (action) {
        is AgentAction.Tap,
        is AgentAction.LongPress,
        is AgentAction.InputText -> true
        else -> false
    }

    private fun findCommandRisk(rawCommand: String): RiskHit? {
        val cleaned = sanitizeBenignAppNames(rawCommand)
        return matchRiskRules(cleaned, COMMAND_RISK_RULES)
    }

    private fun findActionAndUiRisk(action: AgentAction, snapshot: ScreenSnapshot?): RiskHit? {
        val textsToInspect = ArrayList<String>(8)

        when (action) {
            is AgentAction.Tap -> {
                if (action.label.isNotBlank()) textsToInspect.add(action.label)
                for (node in uiTargetMatcher.findNodesAtPoint(action.x, action.y, snapshot)) {
                    if (node.text.isNotBlank()) textsToInspect.add(node.text)
                    if (node.contentDesc.isNotBlank()) textsToInspect.add(node.contentDesc)
                }
            }
            is AgentAction.LongPress -> {
                if (action.label.isNotBlank()) textsToInspect.add(action.label)
                for (node in uiTargetMatcher.findNodesAtPoint(action.x, action.y, snapshot)) {
                    if (node.text.isNotBlank()) textsToInspect.add(node.text)
                    if (node.contentDesc.isNotBlank()) textsToInspect.add(node.contentDesc)
                }
            }
            is AgentAction.InputText -> {
                val targetNode = action.targetNodeIndex?.let { idx ->
                    snapshot?.nodes?.firstOrNull { it.index == idx }
                }
                if (targetNode != null) {
                    if (targetNode.text.isNotBlank()) textsToInspect.add(targetNode.text)
                    if (targetNode.contentDesc.isNotBlank()) textsToInspect.add(targetNode.contentDesc)
                    if (targetNode.viewId.isNotBlank()) textsToInspect.add(targetNode.viewId)
                }
            }
            is AgentAction.OpenDeepLink -> {
                if (action.uri.contains("appId=20000116", ignoreCase = true)) {
                    return RiskHit("转账/支付", "Transfer/Payment", "Alipay Transfer DeepLink")
                }
                // Check deep-link label only for transfer/pay execution (allow benign scan shortcuts)
                val sanitizedLabel = sanitizeBenignAppNames(action.label)
                matchRiskRules(sanitizedLabel, DEEPLINK_RISK_RULES)?.let { return it }
            }
            else -> Unit
        }

        for (candidate in textsToInspect) {
            val sanitized = sanitizeBenignAppNames(candidate)
            matchRiskRules(sanitized, UI_BUTTON_RISK_RULES)?.let { return it }
        }
        return null
    }

    /**
     * Strips benign app brand names and QR/scanner display phrases (e.g. "支付宝", "付款码",
     * "收款码", "收付款", "扫一扫", "pay code") before keyword matching so simply launching
     * Alipay or showing a QR code / scanner is not falsely flagged by the substring "支付"/"付款"/"pay".
     */
    private fun sanitizeBenignAppNames(text: String): String {
        return text
            .replace("支付宝", " ")
            .replace("微信支付分", " ")
            .replace("付款码", " ")
            .replace("收付款", " ")
            .replace("收款码", " ")
            .replace("乘车码", " ")
            .replace("扫一扫", " ")
            .replace(Regex("\\balipay\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\bpaypal\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\bunionpay\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b(?:pay(?:ment)?\\s*(?:qr\\s*)?code|receive\\s*(?:qr\\s*)?code|scan\\s*qr)\\b", RegexOption.IGNORE_CASE), " ")
    }

    private fun matchRiskRules(text: String, rules: List<RiskRule>): RiskHit? {
        if (text.isBlank()) return null
        val lower = text.lowercase(Locale.ROOT)
        for (rule in rules) {
            val m = rule.pattern.find(lower)
            if (m != null) {
                return RiskHit(
                    categoryZh = rule.categoryZh,
                    categoryEn = rule.categoryEn,
                    matched = m.value.trim()
                )
            }
        }
        return null
    }

    private data class RiskRule(
        val categoryZh: String,
        val categoryEn: String,
        val pattern: Regex
    )

    private data class RiskHit(
        val categoryZh: String,
        val categoryEn: String,
        val matched: String
    )

    companion object {
        private val COMMAND_RISK_RULES = listOf(
            RiskRule(
                categoryZh = "支付/转账",
                categoryEn = "Payment/Transfer",
                pattern = Regex(
                    "(?:确认支付|立即支付|去支付|马上支付|免密支付|一键支付|指纹支付|人脸支付|确认付款|立即付款|去付款|付款|支付|买单|结账|去结算|立即结算|提交订单|确认下单|立即购买|确认购买|发红包|塞钱进红包|转账|确认转账|汇款|打钱|提现|充值|还款|缴费|" +
                        "\\bpay\\s+now\\b|\\bconfirm\\s+payment\\b|\\bcomplete\\s+payment\\b|\\bmake\\s+(?:a\\s+)?payment\\b|\\bsubmit\\s+order\\b|\\bplace\\s+(?:your\\s+)?order\\b|\\bbuy\\s+now\\b|\\bcheckout\\b|\\bcheck\\s+out\\b|\\bsend\\s+money\\b|\\btransfer\\s+(?:money|funds)\\b|\\bwire\\s+transfer\\b|\\bwithdraw\\b|\\bred\\s+packet\\b)"
                )
            ),
            RiskRule(
                categoryZh = "删除/格式化/卸载",
                categoryEn = "Destructive Delete/Wipe",
                pattern = Regex(
                    "(?:彻底删除|永久删除|全部删除|批量删除|确认删除|删除|清空数据|清空全部|清空回收站|清空聊天|清空|卸载|格式化|恢复出厂|清除所有数据|注销账号|注销账户|销毁|" +
                        "\\bdelete\\b|\\berase\\b|\\buninstall\\b|\\bfactory\\s+reset\\b|\\bformat\\b|\\bwipe\\b|\\bclear\\s+all\\s+data\\b|\\bremove\\s+all\\b|\\bdelete\\s+account\\b|\\bclose\\s+account\\b)"
                )
            ),
            RiskRule(
                categoryZh = "账号安全/登出",
                categoryEn = "Account/Logout",
                pattern = Regex(
                    "(?:退出登录|退出账号|登出|修改密码|重置密码|解绑银行卡|解除绑定|" +
                        "\\blog\\s*out\\b|\\bsign\\s*out\\b|\\bchange\\s+password\\b|\\breset\\s+password\\b|\\bunlink\\s+card\\b)"
                )
            )
        )

        private val UI_BUTTON_RISK_RULES = listOf(
            RiskRule(
                categoryZh = "支付/下单",
                categoryEn = "Payment/Order",
                pattern = Regex(
                    "(?:确认支付|立即支付|去支付|付款|立即付款|确认付款|免密支付|支付|去结算|立即结算|提交订单|确认下单|立即购买|确认购买|发红包|塞钱进红包|转账|确认转账|立即转账|提现|确认提现|立即充值|还款|买单|结账|" +
                        "\\bpay\\b|\\bpay\\s+now\\b|\\bconfirm\\s+pay(?:ment)?\\b|\\bcheckout\\b|\\bplace\\s+order\\b|\\bsubmit\\s+order\\b|\\bbuy\\s+now\\b|\\btransfer\\b|\\bsend\\s+money\\b|\\bwithdraw\\b|\\bpurchase\\b)"
                )
            ),
            RiskRule(
                categoryZh = "删除/卸载/重置",
                categoryEn = "Delete/Reset",
                pattern = Regex(
                    "(?:删除|彻底删除|永久删除|确认删除|清空|卸载|格式化|恢复出厂|清除数据|注销|" +
                        "\\bdelete\\b|\\bdelete\\s+all\\b|\\bconfirm\\s+delete\\b|\\berase\\b|\\buninstall\\b|\\bformat\\b|\\bfactory\\s+reset\\b|\\bwipe\\b|\\bclear\\s+data\\b)"
                )
            ),
            RiskRule(
                categoryZh = "账号安全/登出",
                categoryEn = "Account/Logout",
                pattern = Regex(
                    "(?:退出登录|退出当前账号|登出|注销账号|修改密码|重置密码|解绑|" +
                        "\\blog\\s*out\\b|\\bsign\\s*out\\b|\\bdelete\\s+account\\b|\\breset\\s+password\\b)"
                )
            )
        )

        private val DEEPLINK_RISK_RULES = listOf(
            RiskRule(
                categoryZh = "转账/付款",
                categoryEn = "Transfer/Payment",
                pattern = Regex("(?:转账|确认支付|立即支付|\\btransfer\\b|\\bconfirm\\s+payment\\b)")
            )
        )
    }
}
