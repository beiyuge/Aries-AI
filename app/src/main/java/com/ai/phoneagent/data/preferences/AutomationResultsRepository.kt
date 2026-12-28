package com.ai.phoneagent.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/** 自动化结果独立 DataStore，存储最近一次自动化任务的运行状态与日志。 */
private val Context.automationResultsDataStore by preferencesDataStore(name = "automation_results")

/** 自动化结果仓库：持久化最近一次自动化执行的结果快照（成败、消息、步数、日志等）。 */
class AutomationResultsRepository(
    private val context: Context,
) {
    private object Keys {
        val lastResultSuccess = booleanPreferencesKey("last_result_success")
        val lastResultMessage = stringPreferencesKey("last_result_message")
        val lastResultSteps = intPreferencesKey("last_result_steps")
        val lastResultTime = longPreferencesKey("last_result_time")
        val runId = stringPreferencesKey("run_id")
        val goal = stringPreferencesKey("goal")
        val startedAt = longPreferencesKey("started_at")
        val status = stringPreferencesKey("status")
        val lastLog = stringPreferencesKey("last_log")
        // Preserve the confirmation level of results saved before the single-engine migration.
        val level = stringPreferencesKey("preview_level")
    }

    /** 一次性写入完整结果快照；未显式传入状态时按成败推导为 SUCCEEDED/FAILED。 */
    suspend fun saveResult(
        success: Boolean,
        message: String,
        steps: Int,
        time: Long,
        log: String,
        runId: String = "",
        goal: String = "",
        startedAt: Long = 0L,
        status: String = if (success) "SUCCEEDED" else "FAILED",
        level: String = "",
    ) {
        context.automationResultsDataStore.edit { prefs ->
            prefs[Keys.level] = level
            prefs[Keys.runId] = runId
            prefs[Keys.goal] = goal
            prefs[Keys.startedAt] = startedAt
            prefs[Keys.status] = status
            prefs[Keys.lastResultSuccess] = status == "SUCCEEDED"
            prefs[Keys.lastResultMessage] = message
            prefs[Keys.lastResultSteps] = steps
            prefs[Keys.lastResultTime] = time
            prefs[Keys.lastLog] = log
        }
    }

    /** A persisted RUNNING marker is never a replayable command. Only the application runtime calls this on creation. */
    suspend fun recoverInterrupted(): LastResult {
        val restored = context.automationResultsDataStore.edit { prefs ->
            if (prefs[Keys.status] == "RUNNING") {
                prefs[Keys.status] = "INTERRUPTED"
                prefs[Keys.lastResultMessage] = context.getString(com.ai.phoneagent.R.string.automation_engine_interrupted)
                prefs[Keys.lastResultSuccess] = false
            }
        }
        return decode(restored)
    }

    suspend fun clearAll() {
        context.automationResultsDataStore.edit { prefs -> prefs.clear() }
    }

    // ─── 阻塞式快照读取 ────────────────────────────────────────────

    /** 最近一次自动化结果的快照数据。 */
    data class LastResult(
        val success: Boolean,
        val message: String,
        val steps: Int,
        val time: Long,
        val log: String,
        val runId: String = "",
        val goal: String = "",
        val startedAt: Long = 0L,
        val status: String = if (success) "SUCCEEDED" else "FAILED",
        val level: String = "",
    ) {
        fun matchesRun(id: String): Boolean = id.isNotBlank() && runId == id
    }

    /** 从偏好项解码为 [LastResult]，缺失字段按默认值回填。 */
    private fun decode(prefs: androidx.datastore.preferences.core.Preferences) = LastResult(
        // Previous releases also marked SUBMITTED as successful. Only use
        // the legacy boolean for records that predate the status field.
        success = prefs[Keys.status]?.let { it == "SUCCEEDED" } ?: (prefs[Keys.lastResultSuccess] == true),
        message = prefs[Keys.lastResultMessage].orEmpty(),
        steps = prefs[Keys.lastResultSteps] ?: 0,
        time = prefs[Keys.lastResultTime] ?: 0L,
        log = prefs[Keys.lastLog].orEmpty(),
        runId = prefs[Keys.runId].orEmpty(),
        level = prefs[Keys.level].orEmpty(),
        goal = prefs[Keys.goal].orEmpty(),
        startedAt = prefs[Keys.startedAt] ?: 0L,
        status = prefs[Keys.status] ?: if (prefs[Keys.lastResultSuccess] == true) "SUCCEEDED" else "FAILED",
    )

    val resultFlow: Flow<LastResult> = context.automationResultsDataStore.data.map(::decode)
    fun getLastResultBlocking(): LastResult = runBlocking { resultFlow.first() }
}
