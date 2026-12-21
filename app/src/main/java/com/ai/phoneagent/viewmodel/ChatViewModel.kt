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
import com.ai.phoneagent.automation.AutomationLevel
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.ChatProfile
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import com.ai.phoneagent.home.ContextPlan
import com.ai.phoneagent.data.preferences.MainUiPreferencesRepository
import com.ai.phoneagent.helper.AttachmentManager
import com.ai.phoneagent.home.AttachmentIntake
import com.ai.phoneagent.home.AttachmentUnavailable
import com.ai.phoneagent.automation.ReviewOrigin
import com.ai.phoneagent.home.ChatArchive
import com.ai.phoneagent.home.ChatClient
import com.ai.phoneagent.home.ChatProtocol
import com.ai.phoneagent.home.ChatReply
import com.ai.phoneagent.home.ChatStream
import com.ai.phoneagent.home.ChildResult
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    private var pendingStart by mutableStateOf<ParentTurn?>(null)
    val autoStartCandidate: StoredMessageRecord?
        get() = pendingStart?.takeIf {
            it.requestedUnder == runtime.options.value && it.profile == profile.value
        }?.card
    private var visible = false

    fun homeVisible(value: Boolean) {
        visible = value
        if (!value) disarm()
    }

    fun disarm() { pendingStart = null }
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

    // Ephemeral by design. No key, screenshot or serialized invocation is stored in Room.
    // A restored card may show its receipt but must not replay a model request.
    private class ParentTurn(
        val conversation: Long,
        var card: StoredMessageRecord,
        val profile: ChatProfile,
        val plan: ContextPlan,
        val retry: Boolean,
        val images: Boolean,
        val effort: ReasoningEffort,
        val response: ChatReply,
        val origin: ReviewOrigin?,
        val requestedUnder: AutomationSettings?,
    ) {
        var runId: String? = null
        val results = mutableListOf<ChildResult>()
        var next = checkNotNull(response.handoff)
        var complete = false
    }
    private val parents = mutableMapOf<Long, ParentTurn>()

    // An explicit retry of the latest live card starts a fresh run. Keep only
    // the original request, never a verdict, continuation or persisted grant.
    private data class LiveRetry(val runId: String, val origin: ReviewOrigin)
    private var liveRetry: LiveRetry? = null

    // Never infer the user's intent from a proposed instruction, a restored
    // message, a previous conversation or a model's tool arguments.
    internal fun reviewOrigin(rowId: Long, message: StoredMessageRecord): ReviewOrigin? {
        val current = book?.takeIf { it.activeId == rowId } ?: return null
        val parent = parents[rowId]
        if (parent == null) {
            val retry = liveRetry ?: return null
            if (generating || message.card?.outcome == null || message.runId != retry.runId ||
                profile.value != retry.origin.profile ||
                current.active.messages.lastOrNull { it.isUser || it.card != null } !== message) return null
            return retry.origin
        }
        if (parent.card !== message || parent.runId != null || parent.complete ||
            current.active.messages.lastOrNull() !== message || profile.value != parent.profile) return null
        return parent.origin
    }

    // Only the original settings may arm a new card. A subsequent opt-in
    // (especially a switch to Full) cannot start an older queued operation.
    private fun offerAutoStart(parent: ParentTurn) {
        val settings = parent.requestedUnder ?: return
        if (!settings.autoStart || settings != runtime.options.value || !parent.response.autoEligible ||
            !visible || book?.activeId != parent.conversation || profile.value != parent.profile ||
            book?.active?.messages?.lastOrNull() !== parent.card || draft.isNotBlank() ||
            attachments.attachments.value.isNotEmpty()) return
        if (settings.level == AutomationLevel.SMART.name && parent.origin == null) return
        pendingStart = parent
    }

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
            runtime.completions.collect(::receive)
        }
    }

    fun retrySave() { book?.let(archive::save) }

    private fun change(next: ConversationBook) {
        val old = book
        if (old == next) return
        if (old != null && old.activeId != next.activeId) {
            liveRetry = null
            disarm()
            if (next.rows.any { it.id == old.activeId }) drafts[old.activeId] = Draft(draft, attachments)
            val saved = drafts.remove(next.activeId)
            replaceDraft(saved?.text.orEmpty())
            attachments = saved?.files ?: AttachmentManager(app)
        }
        parents.entries.removeAll { (id, parent) ->
            val last = next.rows.firstOrNull { it.id == id }?.messages?.lastOrNull()
            if (parent.runId == null) last !== parent.card else last?.runId != parent.runId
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
        val settings = runtime.options.value
        val effort = ReasoningEffort.from(settings?.reasoningEffort.orEmpty())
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
        if (parents[row.id]?.runId != null) {
            events.trySend(Notice(R.string.home_retry_active_task))
            return false
        }
        if (!owner.begin(row.id)) return false
        liveRetry = null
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
                connection.tools.webEnabled = { runtime.options.value?.webTools == true && profile.value == config }
                connection.tools.systemEnabled = {
                    val options = runtime.options.value
                    options?.level == AutomationLevel.FULL.name && options.shizukuTools && profile.value == config
                }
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
                else {
                    val card = finish(row.id, reply, SystemClock.elapsedRealtime() - now)
                    if (card != null && reply.handoff != null) {
                        // Eligibility to start automatically is checked separately in offerAutoStart.
                        // A manually started tool still needs the original user text for each review.
                        val origin = if ((!retry || edited != null) && updated.isUser && updated.content.isNotBlank() &&
                            updated.attachments.isEmpty()) ReviewOrigin(updated.content, config) else null
                        val parent = ParentTurn(row.id, card, config, plan, retry, images, effort, reply, origin, settings)
                        parents[row.id] = parent
                        offerAutoStart(parent)
                    }
                }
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
                release(row.id)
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

    private fun finish(id: Long, reply: ChatReply, elapsed: Long): StoredMessageRecord? {
        val messages = reply.messages(app.getString(R.string.app_name), elapsed,
            app.getString(R.string.automation_invalid_handoff))
        if (messages.isEmpty()) {
            finish(id, R.string.home_no_answer)
            return null
        }
        book?.let { current ->
            change(current.update(id) { it.copy(messages = it.messages + messages, updatedAt = System.currentTimeMillis()) })
        }
        return messages.lastOrNull()?.takeIf { it.card != null }
    }

    private fun release(id: Long) {
        stream = null
        owner.finish(id)
        generating = false
        resumeParent()
    }

    private fun receive(task: TaskSnapshot) {
        val current = book ?: return
        val updated = current.receipt(task)
        if (updated === current) return
        change(updated)
        val parent = parents.values.singleOrNull { it.runId == task.runId } ?: return
        parent.results += ChildResult(parent.next.id, task)
        // A changed provider must never receive a previous provider's tool data.
        val next = try {
            check(profile.value == parent.profile)
            ChatProtocol.nextDevice(parent.response.calls, parent.results)
        } catch (_: Exception) {
            parents.remove(parent.conversation)
            return finish(parent.conversation, R.string.home_reply_unavailable)
        }
        if (next != null) {
            parent.next = next
            val proposal = StoredMessageRecord(app.getString(R.string.app_name), next.instruction, false,
                automationBackground = next.background, card = StoredTaskCard(next.instruction, inspectApp = next.inspectApp), structured = true)
            parent.runId = null
            parent.card = proposal
            change(updated.update(parent.conversation) {
                it.copy(messages = it.messages + proposal, updatedAt = System.currentTimeMillis())
            })
            offerAutoStart(parent)
            return
        }
        parent.complete = true
        resumeParent()
    }

    /** A second conversation can generate while a child runs. Serialize the
     * return leg behind that stream, and consume the binding before any IO. */
    private fun resumeParent() {
        val parent = parents.values.firstOrNull { it.complete } ?: return
        val id = parent.conversation
        if (!owner.begin(id)) return
        parents.remove(id)
        generating = true
        generation = viewModelScope.launch {
            try {
                val row = book?.rows?.firstOrNull { it.id == id } ?: return@launch
                val last = row.messages.lastOrNull() ?: return@launch
                if (last.runId != parent.runId || last.card?.outcome != parent.results.last().status) return@launch
                if (profile.value != parent.profile) return@launch finish(id, R.string.home_reply_unavailable)
                val connection = client.connect(parent.profile, parent.images, parent.effort)
                val history = client.history(row.messages, parent.plan, parent.retry)
                val receipt = withContext(Dispatchers.Default) {
                    ChatProtocol.receipt(parent.response, parent.results, app.getString(R.string.home_child_skipped))
                }
                if (profile.value != parent.profile) return@launch finish(id, R.string.home_reply_unavailable)
                val now = SystemClock.elapsedRealtime()
                val display = LiveTurn(id, "result-${parent.runId}", app.getString(R.string.app_name))
                val request = ChatStream(connection, display)
                stream = request
                val answer = request.collect(history, parent.retry, receipt)
                currentCoroutineContext().ensureActive()
                if (answer == null) finish(id, R.string.home_chat_stopped)
                else if (answer.text.isBlank() || answer.invalidHandoff) finish(id, R.string.home_reply_unavailable)
                else finish(id, answer, SystemClock.elapsedRealtime() - now)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                finish(id, R.string.home_reply_unavailable)
            } finally {
                release(id)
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
        // A late launch notification carries its own terminal result. Never
        // reconcile unrelated cards against whichever task is on screen now.
        change(next.receipt(task))
        if (rowId == current.activeId) {
            disarm()
            scrollSignal++
        }
    }

    fun bindRun(rowId: Long, index: Int, expected: StoredMessageRecord, runId: String): Boolean {
        val current = book ?: return false
        val card = expected.card ?: return false
        if (runId.isBlank() || generating || rowId != current.activeId || current.active.messages.getOrNull(index) !== expected ||
            card.rejected || (expected.runId != null && card.outcome == null)) return false
        val source = if (runtime.options.value?.level == AutomationLevel.SMART.name)
            reviewOrigin(rowId, expected) else null
        val pending = parents[rowId]
        if (pending != null) {
            if (pending.card !== expected || pending.runId != null || pending.next.instruction != card.instruction ||
                pending.next.inspectApp != card.inspectApp || pending.next.background != expected.automationBackground) return false
            if (profile.value != pending.profile) {
                events.trySend(Notice(R.string.home_profile_changed))
                return false
            }
            pending.runId = runId
        }
        liveRetry = source?.let { LiveRetry(runId, it) }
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
        if (card.outcome == null) receive(TaskSnapshot(runId, card.instruction, System.currentTimeMillis(),
            TaskStatus.FAILED, message = app.getString(R.string.home_task_start_failed)))
    }

    override fun onCleared() {
        stream?.stop()
        super.onCleared()
    }
}
