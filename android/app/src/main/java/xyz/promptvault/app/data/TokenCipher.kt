package xyz.promptvault.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 可替换的 token 加解密接口：生产用 Android Keystore，JVM 单测用内存假实现。 */
interface TokenCipher {
    fun encrypt(plain: String): String
    fun decrypt(stored: String): String?
}

/**
 * Android Keystore AES-256-GCM。
 * - 密钥不可导出，不落盘到应用数据；root 提取 DataStore 也拿不到明文 token。
 * - 密钥被系统永久失效（如设备凭据变更）或数据损坏时删除失效密钥并返回 null，由上层按未登录处理。
 */
class AndroidKeystoreTokenCipher : TokenCipher {

    override fun encrypt(plain: String): String {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val cipherText = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        val packed = ByteArray(1 + iv.size + cipherText.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(cipherText, 0, packed, 1 + iv.size, cipherText.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    override fun decrypt(stored: String): String? {
        return try {
            val packed = Base64.decode(stored, Base64.NO_WRAP)
            if (packed.size < 2) return null
            val ivLen = packed[0].toInt() and 0xFF
            if (ivLen !in 12..16 || packed.size <= 1 + ivLen) return null
            val iv = packed.copyOfRange(1, 1 + ivLen)
            val cipherText = packed.copyOfRange(1 + ivLen, packed.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getExistingKey() ?: return null, GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        } catch (e: UnrecoverableKeyException) {
            deleteKey()
            null
        } catch (e: Exception) {
            // KeyPermanentlyInvalidatedException / AEADBadTagException / IllegalArgumentException
            if (e.javaClass.simpleName.contains("KeyPermanentlyInvalidated")) deleteKey()
            null
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun getExistingKey(): SecretKey? =
        keyStore().getKey(KEY_ALIAS, null) as? SecretKey

    private fun getOrCreateKey(): SecretKey {
        getExistingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun deleteKey() {
        runCatching { keyStore().deleteEntry(KEY_ALIAS) }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "promptvault_token_key_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
