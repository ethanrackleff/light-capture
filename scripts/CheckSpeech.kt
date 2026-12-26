import dev.rackleff.inbox.HZ
import dev.rackleff.inbox.Speech
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Random
import javax.sound.sampled.AudioSystem
import kotlinx.coroutines.runBlocking

// Exercise the actual Kotlin + JNI path, including extraction of the bundled model.
fun main(args: Array<String>) = runBlocking {
    val folder = Files.createTempDirectory("inbox-speech-test").toFile()
    try {
        val original = AudioSystem.getAudioInputStream(File(args.single())).use {
            check(it.format.sampleRate == HZ.toFloat() && it.format.channels == 1)
            check(it.format.sampleSizeInBits == 16 && !it.format.isBigEndian)
            it.readBytes()
        }
        val speech = Speech(folder) { File("tool/src/main/assets", it).readBytes() }
        suspend fun words(label: String, pcm: ByteArray): String {
            val buffer = dev.rackleff.inbox.RecordingBuffer()
            val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            while (samples.hasRemaining()) {
                val frame = ShortArray(minOf(samples.remaining(), HZ / 50))
                samples.get(frame)
                buffer.append(frame)
            }
            val captured = buffer.finish()
            check(captured.contentEquals(pcm))
            val text = speech.transcribe(captured)
            println("$label → $text")
            return text.lowercase().replace(Regex("[^a-z]+"), " ").trim()
        }
        fun mapSamples(transform: (Int) -> Int): ByteArray {
            val result = original.copyOf()
            val samples = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (i in 0 until samples.capacity()) {
                samples.put(i, transform(samples[i].toInt()).coerceIn(-32768, 32767).toShort())
            }
            return result
        }
        val expected = "and so my fellow americans ask not what your country can do for you " +
            "ask what you can do for your country"
        check(words("Normal", original) == expected)
        check(words("Quiet", mapSamples { it / 8 }) == expected)
        check(words("Empty", ByteArray(0)).isEmpty())
        check(words("Interrupted", original.copyOf(640)).isEmpty())
        check(words("Silence", ByteArray(HZ * 2)).isEmpty())
        check(words("Tap", ByteArray(HZ * 2).apply { this[HZ + 1] = 127 }).isEmpty())
        val rng = Random(42)
        val noise = mapSamples { (85 * rng.nextGaussian()).toInt() }
        check(words("Background noise", noise).isEmpty())
        val block = original + ByteArray(2 * HZ)
        val longNote = words("Multiple windows", block + block + block)
        check(longNote.split("what you can do for your country").size == 4)
        println("Speech checks passed")
    } finally {
        folder.deleteRecursively()
    }
}
