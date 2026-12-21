package de.scanvault.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Verschlüsselt/entschlüsselt Geheimnisse – zur Testbarkeit als Schnittstelle. */
interface SecretCipher {
    fun encrypt(plain: String): String
    fun decrypt(cipher: String): String
}

/**
 * AES-256-GCM mit einem Schlüssel aus dem Android Keystore. Der Schlüssel ist nicht exportierbar;
 * gespeichert wird nur Base64(IV ‖ Ciphertext). Leere Eingaben bleiben leer.
 */
class KeystoreSecretCipher(private val alias: String = "scanvault_secrets_v1") : SecretCipher {

    private val keyStore: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun key(): SecretKey {
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    override fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    override fun decrypt(cipher: String): String {
        if (cipher.isEmpty()) return ""
        val raw = Base64.decode(cipher, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        return String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }
}

/** Nur für Tests: keine Verschlüsselung. */
class PlainSecretCipher : SecretCipher {
    override fun encrypt(plain: String) = plain
    override fun decrypt(cipher: String) = cipher
}

/** Logging ohne Inhalte: Token, Passwörter und Dokumenttexte werden nie geloggt. */
object SafeLog {
    private const val TAG = "ScanVault"
    fun i(msg: String) { runCatching { android.util.Log.i(TAG, redact(msg)) } }
    fun w(msg: String, t: Throwable? = null) { runCatching { android.util.Log.w(TAG, redact(msg) + (t?.let { " (${it.javaClass.simpleName}: ${redact(it.message ?: "")})" } ?: "")) } }

    private val TOKEN = Regex("""(?i)(token|authorization|password|passwort)\s*[:=]\s*\S+""")
    fun redact(s: String): String = s.replace(TOKEN, "$1=***")
}
