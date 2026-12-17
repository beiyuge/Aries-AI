package com.ai.phoneagent.core.automation

/** 任务执行状态；isTerminal 表示已进入不再变化的终态。 */
enum class TaskStatus {
    RUNNING, PAUSED, WAITING_INPUT, WAITING_CONFIRM, TAKE_OVER, VERIFY,
    SUBMITTED, SUCCEEDED, OBSERVED, MODEL_REPORTED_COMPLETE, FAILED, CANCELLED, STOP, TIMEOUT, INTERRUPTED;
    val isTerminal: Boolean get() = this == SUBMITTED || this == SUCCEEDED || this == OBSERVED || this == MODEL_REPORTED_COMPLETE || this == FAILED || this == CANCELLED || this == STOP || this == TIMEOUT || this == INTERRUPTED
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
)
