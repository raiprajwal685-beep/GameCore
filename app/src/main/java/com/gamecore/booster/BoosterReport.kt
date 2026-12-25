package com.gamecore.booster

import com.gamecore.runtime.GameMode

enum class StepStatus { APPLIED, SKIPPED, FAILED }

/** One booster action and what really happened, including why it was skipped. */
data class BoostStep(val name: String, val status: StepStatus, val detail: String)

data class BoostReport(
    val gamePackage: String?,
    val mode: GameMode?,
    val steps: List<BoostStep>
) {
    val applied: Int get() = steps.count { it.status == StepStatus.APPLIED }

    fun summary(): String {
        if (steps.isEmpty()) return "Nothing to do"
        val skipped = steps.count { it.status == StepStatus.SKIPPED }
        val failed = steps.count { it.status == StepStatus.FAILED }
        return buildString {
            append(applied).append(" applied")
            if (skipped > 0) append(", ").append(skipped).append(" skipped")
            if (failed > 0) append(", ").append(failed).append(" failed")
        }
    }

    fun details(): String = steps.joinToString("\n") { step ->
        step.name + ": " + step.status.name.lowercase() + " - " + step.detail
    }
}
