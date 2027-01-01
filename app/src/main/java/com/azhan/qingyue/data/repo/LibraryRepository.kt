package com.azhan.qingyue.data.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import androidx.documentfile.provider.DocumentFile
import com.azhan.qingyue.data.local.BookEntity
import com.azhan.qingyue.data.local.ClipEntity
import com.azhan.qingyue.data.local.LibraryDao
import com.azhan.qingyue.data.local.ShelfEntity
import com.azhan.qingyue.data.local.ShelfWithBooks
import com.azhan.qingyue.security.CryptoSession
import com.azhan.qingyue.security.ShelfCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import javax.crypto.spec.SecretKeySpec

data class AddShelfResult(
    val shelfId: Long,
    val shelfName: String,
    val addedCount: Int,
    val alreadyExists: Boolean = false,
    val error: String? = null,
) {
    val isSuccess: Boolean get() = error == null
}

/** 删除手机里原始文件的结果。 */
enum class DeleteFileResult {
    /** 文件已删除（或本来就不存在）。 */
    DELETED,

    /** 没有写权限 —— 多半是旧版本只持久化了读权限，需要重新授权目录。 */
    NO_PERMISSION,

    /** 系统拒绝或发生其它错误。 */
    FAILED,
}

/** 分组加密操作的结果。 */
sealed interface ShelfCryptoResult {
    /** 文件级加密完成。个别文件失败时 [failed] 非空：失败的书保持明文，列表仍会加密。 */
    data class Encrypted(val count: Int, val failed: List<String>) : ShelfCryptoResult

    /** 解锁成功（只把密钥放进内存会话，不改磁盘上的密文）。 */
    data class Unlocked(val count: Int) : ShelfCryptoResult

    /** 解除加密完成。个别文件失败时 [failed] 非空：分组保持加密，已还原的书保持明文。 */
    data class Decrypted(val count: Int, val failed: List<String>) : ShelfCryptoResult

    data class Failed(val message: String) : ShelfCryptoResult
}

/** 加密 / 解除加密的进度（按本计）。 */
data class CryptoProgress(
    /** "encrypt" 或 "decrypt"。 */
    val action: String,
    val completed: Int,
    val total: Int,
    val currentName: String,
)

/**
 * 书架与扫描。
 *
 * 目录授权走 SAF（ACTION_OPEN_DOCUMENT_TREE）并 takePersistableUriPermission，
 * 因此不需要任何存储权限，重启后依然可读。
 */
class LibraryRepository(
    private val context: Context,
    private val dao: LibraryDao,
) {

    /**
     * 书架列表：组内**固定按文件名排序**，不随阅读时间跳动。
     *
     * 以前按 lastReadAt 倒序，结果是「刚读过的书跳到组内最前面」——
     * 位置会变，下一次想找它就得重新扫一遍。位置稳定比「最近在读」更重要。
     * Room 的 @Relation 本身不带排序能力，所以在这一层补。
     */
    fun observeShelves(): Flow<List<ShelfWithBooks>> =
        dao.observeShelvesWithBooks().map { shelves ->
            shelves.map { shelf -> shelf.copy(books = shelf.books.sortedWith(BOOK_ORDER)) }
        }

    /** 全部书架的轻量流（不带书目）。锁定分组的过滤只关心加密/解锁状态。 */
    fun observeShelfLockStates(): Flow<List<ShelfEntity>> = dao.observeAllShelves()

    /** 首页「最近阅读」只展示最近 3 本，多了会把纵向空间挤掉。 */
    fun observeRecent(limit: Int = 3): Flow<List<BookEntity>> = dao.observeRecentBooks(limit)

    /** 收藏列表。收藏是跨书架的标记，所以这里单独查而不是按 shelf 分组。 */
    fun observeFavorites(): Flow<List<BookEntity>> = dao.observeFavoriteBooks()

    suspend fun setFavorite(bookId: Long, favorite: Boolean) = withContext(Dispatchers.IO) {
        dao.setFavorite(bookId, favorite)
    }

    // ---------- 文字片段收藏 ----------

    fun observeClips(): Flow<List<ClipEntity>> = dao.observeClips()

    /**
     * 收藏一段文字。
     *
     * @return false 表示这段文字之前已经收藏过（同书同内容），不重复入库。
     */
    suspend fun addClip(
        bookId: Long,
        bookTitle: String,
        chapterTitle: String?,
        text: String,
        offset: Int,
    ): Boolean = withContext(Dispatchers.IO) {
        // 持久化必须保留用户圈选的原文；trim 会让列表与高亮不完全一致。
        if (text.isBlank()) return@withContext false
        if (dao.countClip(bookId, text) > 0) return@withContext false
        dao.insertClip(
            ClipEntity(
                bookId = bookId,
                bookTitle = bookTitle,
                chapterTitle = chapterTitle,
                text = text,
                offset = offset,
            ),
        )
        true
    }

    suspend fun removeClip(clipId: Long) = withContext(Dispatchers.IO) {
        dao.deleteClip(clipId)
    }

    /** 添加一个本地文件夹为书架。重复添加同一目录会直接重扫而不是建第二条记录。 */
    suspend fun addShelf(treeUri: Uri): AddShelfResult = withContext(Dispatchers.IO) {
        val uriString = treeUri.toString()

        val existing = dao.findShelfByUri(uriString)
        if (existing != null) {
            // 重新选同一个目录时把授权重新持久化一遍 —— 用户可能是来补授权的
            // （旧版本只授过读权限，或系统回收过授权），这一步让「重新添加目录」
            // 真正把读写权限固定下来，而不是只靠选择器给的临时授权撑到进程结束。
            runCatching { persistPermission(treeUri) }
            val added = scanShelf(existing.id, treeUri)
            return@withContext AddShelfResult(
                shelfId = existing.id,
                shelfName = existing.name,
                addedCount = added,
                alreadyExists = true,
            )
        }

        runCatching { persistPermission(treeUri) }

        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: return@withContext AddShelfResult(-1L, "", 0, error = "无法读取该目录")

        val name = root.name?.takeIf { it.isNotBlank() } ?: "未命名目录"
        val shelfId = dao.insertShelf(ShelfEntity(name = name, treeUri = uriString))
        if (shelfId == -1L) {
            return@withContext AddShelfResult(-1L, name, 0, error = "目录已存在")
        }

        val added = scanShelf(shelfId, treeUri)
        AddShelfResult(shelfId = shelfId, shelfName = name, addedCount = added)
    }

    suspend fun rescanShelf(shelfId: Long): Int = withContext(Dispatchers.IO) {
        val shelf = dao.findShelf(shelfId) ?: return@withContext 0
        scanShelf(shelfId, Uri.parse(shelf.treeUri))
    }

    suspend fun rescanAll(): Int = withContext(Dispatchers.IO) {
        var total = 0
        for (shelf in dao.allShelves()) {
            total += scanShelf(shelf.id, Uri.parse(shelf.treeUri))
        }
        total
    }

    suspend fun removeShelf(shelfId: Long) = withContext(Dispatchers.IO) {
        val shelf = dao.findShelf(shelfId)
        // 外键 CASCADE 会一并清掉该书架下的书籍记录。
        dao.deleteShelf(shelfId)
        shelf?.let {
            val uri = Uri.parse(it.treeUri)
            // 可能只持久化过读权限，所以两档都试一次。
            runCatching { releasePermission(uri, readOnly = false) }
                .onFailure { runCatching { releasePermission(uri, readOnly = true) } }
        }
    }

    /** 书架下的全部书籍。移除书架前用来清理封面缓存 —— CASCADE 只删表，不删文件。 */
    suspend fun booksOfShelf(shelfId: Long): List<BookEntity> = withContext(Dispatchers.IO) {
        dao.booksOfShelf(shelfId)
    }

    /** 书架对应的目录 tree uri，删除文件前重新授权时用来定位到同一个目录。 */
    suspend fun treeUriOfShelf(shelfId: Long): String? = withContext(Dispatchers.IO) {
        dao.findShelf(shelfId)?.treeUri
    }

    /**
     * 删除手机里的原始电子书文件。
     *
     * 需要目录的**写**权限。删之前必须先显式检查持久化授权 ——
     * `DocumentFile.delete()` 会把 `SecurityException` 吞掉并返回 false，
     * 依赖异常来识别「没权限」的话，用户只会看到一句「删除失败」，
     * 永远到不了重新授权的引导弹窗（1.3.21 及以前就是这个坑）。
     *
     * 历史原因：1.3.8 及以前添加目录只持久化了读权限；系统也可能回收授权
     * （长时间未用、持久化授权数量达到上限时挤掉最旧的）。这里统一前置检查，
     * 缺读或缺写都返回 [DeleteFileResult.NO_PERMISSION]，由 UI 引导补授权。
     */
    suspend fun deleteDocument(book: BookEntity): DeleteFileResult = withContext(Dispatchers.IO) {
        // 授权挂在书架的 tree uri 上，直接用它检查 —— 比从 documentUri 反推更可靠，
        // 也避免了 DocumentsContract.getTreeDocumentUri（hide API，公开 SDK 里没有）。
        val shelf = dao.findShelf(book.shelfId)
        val treeUri = shelf?.treeUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (treeUri == null || !hasTreePermission(treeUri, needWrite = true)) {
            return@withContext DeleteFileResult.NO_PERMISSION
        }
        val uri = Uri.parse(book.documentUri)
        try {
            val document = DocumentFile.fromSingleUri(context, uri)
            when {
                document == null -> DeleteFileResult.FAILED
                // 文件已经被用户在系统文件管理器里删掉了，算成功，别让记录卡住。
                !document.exists() -> DeleteFileResult.DELETED
                document.delete() -> DeleteFileResult.DELETED
                else -> DeleteFileResult.FAILED
            }
        } catch (security: SecurityException) {
            DeleteFileResult.NO_PERMISSION
        } catch (other: Exception) {
            DeleteFileResult.FAILED
        }
    }

    /**
     * 检查书架目录的持久化授权。授权记录的 uri 就是当初 takePersistableUriPermission
     * 时传入的 tree uri（与 [com.azhan.qingyue.data.local.ShelfEntity.treeUri] 同一来源），
     * 直接按它比较。
     */
    private fun hasTreePermission(treeUri: Uri, needWrite: Boolean): Boolean {
        val permissions = context.contentResolver.persistedUriPermissions
        val read = permissions.any { it.uri == treeUri && it.isReadPermission }
        val write = permissions.any { it.uri == treeUri && it.isWritePermission }
        return read && (!needWrite || write)
    }

    /** 重新授权后补持久化写权限。返回是否真的拿到了。 */
    suspend fun grantWriteAccess(treeUri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }.isSuccess
    }

    // ------------------------------------------------------------ shelf crypto

    /** 已解锁（内存里有文件密钥）的书架 id。加密分组在进程重启后回到锁定状态。 */
    private val _unlockedShelfIds = MutableStateFlow(CryptoSession.unlockedShelfIds())
    val unlockedShelfIds: StateFlow<Set<Long>> = _unlockedShelfIds.asStateFlow()

    private val _cryptoProgress = MutableStateFlow<CryptoProgress?>(null)
    val cryptoProgress: StateFlow<CryptoProgress?> = _cryptoProgress.asStateFlow()

    suspend fun isShelfEncrypted(shelfId: Long): Boolean = withContext(Dispatchers.IO) {
        dao.findShelf(shelfId)?.encrypted == true
    }

    /** 已解锁的单本加密书 id（书自己的密码解锁，与分组解锁状态无关）。 */
    private val _unlockedBookIds = MutableStateFlow(CryptoSession.unlockedBookIds())
    val unlockedBookIds: StateFlow<Set<Long>> = _unlockedBookIds.asStateFlow()

    /** 某个书架下加密书的数量（分组密文 + 单本密文），移除书架前拦截用。 */
    suspend fun countEncryptedBooks(shelfId: Long): Int = withContext(Dispatchers.IO) {
        dao.countEncryptedBooks(shelfId)
    }

    /**
     * 加密一个分组：组内每本未加密书的文件被改写成隐藏密文文件（`.<uuid>.qyenc`），
     * 原明文文件删除。
     *
     * 分组还没有锁定密码时，输入的密码会先成为分组锁定密码（生成文件密钥并用它
     * 包裹后存进分组记录）；已有密码时输入的密码会被验证，文件密钥解出来继续复用
     * —— 同一分组的所有密文永远共用这一把密码。
     *
     * 中途个别文件失败（例如权限不足）不会丢数据：失败的书保持明文原样，
     * 分组仍会加密，失败名单在结果里报给用户。
     */
    suspend fun encryptShelf(shelfId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("目录不存在")
            if (shelf.encrypted) return@withContext ShelfCryptoResult.Failed("这个分组已经加密了")
            if (password.length < 4) return@withContext ShelfCryptoResult.Failed("密码至少需要 4 位")
            val books = dao.booksOfShelf(shelfId).filterNot { it.encrypted }
            if (books.isEmpty()) return@withContext ShelfCryptoResult.Failed("分组里没有可以加密的书")
            if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                return@withContext ShelfCryptoResult.Failed(
                    "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                )
            }

            // 文件密钥：分组已设锁定密码就验证并复用，没设就用输入的密码设一把
            val key: SecretKeySpec
            if (shelf.salt.isNullOrEmpty()) {
                key = ShelfCrypto.newFileKey()
                val salt = ShelfCrypto.newSalt()
                // 先落锁、注册会话，再动文件 —— 中途被杀时分组保持加密、密钥仍在内存，
                // 已处理的书正常读，未处理的书还是明文，不会出现「明文已删但密钥丢失」。
                dao.updateShelfLock(
                    id = shelfId,
                    encrypted = true,
                    salt = Base64.encodeToString(salt, Base64.NO_WRAP),
                    wrappedKey = ShelfCrypto.wrapKey(
                        key,
                        password.toCharArray(),
                        salt,
                        ShelfCrypto.LOCK_ITERATIONS,
                    ),
                    iterations = ShelfCrypto.LOCK_ITERATIONS,
                )
            } else {
                key = fileKeyFor(shelf, password)
                    ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            }
            CryptoSession.registerShelf(shelfId, key)
            _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()

            val failed = mutableListOf<String>()
            var count = 0
            val treeUri = Uri.parse(shelf.treeUri)
            books.forEachIndexed { index, book ->
                _cryptoProgress.value = CryptoProgress("encrypt", index, books.size, book.title)
                runCatching {
                    val newUri = encryptBookFile(book, key, treeUri)
                    dao.updateBook(book.copy(documentUri = newUri, encrypted = true))
                }.onSuccess { count += 1 }.onFailure { failed += book.fileName }
            }
            _cryptoProgress.value = null
            if (!shelf.salt.isNullOrEmpty()) {
                // 复用旧锁：锁信息不变，只把「列表加密」标志置上
                dao.updateShelfLock(
                    id = shelfId,
                    encrypted = true,
                    salt = shelf.salt,
                    wrappedKey = shelf.wrappedKey,
                    iterations = shelf.iterations,
                )
            }
            dao.touchShelf(shelfId, System.currentTimeMillis())
            ShelfCryptoResult.Encrypted(count, failed)
        }

    /** 输入分组锁定密码解锁列表：只把文件密钥解到内存会话，磁盘上的密文不动。 */
    suspend fun unlockShelf(shelfId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("目录不存在")
            if (!shelf.encrypted) return@withContext ShelfCryptoResult.Failed("这个分组没有加密")
            val key = fileKeyFor(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            CryptoSession.registerShelf(shelfId, key)
            _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
            ShelfCryptoResult.Unlocked(dao.booksOfShelf(shelfId).size)
        }

    /** 锁定列表：清掉内存里的文件密钥与组内所有书的会话副本，列表回到不可见。 */
    suspend fun lockShelf(shelfId: Long) = withContext(Dispatchers.IO) {
        CryptoSession.unregisterShelf(shelfId)
        dao.booksOfShelf(shelfId).forEach { CryptoSession.unregisterBook(it.id) }
        _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
        _unlockedBookIds.value = CryptoSession.unlockedBookIds()
    }

    /**
     * 解除列表加密：输入分组锁定密码后把组内每本密文还原成明文文件并删除密文。
     * **锁定密码保留** —— 之后还可以继续加密整个列表或单本书。
     * 全部成功才把「列表加密」标志清掉；有失败时列表保持加密，已还原的书保持明文。
     */
    suspend fun decryptShelf(shelfId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("目录不存在")
            if (!shelf.encrypted) return@withContext ShelfCryptoResult.Failed("这个分组没有加密")
            val key = fileKeyFor(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            // 还原文件要创建文档 + 删除密文，同样需要写权限；提前拦住避免解到一半才失败
            if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                return@withContext ShelfCryptoResult.Failed(
                    "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                )
            }
            val encryptedBooks = dao.encryptedBooksOfShelf(shelfId)

            // 与加密同理：先注册会话再动文件，失败也留着密钥继续读密文。
            CryptoSession.registerShelf(shelfId, key)
            _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()

            val failed = mutableListOf<String>()
            var count = 0
            val treeUri = Uri.parse(shelf.treeUri)
            encryptedBooks.forEachIndexed { index, book ->
                _cryptoProgress.value = CryptoProgress("decrypt", index, encryptedBooks.size, book.title)
                runCatching {
                    val restoredUri = decryptBookFile(book, key, treeUri)
                    dao.updateBook(book.copy(documentUri = restoredUri, encrypted = false))
                }.onSuccess { count += 1 }.onFailure { failed += book.fileName }
            }
            _cryptoProgress.value = null

            if (failed.isEmpty()) {
                // 只清「列表加密」标志，锁定密码保留
                dao.updateShelfLock(
                    id = shelfId,
                    encrypted = false,
                    salt = shelf.salt,
                    wrappedKey = shelf.wrappedKey,
                    iterations = shelf.iterations,
                )
                CryptoSession.unregisterShelf(shelfId)
                _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
            }
            ShelfCryptoResult.Decrypted(count, failed)
        }

    // ---------------- 单本加密 ----------------
    //
    // 用的是**分组锁定密码**（先给分组设置密码，这里才有密码可用）。
    // 单本密文的书在列表里仍可见（带锁标），解锁 / 锁定 / 删除都只影响这一本。

    /**
     * 加密一本书：文件改写成隐藏密文、原明文删除，用**分组锁定密码**。
     * 分组还没有锁定密码时，输入的密码会先成为分组锁定密码（列表本身不加密）。
     * 加密完成后这本书处于锁定状态：列表里仍可见，输入分组密码才能阅读。
     */
    suspend fun encryptBook(bookId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val book = dao.findBook(bookId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书")
            if (book.encrypted) return@withContext ShelfCryptoResult.Failed("这本书已经加密了")
            if (password.length < 4) return@withContext ShelfCryptoResult.Failed("密码至少需要 4 位")
            val shelf = dao.findShelf(book.shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书所属的目录")
            if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                return@withContext ShelfCryptoResult.Failed(
                    "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                )
            }

            // 文件密钥：分组已设密码就验证并复用；没设就用输入的密码设置一把（列表本身不加密）
            val key: SecretKeySpec
            if (shelf.salt.isNullOrEmpty()) {
                key = ShelfCrypto.newFileKey()
                val salt = ShelfCrypto.newSalt()
                dao.updateShelfLock(
                    id = shelf.id,
                    encrypted = false,
                    salt = Base64.encodeToString(salt, Base64.NO_WRAP),
                    wrappedKey = ShelfCrypto.wrapKey(
                        key,
                        password.toCharArray(),
                        salt,
                        ShelfCrypto.LOCK_ITERATIONS,
                    ),
                    iterations = ShelfCrypto.LOCK_ITERATIONS,
                )
            } else {
                key = fileKeyFor(shelf, password)
                    ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            }

            // 文件先行（写密文 → 删明文，失败自动回滚），然后一条 UPDATE 原子落
            // 「密文 uri + encrypted 标志」。中途被杀最坏留下一个孤儿密文文件，
            // 书记录与原文件保持一致。
            val newUri = runCatching { encryptBookFile(book, key, Uri.parse(shelf.treeUri)) }
                .getOrElse {
                    return@withContext ShelfCryptoResult.Failed(it.message ?: "加密失败")
                }
            dao.updateBook(book.copy(documentUri = newUri, encrypted = true))
            // 不注册会话：加密后这本书处于锁定状态，输入分组密码解锁后才能阅读
            ShelfCryptoResult.Encrypted(1, emptyList())
        }

    /** 输入分组锁定密码解锁这本书：文件密钥的副本放进这本书的会话，其它书不受影响。 */
    suspend fun unlockBook(bookId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val book = dao.findBook(bookId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书")
            if (!book.encrypted) return@withContext ShelfCryptoResult.Failed("这本书没有加密")
            val shelf = dao.findShelf(book.shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书所属的目录")
            val key = fileKeyFor(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            CryptoSession.registerBook(bookId, key)
            _unlockedBookIds.value = CryptoSession.unlockedBookIds()
            ShelfCryptoResult.Unlocked(1)
        }

    /** 锁定单本加密的书：清掉这本书的会话副本，其它书不受影响。 */
    suspend fun lockBook(bookId: Long) = withContext(Dispatchers.IO) {
        CryptoSession.unregisterBook(bookId)
        _unlockedBookIds.value = CryptoSession.unlockedBookIds()
    }

    /** 解除单本加密：这本书的密文还原成明文文件并删除密文，分组与其它书不变。 */
    suspend fun decryptBook(bookId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val book = dao.findBook(bookId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书")
            if (!book.encrypted) return@withContext ShelfCryptoResult.Failed("这本书没有加密")
            val shelf = dao.findShelf(book.shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书所属的目录")
            val key = fileKeyFor(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                return@withContext ShelfCryptoResult.Failed(
                    "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                )
            }

            val restoredUri = runCatching { decryptBookFile(book, key, Uri.parse(shelf.treeUri)) }
                .getOrElse {
                    return@withContext ShelfCryptoResult.Failed(it.message ?: "解除加密失败")
                }
            dao.updateBook(book.copy(documentUri = restoredUri, encrypted = false))
            CryptoSession.unregisterBook(bookId)
            _unlockedBookIds.value = CryptoSession.unlockedBookIds()
            ShelfCryptoResult.Decrypted(1, emptyList())
        }

    /**
     * 删除加密书的密文文件前的密码验证：不解锁、不改动任何加密状态，
     * 只确认用户知道分组锁定密码 —— 密文一旦删除，有密码也无法恢复。
     */
    suspend fun verifyEncryptedBookPassword(book: BookEntity, password: String): Boolean =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(book.shelfId) ?: return@withContext false
            fileKeyFor(shelf, password) != null
        }

    /** 用分组锁定密码解出文件密钥；密码错误或分组还没设密码时返回 null。 */
    private fun fileKeyFor(shelf: ShelfEntity, password: String): SecretKeySpec? =
        unwrapLockKey(shelf.salt, shelf.wrappedKey, shelf.iterations, password)

    private fun unwrapLockKey(
        salt: String?,
        wrappedKey: String?,
        iterations: Int,
        password: String,
    ): SecretKeySpec? {
        if (salt.isNullOrEmpty() || wrappedKey.isNullOrEmpty() || iterations <= 0) return null
        return runCatching {
            val saltBytes = Base64.decode(salt, Base64.NO_WRAP)
            ShelfCrypto.unwrapKey(wrappedKey, password.toCharArray(), saltBytes, iterations)
        }.getOrNull()
    }

    /** 单本加密：写密文 → 删明文 → 返回密文 uri。任一步失败都把密文清掉、原文件保持原样。 */
    private fun encryptBookFile(book: BookEntity, key: SecretKeySpec, treeUri: Uri): String {
        val childUri = Uri.parse(book.documentUri)
        val parentUri = parentDocumentUriOf(treeUri, childUri)
        val plain = readDocumentBytes(childUri, book.fileName)
        val cipher = ShelfCrypto.sealFile(plain, key)
        val newUri = createDocumentAt(parentUri, "application/octet-stream", ShelfCrypto.newHiddenName())
            ?: throw IllegalStateException("无法创建加密文件（可能缺少写权限）")
        try {
            writeDocumentBytes(newUri, cipher, book.fileName)
            if (!deleteDocByUri(childUri)) throw IllegalStateException("无法删除原文件")
        } catch (t: Throwable) {
            runCatching { deleteDocByUri(newUri) }
            throw t
        }
        return newUri.toString()
    }

    /** 单本还原：写明文 → 删密文 → 返回明文 uri。任一步失败都把还原文件清掉、密文保持原样。 */
    private fun decryptBookFile(book: BookEntity, key: SecretKeySpec, treeUri: Uri): String {
        val childUri = Uri.parse(book.documentUri)
        val parentUri = parentDocumentUriOf(treeUri, childUri)
        val cipher = readDocumentBytes(childUri, book.fileName)
        val plain = ShelfCrypto.openFile(cipher, key)
            ?: throw IllegalStateException("解密失败：密钥不匹配或文件已损坏")
        val restored = createDocumentAt(parentUri, mimeForFormat(book.format), book.fileName)
            ?: throw IllegalStateException("无法还原文件（可能缺少写权限）")
        try {
            writeDocumentBytes(restored, plain, book.fileName)
            if (!deleteDocByUri(childUri)) throw IllegalStateException("无法删除加密文件")
        } catch (t: Throwable) {
            runCatching { deleteDocByUri(restored) }
            throw t
        }
        return restored.toString()
    }

    /**
     * 书籍文档一定在某个树目录里：由书架的 tree uri + 文档 uri
     * 反推它所在子目录的 document uri。
     */
    private fun parentDocumentUriOf(treeUri: Uri, documentUri: Uri): Uri {
        val docId = DocumentsContract.getDocumentId(documentUri)
        // 书籍文件至少有一层目录，所以截到最后一个「/」之前一定是其父目录 id
        val parentDocId = docId.substringBeforeLast('/')
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
    }

    private fun createDocumentAt(parentUri: Uri, mimeType: String, displayName: String): Uri? =
        runCatching {
            DocumentsContract.createDocument(context.contentResolver, parentUri, mimeType, displayName)
        }.getOrNull()

    private fun deleteDocByUri(uri: Uri): Boolean =
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
            .getOrDefault(false)

    private fun readDocumentBytes(uri: Uri, name: String): ByteArray {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw FileNotFoundException("无法读取文件：$name")
        return input.use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_ENCRYPT_FILE_BYTES) {
                    throw IllegalStateException("文件超过 64MB，暂不支持加密")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    private fun writeDocumentBytes(uri: Uri, data: ByteArray, name: String) {
        // "wt" = 写 + 截断，避免残留旧尾部
        val out = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IllegalStateException("无法写入文件：$name")
        out.use { it.write(data) }
    }

    private fun mimeForFormat(format: String): String = when (format.lowercase()) {
        "txt" -> "text/plain"
        "epub" -> "application/epub+zip"
        "mobi" -> "application/x-mobipocket-ebook"
        "md", "markdown" -> "text/markdown"
        else -> "application/octet-stream"
    }

    // ------------------------------------------------------------ permission

    /**
     * 持久化目录授权。
     *
     * 必须连**写**权限一起要：删除本地文件要用到它。老版本只存了读权限，
     * 所以这里先试读写、失败再退回只读，保证加书架本身永远不因为权限失败。
     */
    private fun persistPermission(treeUri: Uri) {
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, both)
        }.onFailure {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun releasePermission(uri: Uri, readOnly: Boolean) {
        val flags = if (readOnly) {
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        } else {
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        }
        context.contentResolver.releasePersistableUriPermission(uri, flags)
    }

    /**
     * 扫描目录下的电子书并入库。已存在的书（按 documentUri 判定）跳过，
     * 从而保留阅读进度不被覆盖。
     */
    private suspend fun scanShelf(shelfId: Long, treeUri: Uri): Int {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return 0

        val found = ArrayList<DocumentFile>(64)
        walk(root, 0, found)

        val known = dao.allBookUris().toHashSet()
        val fresh = ArrayList<BookEntity>(found.size)
        for (file in found) {
            val uri = file.uri.toString()
            if (uri in known) continue
            val fileName = file.name ?: continue
            fresh += BookEntity(
                shelfId = shelfId,
                documentUri = uri,
                fileName = fileName,
                title = titleFromFileName(fileName),
                format = formatOf(fileName),
            )
        }
        if (fresh.isNotEmpty()) dao.insertBooks(fresh)
        dao.touchShelf(shelfId, System.currentTimeMillis())
        return fresh.size
    }

    private fun walk(dir: DocumentFile, depth: Int, out: MutableList<DocumentFile>) {
        if (depth > MAX_SCAN_DEPTH) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (child in children) {
            val name = child.name ?: continue
            if (name.startsWith('.')) continue
            if (child.isDirectory) {
                walk(child, depth + 1, out)
            } else if (isSupported(name)) {
                out += child
            }
        }
    }

    companion object {
        private const val MAX_SCAN_DEPTH = 8

        /** 加密/解密单本文件的体积上限，与 BookRepository.MAX_FILE_BYTES 保持一致。 */
        private const val MAX_ENCRYPT_FILE_BYTES = 64L * 1024 * 1024

        /** 组内排序：按文件名（大小写不敏感）。位置稳定，阅读不会改变顺序。 */
        private val BOOK_ORDER = compareBy<BookEntity> { it.fileName.ifBlank { it.title }.lowercase() }
            .thenBy { it.title.lowercase() }

        val SUPPORTED_EXTENSIONS = setOf("txt", "epub", "mobi", "md", "markdown")

        fun formatOf(fileName: String): String =
            fileName.substringAfterLast('.', "").lowercase()

        fun isSupported(fileName: String): Boolean =
            formatOf(fileName) in SUPPORTED_EXTENSIONS

        fun titleFromFileName(fileName: String): String =
            fileName.substringBeforeLast('.').trim().ifBlank { fileName }
    }
}
