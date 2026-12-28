package com.ai.phoneagent.core.automation

/** 任务执行状态；isTerminal 表示已进入不再变化的终态。 */
enum class TaskStatus {
    RUNNING, PAUSED, WAITING_INPUT, WAITING_CONFIRM, TAKE_OVER, VERIFY,
    SUBMITTED, SUCCEEDED, OBSERVED, MODEL_REPORTED_COMPLETE, FAILED, CANCELLED, STOP, TIMEOUT, INTERRUPTED;
    val isTerminal: Boolean get() = when (this) {
        RUNNING, PAUSED, WAITING_INPUT, WAITING_CONFIRM, TAKE_OVER, VERIFY -> false
        SUBMITTED, SUCCEEDED, OBSERVED, MODEL_REPORTED_COMPLETE, FAILED, CANCELLED, STOP, TIMEOUT, INTERRUPTED -> true
    }

    companion object {
        // A stored outcome is a receipt, never a live command or a resumable prompt.
        fun restoredOutcome(value: String): TaskStatus =
            entries.firstOrNull { it.name == value && it.isTerminal } ?: INTERRUPTED
    }
}

/** 一次自动化任务运行的快照：目标、起止时间、状态、步数与日志。 */
data class TaskSnapshot(
    val runId: String,
    val goal: String,
    val startedAt: Long,
    val status: TaskStatus = TaskStatus.RUNNING,
    val steps: Int = 0,
    val log: String = "",
    val message: String = "",
    val sequence: Long = 0,
    val promptId: Long = 0,
    val isolated: Boolean = false,
    val level: String = "",
    val maxSteps: Int? = null,
)
