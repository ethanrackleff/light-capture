package dev.rackleff.inbox

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A code binds one page to one credential. Never include either in logs or UI state. */
class Pairing private constructor(val pageId: String, val token: String) {
    companion object {
        private const val PREFIX = "capture:v1:"
        private val page = Regex("[a-f0-9]{32}")

        fun parse(code: String): Pairing? {
            if (code.length > 320 || !code.startsWith(PREFIX)) return null
            val payload = code.removePrefix(PREFIX)
            val id = payload.substringBefore(':')
            val token = payload.substringAfter(':', "")
            if (!page.matches(id) || !Connection.valid(token)) return null
            return Pairing(id, token)
        }
    }

    internal fun encoded() = "$PREFIX$pageId:$token"
    override fun toString() = "Pairing(redacted)"
}

/** The private file contains a fresh 12-byte IV followed by ciphertext and its GCM tag. */
class Connection(private val directory: File) {
    private val file = File(directory, "notion.v1")

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "inbox.notion.v1"
        private const val CIPHER = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private val lock = Any()
        private val pattern = Regex("""(?:ntn_|secret_)[A-Za-z0-9_-]{32,256}""")

        fun valid(token: String): Boolean = pattern.matches(token)
    }

    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun createKey(): SecretKey {
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(ALIAS, purposes)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }.generateKey()
    }

    fun save(pairing: Pairing) {
        synchronized(lock) {
            val key = store().getKey(ALIAS, null) as? SecretKey ?: createKey()
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == IV_BYTES)
            val bytes = pairing.encoded().toByteArray(Charsets.US_ASCII)
            val encrypted = try { cipher.doFinal(bytes) } finally { bytes.fill(0) }
            directory.mkdirs()
            val pending = File.createTempFile("notion", ".tmp", directory)
            try {
                pending.outputStream().use {
                    it.write(cipher.iv)
                    it.write(encrypted)
                    it.fd.sync()
                }
                Files.move(
                    pending.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
                )
            } finally {
                pending.delete()
            }
        }
    }

    /** Restoring app data without its device-bound key requires a new pairing. */
    fun read(): Pairing? = synchronized(lock) {
        if (file.length() !in 29L..512L) return null
        try {
            val key = store().getKey(ALIAS, null) as? SecretKey ?: return null
            val packed = file.readBytes()
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed, 0, IV_BYTES))
            val bytes = cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES)
            try { Pairing.parse(String(bytes, Charsets.US_ASCII)) } finally { bytes.fill(0) }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    fun clear() {
        synchronized(lock) {
            Files.deleteIfExists(file.toPath())
            store().deleteEntry(ALIAS)
        }
    }
}
