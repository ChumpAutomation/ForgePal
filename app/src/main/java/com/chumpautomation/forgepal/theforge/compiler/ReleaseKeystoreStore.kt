package com.chumpautomation.forgepal.theforge.compiler

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.example.core.security.AndroidKeystoreCipher
import com.example.core.security.SecretCipher
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.KeyStore

private class NoOpKeystoreRobolectricCipher : SecretCipher {
    override fun encrypt(plainText: String): String = plainText
    override fun decrypt(encoded: String): String? = encoded
}

class ReleaseKeystoreStore(
    context: Context,
    private val storageDirOverride: File? = null,
    private val cipher: SecretCipher = defaultCipher(),
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun storageDir(): File =
        (storageDirOverride ?: File(appContext.filesDir, KEYSTORE_DIR_NAME)).apply {
            if (!exists()) mkdirs()
        }

    private fun keystoreFile(): File = File(storageDir(), RELEASE_KEYSTORE_FILE)

    fun importKeystore(
        input: InputStream,
        storePassword: String,
        keyAlias: String,
        keyPassword: String,
        storeType: String = "PKCS12",
    ): Result<Unit> = runCatching {
        require(storePassword.isNotEmpty()) { "Keystore password is required." }
        require(keyAlias.isNotBlank()) { "Key alias is required." }
        require(keyPassword.isNotEmpty()) { "Key password is required." }

        val bytes = input.readBytes()
        require(bytes.isNotEmpty()) { "Keystore file is empty." }

        // Validate credentials and key entry before persisting
        val resolvedType = validateKeystoreBytes(bytes, storePassword, keyAlias, keyPassword, storeType)

        val target = keystoreFile()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }

        prefs.edit()
            .putString(KEY_STORE_TYPE, resolvedType)
            .putString(KEY_ALIAS, keyAlias.trim())
            .putString(KEY_STORE_PWD_ENC, cipher.encrypt(storePassword))
            .putString(KEY_ENTRY_PWD_ENC, cipher.encrypt(keyPassword))
            .putBoolean(KEY_CONFIGURED, true)
            .commit()
    }

    fun isConfigured(): Boolean {
        val file = keystoreFile()
        return prefs.getBoolean(KEY_CONFIGURED, false) && file.isFile && file.length() > 0L
    }

    fun loadKeystoreMaterial(): KeystoreMaterial? {
        if (!isConfigured()) return null
        val alias = prefs.getString(KEY_ALIAS, null)?.takeIf { it.isNotBlank() } ?: return null
        val storeType = prefs.getString(KEY_STORE_TYPE, "PKCS12") ?: "PKCS12"
        val storePwd = prefs.getString(KEY_STORE_PWD_ENC, null)?.let { cipher.decrypt(it) } ?: return null
        val keyPwd = prefs.getString(KEY_ENTRY_PWD_ENC, null)?.let { cipher.decrypt(it) } ?: return null
        return KeystoreMaterial(
            keystoreFile = keystoreFile(),
            storePassword = storePwd,
            keyAlias = alias,
            keyPassword = keyPwd,
            storeType = storeType,
        )
    }

    fun clear() {
        val file = keystoreFile()
        if (file.exists()) file.delete()
        prefs.edit().clear().commit()
    }

    private fun validateKeystoreBytes(
        bytes: ByteArray,
        storePassword: String,
        keyAlias: String,
        keyPassword: String,
        preferredType: String,
    ): String {
        val candidates = listOf(preferredType, "PKCS12", "JKS").distinct()
        var lastError: Throwable? = null
        for (type in candidates) {
            try {
                val ks = KeyStore.getInstance(type)
                ByteArrayInputStream(bytes).use { ks.load(it, storePassword.toCharArray()) }
                val key = ks.getKey(keyAlias.trim(), keyPassword.toCharArray())
                    ?: throw IllegalArgumentException("Alias '$keyAlias' not found in keystore.")
                val cert = ks.getCertificate(keyAlias.trim())
                    ?: throw IllegalArgumentException("Certificate for alias '$keyAlias' not found.")
                if (key.algorithm.isNotBlank() && cert.encoded.isNotEmpty()) {
                    return type
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw IllegalArgumentException("Could not open keystore: ${lastError?.message ?: "invalid keystore or password"}", lastError)
    }

    companion object {
        const val PREFS_NAME = "forgepal_release_keystore"
        private const val KEYSTORE_DIR_NAME = "compiler_keys"
        private const val RELEASE_KEYSTORE_FILE = "release.keystore"
        private const val KEY_CONFIGURED = "configured"
        private const val KEY_STORE_TYPE = "store_type"
        private const val KEY_ALIAS = "key_alias"
        private const val KEY_STORE_PWD_ENC = "store_pwd_enc"
        private const val KEY_ENTRY_PWD_ENC = "entry_pwd_enc"

        private fun defaultCipher(): SecretCipher =
            if ("robolectric".equals(Build.FINGERPRINT, ignoreCase = true)) {
                NoOpKeystoreRobolectricCipher()
            } else {
                AndroidKeystoreCipher(keyAlias = "forgepal_release_keystore_aes256_gcm")
            }
    }
}
