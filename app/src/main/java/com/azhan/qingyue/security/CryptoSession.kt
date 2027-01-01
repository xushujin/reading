package com.azhan.qingyue.security

import java.util.concurrent.ConcurrentHashMap
import javax.crypto.spec.SecretKeySpec

/**
 * 内存里缓存「已用密码解开过的分组文件密钥」（按书架 id）。
 *
 * 加密不需要经过这里 —— 加密时直接用 [DeviceKeyWrap] 从 Keystore 解出文件密钥。
 * 这里只服务于阅读：打开一本加密书时输入密码解开文件密钥后，同一个分组的其它
 * 加密书在本次进程内可以直接读，不必每本都输一次密码。进程被杀即清空。
 */
object CryptoSession {

    private val keys = ConcurrentHashMap<Long, SecretKeySpec>()

    fun register(shelfId: Long, key: SecretKeySpec) {
        keys[shelfId] = key
    }

    fun key(shelfId: Long): SecretKeySpec? = keys[shelfId]

    fun unregister(shelfId: Long) {
        keys.remove(shelfId)
    }

    fun unlockedShelfIds(): Set<Long> = keys.keys.toSet()
}
