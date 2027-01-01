package com.azhan.qingyue.security

import java.util.concurrent.ConcurrentHashMap
import javax.crypto.spec.SecretKeySpec

/**
 * 仅在内存里保存已解锁的文件密钥。
 *
 * 每个设置了锁定密码的分组只有**一把文件密钥**（fileKey，被分组密码包裹后
 * 落盘），两级会话存的都是它的副本：
 * - 分组会话（按书架 id）：解锁列表后放入 —— 组内所有密文书可读；
 * - 书籍会话（按书 id）：单本解锁时放入 —— 只有这本书可读，其它书仍锁定。
 *
 * 进程被杀 / 用户手动锁定后即失效 —— 密码与文件密钥都不落盘，
 * 落盘的只有被密码包裹过的副本。所以加密内容在每次启动时一律回到锁定状态。
 */
object CryptoSession {

    private val shelfKeys = ConcurrentHashMap<Long, SecretKeySpec>()
    private val bookKeys = ConcurrentHashMap<Long, SecretKeySpec>()

    // ---------- 分组级 ----------

    fun registerShelf(shelfId: Long, key: SecretKeySpec) {
        shelfKeys[shelfId] = key
    }

    fun shelfKey(shelfId: Long): SecretKeySpec? = shelfKeys[shelfId]

    fun isShelfUnlocked(shelfId: Long): Boolean = shelfKeys.containsKey(shelfId)

    fun unregisterShelf(shelfId: Long) {
        shelfKeys.remove(shelfId)
    }

    fun unlockedShelfIds(): Set<Long> = shelfKeys.keys.toSet()

    // ---------- 书籍级（分组文件密钥的副本） ----------

    fun registerBook(bookId: Long, key: SecretKeySpec) {
        bookKeys[bookId] = key
    }

    fun bookKey(bookId: Long): SecretKeySpec? = bookKeys[bookId]

    fun unregisterBook(bookId: Long) {
        bookKeys.remove(bookId)
    }

    fun unlockedBookIds(): Set<Long> = bookKeys.keys.toSet()
}
