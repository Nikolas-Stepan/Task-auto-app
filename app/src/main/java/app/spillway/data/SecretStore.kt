package app.spillway.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API keys encrypted with an AES-GCM key that never leaves the Android Keystore (hardware-backed where
 * available). Values are never logged, never shown again after entry (only the last 4 characters) and never
 * placed into prompts – providers receive them only as an authentication header.
 */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("spillway_secrets", Context.MODE_PRIVATE)
    private val alias = "spillway.secrets.v1"

    @Synchronized
    private fun key(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        check(create) { "Protected storage unavailable" }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun put(ref: String, value: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(create = true)) }
        val enc = c.doFinal(value.toByteArray(Charsets.UTF_8))
        val edit = prefs.edit().putString(ref,
            Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP))
        if (ref == "backup.recovery-code") edit.remove("$ref.hint") else edit.putString("$ref.hint", value.takeLast(4))
        check(edit.commit()) { "Could not save to protected storage" }
    }

    fun get(ref: String): String? {
        val stored = prefs.getString(ref, null) ?: return null
        val (iv, data) = stored.split(":").takeIf { it.size == 2 } ?: return null
        return runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrNull()
    }

    fun has(ref: String) = prefs.contains(ref)
    fun hint(ref: String): String? = prefs.getString("$ref.hint", null)
    fun remove(ref: String) { prefs.edit().remove(ref).remove("$ref.hint").commit() }
}
