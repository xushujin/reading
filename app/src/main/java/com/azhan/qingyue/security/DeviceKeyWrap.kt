package com.azhan.qingyue.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 用 Android Keystore 的设备级密钥包裹「文件密钥」，让加密操作免密进行。
 *
 * 为什么需要它：用户要求「加密时不再输密码，只有解密时才输密码」。密码本身不落盘，
 * 所以加密时无法从密码派生密钥；把文件密钥再用系统 Keystore 包裹一份落盘，
 * 加密时由系统解出文件密钥即可（App 仍拿不到明文密码，Keystore 密钥也导出不了）。
 *
 * 解密（解锁阅读 / 解除加密）仍走 [ShelfCrypto.wrapKey] 那份「密码包裹」的密钥，
 * 必须输入密码才能解开 —— 所以加密能力交给设备，解密能力交给密码。
 *
 * 卸载重装后 Keystore 密钥会随 App 数据一起消失，但密码包裹的副本还在：
 * 用户输一次密码解密时会自动用当前 Keystore 重新包裹，加密能力随之自愈。
 */
object DeviceKeyWrap {

    private const val ALIAS = "qingyue_shelf_filekey_v1"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_SIZE = 12

    private fun deviceKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(spec)
        return generator.generateKey()
    }

    /** 用 Keystore 密钥包裹文件密钥，返回 Base64(IV + 密文)。 */
    fun wrap(fileKey: SecretKeySpec): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, deviceKey())
        }
        val payload = cipher.iv + cipher.doFinal(fileKey.encoded)
        return Base64.getEncoder().encodeToString(payload)
    }

    /** 解出文件密钥；Keystore 密钥丢失（如卸载重装）时返回 null。 */
    fun unwrap(wrapped: String): SecretKeySpec? = runCatching {
        val raw = Base64.getDecoder().decode(wrapped)
        if (raw.size < GCM_IV_SIZE + 16) error("密文不完整")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(
                Cipher.DECRYPT_MODE,
                deviceKey(),
                GCMParameterSpec(GCM_TAG_BITS, raw.copyOfRange(0, GCM_IV_SIZE)),
            )
        }
        SecretKeySpec(cipher.doFinal(raw.copyOfRange(GCM_IV_SIZE, raw.size)), "AES")
    }.getOrNull()
}
