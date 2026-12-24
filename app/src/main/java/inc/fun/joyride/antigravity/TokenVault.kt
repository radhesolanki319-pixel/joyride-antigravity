package inc.`fun`.joyride.antigravity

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
 * Refresh token ki tijori — Android Keystore ki chaabi se
 * AES-GCM band karke rakhta hai. Token saaf text me disk par
 * kabhi nahi rehta, aur log/chat me bhi kabhi nahi jata.
 * Har galti par khaali jawab, app kabhi nahi girega.
 */
class TokenVault(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun putRefreshToken(token: String): Boolean {
        val clean = token.trim()
        if (clean.isBlank() || clean.length > 16384) return false
        return synchronized(LOCK) {
            try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, secretKey())
                val encrypted = cipher.doFinal(clean.toByteArray(Charsets.UTF_8))
                val committed = prefs.edit()
                    .putString(KEY_CIPHER, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                    .commit()
                committed && getRefreshTokenLocked() == clean
            } catch (ignored: Throwable) {
                false
            }
        }
    }

    fun getRefreshToken(): String = synchronized(LOCK) { getRefreshTokenLocked() }

    private fun getRefreshTokenLocked(): String {
        return try {
            val cipherText = prefs.getString(KEY_CIPHER, null) ?: return ""
            val iv = prefs.getString(KEY_IV, null) ?: return ""
            if (cipherText.length > 90000 || iv.length > 256) return ""
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(cipherText, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (ignored: Throwable) {
            ""
        }
    }

    fun clearRefreshToken(): Boolean = synchronized(LOCK) {
        try {
            prefs.edit().remove(KEY_CIPHER).remove(KEY_IV).commit() &&
                prefs.getString(KEY_CIPHER, null).isNullOrEmpty()
        } catch (ignored: Throwable) {
            false
        }
    }

    fun putEmail(email: String) {
        try {
            prefs.edit().putString(KEY_EMAIL, email.trim().take(254)).apply()
        } catch (ignored: Throwable) {
        }
    }

    fun getEmail(): String = try {
        prefs.getString(KEY_EMAIL, "") ?: ""
    } catch (ignored: Throwable) {
        ""
    }

    fun clearEmail() {
        try {
            prefs.edit().remove(KEY_EMAIL).apply()
        } catch (ignored: Throwable) {
        }
    }

    fun putModel(model: String) {
        try {
            prefs.edit().putString(KEY_MODEL, model.trim().take(128)).apply()
        } catch (ignored: Throwable) {
        }
    }

    fun getModel(): String = try {
        prefs.getString(KEY_MODEL, "") ?: ""
    } catch (ignored: Throwable) {
        ""
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private val LOCK = Any()
        private const val PREFS = "joyride_anti_vault"
        private const val KEY_CIPHER = "refresh_cipher"
        private const val KEY_IV = "refresh_iv"
        private const val KEY_EMAIL = "login_email"
        private const val KEY_MODEL = "model_name"
        private const val KEY_ALIAS = "joyride_anti_token"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
