package com.ai.phoneagent.viewmodel

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.MainUiPreferencesRepository
import com.ai.phoneagent.helper.AttachmentManager
import com.ai.phoneagent.home.AttachmentIntake
import com.ai.phoneagent.home.AttachmentUnavailable
import com.ai.phoneagent.home.ChatArchive
import com.ai.phoneagent.home.ChatClient
import com.ai.phoneagent.home.ChatProtocol
import com.ai.phoneagent.home.ChatReply
import com.ai.phoneagent.home.ChatStream
import com.ai.phoneagent.home.ConversationBook
import com.ai.phoneagent.home.SetupRequired
import com.ai.phoneagent.home.imageMime
import com.ai.phoneagent.home.messages
import com.ai.phoneagent.home.replace
import com.ai.phoneagent.home.turn
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.ChatRequestOwner
import com.ai.phoneagent.home.LiveTurn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Activity-retained state. No Activity, launcher, navigation or Flutter engine is retained. */
internal class ChatViewModel(
    private val app: Application,
    private val archive: ChatArchive,
    preferences: AppPreferencesRepository,
    ui: MainUiPreferencesRepository,
    private val runtime: AutomationRuntime,
    val client: ChatClient,
) : AndroidViewModel(app) {
    private class Draft(val text: String, val files: AttachmentManager)
    private val drafts = mutableMapOf<Long, Draft>()
    val intake = AttachmentIntake(viewModelScope)
    val importing get() = intake.busy
    var attachments by mutableStateOf(AttachmentManager(app))
        private set
    var countdownCandidate by mutableStateOf<StoredMessageRecord?>(null)
        private set
    private var visible = false

    fun homeVisible(value: Boolean) {
        visible = value
        if (!value) disarm()
    }

    fun disarm() { countdownCandidate = null }
    val profile = preferences.chatProfileFlow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val expandThinking = ui.thinkingExpandedByDefaultFlow
    val plainMessages = ui.plainMessagesFlow
    val saveFailed = archive.saveFailed
    class Notice(val messageId: Int, val settings: Boolean = false)
    private val events = Channel<Notice>(Channel.BUFFERED)
    val notices = events.receiveAsFlow()

    var book by mutableStateOf<ConversationBook?>(null)
        private set
    var readFailed by mutableStateOf(false)
        private set
    private var loading: Job? = null
    var agent by mutableStateOf(false)
    var draft by mutableStateOf("")
        private set
    var draftVersion by mutableLongStateOf(0L)
        private set
    var scrollSignal by mutableLongStateOf(0L)
    var generating by mutableStateOf(false)
        private set
    var stream by mutableStateOf<ChatStream?>(null)
        private set
    private val owner = ChatRequestOwner()
    private var generation: Job? = null

    fun load(restore: Boolean) {
        if (book != null || loading?.isActive == true) return
        readFailed = false
        loading = viewModelScope.launch {
            try {
                val saved = archive.open(restore)
                change(saved.reconcile(runtime.restoredTask()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed read must not be followed by an empty write.
                readFailed = true
                return@launch
            }
            runtime.task.filterNotNull().collect { task ->
                if (task.status.isTerminal) book?.let { change(it.receipt(task)) }
            }
        }
    }

    fun retrySave() { book?.let(archive::save) }

    private fun change(next: ConversationBook) {
        val old = book
        if (old == next) return
        if (old != null && old.activeId != next.activeId) {
            disarm()
            if (next.rows.any { it.id == old.activeId }) drafts[old.activeId] = Draft(draft, attachments)
            val saved = drafts.remove(next.activeId)
            replaceDraft(saved?.text.orEmpty())
            attachments = saved?.files ?: AttachmentManager(app)
        }
        book = next
        archive.save(next)
    }

    fun select(id: Long) { book?.let { change(it.select(id)) } }
    fun newChat() { book?.let { change(it.newChat(System.currentTimeMillis())) } }

    fun delete(id: Long) {
        drafts.remove(id)
        if (owner.conversationId == id) {
            stream?.stop()
            generation?.cancel()
        }
        book?.let { change(it.delete(id, System.currentTimeMillis())) }
    }

    fun editAttachment(token: Long, remove: Boolean): Boolean {
        if (importing || generating) return false
        val file = attachments.attachments.value.singleOrNull { it.previewToken == token } ?: return false
        disarm()
        if (remove) attachments.removeAttachment(token)
        else replaceDraft(listOf(draft, "【${file.fileName}】").filter(String::isNotBlank).joinToString("\n"))
        return true
    }

    fun editDraft(value: String, version: Long): Boolean {
        if (version != draftVersion) return false
        if (draft != value) disarm()
        draft = value
        return true
    }

    fun replaceDraft(text: String) {
        disarm()
        draft = text
        draftVersion++
    }

    /** An edit or retry belongs to an exact turn, including repeated, identical prompts. */
    fun generate(retryIndex: Int? = null, edited: String? = null): Boolean {
        if (importing) return false
        val row = book?.active ?: return false
        val config = profile.value ?: return false
        val effort = ReasoningEffort.from(runtime.options.value?.reasoningEffort.orEmpty())
        val retry = retryIndex != null
        val text = draft.trim()
        val files = if (retry) emptyList() else attachments.attachments.value.toList()
        if (!retry && text.isEmpty() && files.isEmpty()) return false
        if (retryIndex != null) {
            if (retryIndex !in row.messages.indices) return false
            if (row.messages.drop(retryIndex).any { it.runId != null && it.card != null && it.card.outcome == null }) {
                events.trySend(Notice(R.string.home_retry_active_task))
                return false
            }
        }
        if (!owner.begin(row.id)) return false
        disarm()
        val version = draftVersion
        generating = true
        generation = viewModelScope.launch {
            var submitted = false
            try {
                val input = if (retry) row.messages else row.messages + StoredMessageRecord(
                    app.getString(R.string.home_chat_user), text, true, attachments = files, structured = true,
                )
                val plan = ChatProtocol.plan(input, retryIndex) ?: return@launch
                val prompt = input[plan.target]
                val updated = if (edited == null) prompt else prompt.copy(content = edited.trim())
                val turn = input.take(plan.target) + updated
                val images = plan.indexes.any { i -> turn[i].attachments.any { it.imageMime != null } }
                val connection = client.connect(config, images, effort)
                currentCoroutineContext().ensureActive()
                if (connection.insecure) events.trySend(Notice(R.string.home_http_warning))
                val history = client.history(turn, plan, retry)
                currentCoroutineContext().ensureActive()
                val current = book ?: return@launch
                // A task result may have arrived during attachment encoding. Never overwrite it.
                val live = current.rows.firstOrNull { it.id == row.id } ?: return@launch
                if (retry && live.messages != row.messages) return@launch
                if (!retry && (draftVersion != version || draft.trim() != text || attachments.attachments.value != files)) return@launch
                change(current.update(row.id) {
                    it.turn(if (retry) turn else it.messages + updated, System.currentTimeMillis())
                })
                if (!retry) {
                    replaceDraft("")
                    attachments.clearAttachments()
                }
                submitted = true
                val now = SystemClock.elapsedRealtime()
                val display = LiveTurn(row.id, "stream-${row.id}-$now", app.getString(R.string.app_name))
                val request = ChatStream(connection, display)
                stream = request
                if (book?.activeId == row.id) scrollSignal++
                val reply = request.collect(history, retry)
                currentCoroutineContext().ensureActive()
                if (reply == null) finish(row.id, R.string.home_chat_stopped)
                else finish(row.id, reply, SystemClock.elapsedRealtime() - now)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AttachmentUnavailable) {
                events.trySend(Notice(R.string.home_image_unavailable))
            } catch (missing: SetupRequired) {
                events.trySend(Notice(missing.messageId, true))
            } catch (error: Exception) {
                val message = if (error is AutoGlmClient.ApiException && error.code == 429)
                    R.string.chat_server_busy else R.string.home_chat_failed
                if (submitted) finish(row.id, message) else events.trySend(Notice(message))
            } finally {
                stream = null
                owner.finish(row.id)
                generating = false
            }
        }
        return true
    }

    private fun finish(id: Long, message: Int) {
        val notice = StoredMessageRecord(app.getString(R.string.app_name), app.getString(message),
            isUser = false, structured = true, notice = true)
        book?.let { current ->
            change(current.update(id) { it.copy(messages = it.messages + notice, updatedAt = System.currentTimeMillis()) })
        }
    }

    private fun finish(id: Long, reply: ChatReply, elapsed: Long) {
        val messages = reply.messages(app.getString(R.string.app_name), elapsed,
            app.getString(R.string.automation_invalid_handoff))
        if (messages.isEmpty()) return finish(id, R.string.home_no_answer)
        book?.let { current ->
            change(current.update(id) { it.copy(messages = it.messages + messages, updatedAt = System.currentTimeMillis()) })
            if (visible && current.activeId == id && draft.isBlank() && attachments.attachments.value.isEmpty()) {
                countdownCandidate = messages.lastOrNull()?.takeIf { it.card != null && runtime.options.value?.countdown == true }
            }
        }
    }

    fun stop() {
        val active = stream
        if (active != null) active.stop() else generation?.cancel()
    }

    /** A locally started task is one card. It is excluded from model history and cannot auto-start again. */
    fun recordTask(rowId: Long, task: TaskSnapshot) {
        val current = book ?: return
        val row = current.rows.firstOrNull { it.id == rowId } ?: return
        if (row.messages.any { it.runId == task.runId }) return
        val card = StoredMessageRecord(
            app.getString(R.string.app_name), task.goal, false, runId = task.runId,
            card = StoredTaskCard(task.goal), structured = true,
        )
        val next = current.update(rowId) { it.turn(it.messages + card, task.startedAt) }
        // A fast system handoff can finish before the launch event is collected.
        change(next.reconcile(runtime.task.value))
        if (rowId == current.activeId) {
            disarm()
            scrollSignal++
        }
    }

    fun bindRun(rowId: Long, index: Int, expected: StoredMessageRecord, runId: String): Boolean {
        val current = book ?: return false
        val card = expected.card ?: return false
        if (generating || rowId != current.activeId || current.active.messages.getOrNull(index) !== expected ||
            card.rejected || (expected.runId != null && card.outcome == null)) return false
        disarm()
        change(current.update(rowId) {
            it.replace(index, expected.copy(runId = runId, card = card.copy(outcome = null, logs = emptyList())))
        })
        return true
    }

    fun launchFailed(runId: String) {
        val current = book ?: return
        val row = current.rows.firstOrNull { it.messages.any { m -> m.runId == runId } } ?: return
        val idx = row.messages.indexOfFirst { it.runId == runId }
        val message = row.messages[idx]
        val card = message.card ?: return
        if (card.outcome == null) change(current.update(row.id) {
            it.replace(idx, message.copy(card = card.copy(outcome = TaskStatus.FAILED.name)))
        })
    }

    override fun onCleared() {
        stream?.stop()
        super.onCleared()
    }
}
