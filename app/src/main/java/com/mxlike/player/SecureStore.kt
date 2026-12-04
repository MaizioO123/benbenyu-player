package com.mxlike.player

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
 * NAS 密码的加密落盘。
 *
 * 做法：密钥由 Android Keystore 生成并保管（不可导出），密码用 AES-256-GCM 加密后
 * 只把 [IV + 密文] 写进普通 SharedPreferences。换设备、清除应用数据、卸载重装都会
 * 导致密钥失效——此时 [loadPassword] 返回空串并顺手清掉脏数据，用户重输一次即可。
 *
 * 刻意不用 androidx.security:security-crypto：该库已被 Jetpack 标记 deprecated，
 * 且会多带一个 Tink 依赖；这里只需要一个 AES/GCM 封装。
 */
object SecureStore {

    private const val PREFS = "mxlike_secure"
    private const val ENTRY_PASSWORD = "nas_password"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "mxlike_nas_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128

    fun savePassword(context: Context, password: String) {
        if (password.isEmpty()) {
            clearPassword(context)
            return
        }
        val ok = runCatching {
            // 加密时不能自己传 IV：Keystore 默认 setRandomizedEncryptionRequired(true)，
            // 调用方指定 IV 会抛 InvalidAlgorithmParameterException。IV 由 Cipher 生成后取回。
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val iv = cipher.iv
            val cipherText = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
            val blob = Base64.encodeToString(iv + cipherText, Base64.NO_WRAP)
            prefs(context).edit().putString(ENTRY_PASSWORD, blob).apply()
        }.isSuccess
        if (!ok) clearPassword(context)
    }

    /** 读不到（首次、换机、密钥失效）时返回空串，不抛异常。 */
    fun loadPassword(context: Context): String = runCatching {
        val encoded = prefs(context).getString(ENTRY_PASSWORD, null)
        if (encoded.isNullOrEmpty()) return ""
        val blob = Base64.decode(encoded, Base64.NO_WRAP)
        if (blob.size <= IV_LENGTH) return ""
        val iv = blob.copyOfRange(0, IV_LENGTH)
        val cipherText = blob.copyOfRange(IV_LENGTH, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
        String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }.getOrElse {
        clearPassword(context)
        ""
    }

    fun clearPassword(context: Context) {
        prefs(context).edit().remove(ENTRY_PASSWORD).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
