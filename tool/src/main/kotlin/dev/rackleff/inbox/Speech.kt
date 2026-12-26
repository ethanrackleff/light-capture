package dev.rackleff.inbox

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val HZ = 16000
const val MAX_SECONDS = 180
private const val MODEL_SHA256 = "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f"
private const val CHUNK_BYTES = 4 * 1024 * 1024

// Three minutes of mono PCM16 fit in 5.76 MB. Never spool the microphone to disk.
internal class RecordingBuffer {
    private val bytes = ByteBuffer.allocate(HZ * MAX_SECONDS * 2).order(ByteOrder.LITTLE_ENDIAN)
    private val samples = bytes.asShortBuffer()
    val seconds get() = samples.position() / HZ

    fun append(frame: ShortArray) {
        samples.put(frame, 0, minOf(frame.size, samples.remaining()))
    }

    fun finish(): ByteArray {
        val size = samples.position() * 2
        return if (size == bytes.capacity()) bytes.array() else bytes.array().copyOf(size)
    }
}

private object NativeSpeech {
    init { System.loadLibrary("inbox") }
    external fun decode(model: String, pcm: ByteArray): ByteArray
}

// The SDK reads an asset into a ByteArray. Extract in pieces to bound Java heap use.
internal class SpeechModel(
    private val root: File,
    private val readAsset: (String) -> ByteArray,
    private val digest: String = MODEL_SHA256,
) {
    suspend fun prepare(): File {
        val target = File(root, "whisper-$digest.bin")
        val size = readAsset("speech/size.txt").decodeToString().trim().toLong()
        check(size in 1L..100_000_000L)
        if (target.isFile && target.length() == size) return target
        val staging = File(root, "whisper-staging.tmp")
        val hash = MessageDigest.getInstance("SHA-256")
        try {
            staging.outputStream().use { output ->
                var remaining = size
                var index = 0
                while (remaining > 0) {
                    currentCoroutineContext().ensureActive()
                    val number = (index++).toString().padStart(3, '0')
                    val part = readAsset("speech/part-$number.bin")
                    check(part.size.toLong() == minOf(remaining, CHUNK_BYTES.toLong()))
                    hash.update(part)
                    output.write(part)
                    remaining -= part.size
                }
                check(hash.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } == digest)
                output.fd.sync()
            }
            Files.move(staging.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staging.delete()
        }
        return target
    }
}

class Speech(private val root: File, readAsset: (String) -> ByteArray) {
    private val model = SpeechModel(root, readAsset)

    // Only one model in memory even on screen recreation.
    suspend fun transcribe(audio: ByteArray): String = decoding.withLock {
        if (audio.isEmpty()) return@withLock ""
        check(audio.size in 2..HZ * MAX_SECONDS * 2 && audio.size % 2 == 0)
        val path = model.prepare()
        currentCoroutineContext().ensureActive()
        val utf8 = NativeSpeech.decode(path.absolutePath, audio)
        currentCoroutineContext().ensureActive()
        val result = utf8.decodeToString(throwOnInvalidSequence = true).trim()
        // Only remove the old extracted 0.1 model after Whisper has run.
        val old = File(root, "en-0.3.75")
        if (File(old, "am/final.mdl").isFile) old.deleteRecursively()
        result
    }

    private companion object { val decoding = Mutex() }
}
