package com.azhan.qingyue.security

import java.util.concurrent.ConcurrentHashMap
import javax.crypto.spec.SecretKeySpec

/**
 * 仅在内存里保存已解锁的文件密钥。
 *
 * 两级索引互不相干：
 * - 分组密钥（按书架 id）：分组加密时生成，解锁整个分组共用；
 * - 书籍密钥（按书 id）：单本加密的书各有自己的密码与密钥，只影响这一本。
 *
 * 进程被杀 / 用户手动锁定后即失效 —— 密钥本身不落盘，落盘的只有被密码
 * 包裹过的副本。所以加密内容在每次启动时一律回到锁定状态。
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

    // ---------- 书籍级 ----------

    fun registerBook(bookId: Long, key: SecretKeySpec) {
        bookKeys[bookId] = key
    }

    fun bookKey(bookId: Long): SecretKeySpec? = bookKeys[bookId]

    fun unregisterBook(bookId: Long) {
        bookKeys.remove(bookId)
    }

    fun unlockedBookIds(): Set<Long> = bookKeys.keys.toSet()
}
