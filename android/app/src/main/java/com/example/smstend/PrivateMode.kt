package com.example.smstend

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Private mode (Pro): end-to-end encryption between this phone and your browser; the website stores only ciphertext.
 * The scheme is the same as the website's reference (website/app/private.py) and the browser's (private.js), checked
 * by shared test vectors. The private password never leaves the phone; the derived key is kept wrapped by the
 * Android Keystore, so other apps and backups cannot read it.
 */
object PrivateMode {
    const val ITERATIONS = 600_000
    private const val ENC = "e1."
    private const val TAG = "h1."

    // ------------------------------------------------------------------ the scheme (pure, unit-tested)
    class Keys(val enc: ByteArray, val mac: ByteArray)

    fun b64u(data: ByteArray): String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    fun unb64u(text: String): ByteArray = java.util.Base64.getUrlDecoder().decode(text)

    fun derive(password: String, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, iterations, 256)).encoded

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    /** HKDF-SHA256 with no salt, one block (32 bytes): enough for our two 32-byte keys. */
    private fun hkdf(ikm: ByteArray, info: String): ByteArray {
        val prk = hmac(ByteArray(32), ikm)
        return hmac(prk, info.toByteArray() + byteArrayOf(1))
    }

    fun keys(key: ByteArray) = Keys(hkdf(key, "sms-tend enc"), hkdf(key, "sms-tend tag"))

    fun encrypt(keys: Keys, text: String, nonce: ByteArray = ByteArray(12).also { SecureRandom().nextBytes(it) }): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.enc, "AES"), GCMParameterSpec(128, nonce))
        return ENC + b64u(nonce + cipher.doFinal(text.toByteArray()))
    }

    fun decrypt(keys: Keys, value: String): String {
        val raw = unb64u(value.removePrefix(ENC))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.enc, "AES"), GCMParameterSpec(128, raw, 0, 12))
        return String(cipher.doFinal(raw, 12, raw.size - 12))
    }

    fun tag(keys: Keys, text: String): String = TAG + b64u(hmac(keys.mac, text.toByteArray()).copyOf(16))

    fun isEncrypted(value: String) = value.startsWith(ENC)

    // ------------------------------------------------------------------ this phone's key
    private const val ALIAS = "sms-tend-private-wrap"
    private fun prefs(context: Context) = context.getSharedPreferences("private", Context.MODE_PRIVATE)

    private fun wrapKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    /** Remembers the derived key for this website connection (wrapped by the Keystore). */
    fun remember(context: Context, key: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey()) }
        val wrapped = cipher.iv + cipher.doFinal(key)
        prefs(context).edit().putString("key:" + SyncSettings(context).connection, b64u(wrapped)).apply()
        cached = null
    }

    fun forget(context: Context) {
        prefs(context).edit().remove("key:" + SyncSettings(context).connection).apply()
        cached = null
    }

    @Volatile private var cached: Pair<String, Keys>? = null

    /** The keys for the current website connection, or null when private mode is not unlocked on this phone. */
    fun keys(context: Context): Keys? {
        val connection = SyncSettings(context).connection
        cached?.takeIf { it.first == connection }?.let { return it.second }
        val stored = prefs(context).getString("key:$connection", null) ?: return null
        return runCatching {
            val raw = unb64u(stored)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, raw, 0, 12)) }
            keys(cipher.doFinal(raw, 12, raw.size - 12))
        }.getOrNull()?.also { cached = connection to it }
    }

    /** What the website said last: private mode on for this account (even if this phone has no key yet). */
    fun websiteSaysOn(context: Context) = prefs(context).getBoolean("on:" + SyncSettings(context).connection, false)
    fun setWebsiteSaysOn(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("on:" + SyncSettings(context).connection, on).apply()

    // ------------------------------------------------------------------ messages
    /** One SMS as private mode uploads it: a pseudonym address, the encrypted {number, text, name}, a tag of the text. */
    fun seal(keys: Keys, m: SmsMessageData): Triple<String, String, String> {
        val inner = JSONObject().put("a", m.address).put("b", m.webBody).put("n", m.name).toString()
        return Triple(tag(keys, Organize.key(m.address)), encrypt(keys, inner), tag(keys, m.webBody))
    }

    /** A value the browser encrypted (a reply's number or text, a note): plain text, or itself when not encrypted. */
    fun open(context: Context, value: String): String {
        if (!isEncrypted(value)) return value
        val keys = keys(context) ?: throw IllegalStateException("Private mode: enter your private password on the Sync tab.")
        return decrypt(keys, value)
    }

    /** The website's key for a conversation: the pseudonym in private mode, else the person key. */
    fun remoteKey(context: Context, address: String): String {
        val keys = if (websiteSaysOn(context)) keys(context) else null
        return if (keys != null) tag(keys, Organize.key(address)) else Organize.key(address)
    }
}
