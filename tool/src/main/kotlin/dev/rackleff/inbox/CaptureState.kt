package dev.rackleff.inbox

enum class View { HOME, RECORD, REVIEW, SAVED, SETTINGS, SCAN, REMOVE, RESEND, FORGET, SENT }

data class State(
    val view: View = View.HOME,
    val connected: Boolean = false,
    val busy: String? = "Opening…",
    val message: String? = null,
    val drafts: List<Draft> = emptyList(),
    val selected: Draft? = null,
    val editingDrafts: Boolean = false,
    // Only explicit taps enter this in-memory queue. Restarting never replays a send.
    val pendingSends: List<Draft> = emptyList(),
    val sentInEdit: List<Draft> = emptyList(),
    val unsavedText: String = "",
    val seconds: Int = 0,
) {
    val sending get() = pendingSends.isNotEmpty()

    // Leave completed rows in place until Done so rapid taps never hit a shifted arrow.
    val draftRows get() = if (sentInEdit.isEmpty()) drafts else (drafts + sentInEdit).sortedByDescending { it.id }

    fun toggleDraftEdit(): State {
        if (view != View.SAVED || busy != null || sending || message != null) return this
        if (!editingDrafts && drafts.isEmpty()) return this
        return copy(editingDrafts = !editingDrafts, sentInEdit = emptyList())
    }

    fun requestQuickSend(note: Draft, confirmResend: Boolean = false): State {
        if (!editingDrafts || busy != null || message != null || note.text.isBlank()) return this
        if (note !in drafts || note in pendingSends) return this
        if (confirmResend) {
            if (view != View.RESEND || selected != note || !note.uncertain) return this
        } else if (view != View.SAVED) return this
        if (!connected) return copy(view = View.SETTINGS, selected = null)
        if (note.uncertain && !confirmResend) {
            if (sending) return this
            return copy(view = View.RESEND, selected = note)
        }
        return copy(view = View.SAVED, selected = null, pendingSends = pendingSends + note)
    }

    fun quickSendFinished(result: SendResult, remaining: List<Draft>): State {
        val note = pendingSends.first()
        return if (result == SendResult.SENT) {
            copy(drafts = remaining, sentInEdit = sentInEdit + note, pendingSends = pendingSends.drop(1))
        } else {
            val stopped = if (pendingSends.size > 1) " Other queued drafts were not sent." else ""
            copy(drafts = remaining, pendingSends = emptyList(), message = result.failureMessage() + stopped)
        }
    }

    fun requestRemoval(note: Draft): State {
        if (busy != null || sending || message != null) return this
        val valid = when (view) {
            View.SAVED -> editingDrafts && note in drafts
            View.REVIEW -> note == selected
            else -> false
        }
        return if (valid) copy(view = View.REMOVE, selected = note) else this
    }

    // Keep edit mode active across confirmations so another draft can be removed.
    fun cancelConfirmation(): State = if (editingDrafts) copy(view = View.SAVED, selected = null)
        else copy(view = View.REVIEW)

    fun removed(remaining: List<Draft>): State = copy(
        view = if (editingDrafts) View.SAVED else View.HOME,
        drafts = remaining,
        selected = null,
        editingDrafts = editingDrafts && (remaining.isNotEmpty() || sentInEdit.isNotEmpty()),
    )
}

fun SendResult.failureMessage(): String? = when (this) {
    SendResult.SENT -> null
    SendResult.AUTH -> "Invalid Notion key. Replace it in Settings."
    SendResult.PAGE -> "Check page access and Insert content in Notion."
    SendResult.OFFLINE -> "No connection. Your draft is saved. Try again when online."
    SendResult.RATE -> "Notion is busy. Wait a minute before sending again."
    SendResult.UNCERTAIN -> "Check Notion before retrying. Notion didn’t confirm delivery."
    SendResult.REJECTED -> "Notion couldn’t accept this note. Your draft is saved."
}
