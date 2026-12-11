package malteish.athlete.backup

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the backup passphrase on this phone for automatic backups, encrypted with a key from the Android key store.
 * The key never leaves the phone, so a restore on a new phone needs the passphrase typed in (spec 4, Sicherung 4).
 */
object PassphraseStore {
    private const val ALIAS = "athlete-backup-passphrase"
    private const val KEY = "passphrase"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun save(prefs: SharedPreferences, passphrase: CharArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val bytes = Charsets.UTF_8.encode(CharBuffer.wrap(passphrase)).let { b -> ByteArray(b.remaining()).also(b::get) }
        val sealed = cipher.doFinal(bytes)
        bytes.fill(0)
        val blob = ByteBuffer.allocate(1 + cipher.iv.size + sealed.size).put(cipher.iv.size.toByte()).put(cipher.iv).put(sealed).array()
        prefs.edit().putString(KEY, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    fun load(prefs: SharedPreferences): CharArray? = runCatching {
        val blob = Base64.decode(prefs.getString(KEY, null) ?: return null, Base64.NO_WRAP)
        val ivSize = blob[0].toInt()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 1, ivSize))
        }
        val plain = cipher.doFinal(blob, 1 + ivSize, blob.size - 1 - ivSize)
        val chars = Charsets.UTF_8.decode(ByteBuffer.wrap(plain))
        plain.fill(0)
        CharArray(chars.remaining()).also(chars::get)
    }.getOrNull()

    fun clear(prefs: SharedPreferences) {
        prefs.edit().remove(KEY).apply()
    }
}
