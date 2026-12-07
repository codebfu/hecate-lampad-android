// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Kind of secure lock the stored secret unlocks. */
enum class UnlockSecretType { PIN, PASSWORD }

/** Validation of the secret entered in the opt-in screen (pure, unit-tested). */
object UnlockSecretRules {
    const val PIN_MIN = 4
    const val PIN_MAX = 16
    const val PASSWORD_MIN = 4
    const val PASSWORD_MAX = 64

    /** Returns null when valid, otherwise an English error message. */
    fun validate(type: UnlockSecretType, secret: String, confirmation: String): String? {
        if (secret != confirmation) return "The two entries do not match."
        return when (type) {
            UnlockSecretType.PIN -> when {
                secret.length !in PIN_MIN..PIN_MAX -> "A PIN has $PIN_MIN to $PIN_MAX digits."
                !secret.all { it in '0'..'9' } -> "A PIN contains digits only."
                else -> null
            }
            UnlockSecretType.PASSWORD -> when {
                secret.length !in PASSWORD_MIN..PASSWORD_MAX ->
                    "A password has $PASSWORD_MIN to $PASSWORD_MAX characters."
                secret.any { it == '\n' || it == '\r' } -> "A password cannot contain line breaks."
                else -> null
            }
        }
    }
}

/**
 * Opt-in storage of the lock-screen secret used by `android.screen.unlock`.
 *
 * The secret never leaves the device: it is encrypted with an AES-GCM key that
 * lives in the Android Keystore (non-exportable) and only the ciphertext is
 * kept in the app's private preferences. The key does not require user
 * authentication, otherwise it could not be used while the device is locked.
 * Disabling deletes both the ciphertext and the key.
 */
class RemoteUnlockStore(context: Context) {
    companion object {
        private const val PREFS = "remote_unlock"
        private const val KEY_ALIAS = "hecate_lampad_remote_unlock"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }

    class Stored(val type: UnlockSecretType, val secret: CharArray)

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(): Boolean = prefs.contains("ciphertext") && prefs.contains("type")

    fun storedType(): UnlockSecretType? =
        prefs.getString("type", null)?.let { runCatching { UnlockSecretType.valueOf(it) }.getOrNull() }

    fun enable(type: UnlockSecretType, secret: CharArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val plain = String(secret).toByteArray(Charsets.UTF_8)
        try {
            val ciphertext = cipher.doFinal(plain)
            prefs.edit()
                .putString("type", type.name)
                .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString("ciphertext", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .commit()
        } finally {
            plain.fill(0)
        }
    }

    /** Decrypt the stored secret; callers must wipe [Stored.secret] after use. */
    fun load(): Stored? {
        val type = storedType() ?: return null
        val iv = prefs.getString("iv", null) ?: return null
        val ciphertext = prefs.getString("ciphertext", null) ?: return null
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        val plain = cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP))
        try {
            return Stored(type, String(plain, Charsets.UTF_8).toCharArray())
        } finally {
            plain.fill(0)
        }
    }

    /** Turn the feature off: forget the ciphertext and destroy the Keystore key. */
    fun disable() {
        prefs.edit().clear().commit()
        runCatching {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
