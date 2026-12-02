package com.gratux.extensions

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets storage for extensions. Values are encrypted with an AES/GCM key that
 * lives in the Android Keystore, so a copied app data folder cannot be decrypted
 * on another device (or after the key is deleted). The file only holds
 * base64(iv || ciphertext).
 */
object Secrets {

    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "gratux-extension-secrets"
    private const val FILE = "secrets.json"

    fun set(context: Context, extensionId: String, key: String, value: String) {
        if (key.isBlank()) return
        val file = fileFor(context, extensionId)
        val json = read(file)
        json.put(key, encrypt(value))
        write(file, json)
    }

    fun get(context: Context, extensionId: String, key: String): String? {
        val json = read(fileFor(context, extensionId))
        if (!json.has(key)) return null
        return runCatching { decrypt(json.optString(key)) }.getOrNull()
    }

    fun delete(context: Context, extensionId: String, key: String) {
        val file = fileFor(context, extensionId)
        val json = read(file)
        if (json.has(key)) {
            json.remove(key)
            write(file, json)
        }
    }

    fun clear(context: Context, extensionId: String) {
        fileFor(context, extensionId).delete()
    }

    private fun fileFor(context: Context, extensionId: String): File =
        File(File(File(context.filesDir, "extension-data"), extensionId), FILE)

    private fun read(file: File): JSONObject =
        if (file.isFile) runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()) else JSONObject()

    private fun write(file: File, json: JSONObject) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "$FILE.tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(json.toString())
            tmp.delete()
        }
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val combined = cipher.iv + encrypted
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(payload: String): String {
        val combined = Base64.decode(payload, Base64.NO_WRAP)
        if (combined.size < 13) throw IllegalArgumentException("Stored secret is corrupt")
        val iv = combined.copyOfRange(0, 12)
        val ciphertext = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }
}
