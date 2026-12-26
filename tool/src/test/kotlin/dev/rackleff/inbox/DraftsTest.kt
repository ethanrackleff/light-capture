package dev.rackleff.inbox

import java.io.File
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class DraftsTest {
    private lateinit var folder: File
    private lateinit var store: Drafts
    @BeforeTest fun setup() {
        folder = Files.createTempDirectory("inbox-test").toFile()
        store = Drafts(folder)
    }
    @AfterTest fun teardown() { folder.deleteRecursively() }

    private fun editList() = State(view = View.SAVED, busy = null, connected = true,
        drafts = store.list()).toggleDraftEdit()

    @Test fun quickSendsAreOrderedAndDoNotMoveTargetsOrSendTheSameRowTwice() {
        val first = store.newText(11, "Same title")
        val second = store.newText(12, "Same title")
        val third = store.newText(13, "A third note")
        val rows = store.list()
        var state = editList().requestQuickSend(second).requestQuickSend(second).requestQuickSend(first)
        assertEquals(listOf(second, first), state.pendingSends)
        assertEquals(state, state.requestRemoval(second))
        assertEquals(state, state.toggleDraftEdit())
        val requests = mutableListOf<Long>()
        for (note in listOf(second, first, third)) {
            assertEquals(note, state.pendingSends.first())
            val result = store.send(note) { requests.add(note.id); SendResult.SENT }
            state = state.quickSendFinished(result, store.list())
            assertEquals(rows, state.draftRows)
            assertEquals(store.list(), state.drafts)
            assertTrue(state.editingDrafts)
            assertEquals(View.SAVED, state.view)
            assertEquals(state, state.requestQuickSend(note))
            assertEquals(state, state.requestRemoval(note))
            if (note == second) state = state.requestQuickSend(third)
        }
        assertEquals(listOf(12L, 11L, 13L), requests)
        assertFalse(state.sending)
        val done = state.toggleDraftEdit()
        assertFalse(done.editingDrafts)
        assertTrue(done.draftRows.isEmpty())
        assertTrue(Drafts(folder).list().isEmpty())
    }

    @Test fun quickSendRequiresEditModeAndCurrentTextAndNeverQueuesRawAudio() {
        val note = store.newText(42, "Draft")
        val audio = File(folder, "43.pcm").apply { writeBytes(byteArrayOf(1, 2)) }
        val editing = editList()
        val saved = editing.toggleDraftEdit()
        assertEquals(saved, saved.requestQuickSend(note))
        assertEquals(editing, editing.requestQuickSend(note.copy(text = "Old text")))
        assertEquals(listOf(note), editing.drafts)
        assertFailsWith<IllegalArgumentException> { Draft(43, "") }
        assertTrue(audio.exists())
        val disconnected = editing.copy(connected = false).requestQuickSend(note)
        assertEquals(View.SETTINGS, disconnected.view)
        assertFalse(disconnected.sending)
        assertEquals(editing.drafts, store.list())
    }

    @Test fun uncertainQuickSendRequiresExplicitResendAndCancelRestoresList() {
        val note = Draft(42, "Maybe delivered", uncertain = true)
        store.save(note)
        val other = store.newText(43, "Wait")
        val editing = editList()
        val confirm = editing.requestQuickSend(note)
        assertEquals(View.RESEND, confirm.view)
        assertFalse(confirm.sending)
        assertEquals(confirm, confirm.requestQuickSend(note))
        assertEquals(confirm, confirm.requestQuickSend(other, confirmResend = true))
        assertEquals(editing, confirm.cancelConfirmation())
        val retry = confirm.requestQuickSend(note, confirmResend = true)
        assertEquals(View.SAVED, retry.view)
        assertNull(retry.selected)
        assertEquals(listOf(note), retry.pendingSends)
        assertEquals(retry, retry.requestQuickSend(note))
    }

    @Test fun offlineRetryCannotClearAnEarlierUnconfirmedDelivery() {
        val original = store.newText(97, "Check before resending")
        val first = editList().requestQuickSend(original)
        val uncertain = store.send(original) { SendResult.UNCERTAIN }
        val stopped = first.quickSendFinished(uncertain, store.list()).copy(message = null)
        val note = stopped.drafts.single()
        assertTrue(note.uncertain)
        val retry = stopped.requestQuickSend(note).requestQuickSend(note, confirmResend = true)
        val offline = store.send(retry.pendingSends.single()) { SendResult.OFFLINE }
        val after = retry.quickSendFinished(offline, store.list()).copy(message = null)
        assertEquals(note, Drafts(folder).list().single())
        assertEquals(View.RESEND, after.requestQuickSend(note).view)
        assertFalse(after.requestQuickSend(note).sending)
    }

    @Test fun failedQuickSendStopsQueueAndKeepsUnsentNotes() {
        val first = store.newText(201, "One")
        val next = store.newText(202, "Two")
        for (failure in SendResult.entries.filter { it != SendResult.SENT }) {
            store.save(first)
            val busy = editList().requestQuickSend(first).requestQuickSend(next)
            val result = store.send(first) { failure }
            val stopped = busy.quickSendFinished(result, store.list())
            assertFalse(stopped.sending)
            assertTrue(stopped.editingDrafts)
            assertNotNull(stopped.message)
            assertEquals(stopped, stopped.requestQuickSend(next))
            assertEquals(listOf(next, first.copy(uncertain = failure == SendResult.UNCERTAIN)), stopped.drafts)
            assertEquals(stopped.drafts, Drafts(folder).list())
        }
    }

    @Test fun editModeRejectsStaleDeletesAndCancelKeepsTheSelectedNote() {
        val note = store.newText(501, "A draft")
        val saved = State(view = View.SAVED, drafts = store.list(), busy = null)
        assertEquals(saved, saved.requestRemoval(note))
        val editing = saved.toggleDraftEdit()
        assertTrue(editing.editingDrafts)
        assertEquals(editing, editing.requestRemoval(note.copy(id = 502)))
        val confirm = editing.requestRemoval(note)
        assertEquals(View.REMOVE, confirm.view)
        assertEquals(note, confirm.selected)
        assertEquals(editing, confirm.cancelConfirmation())
        assertEquals(saved, confirm.cancelConfirmation().toggleDraftEdit())
        assertEquals(listOf(note), store.list())
    }

    @Test fun deleteFromDraftsUsesTheChosenIdAndExitsEditModeAfterLastDraft() {
        val first = store.newText(101, "Same title")
        val second = store.newText(102, "Same title")
        val third = assertNotNull(store.newTranscript(103, "Spoken note"))
        var state = State(view = View.SAVED, drafts = store.list(), busy = null).toggleDraftEdit()
        for (note in listOf(second, third, first)) {
            val confirm = state.requestRemoval(note)
            assertEquals(View.REMOVE, confirm.view)
            assertEquals(note, confirm.selected)
            store.discard(checkNotNull(confirm.selected).id)
            val remaining = state.drafts - note
            state = confirm.removed(store.list())
            assertEquals(View.SAVED, state.view)
            assertNull(state.selected)
            assertEquals(remaining, state.drafts)
            assertEquals(remaining.isNotEmpty(), state.editingDrafts)
        }
        assertFalse(state.toggleDraftEdit().editingDrafts)
    }

    @Test fun deletingFromNoteRetainsTheOriginalCancelAndDeleteDestinations() {
        val note = store.newText(102, "Current note")
        val review = State(view = View.REVIEW, selected = note, busy = null)
        assertEquals(review, review.requestRemoval(Draft(103, "Different draft")))
        val confirm = review.requestRemoval(note)
        assertEquals(review, confirm.cancelConfirmation())
        assertEquals(View.HOME, confirm.removed(emptyList()).view)
        val busy = review.copy(busy = "Sending…")
        assertEquals(busy, busy.requestRemoval(note))
    }

    @Test fun typedNotesSurviveRestartAndEditWithoutCreatingARecording() {
        val text = "Pick up coffee\nCall Sam after the ride 🚲"
        val note = store.newText(210, "  $text  ")
        assertEquals(Draft(210, text), note)
        assertEquals(listOf("210.note"), folder.list()!!.toList())
        val restarted = Drafts(folder)
        assertEquals(note, restarted.list().single())
        val edited = note.copy(text = "Call Sam after the ride")
        restarted.save(edited)
        assertEquals(edited, store.list().single())
        assertFalse(File(folder, "210.pcm").exists())
    }

    @Test fun blankTypedNoteDoesNotCreateADraft() {
        assertFailsWith<IllegalArgumentException> { store.newText(10, " \t\n ") }
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    @Test fun typingPreservesExistingNotesAndUnfinishedRecordingsWithTheSameTime() {
        val pcm = File(folder, "45.pcm")
        pcm.writeBytes(byteArrayOf(1, 2))
        val previous = Draft(46, "Older transcript", uncertain = true)
        store.save(previous)
        val written = store.newText(45, "New note")
        assertEquals(47L, written.id)
        assertEquals(listOf(written, previous), store.list())
        assertContentEquals(byteArrayOf(1, 2), pcm.readBytes())
        val spoken = assertNotNull(store.newTranscript(45, "Transcript"))
        assertEquals(48L, spoken.id)
        assertEquals(listOf(spoken, written, previous), Drafts(folder).list())
        assertContentEquals(byteArrayOf(1, 2), pcm.readBytes())
    }

    @Test fun writtenNoteStaysLocalUntilSendAndSurvivesAnOfflineAttempt() {
        val note = store.newText(101, "Bring a light")
        assertEquals(note, store.list().single())
        assertEquals(SendResult.OFFLINE, store.send(note) { SendResult.OFFLINE })
        assertEquals(note, Drafts(folder).list().single())
        assertEquals(SendResult.SENT, store.send(note) { SendResult.SENT })
        assertTrue(store.list().isEmpty())
    }

    @Test fun textlessRecordingsNeverCreateDraftsOrFiles() {
        for (text in listOf(null, "", "  ", "\n\t\r", "\u00a0")) {
            assertNull(store.newTranscript(42, text))
            assertTrue(Drafts(folder).list().isEmpty())
            assertTrue(folder.listFiles()!!.isEmpty())
        }
        val note = assertNotNull(store.newTranscript(42, "  an idea\nwith a 🐕  "))
        assertEquals(Draft(42, "an idea\nwith a 🐕"), note)
        assertEquals(listOf("42.note"), folder.list()!!.toList())
        assertEquals(listOf(note), Drafts(folder).list())
    }

    @Test fun oldAudioAndBlankNotesStayOutOfDraftsEvenAfterRestart() {
        val kept = store.newText(5, "A real note")
        val pending = Draft(6, "Check Notion", uncertain = true)
        store.save(pending)
        val old = File(folder, "7.pcm").apply { writeBytes(byteArrayOf(7, 8)) }
        File(folder, "8.pcm").createNewFile()
        File(folder, "9.note").writeText("pending\n  \t")
        File(folder, "10.note").writeText("draft\n")
        File(folder, "11.note").createNewFile()
        assertEquals(listOf(pending, kept), Drafts(folder).list())
        for (note in store.list()) store.discard(note.id)
        val empty = editList()
        assertFalse(empty.editingDrafts)
        assertTrue(empty.draftRows.isEmpty())
        assertContentEquals(byteArrayOf(7, 8), old.readBytes())
        assertTrue(Drafts(folder).list().isEmpty())
    }

    @Test fun captureKeepsPcmInMemoryInLittleEndianAndCapsAtThreeMinutes() {
        val buffer = RecordingBuffer()
        assertTrue(buffer.finish().isEmpty())
        buffer.append(shortArrayOf(0x1234, -2))
        assertContentEquals(byteArrayOf(0x34, 0x12, -2, -1), buffer.finish())
        buffer.append(ShortArray(HZ - 2))
        assertEquals(1, buffer.seconds)
        repeat(MAX_SECONDS - 1) { buffer.append(ShortArray(HZ)) }
        buffer.append(shortArrayOf(7, 8))
        assertEquals(MAX_SECONDS, buffer.seconds)
        assertEquals(HZ * MAX_SECONDS * 2, buffer.finish().size)
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    @Test fun pendingSendsAreNeverReplayedOnRestart() {
        val note = Draft(42, "test")
        store.save(note)
        assertEquals(SendResult.UNCERTAIN, store.send(note) {
            assertEquals(note.copy(uncertain = true), Drafts(folder).list().single())
            SendResult.UNCERTAIN
        })
        val stopped = Drafts(folder).list().single()
        assertTrue(stopped.uncertain)
        var attempts = 0
        assertFailsWith<IllegalStateException> { store.send(note) { attempts++; SendResult.SENT } }
        assertEquals(0, attempts)
        assertEquals(SendResult.SENT, store.send(stopped) { SendResult.SENT })
        assertTrue(store.list().isEmpty())
        assertFailsWith<IllegalStateException> { store.send(stopped) { attempts++; SendResult.SENT } }
        assertEquals(0, attempts)
    }

    @Test fun crashDuringAppendRetainsTextAndRequiresConfirmation() {
        val note = Draft(307, "check the garden")
        store.save(note)
        assertFailsWith<java.io.IOException> {
            store.send(note) { throw java.io.IOException("lost reply") }
        }
        val recovered = Drafts(folder).list().single()
        assertEquals(note.copy(uncertain = true), recovered)
        store.save(recovered.copy(text = "check the garden tomorrow"))
        assertTrue(Drafts(folder).list().single().uncertain)
    }

    @Test fun offlineAndInvalidCredentialsPreserveTheOriginal() {
        for (failure in listOf(SendResult.OFFLINE, SendResult.RATE, SendResult.AUTH, SendResult.PAGE)) {
            val note = Draft(43, "edited text")
            store.save(note)
            assertEquals(failure, store.send(note) { failure })
            assertEquals(note, store.list().single())
        }
    }

    @Test fun saveOnlyNonblankTextAndDiscardJustSelectedDraft() {
        assertFails { store.save(Draft(2, "   ")) }
        store.save(Draft(10, "first"))
        store.save(Draft(20, "second"))
        assertEquals(listOf(20L, 10L), store.list().map { it.id })
        store.discard(20)
        assertEquals("first", store.list().single().text)
    }

    @Test fun speechModelIsVerifiedAndReused() = runBlocking {
        val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        var reads = 0
        val model = SpeechModel(folder, { path ->
            when (path) {
                "speech/size.txt" -> "3".encodeToByteArray()
                "speech/part-000.bin" -> { reads++; "abc".encodeToByteArray() }
                else -> error("Unexpected asset")
            }
        }, hash)
        assertEquals("abc", model.prepare().readText())
        assertEquals("abc", model.prepare().readText())
        assertEquals(1, reads)
    }

    @Test fun failedModelInstallDoesNotLeaveAnAudioDraft() = runBlocking {
        val speech = Speech(folder) { path ->
            if (path.endsWith("size.txt")) "3".encodeToByteArray() else "bad".encodeToByteArray()
        }
        assertEquals("", speech.transcribe(ByteArray(0)))
        assertFailsWith<IllegalStateException> {
            store.newTranscript(99, speech.transcribe(byteArrayOf(1, 2)))
        }
        assertTrue(folder.listFiles()!!.isEmpty())
        assertTrue(Drafts(folder).list().isEmpty())
    }

    @Test fun pairingRejectsUrlsAndMalformedCredentials() {
        val demo = "ntn_" + "X".repeat(50)
        assertTrue(Connection.valid(demo))
        for (bad in listOf("", "ntn_", "https://example.org/" + demo, "Bearer $demo", "$demo\n")) {
            assertFalse(Connection.valid(bad))
        }
    }
}
