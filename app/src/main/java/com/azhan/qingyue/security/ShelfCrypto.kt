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
 * - 用户密码经 PBKDF2 派生 KEK，只用来**包裹** fileKey；
 *   改密码只需重新包裹，不用重写已加密的大文件；
 * - 密钥只存「被密码包裹过」的副本（Base64(IV + 密文)），密码本身不落盘、也无法找回；
 * - 密文文件名是 `.<uuid>.qyenc`（点开头 = 大多数文件管理器默认隐藏，且扩展名不会被应用认成书）。
 *
 * 密文格式：
 * - **v1**（兼容旧数据）：magic(8 字节 "QYENC001") + 12 字节 IV + AES-GCM 密文。
 *   加密/解锁信息只存在应用数据库里，卸载后无法恢复。
 * - **v2**（当前）：文件自带恢复头，卸载重装后不依赖数据库，只要记得密码就能恢复：
 *   magic(8 字节 "QYENC002") + salt(16) + iterations(4) + wrappedKey 长度(4) + wrappedKey
 *   + 12 字节 IV + AES-GCM（4 字节原文件名长度 + 原文件名 UTF-8 + 原文件内容）。
 *   wrappedKey/salt 本身被密码保护，记得密码才能解出 fileKey；原文件名放在 GCM 密文里，
 *   不解开就看不到真实书名。
 */
object ShelfCrypto {

    private val MAGIC_V1 = "QYENC001".toByteArray(Charsets.US_ASCII)
    private val MAGIC_V2 = "QYENC002".toByteArray(Charsets.US_ASCII)
    private const val GCM_IV_SIZE = 12
    private const val GCM_TAG_BITS = 128
    private const val KEY_BITS = 256
    private const val SALT_SIZE = 16
    private const val MAX_WRAPPED_KEY_BYTES = 512
    private const val MAX_FILE_NAME_BYTES = 4096

    /** 扫描目录识别 v2 密文时，最多读取文件开头这么多字节来解析恢复头。 */
    const val V2_HEADER_SCAN_BYTES = 1024

    /** 与「轻响」一致的密钥派生强度：每次解锁大约几十毫秒，防暴力尝试足够。 */
    const val LOCK_ITERATIONS = 120_000

    /** 加密文件的扩展名。不在 [com.azhan.qingyue.data.repo.LibraryRepository.SUPPORTED_EXTENSIONS] 里，重扫不会把它当书。 */
    const val ENCRYPTED_EXTENSION = "qyenc"

    private val random = SecureRandom()

    /** v2 密文里自带的恢复信息，仅凭密码即可解开 wrappedKey 得到 fileKey。 */
    class V2Header(
        val salt: ByteArray,
        val iterations: Int,
        val wrappedKey: String,
    )

    /** 解密结果：v1 没有内嵌原文件名（为 null），v2 一定带原文件名。 */
    data class OpenedFile(
        val fileName: String?,
        val bytes: ByteArray,
    )

    fun newSalt(): ByteArray = ByteArray(SALT_SIZE).also { random.nextBytes(it) }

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

    /**
     * v1 整书加密：magic + IV + AES-256-GCM 密文。
     * 仅用于兼容旧密文与已有测试；新加密走 [sealFileV2]。
     */
    fun sealFile(plain: ByteArray, key: SecretKeySpec): ByteArray =
        MAGIC_V1 + gcmEncrypt(plain, key)

    /**
     * v2 自描述加密：把恢复头（salt / iterations / wrappedKey）和原文件名写进文件，
     * 卸载重装后重新添加目录即可发现，输入密码即可解开。
     */
    fun sealFileV2(
        plain: ByteArray,
        fileName: String,
        key: SecretKeySpec,
        salt: ByteArray,
        iterations: Int,
        wrappedKey: String,
    ): ByteArray {
        require(isSafeFileName(fileName)) { "非法文件名" }
        require(salt.size == SALT_SIZE) { "盐长度不正确" }
        require(iterations > 0) { "迭代次数不正确" }
        val header = buildV2Header(salt, iterations, wrappedKey)
        val envelope = packEnvelope(fileName, plain)
        return header + gcmEncrypt(envelope, key)
    }

    /** 读取 v2 文件头；不是 v2 或数据不完整时返回 null。 */
    fun parseV2Header(data: ByteArray): V2Header? {
        if (!startsWith(data, MAGIC_V2)) return null
        val headerLen = v2HeaderLength(data) ?: return null
        val salt = data.copyOfRange(MAGIC_V2.size, MAGIC_V2.size + SALT_SIZE)
        val iterations = readInt(data, MAGIC_V2.size + SALT_SIZE)
        val wrappedLen = readInt(data, MAGIC_V2.size + SALT_SIZE + 4)
        if (wrappedLen !in 1..MAX_WRAPPED_KEY_BYTES) return null
        val wrappedKey = runCatching {
            String(data, V2_FIXED_HEADER_SIZE, wrappedLen, Charsets.UTF_8)
        }.getOrNull() ?: return null
        if (wrappedKey.isBlank()) return null
        if (headerLen <= 0) return null
        return V2Header(salt, iterations, wrappedKey)
    }

    /** 用 v2 文件头里的 salt / wrappedKey 配合密码解出 fileKey；密码不对返回 null。 */
    fun unwrapV2Key(data: ByteArray, password: CharArray): SecretKeySpec? {
        val header = parseV2Header(data) ?: return null
        return unwrapKey(header.wrappedKey, password, header.salt, header.iterations)
    }

    /** 只替换 v2 头部（不重新加密正文），用于密码重新包裹后同步文件头。 */
    fun rewrapV2Header(
        data: ByteArray,
        salt: ByteArray,
        iterations: Int,
        wrappedKey: String,
    ): ByteArray? {
        val header = parseV2Header(data) ?: return null
        val oldHeaderLen = v2HeaderLength(data) ?: return null
        val newHeader = runCatching { buildV2Header(salt, iterations, wrappedKey) }.getOrNull()
            ?: return null
        // header 只为校验 v2 结构存在；正文从旧头之后原样拷贝。
        if (header.salt.isEmpty()) return null
        return newHeader + data.copyOfRange(oldHeaderLen, data.size)
    }

    /** 解密整本书，兼容 v1 / v2；失败返回 null。 */
    fun openFile(data: ByteArray, key: SecretKeySpec): ByteArray? =
        openFileWithName(data, key)?.bytes

    /**
     * 解密整本书并返回内嵌原文件名。
     * v1 返回的 fileName 为 null；v2 返回密封在密文里的原文件名。
     */
    fun openFileWithName(data: ByteArray, key: SecretKeySpec): OpenedFile? {
        if (startsWith(data, MAGIC_V2)) {
            val headerLen = v2HeaderLength(data) ?: return null
            if (data.size < headerLen + GCM_IV_SIZE + 16) return null
            return runCatching {
                val envelope = gcmDecrypt(data.copyOfRange(headerLen, data.size), key)
                unpackEnvelope(envelope)
            }.getOrNull()
        }
        val plain = openV1(data, key) ?: return null
        return OpenedFile(fileName = null, bytes = plain)
    }

    private fun openV1(data: ByteArray, key: SecretKeySpec): ByteArray? = runCatching {
        if (data.size < MAGIC_V1.size + GCM_IV_SIZE + 16) error("密文不完整")
        if (!data.copyOfRange(0, MAGIC_V1.size).contentEquals(MAGIC_V1)) error("不是轻阅加密文件")
        val payload = data.copyOfRange(MAGIC_V1.size, data.size)
        gcmDecrypt(payload, key)
    }.getOrNull()

    private fun buildV2Header(salt: ByteArray, iterations: Int, wrappedKey: String): ByteArray {
        val wrapped = wrappedKey.toByteArray(Charsets.UTF_8)
        require(wrapped.isNotEmpty() && wrapped.size <= MAX_WRAPPED_KEY_BYTES) { "密钥包裹数据无效" }
        require(iterations > 0) { "迭代次数不正确" }
        val out = ByteArray(V2_FIXED_HEADER_SIZE + wrapped.size)
        MAGIC_V2.copyInto(out, 0)
        salt.copyInto(out, MAGIC_V2.size)
        writeInt(out, MAGIC_V2.size + SALT_SIZE, iterations)
        writeInt(out, MAGIC_V2.size + SALT_SIZE + 4, wrapped.size)
        wrapped.copyInto(out, V2_FIXED_HEADER_SIZE)
        return out
    }

    private fun v2HeaderLength(data: ByteArray): Int? {
        if (!startsWith(data, MAGIC_V2)) return null
        if (data.size < V2_FIXED_HEADER_SIZE) return null
        val iterations = readInt(data, MAGIC_V2.size + SALT_SIZE)
        val wrappedLen = readInt(data, MAGIC_V2.size + SALT_SIZE + 4)
        if (iterations <= 0 || iterations > MAX_PBKDF2_ITERATIONS) return null
        if (wrappedLen !in 1..MAX_WRAPPED_KEY_BYTES) return null
        val total = V2_FIXED_HEADER_SIZE + wrappedLen
        if (data.size < total) return null
        return total
    }

    private fun packEnvelope(fileName: String, plain: ByteArray): ByteArray {
        val nameBytes = fileName.toByteArray(Charsets.UTF_8)
        require(nameBytes.size <= MAX_FILE_NAME_BYTES) { "文件名过长" }
        val out = ByteArray(4 + nameBytes.size + plain.size)
        writeInt(out, 0, nameBytes.size)
        nameBytes.copyInto(out, 4)
        plain.copyInto(out, 4 + nameBytes.size)
        return out
    }

    private fun unpackEnvelope(envelope: ByteArray): OpenedFile? {
        if (envelope.size < 4) return null
        val nameLen = readInt(envelope, 0)
        if (nameLen <= 0 || nameLen > MAX_FILE_NAME_BYTES) return null
        if (envelope.size < 4 + nameLen) return null
        val fileName = runCatching {
            String(envelope, 4, nameLen, Charsets.UTF_8)
        }.getOrNull() ?: return null
        if (!isSafeFileName(fileName)) return null
        return OpenedFile(
            fileName = fileName,
            bytes = envelope.copyOfRange(4 + nameLen, envelope.size),
        )
    }

    /** 恢复明文文件时只接受普通文件名，拒绝路径分隔符与控制字符。 */
    fun isSafeFileName(name: String): Boolean =
        name.isNotBlank() &&
            name.length <= 255 &&
            name != "." &&
            name != ".." &&
            name.none { it == '/' || it == '\\' || it == '\u0000' || it < ' ' }

    private fun startsWith(data: ByteArray, magic: ByteArray): Boolean =
        data.size >= magic.size && data.copyOfRange(0, magic.size).contentEquals(magic)

    private fun writeInt(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value ushr 24).toByte()
        out[offset + 1] = (value ushr 16).toByte()
        out[offset + 2] = (value ushr 8).toByte()
        out[offset + 3] = value.toByte()
    }

    private fun readInt(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)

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

    private const val V2_FIXED_HEADER_SIZE = 8 + SALT_SIZE + 4 + 4
    private const val MAX_PBKDF2_ITERATIONS = 5_000_000
}
