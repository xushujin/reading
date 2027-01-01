package com.azhan.qingyue.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {

    @Transaction
    @Query("SELECT * FROM shelves ORDER BY addedAt ASC")
    fun observeShelvesWithBooks(): Flow<List<ShelfWithBooks>>

    @Query("SELECT * FROM books WHERE lastReadAt > 0 ORDER BY lastReadAt DESC LIMIT :limit")
    fun observeRecentBooks(limit: Int): Flow<List<BookEntity>>

    /** 收藏列表：读过的按最近阅读排前面，没读过的按书名。 */
    @Query("SELECT * FROM books WHERE isFavorite = 1 ORDER BY lastReadAt DESC, title ASC")
    fun observeFavoriteBooks(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE id = :id")
    fun observeBook(id: Long): Flow<BookEntity?>

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun findBook(id: Long): BookEntity?

    /** 某个书架下的全部书籍 —— 移除书架前要先按 id 清掉封面缓存文件。 */
    @Query("SELECT * FROM books WHERE shelfId = :shelfId")
    suspend fun booksOfShelf(shelfId: Long): List<BookEntity>

    @Query("SELECT * FROM books WHERE documentUri = :uri LIMIT 1")
    suspend fun findBookByUri(uri: String): BookEntity?

    @Query("SELECT * FROM books WHERE metaLoaded = 0 AND format = :format AND encrypted = 0")
    suspend fun findBooksPendingMeta(format: String): List<BookEntity>

    @Query("SELECT * FROM shelves WHERE treeUri = :uri LIMIT 1")
    suspend fun findShelfByUri(uri: String): ShelfEntity?

    @Query("SELECT * FROM shelves WHERE id = :id")
    suspend fun findShelf(id: Long): ShelfEntity?

    @Query("SELECT * FROM shelves ORDER BY addedAt ASC")
    suspend fun allShelves(): List<ShelfEntity>

    /** 全部书架的实时流：加密分组解锁状态的派生计算要按书架逐个判。 */
    @Query("SELECT * FROM shelves ORDER BY addedAt ASC")
    fun observeAllShelves(): Flow<List<ShelfEntity>>

    /** 写入分组的加密锁信息；解除加密时传 encrypted = false、密钥字段全 null。 */
    @Query(
        "UPDATE shelves SET encrypted = :encrypted, salt = :salt, " +
            "wrappedKey = :wrappedKey, deviceWrappedKey = :deviceWrappedKey, " +
            "iterations = :iterations WHERE id = :id"
    )
    suspend fun updateShelfLock(
        id: Long,
        encrypted: Boolean,
        salt: String?,
        wrappedKey: String?,
        deviceWrappedKey: String?,
        iterations: Int,
    )

    /** 只改「列表是否已加密」标志，不动密钥字段（避免覆盖自愈后的 deviceWrappedKey）。 */
    @Query("UPDATE shelves SET encrypted = :encrypted WHERE id = :id")
    suspend fun setShelfEncrypted(id: Long, encrypted: Boolean)

    /**
     * 某个书架下全部加密书籍（分组密文与单本密文都在内）——
     * 密钥统一由分组锁定密码管，解除分组加密时逐本还原。
     */
    @Query("SELECT * FROM books WHERE shelfId = :shelfId AND encrypted = 1")
    suspend fun encryptedBooksOfShelf(shelfId: Long): List<BookEntity>

    /** 某个书架下加密书的数量 —— 移除书架前的拦截检查用。 */
    @Query("SELECT COUNT(*) FROM books WHERE shelfId = :shelfId AND encrypted = 1")
    suspend fun countEncryptedBooks(shelfId: Long): Int

    @Query("SELECT documentUri FROM books")
    suspend fun allBookUris(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertShelf(shelf: ShelfEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBooks(books: List<BookEntity>): List<Long>

    @Update
    suspend fun updateBook(book: BookEntity)

    /**
     * 恢复出来的 v2 密文打开/还原后拿回真实文件名与格式，刷新占位信息。
     * 只更新加密书，避免旧请求覆盖已经解除加密的明文记录。
     */
    @Query(
        "UPDATE books SET fileName = :fileName, title = :title, format = :format " +
            "WHERE id = :id AND encrypted = 1"
    )
    suspend fun updateEncryptedBookIdentity(
        id: Long,
        fileName: String,
        title: String,
        format: String,
    )

    @Query(
        "UPDATE books SET title = :title, author = :author, charCount = :charCount, " +
            "coverPath = :coverPath, metaLoaded = 1 WHERE id = :id"
    )
    suspend fun updateBookMeta(
        id: Long,
        title: String,
        author: String?,
        charCount: Long,
        coverPath: String?,
    )

    @Query(
        "UPDATE books SET progress = :progress, lastOffset = :offset, " +
            "lastReadAt = :readAt, finished = :finished WHERE id = :id"
    )
    suspend fun updateProgress(
        id: Long,
        progress: Float,
        offset: Int,
        readAt: Long,
        finished: Boolean,
    )

    @Query("UPDATE shelves SET lastScanAt = :at WHERE id = :id")
    suspend fun touchShelf(id: Long, at: Long)

    @Query("UPDATE books SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("DELETE FROM shelves WHERE id = :id")
    suspend fun deleteShelf(id: Long)

    /**
     * 从书架移除一本书。
     *
     * 只删这条记录，**不动**手机里的原始文件 —— 阅读器没有写用户文件系统的授权，
     * 也不该替用户做这个决定。`clips` 同样刻意保留（见 [ClipEntity] 的注释）。
     */
    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteBook(id: Long)

    // ---------- 文字片段收藏 ----------

    @Query("SELECT * FROM clips ORDER BY createdAt DESC")
    fun observeClips(): Flow<List<ClipEntity>>

    @Query("SELECT COUNT(*) FROM clips WHERE bookId = :bookId AND text = :text")
    suspend fun countClip(bookId: Long, text: String): Int

    @Insert
    suspend fun insertClip(clip: ClipEntity): Long

    @Query("DELETE FROM clips WHERE id = :id")
    suspend fun deleteClip(id: Long)

    @Query("DELETE FROM clips WHERE bookId = :bookId")
    suspend fun deleteClipsOfBook(bookId: Long)
}
