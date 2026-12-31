package com.skydive.mobile.agent

/**
 * Tracks step-by-step observations and executed actions for a single autonomous agent task,
 * providing compact history for LLM reflection and preventing infinite same-screen loops.
 */
class TaskMemory {

    data class StepRecord(
        val step: Int,
        val screenHash: String,
        val packageName: String,
        val actionSummary: String,
        val success: Boolean,
        val note: String = ""
    )

    private val records = mutableListOf<StepRecord>()
    private var consecutiveSameHashCount: Int = 0
    private var lastObservedHash: String? = null

    @Synchronized
    fun reset() {
        records.clear()
        consecutiveSameHashCount = 0
        lastObservedHash = null
    }

    /**
     * Records the observed screen hash at the start of a planning step and reports whether
     * the agent has been stuck on the identical screen for 2+ consecutive post-action steps.
     */
    @Synchronized
    fun observeScreen(screenHash: String): Boolean {
        if (screenHash.isBlank()) return false
        if (records.isNotEmpty() && lastObservedHash == screenHash) {
            consecutiveSameHashCount++
        } else {
            consecutiveSameHashCount = 0
        }
        lastObservedHash = screenHash
        return consecutiveSameHashCount >= LOOP_THRESHOLD
    }

    @Synchronized
    fun recordStep(
        step: Int,
        screenHash: String,
        packageName: String,
        actionSummary: String,
        success: Boolean,
        note: String = ""
    ) {
        records.add(
            StepRecord(
                step = step,
                screenHash = screenHash,
                packageName = packageName,
                actionSummary = actionSummary,
                success = success,
                note = note
            )
        )
    }

    @Synchronized
    fun lastStepFailed(): Boolean = records.lastOrNull()?.success == false

    @Synchronized
    fun stepCount(): Int = records.size

    @Synchronized
    fun allActionSummaries(): String =
        records.joinToString(" -> ") { it.actionSummary }.ifBlank { "none" }

    @Synchronized
    fun formatHistoryForPrompt(maxEntries: Int = 8): List<String> =
        records.takeLast(maxEntries).map { rec ->
            val status = if (rec.success) "OK" else "FAIL"
            val suffix = if (rec.note.isNotBlank()) " (${rec.note.take(80)})" else ""
            "Step ${rec.step} [${rec.packageName}]: ${rec.actionSummary} => $status$suffix"
        }

    companion object {
        private const val LOOP_THRESHOLD = 2
    }
}
