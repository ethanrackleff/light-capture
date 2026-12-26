package dev.rackleff.inbox

import android.Manifest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.audio.CaptureConfig
import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.audio.MicSource
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.shared.LightServiceMethod.GetPermission.Result
import com.thelightphone.sdk.shared.getOrNull
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class InboxViewModel(
    private val directory: File,
    private val audio: LightAudio,
    private val speech: Speech,
) : LightViewModel<Unit>() {
    var state by mutableStateOf(State())
        private set

    private val connection = Connection(directory)
    private val store by lazy { Drafts(File(directory, "notes")) }
    private val notion = Notion()
    private var microphone: Job? = null
    private var foreground = true
    private var origin = View.HOME
    private var settingsOrigin = View.HOME

    init { work("Opening…") { refresh() } }

    private fun work(label: String, run: suspend () -> Unit) {
        state = state.copy(busy = label, message = null)
        viewModelScope.launch {
            try {
                run()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                state = state.copy(message = "Couldn’t open or save the note. Check storage and try again.")
            } finally {
                state = state.copy(busy = null)
            }
        }
    }

    private suspend fun refresh() {
        val (drafts, connected) = withContext(Dispatchers.IO) { store.list() to (connection.read() != null) }
        state = state.copy(drafts = drafts, connected = connected)
    }

    private fun open(view: View) {
        state = state.copy(view = view, message = null)
    }

    fun dismiss() { state = state.copy(message = null) }

    fun settings() {
        if (state.busy != null) return
        settingsOrigin = state.view
        open(View.SETTINGS)
    }

    fun scan() { if (state.busy == null) open(View.SCAN) }
    fun askForget() = open(View.FORGET)
    fun forget() {
        if (state.view != View.FORGET || state.busy != null) return
        open(View.SETTINGS)
        work("Disconnecting…") {
            withContext(Dispatchers.IO) { connection.clear() }
            state = state.copy(connected = false)
        }
    }

    fun pair(value: String) {
        if (state.view != View.SCAN || state.busy != null) return
        open(View.SETTINGS)
        val pairing = Pairing.parse(value)
        if (pairing == null) {
            state = state.copy(message = "Scan the QR code from Capture Setup on your computer.")
            return
        }
        work("Saving connection…") {
            try {
                withContext(Dispatchers.IO) { connection.save(pairing) }
                state = state.copy(connected = true, view = settingsOrigin,
                    message = "Page saved. Send a test note to check access.")
            } catch (_: Exception) {
                state = state.copy(message = "Couldn’t save the key. Unlock the phone and try again.")
            }
        }
    }

    fun saved() {
        if (state.view != View.HOME || state.busy != null) return
        state = state.copy(view = View.SAVED, editingDrafts = false, selected = null)
        work("Opening…") { refresh() }
    }

    fun toggleDraftEdit() { state = state.toggleDraftEdit() }

    fun review(draft: Draft) {
        if (state.view != View.SAVED || state.busy != null || state.editingDrafts) return
        origin = View.SAVED
        state = state.copy(view = View.REVIEW, selected = draft)
    }

    fun write(text: String) {
        if (state.view != View.HOME || state.busy != null || text.isBlank()) return
        val createdAt = System.currentTimeMillis()
        work("Saving…") {
            val note = try {
                withContext(Dispatchers.IO) { store.newText(createdAt, text) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                state = state.copy(unsavedText = text,
                    message = "Couldn’t save. Tap the pencil to reopen your text and try again.")
                return@work
            }
            origin = View.HOME
            state = state.copy(view = View.REVIEW, selected = note, unsavedText = "")
            refresh()
        }
    }

    fun edit(id: Long, text: String) {
        val draft = state.selected ?: return
        if (state.busy != null || id != draft.id || state.view != View.REVIEW) return
        if (text.isBlank()) {
            state = state.copy(message = "The note is empty. Your original is still saved.")
            return
        }
        val edited = draft.copy(text = text.trim())
        work("Saving…") {
            withContext(Dispatchers.IO) { store.save(edited) }
            state = state.copy(selected = edited)
            refresh()
        }
    }

    fun record(requestAccess: () -> Unit) {
        if (state.view != View.HOME || state.busy != null) return
        work("Checking microphone…") {
            val permission = checkPermission(Manifest.permission.RECORD_AUDIO).getOrNull()?.permissionResult
            if (!foreground) return@work
            if (permission != null && permission != Result.Granted) {
                state = state.copy(message = "Allow microphone access in LightOS, then tap the microphone again.")
                requestAccess()
                return@work
            }
            val startedAt = System.currentTimeMillis()
            origin = View.HOME
            state = state.copy(view = View.RECORD, seconds = 0, busy = "Starting mic…", selected = null)
            val (pcm, interruption) = try {
                capture()
            } finally {
                state = state.copy(view = View.HOME, busy = "Transcribing…")
            }
            if (pcm.isEmpty()) {
                state = state.copy(message = interruption ?: "No audio. Check microphone access and try again.")
                return@work
            }
            val text = transcribe(pcm)
            val note = withContext(Dispatchers.IO) { store.newTranscript(startedAt, text) }
            if (note == null) {
                state = state.copy(message = interruption ?: if (text == null)
                    "Couldn’t transcribe. Try recording again." else "No speech detected. Try recording again.")
                return@work
            }
            state = state.copy(view = View.REVIEW, selected = note, message = interruption)
            refresh()
        }
    }

    private suspend fun capture(): Pair<ByteArray, String?> = coroutineScope {
        // LightAudio conflates its flow. Keep disk I/O out of the collector, with
        // a bounded queue of the SDK's own copies. Stop cancels only the producer.
        val pending = Channel<ShortArray>(64)
        var interruption: String? = null
        val producer = launch(Dispatchers.IO) {
            try {
                // Request 20 ms frames. Android may require a larger minimum.
                val mic = audio.newCapture(CaptureConfig(HZ, HZ / 50, MicSource.Mic))
                withTimeoutOrNull((MAX_SECONDS + 1) * 1000L) {
                    var remaining = HZ * MAX_SECONDS
                    mic.asFlow().takeWhile { remaining > 0 }.collect { samples ->
                        if (samples.isEmpty()) return@collect
                        val count = minOf(remaining, samples.size)
                        pending.send(if (count == samples.size) samples else samples.copyOf(count))
                        remaining -= count
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                interruption = "Microphone interrupted. Check access in LightOS."
            }
        }
        microphone = producer
        producer.invokeOnCompletion { pending.close() }
        val pcm = try {
            val first = withTimeoutOrNull(5000L) { pending.receiveCatching().getOrNull() }
            if (first == null) ByteArray(0) else {
                if (producer.isActive) state = state.copy(busy = null)
                withContext(Dispatchers.Default) {
                    val buffer = RecordingBuffer()
                    var samples: ShortArray = first
                    while (true) {
                        val previous = buffer.seconds
                        buffer.append(samples)
                        if (buffer.seconds != previous) withContext(Dispatchers.Main) {
                            if (producer.isActive) state = state.copy(seconds = buffer.seconds)
                        }
                        samples = pending.receiveCatching().getOrNull() ?: break
                    }
                    buffer.finish()
                }
            }
        } finally {
            stop()
        }
        producer.join()
        pcm to interruption
    }

    fun stop() {
        val producer = microphone ?: return
        microphone = null
        producer.cancel()
        state = state.copy(busy = "Transcribing…")
    }

    private suspend fun transcribe(pcm: ByteArray): String? = try {
        withContext(Dispatchers.IO) { speech.transcribe(pcm) }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: LinkageError) {
        null
    } catch (_: Exception) {
        null
    }

    fun askRemove(draft: Draft) { state = state.requestRemoval(draft) }

    fun remove() {
        val draft = state.selected ?: return
        if (state.view != View.REMOVE || state.busy != null) return
        work("Deleting…") {
            val remaining = withContext(Dispatchers.IO) {
                store.discard(draft.id)
                store.list()
            }
            state = state.removed(remaining)
        }
    }

    private suspend fun deliver(draft: Draft) = withContext(Dispatchers.IO) {
        val pairing = connection.read() ?: return@withContext SendResult.AUTH
        store.send(draft) { notion.send(pairing.pageId, pairing.token, draft.id, draft.text) }
    }

    fun quickSend(draft: Draft, confirmResend: Boolean = false) {
        val previous = state
        state = previous.requestQuickSend(draft, confirmResend)
        if (state == previous) return
        if (state.view == View.SETTINGS) settingsOrigin = View.SAVED
        // Only the first tap starts a worker. Later taps append while it waits for Notion.
        if (previous.sending || !state.sending) return
        viewModelScope.launch {
            try {
                while (state.sending) {
                    val next = state.pendingSends.first()
                    val result = deliver(next)
                    val remaining = withContext(Dispatchers.IO) { store.list() }
                    state = state.quickSendFinished(result, remaining)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // If the append or local cleanup failed, reload the persisted pending flag.
                state = state.copy(pendingSends = emptyList(), editingDrafts = false,
                    sentInEdit = emptyList(), view = View.HOME,
                    message = "Sending stopped. Check Notion before retrying from Drafts.")
            }
        }
    }

    fun send() {
        val draft = state.selected ?: return
        if (state.busy != null || draft.text.isBlank() || state.view !in listOf(View.REVIEW, View.RESEND)) return
        if (state.editingDrafts) return quickSend(draft, confirmResend = true)
        if (!state.connected) return settings()
        if (draft.uncertain && state.view != View.RESEND) return open(View.RESEND)
        open(View.REVIEW)
        work("Sending to Notion…") {
            val result = deliver(draft)
            refresh()
            state = state.copy(
                selected = state.drafts.firstOrNull { it.id == draft.id },
                view = if (result == SendResult.SENT) View.SENT else View.REVIEW,
                message = result.failureMessage()
            )
        }
    }

    override fun onAppPause() {
        foreground = false
        if (state.view == View.RECORD) stop()
    }

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) { foreground = true }

    override fun onBackPressed(): Boolean {
        when {
            state.view == View.RECORD -> stop()
            state.busy != null || state.sending -> return true
            state.message != null -> dismiss()
            state.view == View.SCAN || state.view == View.FORGET -> open(View.SETTINGS)
            state.view == View.SETTINGS -> open(settingsOrigin)
            state.view == View.REMOVE || state.view == View.RESEND -> state = state.cancelConfirmation()
            state.view == View.SAVED && state.editingDrafts -> toggleDraftEdit()
            state.view == View.REVIEW -> state = state.copy(view = origin, selected = null)
            state.view == View.HOME -> return false
            else -> state = state.copy(view = View.HOME, selected = null)
        }
        return true
    }

    override fun onCleared() { microphone?.cancel() }
}
