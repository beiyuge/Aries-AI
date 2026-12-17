package com.ai.phoneagent.ui.flutter

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.BinaryMessenger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Shared lifecycle for Flutter surfaces that project an immutable Android state.
 * [version] changes only the revision field. Commands are tied to what the user
 * saw, and a detached engine can never answer on the next engine's messenger.
 */
abstract class VersionedFlutterFragment<F : Any, A : Any>(
    private val entrypoint: String,
    private val version: (F, Long) -> F,
) : AriesFlutterFragment() {
    private var session = 0L
    private var revision = 0L
    private var subscribed = false
    private var pending: ((Result<F>) -> Unit)? = null
    private var handler: (suspend (A) -> Boolean)? = null
    private var sending = false
    protected var currentFrame: F? = null
        private set
    internal var rendered by mutableStateOf<F?>(null)
        private set

    internal val ready by derivedStateOf { rendered != null }

    protected abstract fun connect(messenger: BinaryMessenger, enabled: Boolean)
    protected abstract fun publish(frame: F)
    protected open fun accepts(frame: F, action: A) = true

    final override fun getDartEntrypointFunctionName() = entrypoint

    final override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        connect(flutterEngine.dartExecutor.binaryMessenger, true)
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        session++
        connect(flutterEngine.dartExecutor.binaryMessenger, false)
        pending = null
        handler = null
        currentFrame = null
        rendered = null
        subscribed = false
        sending = false
        super.cleanUpFlutterEngine(flutterEngine)
    }

    internal fun bind(state: F, handler: suspend (A) -> Boolean) {
        this.handler = handler
        val previous = currentFrame
        if (previous != null && version(previous, 0) == state) return
        val next = version(state, ++revision)
        currentFrame = next
        val attach = pending
        pending = null
        if (attach != null) attach(Result.success(next))
        else if (subscribed) publish(next)
    }

    fun attach(callback: (Result<F>) -> Unit) {
        subscribed = true
        val frame = currentFrame
        if (frame == null) pending = callback else callback(Result.success(frame))
    }

    fun displayed(revision: Long) {
        if (subscribed && this.revision == revision) rendered = currentFrame
    }

    protected fun dispatch(
        revision: Long,
        action: A,
        callback: (Result<Boolean>) -> Unit,
        allowStale: Boolean = false,
        exclusive: Boolean = true,
    ) {
        val frame = currentFrame
        val perform = handler
        if (frame == null || perform == null || !isResumed || !subscribed ||
            (sending && exclusive) || !accepts(frame, action) ||
            (!allowStale && (revision != this.revision || rendered !== frame))
        ) return callback(Result.success(false))
        if (exclusive) sending = true
        val owner = session
        lifecycleScope.launch {
            val accepted = try {
                perform(action)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                if (exclusive && session == owner) sending = false
            }
            if (session == owner) callback(Result.success(accepted))
        }
    }
}
