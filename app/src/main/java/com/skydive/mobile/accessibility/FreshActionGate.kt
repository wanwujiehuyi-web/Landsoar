package com.skydive.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import com.skydive.mobile.core.AgentAction
import kotlinx.coroutines.delay

/**
 * Action Freshness Gate: right before executing any coordinate-based gesture (Tap, LongPress, Swipe),
 * verifies that the current screen structural hash still matches expectedScreenHash.
 * Prevents stale blind taps when a popup, ad, or page transition appeared between planning and execution.
 */
class FreshActionGate(
    private val nodeTreeExtractor: NodeTreeExtractor
) {

    companion object {
        private const val EMPTY_WINDOW_RETRY_DELAY_MS = 40L
    }

    suspend fun verifyBeforeAction(
        service: AccessibilityService,
        action: AgentAction,
        expectedScreenHash: String?,
        lastEventPackage: String = ""
    ): Result<Unit> {
        if (expectedScreenHash.isNullOrBlank()) {
            return Result.success(Unit)
        }

        val isCoordinateAction = when (action) {
            is AgentAction.Tap,
            is AgentAction.LongPress,
            is AgentAction.Swipe -> true
            else -> false
        }
        if (!isCoordinateAction) {
            return Result.success(Unit)
        }

        var (actualPkg, actualHash) = nodeTreeExtractor.computeQuickState(service, lastEventPackage)
        // Brief single retry if active window was transiently empty mid-transition
        if (actualPkg.isEmpty() && actualHash != expectedScreenHash) {
            delay(EMPTY_WINDOW_RETRY_DELAY_MS)
            val retried = nodeTreeExtractor.computeQuickState(service, lastEventPackage)
            actualPkg = retried.first
            actualHash = retried.second
        }

        return if (actualHash == expectedScreenHash) {
            Result.success(Unit)
        } else {
            Result.failure(
                IllegalStateException(
                    "stale_screen: screen changed before action " +
                        "(expected=$expectedScreenHash, actual=$actualHash, pkg=$actualPkg)"
                )
            )
        }
    }
}
