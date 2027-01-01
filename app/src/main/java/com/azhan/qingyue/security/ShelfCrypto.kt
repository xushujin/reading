package com.azhan.qingyue.security

import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 分组加密用到的密码学原语。与「轻响」的播放列表加密同一套设计：
 *
 * - 每个加密分组生成一把随机 256-bit 文件密钥 fileKey（AES-256-GCM 加密书籍文件）；
 * - 用户密码通过 PBKDF2-HMAC-SHA256 派生 KEK，只用来**包裹** fileKey；
 *   改密码只需重新包裹，不用重写已加密的大文件；
 * - 密钥只存「被密码包裹过」的副本（Base64(IV + 密文)），密码本身不落盘、也无法找回；
 * - 书籍密文文件格式：magic(8 字节 "QYENC001") + 12 字节随机 IV + AES-GCM 密文（含 128-bit tag）。
 *   文件名是 `.<uuid>.qyenc`（点开头 = 大多数文件管理器默认隐藏，且扩展名不会被应用认成书）。
 */
object ShelfCrypto {

    private val MAGIC = "QYENC001".toByteArray(Charsets.US_ASCII)
    private const val GCM_IV_SIZE = 12
    private const val GCM_TAG_BITS = 128
    private const val KEY_BITS = 256

    /** 与「轻响」一致的密钥派生强度：每次解锁大约几十毫秒，防暴力尝试足够。 */
    const val LOCK_ITERATIONS = 120_000

    /** 加密文件的扩展名。不在 [com.azhan.qingyue.data.repo.LibraryRepository.SUPPORTED_EXTENSIONS] 里，重扫不会把它当书。 */
    const val ENCRYPTED_EXTENSION = "qyenc"

    private val random = SecureRandom()

    fun newSalt(): ByteArray = ByteArray(16).also { random.nextBytes(it) }

    fun newFileKey(): SecretKeySpec =
        SecretKeySpec(ByteArray(KEY_BITS / 8).also { random.nextBytes(it) }, "AES")

    /** 隐藏密文文件名：点开头 + 随机 uuid，看不出原书名。 */
    fun newHiddenName(): String =
        "." + UUID.randomUUID().toString().replace("-", "") + "." + ENCRYPTED_EXTENSION

    fun deriveKek(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    /** 用密码派生的 KEK 包裹 fileKey，返回 Base64(IV + 密文)。 */
    fun wrapKey(fileKey: SecretKeySpec, password: CharArray, salt: ByteArray, iterations: Int): String {
        val kek = deriveKek(password, salt, iterations)
        val payload = gcmEncrypt(fileKey.encoded, kek)
        return Base64.getEncoder().encodeToString(payload)
    }

    /** 解开被密码包裹的 fileKey；密码不对 / 数据被篡改时返回 null。 */
    fun unwrapKey(wrapped: String, password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec? =
        runCatching {
            val kek = deriveKek(password, salt, iterations)
            val raw = gcmDecrypt(Base64.getDecoder().decode(wrapped), kek)
            SecretKeySpec(raw, "AES")
        }.getOrNull()

    /** 加密整本书：magic + IV + AES-256-GCM 密文。阅读器加载本来就是整文件进内存，GCM 还能防篡改。 */
    fun sealFile(plain: ByteArray, key: SecretKeySpec): ByteArray =
        MAGIC + gcmEncrypt(plain, key)

    /** 解密整本书；magic 不对、密钥不对或密文被篡改时返回 null。 */
    fun openFile(data: ByteArray, key: SecretKeySpec): ByteArray? = runCatching {
        if (data.size < MAGIC.size + GCM_IV_SIZE + 16) error("密文不完整")
        if (!data.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) error("不是轻阅加密文件")
        val payload = data.copyOfRange(MAGIC.size, data.size)
        gcmDecrypt(payload, key)
    }.getOrNull()

    private fun gcmEncrypt(plain: ByteArray, key: SecretKeySpec): ByteArray {
        val iv = ByteArray(GCM_IV_SIZE).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
        return iv + cipher.doFinal(plain)
    }

    private fun gcmDecrypt(data: ByteArray, key: SecretKeySpec): ByteArray {
        if (data.size < GCM_IV_SIZE + 16) error("密文不完整")
        val iv = data.copyOfRange(0, GCM_IV_SIZE)
        val body = data.copyOfRange(GCM_IV_SIZE, data.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
        return cipher.doFinal(body)
    }
}
