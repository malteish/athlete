package malteish.athlete.backup

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Optional encryption of a backup file, format `athlete-enc/1` (spec 4, Sicherung 4). Documented in
 * docs/formats/backup-format.md. The key comes from the passphrase with PBKDF2-HMAC-SHA256 and a random salt per
 * file; the content is encrypted in chunks with AES-256-GCM, so neither side needs the whole file in memory and a
 * cut-off file is detected (the last chunk carries a "final" flag in its nonce).
 */
object BackupEncryption {
    val MAGIC = "ATHENC1\n".toByteArray(Charsets.US_ASCII)
    const val KDF_PBKDF2_SHA256: Int = 1
    const val DEFAULT_ITERATIONS = 600_000
    const val MAX_ITERATIONS = 10_000_000
    const val CHUNK_SIZE = 64 * 1024
    const val SALT_SIZE = 16
    const val KEY_CHECK_SIZE = 16
    private const val TAG_BITS = 128
    private const val TAG_SIZE = TAG_BITS / 8
    private val KEY_CHECK_LABEL = "athlete-enc/1 key check".toByteArray(Charsets.US_ASCII)

    class Keys(val encryption: ByteArray, val check: ByteArray)

    fun deriveKeys(passphrase: CharArray, salt: ByteArray, iterations: Int): Keys {
        val spec = PBEKeySpec(passphrase, salt, iterations, 512)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(bytes, 32, 32, "HmacSHA256"))
            val check = mac.doFinal(KEY_CHECK_LABEL).copyOf(KEY_CHECK_SIZE)
            return Keys(bytes.copyOf(32), check)
        } finally {
            spec.clearPassword()
        }
    }

    /** Whether [head] (the first bytes of a file) starts an encrypted backup. */
    fun isEncrypted(head: ByteArray): Boolean = head.size >= MAGIC.size && head.copyOf(MAGIC.size).contentEquals(MAGIC)

    fun encrypt(out: OutputStream, passphrase: CharArray, iterations: Int = DEFAULT_ITERATIONS, random: SecureRandom = SecureRandom()): OutputStream {
        val salt = ByteArray(SALT_SIZE).also(random::nextBytes)
        val keys = deriveKeys(passphrase, salt, iterations)
        val header = ByteArrayOutputStream().also { b ->
            DataOutputStream(b).apply {
                write(MAGIC)
                writeByte(KDF_PBKDF2_SHA256)
                writeInt(iterations)
                writeByte(salt.size)
                write(salt)
                writeInt(CHUNK_SIZE)
                write(keys.check)
            }
        }.toByteArray()
        out.write(header)
        return ChunkEncryptor(out, keys.encryption, header)
    }

    /**
     * Opens an encrypted stream. Throws [BackupException] with [BackupException.Kind.WRONG_PASSPHRASE] before any
     * content is read when the passphrase does not match.
     */
    fun decrypt(input: InputStream, passphrase: CharArray): InputStream {
        val din = DataInputStream(input.buffered())
        val headerBytes = ByteArrayOutputStream()
        val h = DataOutputStream(headerBytes)
        try {
            val magic = ByteArray(MAGIC.size).also(din::readFully)
            if (!magic.contentEquals(MAGIC)) throw BackupException(BackupException.Kind.NOT_A_BACKUP, "no encryption header")
            h.write(magic)
            val kdf = din.readUnsignedByte().also(h::writeByte)
            if (kdf != KDF_PBKDF2_SHA256) throw BackupException(BackupException.Kind.UNSUPPORTED_VERSION, "unknown key derivation $kdf")
            val iterations = din.readInt().also(h::writeInt)
            if (iterations !in 1..MAX_ITERATIONS) throw BackupException(BackupException.Kind.CORRUPT, "iterations out of range")
            val saltSize = din.readUnsignedByte().also(h::writeByte)
            if (saltSize !in 8..64) throw BackupException(BackupException.Kind.CORRUPT, "salt size out of range")
            val salt = ByteArray(saltSize).also(din::readFully).also(h::write)
            val chunk = din.readInt().also(h::writeInt)
            if (chunk !in 1024..(16 shl 20)) throw BackupException(BackupException.Kind.CORRUPT, "chunk size out of range")
            val check = ByteArray(KEY_CHECK_SIZE).also(din::readFully).also(h::write)
            val keys = deriveKeys(passphrase, salt, iterations)
            if (!MessageDigest.isEqual(keys.check, check)) throw BackupException(BackupException.Kind.WRONG_PASSPHRASE, "passphrase does not match")
            return ChunkDecryptor(din, keys.encryption, headerBytes.toByteArray(), chunk)
        } catch (e: EOFException) {
            throw BackupException(BackupException.Kind.TRUNCATED, "encryption header incomplete", e)
        }
    }

    internal fun nonce(counter: Long, final: Boolean): ByteArray {
        val b = ByteBuffer.allocate(12)
        b.put(0) // counter is 11 bytes big-endian; the top three bytes are always 0 here
        b.put(0)
        b.put(0)
        b.putLong(counter)
        b.put(if (final) 1 else 0)
        return b.array()
    }

    private fun cipher(mode: Int, key: ByteArray, counter: Long, final: Boolean, aad: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce(counter, final)))
            updateAAD(aad)
        }

    private class ChunkEncryptor(out: OutputStream, private val key: ByteArray, private val aad: ByteArray) : FilterOutputStream(out) {
        private val buffer = ByteArray(CHUNK_SIZE)
        private var filled = 0
        private var counter = 0L
        private var closed = false

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var n = len
            while (n > 0) {
                // A full buffer is only sealed when more data follows, so the last chunk is always marked final.
                if (filled == CHUNK_SIZE) seal(final = false)
                val take = minOf(n, CHUNK_SIZE - filled)
                System.arraycopy(b, o, buffer, filled, take)
                filled += take
                o += take
                n -= take
            }
        }

        private fun seal(final: Boolean) {
            out.write(cipher(Cipher.ENCRYPT_MODE, key, counter++, final, aad).doFinal(buffer, 0, filled))
            filled = 0
        }

        override fun flush() {
            out.flush()
        }

        override fun close() {
            if (closed) return
            closed = true
            try {
                seal(final = true)
                out.flush()
            } finally {
                out.close()
            }
        }
    }

    private class ChunkDecryptor(private val input: DataInputStream, private val key: ByteArray, private val aad: ByteArray, chunkSize: Int) : InputStream() {
        private val sealed = ByteArray(chunkSize + TAG_SIZE)
        private var plain = ByteArray(0)
        private var pos = 0
        private var counter = 0L
        private var done = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= plain.size) {
                if (done) return -1
                nextChunk()
            }
            val n = minOf(len, plain.size - pos)
            System.arraycopy(plain, pos, b, off, n)
            pos += n
            return n
        }

        private fun nextChunk() {
            val n = input.readNBytes(sealed, 0, sealed.size)
            if (n == 0) throw BackupException(BackupException.Kind.TRUNCATED, "file ends before its last chunk")
            if (n < TAG_SIZE) throw BackupException(BackupException.Kind.TRUNCATED, "last chunk incomplete")
            // A full chunk can be the last one only if nothing follows it.
            val final = n < sealed.size || input.peekEof()
            try {
                plain = cipher(Cipher.DECRYPT_MODE, key, counter, final, aad).doFinal(sealed, 0, n)
            } catch (e: AEADBadTagException) {
                throw BackupException(
                    if (final) BackupException.Kind.TRUNCATED else BackupException.Kind.CORRUPT,
                    "chunk $counter does not authenticate",
                    e,
                )
            }
            counter++
            pos = 0
            if (final) done = true
        }

        private fun DataInputStream.peekEof(): Boolean {
            if (!markSupported()) throw IOException("mark not supported")
            mark(1)
            val r = read()
            reset()
            return r < 0
        }

        override fun close() = input.close()
    }
}
