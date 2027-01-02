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
import com.azhan.qingyue.security.DeviceKeyWrap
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
    /** 新发现的 v2 加密文件数：典型场景是卸载重装后重新添加原目录。 */
    val recoveredCount: Int = 0,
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
    /** 分组锁定密码已设置或修改。 */
    data object PasswordSet : ShelfCryptoResult

    /** 取消列表锁定完成（密码包裹信息已清除，列表回到未锁定状态）。 */
    data object LockRemoved : ShelfCryptoResult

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
            val scan = scanShelf(existing.id, treeUri)
            return@withContext AddShelfResult(
                shelfId = existing.id,
                shelfName = existing.name,
                addedCount = scan.added,
                alreadyExists = true,
                recoveredCount = scan.recovered,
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

        val scan = scanShelf(shelfId, treeUri)
        AddShelfResult(
            shelfId = shelfId,
            shelfName = name,
            addedCount = scan.added,
            recoveredCount = scan.recovered,
        )
    }

    suspend fun rescanShelf(shelfId: Long): Int = withContext(Dispatchers.IO) {
        val shelf = dao.findShelf(shelfId) ?: return@withContext 0
        scanShelf(shelfId, Uri.parse(shelf.treeUri)).added
    }

    suspend fun rescanAll(): Int = withContext(Dispatchers.IO) {
        var total = 0
        for (shelf in dao.allShelves()) {
            total += scanShelf(shelf.id, Uri.parse(shelf.treeUri)).added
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

    /** 已用密码解开过文件密钥的分组 id（仅用于阅读时免重复输密码，进程重启即清空）。 */
    private val _unlockedShelfIds = MutableStateFlow(CryptoSession.unlockedShelfIds())
    val unlockedShelfIds: StateFlow<Set<Long>> = _unlockedShelfIds.asStateFlow()

    private val _cryptoProgress = MutableStateFlow<CryptoProgress?>(null)
    val cryptoProgress: StateFlow<CryptoProgress?> = _cryptoProgress.asStateFlow()

    suspend fun isShelfEncrypted(shelfId: Long): Boolean = withContext(Dispatchers.IO) {
        dao.findShelf(shelfId)?.encrypted == true
    }

    /** 分组是否已设置锁定密码（salt 非空即已设）。 */
    suspend fun hasShelfPassword(shelfId: Long): Boolean = withContext(Dispatchers.IO) {
        dao.findShelf(shelfId)?.salt.isNullOrEmpty().not()
    }

    /** 某个书架下加密书的数量，移除书架前拦截用。 */
    suspend fun countEncryptedBooks(shelfId: Long): Int = withContext(Dispatchers.IO) {
        dao.countEncryptedBooks(shelfId)
    }

    /**
     * 设置分组锁定密码 —— 不加密任何文件，但会立即把列表标为「已锁定」。
     *
     * 首次设置：生成一把文件密钥，两份包裹落盘 ——
     * 密码包裹（解密时输入密码解开）与 Keystore 包裹（加密时免密取用）。
     * 再次设置（改密码）：复用同一把文件密钥（从内存会话或 Keystore 副本解出），
     * 只换盐与新密码重新包裹，已有密文照常可读。
     */
    suspend fun setShelfPassword(shelfId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("目录不存在")
            if (password.length < 4) return@withContext ShelfCryptoResult.Failed("密码至少需要 4 位")

            val key = if (shelf.salt.isNullOrEmpty()) {
                ShelfCrypto.newFileKey()
            } else {
                // 改密码：保留文件密钥，避免已有密文失效。
                // 旧密码包裹不参与（用户填的是新密码），优先取已解锁的会话密钥，
                // 否则用本机 Keystore 包裹的副本；都拿不到时先让用户解锁一次。
                CryptoSession.key(shelfId) ?: deviceFileKey(shelf)
                    ?: return@withContext ShelfCryptoResult.Failed("请先输入原密码解锁一次，再设置新密码")
            }
            val salt = ShelfCrypto.newSalt()
            val wrapped = ShelfCrypto.wrapKey(
                key,
                password.toCharArray(),
                salt,
                ShelfCrypto.LOCK_ITERATIONS,
            )
            val deviceWrapped = DeviceKeyWrap.wrap(key)
            dao.updateShelfLock(
                id = shelfId,
                encrypted = shelf.encrypted,
                salt = Base64.encodeToString(salt, Base64.NO_WRAP),
                wrappedKey = wrapped,
                deviceWrappedKey = deviceWrapped,
                iterations = ShelfCrypto.LOCK_ITERATIONS,
            )
            // 设置密码即进入锁定状态：清掉本会话里这个列表的密钥，设置完要重新
            // 输入密码才能查看书目；后续加密仍用 Keystore 包裹的副本，不受影响。
            CryptoSession.unregister(shelfId)
            _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
            // 已加密的文件同步新的包裹信息，之后卸载重装用当前密码也能从文件头恢复。
            rewriteEncryptedFiles(
                shelf = shelf,
                key = key,
                header = ShelfCrypto.V2Header(salt, ShelfCrypto.LOCK_ITERATIONS, wrapped),
                onlyBookId = null,
                reheader = true,
            )
            ShelfCryptoResult.PasswordSet
        }

    /** 加密分组内所有未加密的书 —— **免密**，直接取 Keystore 包裹的文件密钥。 */
    suspend fun encryptShelf(shelfId: Long): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("目录不存在")
            if (shelf.salt.isNullOrEmpty()) {
                return@withContext ShelfCryptoResult.Failed("请先设置列表密码")
            }
            val key = deviceFileKey(shelf)
                ?: return@withContext ShelfCryptoResult.Failed("请先输入一次列表密码以恢复加密能力")
            val header = shelfV2Header(shelf)
                ?: return@withContext ShelfCryptoResult.Failed("列表锁信息不完整，请重新设置列表密码")
            val books = dao.booksOfShelf(shelfId).filterNot { it.encrypted }
            if (books.isEmpty()) return@withContext ShelfCryptoResult.Failed("分组里没有需要加密的书")
            if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                return@withContext ShelfCryptoResult.Failed(
                    "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                )
            }

            val failed = mutableListOf<String>()
            var count = 0
            val treeUri = Uri.parse(shelf.treeUri)
            books.forEachIndexed { index, book ->
                _cryptoProgress.value = CryptoProgress("encrypt", index + 1, books.size, book.title)
                runCatching {
                    val newUri = encryptBookFile(book, key, header, treeUri)
                    dao.updateBook(book.copy(documentUri = newUri, encrypted = true))
                }.onSuccess { count += 1 }.onFailure { failed += book.fileName }
            }
            _cryptoProgress.value = null
            if (!shelf.encrypted) {
                dao.setShelfEncrypted(shelfId, true)
            }
            dao.touchShelf(shelfId, System.currentTimeMillis())
            ShelfCryptoResult.Encrypted(count, failed)
        }

    /** 解密分组（阅读用）：输入密码解开文件密钥并缓存到内存会话，磁盘密文不动。 */
    suspend fun unlockShelf(shelfId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("目录不存在")
            val key = fileKeyForPassword(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            healDeviceWrappedKey(shelf, key)
            CryptoSession.register(shelfId, key)
            _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
            shelfV2Header(shelf)?.let { header ->
                rewriteEncryptedFiles(
                    shelf = shelf,
                    key = key,
                    header = header,
                    onlyBookId = null,
                    reheader = false,
                )
            }
            ShelfCryptoResult.Unlocked(dao.encryptedBooksOfShelf(shelfId).size)
        }

    /** 清除内存里的文件密钥：下次阅读加密书需要重新输入密码。 */
    suspend fun lockShelf(shelfId: Long) = withContext(Dispatchers.IO) {
        CryptoSession.unregister(shelfId)
        _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
    }

    /**
     * 去掉列表的锁定密码：输入当前锁定密码确认后，清掉 salt / 密钥包裹信息，
     * 列表回到未锁定状态（之后查看书目不再需要密码）。
     *
     * 列表里还有密文文件时，会先把它们全部还原成明文（逐本进度条）再清锁定 ——
     * 否则锁定信息一清，密文就再也解不开了。任一本还原失败就保留锁定，可重试。
     */
    suspend fun clearShelfPassword(shelfId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("目录不存在")
            if (shelf.salt.isNullOrEmpty()) {
                return@withContext ShelfCryptoResult.Failed("这个列表没有锁定")
            }
            val key = fileKeyForPassword(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            val encryptedBooks = dao.encryptedBooksOfShelf(shelfId)
            if (encryptedBooks.isNotEmpty()) {
                if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                    return@withContext ShelfCryptoResult.Failed(
                        "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                    )
                }
                healDeviceWrappedKey(shelf, key)
                CryptoSession.register(shelfId, key)
                _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
                val (_, failed) = decryptBooks(encryptedBooks, key, Uri.parse(shelf.treeUri))
                if (failed.isNotEmpty()) {
                    return@withContext ShelfCryptoResult.Failed(
                        "还有 ${failed.size} 本未能解除加密（如「${failed.first()}」），" +
                            "已保留锁定密码，请重试",
                    )
                }
            }
            dao.updateShelfLock(
                id = shelfId,
                encrypted = false,
                salt = null,
                wrappedKey = null,
                deviceWrappedKey = null,
                iterations = 0,
            )
            CryptoSession.unregister(shelfId)
            _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
            ShelfCryptoResult.LockRemoved
        }

    /**
     * 解除分组加密：输入密码后把组内每本密文还原成明文文件并删除密文。
     * **锁定密码保留**，之后仍可一键加密；全部成功才清「列表加密」标志。
     */
    suspend fun decryptShelf(shelfId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val shelf = dao.findShelf(shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("目录不存在")
            val key = fileKeyForPassword(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                return@withContext ShelfCryptoResult.Failed(
                    "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                )
            }
            val encryptedBooks = dao.encryptedBooksOfShelf(shelfId)
            if (encryptedBooks.isEmpty()) {
                if (shelf.encrypted) dao.setShelfEncrypted(shelfId, false)
                return@withContext ShelfCryptoResult.Failed("这个列表没有需要解除加密的文件")
            }

            healDeviceWrappedKey(shelf, key)
            CryptoSession.register(shelfId, key)
            _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()

            val (count, failed) = decryptBooks(encryptedBooks, key, Uri.parse(shelf.treeUri))

            if (failed.isEmpty()) {
                dao.setShelfEncrypted(shelfId, false)
                CryptoSession.unregister(shelfId)
                _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
            }
            ShelfCryptoResult.Decrypted(count, failed)
        }

    /**
     * 把一批密文逐本还原成明文文件（更新书目、删除密文），进度写到 [cryptoProgress]。
     * 返回 (成功本数, 失败文件名列表)，调用方决定是清分组加密标志还是保留锁定。
     */
    private suspend fun decryptBooks(
        books: List<BookEntity>,
        key: SecretKeySpec,
        treeUri: Uri,
    ): Pair<Int, List<String>> {
        val failed = mutableListOf<String>()
        var count = 0
        books.forEachIndexed { index, book ->
            _cryptoProgress.value = CryptoProgress("decrypt", index + 1, books.size, book.title)
            runCatching {
                val restored = decryptBookFile(book, key, treeUri)
                dao.updateBook(
                    book.copy(
                        documentUri = restored.uri,
                        encrypted = false,
                        fileName = restored.fileName,
                        format = restored.format,
                        title = restoredTitle(book, restored.fileName),
                    ),
                )
            }.onSuccess { count += 1 }.onFailure { failed += book.fileName }
        }
        _cryptoProgress.value = null
        return count to failed
    }

    // ---------------- 单本加密 ----------------
    //
    // 用所属分组的密码体系（加密免密取 Keystore 密钥，解密需输密码）。
    // 单本密文的书在列表里仍可见（带 🔒 标），直观看出是否被加密。

    /** 加密一本书（免密），用分组文件密钥。分组未设密码时返回失败，由 UI 先引导设密码。 */
    suspend fun encryptBook(bookId: Long): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val book = dao.findBook(bookId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书")
            if (book.encrypted) return@withContext ShelfCryptoResult.Failed("这本书已经加密了")
            val shelf = dao.findShelf(book.shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书所属的目录")
            if (shelf.salt.isNullOrEmpty()) {
                return@withContext ShelfCryptoResult.Failed("请先设置列表密码")
            }
            val key = deviceFileKey(shelf)
                ?: return@withContext ShelfCryptoResult.Failed("请先输入一次列表密码以恢复加密能力")
            val header = shelfV2Header(shelf)
                ?: return@withContext ShelfCryptoResult.Failed("列表锁信息不完整，请重新设置列表密码")
            if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                return@withContext ShelfCryptoResult.Failed(
                    "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                )
            }

            val newUri = runCatching { encryptBookFile(book, key, header, Uri.parse(shelf.treeUri)) }
                .getOrElse {
                    return@withContext ShelfCryptoResult.Failed(it.message ?: "加密失败")
                }
            dao.updateBook(book.copy(documentUri = newUri, encrypted = true))
            ShelfCryptoResult.Encrypted(1, emptyList())
        }

    /** 解密单本书（阅读用）：输入密码解开分组密钥并缓存到会话。 */
    suspend fun unlockBook(bookId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val book = dao.findBook(bookId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书")
            if (!book.encrypted) return@withContext ShelfCryptoResult.Failed("这本书没有加密")
            val shelf = dao.findShelf(book.shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书所属的目录")
            val key = fileKeyForPassword(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            healDeviceWrappedKey(shelf, key)
            CryptoSession.register(shelf.id, key)
            _unlockedShelfIds.value = CryptoSession.unlockedShelfIds()
            shelfV2Header(shelf)?.let { header ->
                rewriteEncryptedFiles(
                    shelf = shelf,
                    key = key,
                    header = header,
                    onlyBookId = book.id,
                    reheader = false,
                )
            }
            ShelfCryptoResult.Unlocked(1)
        }

    /** 解除单本加密：输入密码后把这一本的密文还原成明文并删除密文。 */
    suspend fun decryptBook(bookId: Long, password: String): ShelfCryptoResult =
        withContext(Dispatchers.IO) {
            val book = dao.findBook(bookId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书")
            if (!book.encrypted) return@withContext ShelfCryptoResult.Failed("这本书没有加密")
            val shelf = dao.findShelf(book.shelfId)
                ?: return@withContext ShelfCryptoResult.Failed("找不到这本书所属的目录")
            val key = fileKeyForPassword(shelf, password)
                ?: return@withContext ShelfCryptoResult.Failed("密码错误")
            if (!hasTreePermission(Uri.parse(shelf.treeUri), needWrite = true)) {
                return@withContext ShelfCryptoResult.Failed(
                    "系统没有这个目录的写入权限，请先在书架页重新添加该目录补授权",
                )
            }

            val restored = runCatching { decryptBookFile(book, key, Uri.parse(shelf.treeUri)) }
                .getOrElse {
                    return@withContext ShelfCryptoResult.Failed(it.message ?: "解除加密失败")
                }
            healDeviceWrappedKey(shelf, key)
            dao.updateBook(
                book.copy(
                    documentUri = restored.uri,
                    encrypted = false,
                    fileName = restored.fileName,
                    format = restored.format,
                    title = restoredTitle(book, restored.fileName),
                ),
            )
            ShelfCryptoResult.Decrypted(1, emptyList())
        }

    /** 加密时免密取文件密钥：来自 Keystore 包裹的副本。 */
    private fun deviceFileKey(shelf: ShelfEntity): SecretKeySpec? =
        shelf.deviceWrappedKey?.let { DeviceKeyWrap.unwrap(it) }

    /** 解密时用密码解出文件密钥；密码错误或分组还没设密码时返回 null。 */
    private fun fileKeyForPassword(shelf: ShelfEntity, password: String): SecretKeySpec? =
        unwrapLockKey(shelf.salt, shelf.wrappedKey, shelf.iterations, password)

    /**
     * 卸载重装等情况下 Keystore 密钥会丢失，导致 deviceWrappedKey 解不开、
     * 无法免密加密。用户成功用密码解密时顺带用当前 Keystore 重新包裹，自愈。
     */
    private suspend fun healDeviceWrappedKey(shelf: ShelfEntity, key: SecretKeySpec) {
        if (deviceFileKey(shelf) != null) return
        dao.updateShelfLock(
            id = shelf.id,
            encrypted = shelf.encrypted,
            salt = shelf.salt,
            wrappedKey = shelf.wrappedKey,
            deviceWrappedKey = DeviceKeyWrap.wrap(key),
            iterations = shelf.iterations,
        )
    }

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

    /** 从数据库里的列表锁信息组装成 v2 密文头所需的字段。 */
    private fun shelfV2Header(shelf: ShelfEntity): ShelfCrypto.V2Header? {
        val salt = shelf.salt?.let {
            runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull()
        } ?: return null
        val wrapped = shelf.wrappedKey?.takeIf { it.isNotBlank() } ?: return null
        if (salt.size != 16 || shelf.iterations <= 0) return null
        return ShelfCrypto.V2Header(salt, shelf.iterations, wrapped)
    }

    private data class RestoredFile(
        val uri: String,
        val fileName: String,
        val format: String,
    )

    /** 恢复出来的文件名是原书名时用它刷新标题；旧 v1 密文沿用数据库里的标题。 */
    private fun restoredTitle(book: BookEntity, restoredFileName: String): String =
        if (book.format.isBlank()) titleFromFileName(restoredFileName) else book.title

    /** 单本加密：写 v2 自描述密文 → 删明文 → 返回密文 uri。任一步失败都回滚，原文件保持原样。 */
    private fun encryptBookFile(
        book: BookEntity,
        key: SecretKeySpec,
        header: ShelfCrypto.V2Header,
        treeUri: Uri,
    ): String {
        val childUri = Uri.parse(book.documentUri)
        val parentUri = parentDocumentUriOf(treeUri, childUri)
        val plain = readDocumentBytes(childUri, book.fileName)
        val cipher = ShelfCrypto.sealFileV2(
            plain = plain,
            fileName = book.fileName,
            key = key,
            salt = header.salt,
            iterations = header.iterations,
            wrappedKey = header.wrappedKey,
        )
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

    /** 单本还原：写明文 → 删密文 → 返回明文 uri 与恢复出的原文件名。任一步失败都回滚。 */
    private fun decryptBookFile(book: BookEntity, key: SecretKeySpec, treeUri: Uri): RestoredFile {
        val childUri = Uri.parse(book.documentUri)
        val parentUri = parentDocumentUriOf(treeUri, childUri)
        val cipher = readDocumentBytes(childUri, book.fileName)
        val opened = ShelfCrypto.openFileWithName(cipher, key)
            ?: throw IllegalStateException("解密失败：密钥不匹配或文件已损坏")
        val fileName = opened.fileName ?: book.fileName
        val format = if (opened.fileName != null) formatOf(fileName) else book.format
        val restored = createDocumentAt(parentUri, mimeForFormat(format), fileName)
            ?: throw IllegalStateException("无法还原文件（可能缺少写权限）")
        try {
            writeDocumentBytes(restored, opened.bytes, fileName)
            if (!deleteDocByUri(childUri)) throw IllegalStateException("无法删除加密文件")
        } catch (t: Throwable) {
            runCatching { deleteDocByUri(restored) }
            throw t
        }
        // SAF provider 遇到同名文件可能自动加序号，以实际创建出来的名字为准。
        val actualName = DocumentFile.fromSingleUri(context, restored)?.name ?: fileName
        val actualFormat = if (opened.fileName != null) formatOf(actualName) else format
        return RestoredFile(restored.toString(), actualName, actualFormat)
    }

    /**
     * 批量升级旧 v1 密文为 v2 自描述格式，或把已有 v2 密文的恢复头同步到当前密码包裹。
     *
     * - [reheader] = false：解锁时调用，只把旧的 v1 密文重写成 v2（已是 v2 的跳过）；
     * - [reheader] = true：设置/修改密码后调用，把所有密文的文件头换成新的 salt/wrappedKey。
     *
     * 任一文件失败都不影响解锁/改密码本身（旧头仍可用或下次重试），但会尽量逐本完成。
     * 没有写权限时直接跳过，只保留解锁能力。
     */
    private suspend fun rewriteEncryptedFiles(
        shelf: ShelfEntity,
        key: SecretKeySpec,
        header: ShelfCrypto.V2Header,
        onlyBookId: Long?,
        reheader: Boolean,
    ) {
        val treeUri = Uri.parse(shelf.treeUri)
        if (!hasTreePermission(treeUri, needWrite = true)) return
        val books = dao.encryptedBooksOfShelf(shelf.id)
            .filter { onlyBookId == null || it.id == onlyBookId }
        if (books.isEmpty()) return
        try {
            books.forEachIndexed { index, book ->
                _cryptoProgress.value = CryptoProgress("upgrade", index + 1, books.size, book.title)
                runCatching {
                    val newUri = rewriteEncryptedFile(book, key, header, treeUri, reheader)
                    if (newUri != null) dao.updateBook(book.copy(documentUri = newUri))
                }
            }
        } finally {
            _cryptoProgress.value = null
        }
    }

    private fun rewriteEncryptedFile(
        book: BookEntity,
        key: SecretKeySpec,
        header: ShelfCrypto.V2Header,
        treeUri: Uri,
        reheader: Boolean,
    ): String? {
        val childUri = Uri.parse(book.documentUri)
        val parentUri = parentDocumentUriOf(treeUri, childUri)
        // 先只读文件头判断：已是 v2 且不需要同步文件头时直接跳过，避免每次解锁都整本读一遍。
        val oldV2 = readV2Header(childUri)
        if (oldV2 != null) {
            val headerMatches = oldV2.iterations == header.iterations &&
                oldV2.wrappedKey == header.wrappedKey &&
                oldV2.salt.contentEquals(header.salt)
            if (!reheader || headerMatches) return null
        }
        val data = readDocumentBytes(childUri, book.fileName)
        val updated = if (oldV2 != null) {
            ShelfCrypto.rewrapV2Header(data, header.salt, header.iterations, header.wrappedKey)
                ?: return null
        } else {
            val opened = ShelfCrypto.openFileWithName(data, key) ?: return null
            ShelfCrypto.sealFileV2(
                plain = opened.bytes,
                fileName = book.fileName,
                key = key,
                salt = header.salt,
                iterations = header.iterations,
                wrappedKey = header.wrappedKey,
            )
        }
        val newUri = createDocumentAt(parentUri, "application/octet-stream", ShelfCrypto.newHiddenName())
            ?: return null
        try {
            writeDocumentBytes(newUri, updated, book.fileName)
            if (!deleteDocByUri(childUri)) throw IllegalStateException("无法删除旧密文文件")
        } catch (t: Throwable) {
            runCatching { deleteDocByUri(newUri) }
            throw t
        }
        return newUri.toString()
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
     *
     * 同时识别 v2 自描述密文（文件名 `.<uuid>.qyenc`）：卸载重装后重新添加原目录时，
     * 从密文头恢复列表的 salt/wrappedKey/iterations，并把这些密文作为「待解锁」的
     * 加密书入库，之后输入原密码即可解锁阅读或还原明文。
     */
    private suspend fun scanShelf(shelfId: Long, treeUri: Uri): ScanOutcome {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return ScanOutcome(0, 0)

        val found = ArrayList<ScannedEntry>(64)
        walk(root, 0, found)

        val known = dao.allBookUris().toHashSet()
        val fresh = ArrayList<BookEntity>(found.size)
        var recovered = 0
        var headerFromFile: ShelfCrypto.V2Header? = null
        for (entry in found) {
            val file = entry.file
            val uri = file.uri.toString()
            if (uri in known) continue
            val fileName = file.name ?: continue
            val header = entry.header
            if (header != null) {
                if (headerFromFile == null) headerFromFile = header
                val code = fileName.substringAfter('.').take(4).uppercase().ifBlank { "????" }
                val placeholder = "加密文件 $code"
                fresh += BookEntity(
                    shelfId = shelfId,
                    documentUri = uri,
                    fileName = placeholder,
                    title = placeholder,
                    format = "",
                    encrypted = true,
                )
                recovered += 1
            } else {
                fresh += BookEntity(
                    shelfId = shelfId,
                    documentUri = uri,
                    fileName = fileName,
                    title = titleFromFileName(fileName),
                    format = formatOf(fileName),
                )
            }
        }
        if (fresh.isNotEmpty()) dao.insertBooks(fresh)

        // 典型的重装恢复路径：新库里这个列表还没有锁信息，从密文头补回来。
        // 已有锁信息的列表只补加密标志，不覆盖用户已有的密码包裹数据。
        if (headerFromFile != null) {
            val shelf = dao.findShelf(shelfId)
            if (shelf != null) {
                if (shelf.salt.isNullOrEmpty()) {
                    dao.updateShelfLock(
                        id = shelfId,
                        encrypted = true,
                        salt = Base64.encodeToString(headerFromFile.salt, Base64.NO_WRAP),
                        wrappedKey = headerFromFile.wrappedKey,
                        deviceWrappedKey = null,
                        iterations = headerFromFile.iterations,
                    )
                } else if (!shelf.encrypted) {
                    dao.setShelfEncrypted(shelfId, true)
                }
            }
        }
        dao.touchShelf(shelfId, System.currentTimeMillis())
        return ScanOutcome(added = fresh.size, recovered = recovered)
    }

    private fun walk(dir: DocumentFile, depth: Int, out: MutableList<ScannedEntry>) {
        if (depth > MAX_SCAN_DEPTH) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (child in children) {
            val name = child.name ?: continue
            if (child.isDirectory) {
                // 点开头目录（含隐藏密文目录）不扫，避免把隐藏内容当书。
                if (name.startsWith('.')) continue
                walk(child, depth + 1, out)
                continue
            }
            // 密文：支持 v2 自描述格式才纳入恢复列表；旧 v1 密文没有元数据，仍跳过。
            if (formatOf(name) == ShelfCrypto.ENCRYPTED_EXTENSION) {
                val header = readV2Header(child.uri)
                if (header != null) out += ScannedEntry(child, header)
                continue
            }
            if (name.startsWith('.')) continue
            if (isSupported(name)) out += ScannedEntry(child, null)
        }
    }

    /** 只读文件开头一小段，解析 v2 恢复头；读不到或不是 v2 返回 null。 */
    private fun readV2Header(uri: Uri): ShelfCrypto.V2Header? {
        val prefix = readDocumentPrefix(uri, ShelfCrypto.V2_HEADER_SCAN_BYTES) ?: return null
        return ShelfCrypto.parseV2Header(prefix)
    }

    private fun readDocumentPrefix(uri: Uri, limit: Int): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(limit)
            var total = 0
            while (total < buf.size) {
                val n = input.read(buf, total, buf.size - total)
                if (n < 0) break
                total += n
            }
            buf.copyOf(total)
        }
    }.getOrNull()

    private data class ScannedEntry(
        val file: DocumentFile,
        /** 非空表示这是 v2 加密文件的恢复头。 */
        val header: ShelfCrypto.V2Header?,
    )

    private data class ScanOutcome(val added: Int, val recovered: Int)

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
