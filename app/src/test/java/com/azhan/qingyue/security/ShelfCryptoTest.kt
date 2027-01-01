package com.azhan.qingyue.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ShelfCrypto 的纯 JVM 测试：包裹/解裹密钥、整书加密/解密往返、
 * 错误密码与密文篡改都必须失败（GCM 认证加密的防篡改语义）。
 */
class ShelfCryptoTest {

    private val password = "正确的密码123"

    @Test
    fun `文件加密解密往返无损`() {
        val key = ShelfCrypto.newFileKey()
        val plain = "第一段落。\n\n第二段落。".toByteArray(Charsets.UTF_8)

        val cipher = ShelfCrypto.sealFile(plain, key)
        // 密文不等于明文，且以 QYENC001 开头
        assertFalse(cipher.contentEquals(plain))
        assertTrue(
            cipher.copyOfRange(0, 8).contentEquals("QYENC001".toByteArray(Charsets.US_ASCII)),
        )

        val restored = ShelfCrypto.openFile(cipher, key)
        assertNotNull(restored)
        assertArrayEquals(plain, restored)
    }

    @Test
    fun `每次加密的 IV 不同`() {
        val key = ShelfCrypto.newFileKey()
        val plain = ByteArray(1024) { it.toByte() }
        val a = ShelfCrypto.sealFile(plain, key)
        val b = ShelfCrypto.sealFile(plain, key)
        assertNotEquals(a.toList(), b.toList())
    }

    @Test
    fun `错误的密钥解不开文件`() {
        val key = ShelfCrypto.newFileKey()
        val other = ShelfCrypto.newFileKey()
        val cipher = ShelfCrypto.sealFile("秘密内容".toByteArray(Charsets.UTF_8), key)
        assertNull(ShelfCrypto.openFile(cipher, other))
    }

    @Test
    fun `密文被篡改时解密失败`() {
        val key = ShelfCrypto.newFileKey()
        val cipher = ShelfCrypto.sealFile("秘密内容".toByteArray(Charsets.UTF_8), key)
        val tampered = cipher.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertNull(ShelfCrypto.openFile(tampered, key))
    }

    @Test
    fun `非加密文件拒绝解密`() {
        val key = ShelfCrypto.newFileKey()
        val notEncrypted = "普通 TXT 内容".toByteArray(Charsets.UTF_8)
        assertNull(ShelfCrypto.openFile(notEncrypted, key))
    }

    @Test
    fun `密钥包裹与解裹往返`() {
        val key = ShelfCrypto.newFileKey()
        val salt = ShelfCrypto.newSalt()
        val wrapped = ShelfCrypto.wrapKey(
            key,
            password.toCharArray(),
            salt,
            ShelfCrypto.LOCK_ITERATIONS,
        )

        val unwrapped = ShelfCrypto.unwrapKey(
            wrapped,
            password.toCharArray(),
            salt,
            ShelfCrypto.LOCK_ITERATIONS,
        )
        assertNotNull(unwrapped)
        assertArrayEquals(key.encoded, unwrapped!!.encoded)
    }

    @Test
    fun `密码错误时解裹失败`() {
        val key = ShelfCrypto.newFileKey()
        val salt = ShelfCrypto.newSalt()
        val wrapped = ShelfCrypto.wrapKey(
            key,
            password.toCharArray(),
            salt,
            ShelfCrypto.LOCK_ITERATIONS,
        )
        assertNull(
            ShelfCrypto.unwrapKey(
                wrapped,
                "别的密码".toCharArray(),
                salt,
                ShelfCrypto.LOCK_ITERATIONS,
            ),
        )
    }

    @Test
    fun `盐换了解裹失败`() {
        val key = ShelfCrypto.newFileKey()
        val wrapped = ShelfCrypto.wrapKey(
            key,
            password.toCharArray(),
            ShelfCrypto.newSalt(),
            ShelfCrypto.LOCK_ITERATIONS,
        )
        assertNull(
            ShelfCrypto.unwrapKey(
                wrapped,
                password.toCharArray(),
                ShelfCrypto.newSalt(),
                ShelfCrypto.LOCK_ITERATIONS,
            ),
        )
    }

    @Test
    fun `隐藏密文文件名以点开头且使用 qyenc 扩展名`() {
        val name = ShelfCrypto.newHiddenName()
        assertTrue(name.startsWith("."))
        assertTrue(name.endsWith(".${ShelfCrypto.ENCRYPTED_EXTENSION}"))
        // 两次生成的名字不同（随机 uuid），不会互相覆盖
        assertNotEquals(name, ShelfCrypto.newHiddenName())
        assertEquals(name.length, 1 + 32 + 1 + ShelfCrypto.ENCRYPTED_EXTENSION.length)
    }
}
