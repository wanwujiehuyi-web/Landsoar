package com.skydive.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import com.skydive.mobile.core.UiNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Three-tier native bilingual (Chinese + English + Emoji) text input engine across Android 11–16 (API 30–36).
 * Zero ADBKeyboard dependency; zero permanent clipboard corruption.
 *
 * - Tier 1 (API 33–36 primary, isolated in Api33ImeHelper so API 30–32 ART never loads missing classes):
 *   AccessibilityService.getInputMethod().currentInputConnection.commitText(text, 1, null) + performEditorAction
 * - Tier 2 (API 30–36): AccessibilityNodeInfo.ACTION_SET_TEXT + ACTION_IME_ENTER
 * - Tier 3 fallback (API 30–36): Clipboard backup -> ACTION_PASTE -> NonCancellable restore after 150ms
 */
class NativeImeInput {

    companion object {
        private const val IME_FOCUS_SETTLE_MS = 140L
        private const val SUBMIT_DELAY_MS = 75L
        private const val CLIPBOARD_RESTORE_DELAY_MS = 150L
        private const val MAX_SEARCH_VISITED = 400
    }

    suspend fun inputText(
        service: AccessibilityService,
        text: String,
        submit: Boolean,
        targetNodeHint: UiNode?,
        gestureExecutor: GestureExecutor
    ): Result<String> {
        val targetFocused = ensureInputFieldFocused(service, targetNodeHint, gestureExecutor)

        // Tier 1: API 33–36 native Accessibility InputMethod (best for ZH + EN + Emoji, zero clipboard touch)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val tier1 = tryTier1AccessibilityIme(service, text, submit)
            if (tier1.isSuccess) return tier1
        }

        // Tier 2: AccessibilityNodeInfo.ACTION_SET_TEXT (primary path on API 30–32 & fallback on API 33–36)
        val tier2 = tryTier2SetText(service, text, submit, targetNodeHint)
        if (tier2.isSuccess) return tier2

        // Tier 3: Clipboard backup -> ACTION_PASTE -> guaranteed restore after 150ms
        val tier3 = tryTier3ClipboardPaste(service, text, submit, targetNodeHint)
        if (tier3.isSuccess) return tier3

        return Result.failure(
            IllegalStateException(
                "input_text failed across all 3 tiers (api=${Build.VERSION.SDK_INT}, targetFocused=$targetFocused, len=${text.length})"
            )
        )
    }

    private suspend fun ensureInputFieldFocused(
        service: AccessibilityService,
        targetNodeHint: UiNode?,
        gestureExecutor: GestureExecutor
    ): Boolean {
        val currentFocus = findFocusedEditableNode(service)
        if (currentFocus != null) {
            val matchesTarget = targetNodeHint == null || nodeMatchesHint(currentFocus, targetNodeHint)
            safeRecycle(currentFocus)
            if (matchesTarget) return true
        }

        val liveTarget = findBestEditableNode(service, targetNodeHint)
        if (liveTarget != null) {
            val focused = runCatching {
                val f = liveTarget.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val c = liveTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                f || c
            }.getOrDefault(false)
            val rect = Rect()
            liveTarget.getBoundsInScreen(rect)
            safeRecycle(liveTarget)

            if (focused) {
                delay(IME_FOCUS_SETTLE_MS)
                return true
            }
            if (!rect.isEmpty) {
                gestureExecutor.tap(service, rect.centerX(), rect.centerY(), "focus_input")
                delay(IME_FOCUS_SETTLE_MS)
                return true
            }
        } else if (targetNodeHint != null) {
            gestureExecutor.tap(
                service,
                targetNodeHint.bounds.centerX,
                targetNodeHint.bounds.centerY,
                "focus_input_hint"
            )
            delay(IME_FOCUS_SETTLE_MS)
            return true
        }
        return false
    }

    private suspend fun tryTier1AccessibilityIme(
        service: AccessibilityService,
        text: String,
        submit: Boolean
    ): Result<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return Result.failure(UnsupportedOperationException("API < 33"))
        }

        val commitOutcome = Api33ImeHelper.commitText(service, text)
        if (commitOutcome.isFailure) {
            return commitOutcome
        }

        if (submit) {
            delay(SUBMIT_DELAY_MS)
            val hadExplicitAction = Api33ImeHelper.performEditorSubmit(service)
            if (!hadExplicitAction) {
                performImeEnterOnFocusedNode(service)
            }
        }

        return Result.success("ime_tier1_commit(len=${text.length},submit=$submit)")
    }

    private suspend fun tryTier2SetText(
        service: AccessibilityService,
        text: String,
        submit: Boolean,
        targetNodeHint: UiNode?
    ): Result<String> {
        val node = findBestEditableNode(service, targetNodeHint)
            ?: return Result.failure(IllegalStateException("No editable node found for ACTION_SET_TEXT"))

        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = runCatching {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)

            if (!ok) {
                return Result.failure(IllegalStateException("ACTION_SET_TEXT returned false"))
            }

            if (submit) {
                delay(SUBMIT_DELAY_MS)
                val entered = runCatching {
                    node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }.getOrDefault(false)
                if (!entered && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Api33ImeHelper.performEditorSubmit(service)
                }
            }
            Result.success("ime_tier2_set_text(len=${text.length},submit=$submit)")
        } finally {
            safeRecycle(node)
        }
    }

    private suspend fun tryTier3ClipboardPaste(
        service: AccessibilityService,
        text: String,
        submit: Boolean,
        targetNodeHint: UiNode?
    ): Result<String> {
        val node = findBestEditableNode(service, targetNodeHint)
            ?: return Result.failure(IllegalStateException("No editable node found for ACTION_PASTE"))

        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: run {
                safeRecycle(node)
                return Result.failure(IllegalStateException("ClipboardManager unavailable"))
            }

        return try {
            val previousClip = withContext(Dispatchers.Main) {
                cloneClipData(runCatching { clipboard.primaryClip }.getOrNull())
            }

            var pasted = false
            try {
                withContext(Dispatchers.Main) {
                    runCatching {
                        clipboard.setPrimaryClip(ClipData.newPlainText("landsoar_input", text))
                    }
                }
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                pasted = runCatching {
                    node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                }.getOrDefault(false)

                delay(CLIPBOARD_RESTORE_DELAY_MS)
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    runCatching {
                        if (previousClip != null) {
                            clipboard.setPrimaryClip(previousClip)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            clipboard.clearPrimaryClip()
                        } else {
                            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                    }
                }
            }

            if (!pasted) {
                return Result.failure(IllegalStateException("ACTION_PASTE returned false"))
            }

            if (submit) {
                delay(SUBMIT_DELAY_MS)
                runCatching {
                    node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
            }
            Result.success("ime_tier3_clipboard_paste(len=${text.length},submit=$submit)")
        } finally {
            safeRecycle(node)
        }
    }

    private fun performImeEnterOnFocusedNode(service: AccessibilityService) {
        val focused = findFocusedEditableNode(service) ?: return
        try {
            runCatching {
                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        } finally {
            safeRecycle(focused)
        }
    }

    private fun findFocusedEditableNode(service: AccessibilityService): AccessibilityNodeInfo? {
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
        val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        safeRecycle(root)
        if (focused != null && isEditableNode(focused)) {
            return focused
        }
        if (focused != null) safeRecycle(focused)
        return null
    }

    private fun findBestEditableNode(
        service: AccessibilityService,
        hint: UiNode?
    ): AccessibilityNodeInfo? {
        if (hint != null) {
            val matched = searchLiveNode(service) { node ->
                node.isVisibleToUser && nodeMatchesHint(node, hint)
            }
            if (matched != null) return matched
        }

        findFocusedEditableNode(service)?.let { return it }

        return searchLiveNode(service) { node ->
            node.isVisibleToUser && isEditableNode(node)
        }
    }

    private fun searchLiveNode(
        service: AccessibilityService,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val roots = ArrayList<AccessibilityNodeInfo>(3)
        runCatching { service.rootInActiveWindow }.getOrNull()?.let { root ->
            if (root.contentDescription?.toString() != NodeTreeExtractor.OWN_OVERLAY_TAG) {
                roots.add(root)
            } else {
                safeRecycle(root)
            }
        }
        runCatching { service.windows }.getOrNull().orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .forEach { win ->
                val r = runCatching { win.root }.getOrNull()
                if (r != null) {
                    if (r.contentDescription?.toString() != NodeTreeExtractor.OWN_OVERLAY_TAG) {
                        roots.add(r)
                    } else {
                        safeRecycle(r)
                    }
                }
            }

        var match: AccessibilityNodeInfo? = null
        var visited = 0

        for (root in roots) {
            if (match != null) {
                safeRecycle(root)
                continue
            }
            val queue = ArrayDeque<AccessibilityNodeInfo>(32)
            queue.addLast(root)
            while (queue.isNotEmpty() && visited < MAX_SEARCH_VISITED) {
                val curr = queue.removeFirst()
                visited++
                if (predicate(curr)) {
                    match = curr
                    break
                }
                val count = curr.childCount
                for (i in 0 until count) {
                    val child = runCatching { curr.getChild(i) }.getOrNull() ?: continue
                    queue.addLast(child)
                }
                safeRecycle(curr)
            }
            while (queue.isNotEmpty()) {
                safeRecycle(queue.removeFirst())
            }
        }
        return match
    }

    private fun nodeMatchesHint(node: AccessibilityNodeInfo, hint: UiNode): Boolean {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val boundsClose = abs(rect.left - hint.bounds.left) <= 24 &&
            abs(rect.top - hint.bounds.top) <= 24 &&
            abs(rect.right - hint.bounds.right) <= 24 &&
            abs(rect.bottom - hint.bounds.bottom) <= 24

        if (boundsClose && (isEditableNode(node) || !hint.editable)) {
            return true
        }
        val resId = node.viewIdResourceName.orEmpty()
        if (hint.viewId.isNotEmpty() && resId == hint.viewId && isEditableNode(node)) {
            return true
        }
        return false
    }

    private fun isEditableNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isEditable) return true
        val cls = node.className?.toString().orEmpty()
        return cls.contains("EditText", ignoreCase = true) ||
            cls.contains("AutoCompleteTextView", ignoreCase = true)
    }

    private fun cloneClipData(clip: ClipData?): ClipData? {
        if (clip == null || clip.itemCount == 0) return null
        return runCatching {
            val desc = ClipDescription(clip.description)
            val first = clip.getItemAt(0)
            val copy = ClipData(desc, ClipData.Item(first.text, first.htmlText, first.intent, first.uri))
            for (i in 1 until clip.itemCount) {
                val item = clip.getItemAt(i)
                copy.addItem(ClipData.Item(item.text, item.htmlText, item.intent, item.uri))
            }
            copy
        }.getOrNull()
    }

    private fun safeRecycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }

    /**
     * Isolated API 33+ helper class so Android 11–12 (API 30–32) ART never verifies or resolves
     * android.accessibilityservice.InputMethod or AccessibilityInputConnection.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33ImeHelper {
        fun commitText(service: AccessibilityService, text: String): Result<String> {
            val im = runCatching { service.inputMethod }.getOrNull()
                ?: return Result.failure(IllegalStateException("Accessibility InputMethod unavailable"))
            val conn = runCatching { im.currentInputConnection }.getOrNull()
                ?: return Result.failure(IllegalStateException("No active AccessibilityInputConnection"))
            return runCatching {
                conn.commitText(text, 1, null)
                "committed"
            }
        }

        /**
         * Runs the editor's requested IME action (Search / Send / Go / Done / Next).
         * Returns true if the editor declared an explicit IME action, false if it fell back to default Search.
         */
        fun performEditorSubmit(service: AccessibilityService): Boolean {
            val im = runCatching { service.inputMethod }.getOrNull() ?: return false
            val conn = runCatching { im.currentInputConnection }.getOrNull() ?: return false
            val editorInfo = runCatching { im.currentInputEditorInfo }.getOrNull()
            val imeAction = (editorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
            val hasExplicit = when (imeAction) {
                EditorInfo.IME_ACTION_SEARCH,
                EditorInfo.IME_ACTION_SEND,
                EditorInfo.IME_ACTION_GO,
                EditorInfo.IME_ACTION_DONE,
                EditorInfo.IME_ACTION_NEXT -> true
                else -> false
            }
            val actionToRun = if (hasExplicit) imeAction else EditorInfo.IME_ACTION_SEARCH
            runCatching { conn.performEditorAction(actionToRun) }
            return hasExplicit
        }
    }
}
