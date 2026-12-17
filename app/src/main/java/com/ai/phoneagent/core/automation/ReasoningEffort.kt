package com.ai.phoneagent.core.automation

enum class ReasoningEffort(val wire: String) {
    DEFAULT("default"),
    NONE("none"),
    MINIMAL("minimal"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    XHIGH("xhigh"),
    MAX("max"),
    ULTRA("ultra");

    companion object {
        /** Old profiles may have used the provider default or disabled thinking. */
        fun selected(value: String) = when (val level = from(value)) {
            DEFAULT -> MEDIUM
            NONE -> MINIMAL
            else -> level
        }

        fun from(value: String): ReasoningEffort = entries.firstOrNull { it.wire == value } ?: DEFAULT
    }
}
