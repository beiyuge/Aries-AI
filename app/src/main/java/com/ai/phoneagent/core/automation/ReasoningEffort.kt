package com.ai.phoneagent.core.automation

enum class ReasoningEffort(val wire: String) {
    DEFAULT("default"),
    NONE("none"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high");

    companion object {
        fun from(value: String): ReasoningEffort = entries.firstOrNull { it.wire == value } ?: DEFAULT
    }
}
