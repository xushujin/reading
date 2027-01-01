package com.azhan.qingyue.security

import java.util.concurrent.ConcurrentHashMap
import javax.crypto.spec.SecretKeySpec

/**
 * 仅在内存里保存已解锁分组的文件密钥（按书架 id 索引）。
 *
 * 进程被杀 / 用户点「锁定」后即失效 —— 密钥本身不落盘，落盘的只有被密码
 * 包裹过的副本。所以加密分组在每次启动时一律回到锁定状态，输入密码才可见。
 */
object CryptoSession {

    private val keys = ConcurrentHashMap<Long, SecretKeySpec>()

    fun register(shelfId: Long, key: SecretKeySpec) {
        keys[shelfId] = key
    }

    fun key(shelfId: Long): SecretKeySpec? = keys[shelfId]

    fun isUnlocked(shelfId: Long): Boolean = keys.containsKey(shelfId)

    fun unregister(shelfId: Long) {
        keys.remove(shelfId)
    }

    fun unlockedShelfIds(): Set<Long> = keys.keys.toSet()
}
