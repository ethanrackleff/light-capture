package dev.rackleff.inbox

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class Draft(val id: Long, val text: String, val uncertain: Boolean = false) {
    init { require(text.isNotBlank()) }
}

class Drafts(private val root: File) {
    init { check(root.isDirectory || root.mkdirs()) }

    private fun note(id: Long) = File(root, "$id.note")

    fun newTranscript(time: Long, text: String?): Draft? =
        if (text.isNullOrBlank()) null else newText(time, text)

    fun newText(time: Long, text: String): Draft = synchronized(createLock) {
        require(text.isNotBlank())
        var id = time
        // Reserve timestamps of legacy recordings without importing or deleting them.
        while (note(id).exists() || File(root, "$id.pcm").exists()) id++
        Draft(id, text.trim()).also { save(it) }
    }

    fun list(): List<Draft> = checkNotNull(root.listFiles())
        .filter { it.isFile && it.extension == "note" }
        .mapNotNull { file ->
            val id = file.nameWithoutExtension.toLongOrNull() ?: return@mapNotNull null
            val content = file.readText()
            val text = content.substringAfter('\n', missingDelimiterValue = "")
            if (text.isBlank()) return@mapNotNull null
            check(content.startsWith("draft\n") || content.startsWith("pending\n"))
            Draft(id, text, content.startsWith("pending\n"))
        }
        .sortedByDescending { it.id }

    fun save(draft: Draft) {
        val temp = File.createTempFile("write", ".tmp", root)
        try {
            temp.outputStream().use {
                val header = if (draft.uncertain) "pending\n" else "draft\n"
                it.write((header + draft.text).encodeToByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), note(draft.id).toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    fun discard(id: Long) {
        Files.deleteIfExists(note(id).toPath())
    }

    // Serialize across screen recreations. Never blindly repeat an append after process death.
    fun send(draft: Draft, post: () -> SendResult): SendResult = synchronized(sendLock) {
        check(draft.text.isNotBlank() && draft == list().find { it.id == draft.id })
        save(draft.copy(uncertain = true))
        val result = post()
        when (result) {
            SendResult.SENT -> discard(draft.id)
            SendResult.UNCERTAIN -> Unit
            // A failed retry cannot rule out delivery of an earlier attempt.
            else -> if (!draft.uncertain) save(draft)
        }
        result
    }

    private companion object {
        val createLock = Any()
        val sendLock = Any()
    }
}
