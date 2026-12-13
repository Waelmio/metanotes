package app.metanotes.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/** The DataStore that holds only encrypted passwords (left out of backups and device transfers). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class CredentialsStore

/**
 * Keeps each account's app password, encrypted with an AES key that lives in the Android Keystore (the phone's
 * key safe: the key can be used but never copied out). The encrypted bytes are kept in DataStore. The key needs
 * no screen unlock, so background sync can use it.
 *
 * If the key is gone (a restored backup, a reset Keystore), the password can't be read: [password] then gives
 * null and the app asks to log in again.
 */
@Singleton
class CredentialStore @Inject constructor(@param:CredentialsStore private val store: DataStore<Preferences>) {
    private fun key(accountId: Long) = stringPreferencesKey("password_$accountId")

    suspend fun save(accountId: Long, password: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val sealed = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        val text = b64(cipher.iv) + ":" + b64(sealed)
        store.edit { it[key(accountId)] = text }
    }

    suspend fun password(accountId: Long): String? {
        val text = store.data.first()[key(accountId)] ?: return null
        return try {
            val (iv, sealed) = text.split(':', limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: return null, GCMParameterSpec(128, iv))
            String(cipher.doFinal(sealed), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    suspend fun remove(accountId: Long) {
        store.edit { it.remove(key(accountId)) }
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? = (keyStore().getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey

    @Synchronized
    private fun secretKey(): SecretKey = existingKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        generateKey()
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "metanotes_credentials"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
