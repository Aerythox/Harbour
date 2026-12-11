package com.vertex.harbour.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.vertex.harbour.core.sync.direct.CardHasher
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Where this phone's Directus address and token live. Never in Room (an export copies the .db) and
 * never in the repo: entered on the phone (user decision 2026-12-10).
 */
data class DirectusConnection(val baseUrl: String, val token: String)

interface ConnectionStore {
    /** Null when the phone isn't connected yet, or the saved value can't be read (e.g. restored backup). */
    fun load(): DirectusConnection?
    /** [fromBuild]: the values came built into the app, so a later build may replace them. */
    fun save(connection: DirectusConnection, fromBuild: Boolean = false)
    /** True when the saved connection came built into the app, not typed by an admin. */
    fun savedFromBuild(): Boolean
    fun clear()
}

/** Encrypted with an AES key that stays in the Android Keystore. A backup restored elsewhere can't decrypt it. */
class KeystoreConnectionStore(context: Context) : ConnectionStore {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun load(): DirectusConnection? {
        val url = prefs.getString(KEY_URL, null) ?: return null
        val sealed = prefs.getString(KEY_TOKEN, null) ?: return null
        val token = runCatching { open(sealed) }.getOrNull() ?: return null
        return DirectusConnection(url, token)
    }

    /** Missing on phones saved by the 10 Dec builds, which only ever saved the built-in values. */
    override fun savedFromBuild(): Boolean = prefs.getBoolean(KEY_FROM_BUILD, true)

    override fun save(connection: DirectusConnection, fromBuild: Boolean) {
        prefs.edit().putString(KEY_URL, connection.baseUrl.trim()).putString(KEY_TOKEN, seal(connection.token.trim()))
            .putBoolean(KEY_FROM_BUILD, fromBuild).apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    private fun seal(text: String): String {
        val cipher = Cipher.getInstance(AES_MODE).apply { init(Cipher.ENCRYPT_MODE, aesKey()) }
        val bytes = cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun open(sealed: String): String {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(AES_MODE).apply {
            init(Cipher.DECRYPT_MODE, aesKey(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        }
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }

    private fun aesKey(): SecretKey = keystoreKey(AES_ALIAS) {
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(AES_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    private companion object {
        const val PREFS = "harbour_connection"
        const val KEY_URL = "directus_url"
        const val KEY_TOKEN = "directus_token"
        const val KEY_FROM_BUILD = "from_build"
        const val AES_ALIAS = "harbour_connection_aes"
        const val AES_MODE = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

/**
 * HMAC-SHA256 of a card number with a per-phone key that never leaves the Keystore. The card cache
 * stores only these hashes, never card numbers.
 */
class KeystoreCardHasher : CardHasher {
    private val mac: Mac by lazy {
        val key = keystoreKey(HMAC_ALIAS) {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE).apply {
                init(KeyGenParameterSpec.Builder(HMAC_ALIAS, KeyProperties.PURPOSE_SIGN).build())
            }.generateKey()
        }
        Mac.getInstance("HmacSHA256").apply { init(key) }
    }

    @Synchronized
    override fun hash(cardNumber: String): String =
        mac.doFinal(cardNumber.trim().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private companion object {
        const val HMAC_ALIAS = "harbour_card_hmac"
    }
}

private const val KEYSTORE = "AndroidKeyStore"

private fun keystoreKey(alias: String, create: () -> SecretKey): SecretKey {
    val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    return (store.getKey(alias, null) as? SecretKey) ?: create()
}
