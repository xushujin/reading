package com.azhan.qingyue.ui.bookshelf

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azhan.qingyue.data.local.BookEntity
import com.azhan.qingyue.data.local.ShelfEntity
import com.azhan.qingyue.data.local.ShelfWithBooks
import com.azhan.qingyue.data.local.matchesSearch
import com.azhan.qingyue.data.repo.BookRepository
import com.azhan.qingyue.data.repo.CryptoProgress
import com.azhan.qingyue.data.repo.DeleteFileResult
import com.azhan.qingyue.data.repo.LibraryRepository
import com.azhan.qingyue.data.repo.ShelfCryptoResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 等用户重新授权目录后才能继续删文件的请求。 */
data class PendingPermission(val book: BookEntity, val treeUri: String)

// CryptoRequest 定义在 CryptoDialogs.kt（分组级 + 书籍级共用）。

class BookshelfViewModel(
    private val library: LibraryRepository,
    private val books: BookRepository,
) : ViewModel() {

    /**
     * 书架列表：组内**固定按文件名排序**，不随阅读时间跳动。
     *
     * 加密且未解锁的分组在这里被掩蔽成空列表（标题保留、书目与进度全部隐藏）——
     * 解锁状态由仓库层的内存会话决定，进程重启后一律回到锁定。
     */
    val shelves: StateFlow<List<ShelfWithBooks>> =
        combine(
            library.observeShelves(),
            library.unlockedShelfIds,
        ) { list: List<ShelfWithBooks>, unlocked: Set<Long> ->
            list.map { shelf ->
                if (shelf.shelf.encrypted && shelf.shelf.id !in unlocked) {
                    shelf.copy(books = emptyList())
                } else {
                    shelf
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 首页「最近阅读」只展示最近 3 本；锁定分组里的书不能借这个入口漏出去。 */
    val recent: StateFlow<List<BookEntity>> =
        combine(
            library.observeRecent(),
            library.observeShelves(),
            library.unlockedShelfIds,
        ) { books: List<BookEntity>, list: List<ShelfWithBooks>, unlocked: Set<Long> ->
            val locked = list.asSequence()
                .filter { it.shelf.encrypted && it.shelf.id !in unlocked }
                .map { it.shelf.id }
                .toSet()
            books.filter { it.shelfId !in locked }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** 搜索关键词。空串表示未在搜索，首页照常显示分组。 */
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /**
     * 搜索结果：跨书架在**所有**已入库的书里匹配书名 / 文件名 / 作者。
     *
     * 用 combine 从 [shelves] 派生，而不是另开一条数据库查询 ——
     * 书本来就在 shelves 里，再查一次等于把同一份数据取两遍，
     * 还得额外操心两边不同步（比如刚收藏完、刚扫完目录）。
     */
    val searchResults: StateFlow<List<BookEntity>> =
        combine(shelves, _searchQuery) { groups, query ->
            if (query.isBlank()) {
                // 空查询直接短路，不必遍历全部书籍
                emptyList()
            } else {
                groups.asSequence()
                    .flatMap { it.books.asSequence() }
                    .filter { it.matchesSearch(query) }
                    .sortedBy { it.title }
                    .toList()
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** 非空时表示有一次「删文件但没写权限」的请求，UI 据此弹重新授权提示。 */
    private val _pendingPermission = MutableStateFlow<PendingPermission?>(null)
    val pendingPermission: StateFlow<PendingPermission?> = _pendingPermission.asStateFlow()

    // ---------- 分组加密 ----------

    /** 非空时弹密码对话框（加密 / 解锁 / 解除加密）。 */
    private val _pendingCrypto = MutableStateFlow<CryptoRequest?>(null)
    val pendingCrypto: StateFlow<CryptoRequest?> = _pendingCrypto.asStateFlow()

    /** 密码对话框里显示的错误（密码错误、密码过短等）。 */
    private val _cryptoError = MutableStateFlow<String?>(null)
    val cryptoError: StateFlow<String?> = _cryptoError.asStateFlow()

    private val _cryptoBusy = MutableStateFlow(false)
    val cryptoBusy: StateFlow<Boolean> = _cryptoBusy.asStateFlow()

    /** 加密 / 解除加密的逐本进度，仓库层是单例，直接透传。 */
    val cryptoProgress: StateFlow<CryptoProgress?> = library.cryptoProgress

    /** 内存会话里已解锁的分组 id，UI 用来区分「已加密」与「已加密且已解锁」。 */
    val unlockedShelves: StateFlow<Set<Long>> = library.unlockedShelfIds

    /** 单本加密且已解锁的书 id。 */
    val unlockedBooks: StateFlow<Set<Long>> = library.unlockedBookIds

    fun openEncrypt(shelf: ShelfEntity) {
        _cryptoError.value = null
        // 分组还没有锁定密码时先设置它（弹「设密码 + 确认」框），否则输密码验证
        _pendingCrypto.value = CryptoRequest.Encrypt(shelf, setup = shelf.salt.isNullOrEmpty())
    }

    fun openUnlock(shelf: ShelfEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.Unlock(shelf)
    }

    fun openDecrypt(shelf: ShelfEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.Decrypt(shelf)
    }

    /** 单本加密一本书。setup = true 表示所属分组还没有锁定密码，先设置它。 */
    fun openEncryptBook(book: BookEntity, setup: Boolean) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.EncryptBook(book, setup)
    }

    fun openUnlockBook(book: BookEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.UnlockBook(book)
    }

    fun openDecryptBook(book: BookEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.DecryptBook(book)
    }

    fun dismissCrypto() {
        if (_cryptoBusy.value) return
        _pendingCrypto.value = null
        _cryptoError.value = null
    }

    fun submitCryptoPassword(password: String) {
        val request = _pendingCrypto.value ?: return
        if (_cryptoBusy.value) return

        // 删除加密书的密文：密码验证（不解锁、不改加密状态）通过后直接删这一本。
        if (request is CryptoRequest.DeleteEncryptedBook) {
            val book = request.book
            viewModelScope.launch {
                _cryptoBusy.value = true
                _cryptoError.value = null
                if (!library.verifyEncryptedBookPassword(book, password)) {
                    _cryptoBusy.value = false
                    _cryptoError.value = "密码错误"
                    return@launch
                }
                _pendingCrypto.value = null
                _cryptoBusy.value = false
                deleteFileAndRecord(book)
            }
            return
        }

        // 先把目标名解出来：when (result) 的分支里 request 不在 when (request)
        // 的分支作用域内，smart cast 不到具体类型，拿不到 shelf/book。
        val targetName = when (request) {
            is CryptoRequest.Encrypt -> request.shelf.name
            is CryptoRequest.Unlock -> request.shelf.name
            is CryptoRequest.Decrypt -> request.shelf.name
            is CryptoRequest.EncryptBook -> request.book.title
            is CryptoRequest.UnlockBook -> request.book.title
            is CryptoRequest.DecryptBook -> request.book.title
            is CryptoRequest.DeleteEncryptedBook -> request.book.title
        }
        viewModelScope.launch {
            _cryptoBusy.value = true
            _cryptoError.value = null
            val result = when (request) {
                is CryptoRequest.Encrypt -> library.encryptShelf(request.shelf.id, password)
                is CryptoRequest.Unlock -> library.unlockShelf(request.shelf.id, password)
                is CryptoRequest.Decrypt -> library.decryptShelf(request.shelf.id, password)
                is CryptoRequest.EncryptBook -> library.encryptBook(request.book.id, password)
                is CryptoRequest.UnlockBook -> library.unlockBook(request.book.id, password)
                is CryptoRequest.DecryptBook -> library.decryptBook(request.book.id, password)
                is CryptoRequest.DeleteEncryptedBook -> null
            }
            _cryptoBusy.value = false
            if (result == null) return@launch
            when (result) {
                is ShelfCryptoResult.Encrypted -> {
                    _pendingCrypto.value = null
                    _message.value = when {
                        result.failed.isEmpty() && result.count == 1 ->
                            "已加密「$targetName」（原文件已替换为密文）"

                        result.failed.isEmpty() ->
                            "已加密「$targetName」，共 ${result.count} 本（原文件已替换为密文）"

                        result.count == 0 -> "加密失败：「${result.failed.first()}」"
                        else ->
                            "已加密 ${result.count} 本，${result.failed.size} 本失败：" +
                                "「${result.failed.first()}」"
                    }
                }

                is ShelfCryptoResult.Unlocked -> {
                    _pendingCrypto.value = null
                    _message.value = if (request is CryptoRequest.Unlock) {
                        "已解锁「$targetName」，共 ${result.count} 本"
                    } else {
                        "已解锁「$targetName」"
                    }
                }

                is ShelfCryptoResult.Decrypted -> {
                    _pendingCrypto.value = null
                    _message.value = when {
                        result.failed.isEmpty() && result.count == 1 ->
                            "已解除加密「$targetName」"

                        result.failed.isEmpty() ->
                            "已解除加密「$targetName」，还原 ${result.count} 本"

                        result.count == 0 -> "解除加密失败：「${result.failed.first()}」"
                        else ->
                            "已还原 ${result.count} 本，仍有 ${result.failed.size} 本未还原" +
                                "（分组保持加密）：「${result.failed.first()}」"
                    }
                }

                is ShelfCryptoResult.Failed -> {
                    // 失败时不清请求 —— 对话框留在原地显示错误，改完密码可以重试
                    _cryptoError.value = result.message
                }
            }
        }
    }

    /**
     * 已展开的书架 id。默认空集 = 全部折叠，首页先给一份干净的目录列表，
     * 点分组头才展开书目。状态放 ViewModel 而不是 remember ——
     * 进阅读页再返回时书架页会重新组合，remember 会丢。
     */
    private val _expandedShelves = MutableStateFlow<Set<Long>>(emptySet())
    val expandedShelves: StateFlow<Set<Long>> = _expandedShelves.asStateFlow()

    fun addShelf(uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            val result = library.addShelf(uri)
            _busy.value = false

            _message.value = when {
                !result.isSuccess -> result.error
                result.addedCount == 0 -> "「${result.shelfName}」里没有新的电子书"
                else -> "已从「${result.shelfName}」添加 ${result.addedCount} 本"
            }
            if (result.isSuccess) books.backfillPendingMeta()
        }
    }

    fun rescan(shelfId: Long) {
        viewModelScope.launch {
            // 加密分组重扫没有意义（密文是点开头的隐藏文件，扫不出新书），
            // 更重要的是别让用户误以为密文目录处于「正常」状态。
            if (library.isShelfEncrypted(shelfId)) {
                _message.value = "已加密的分组请先解除加密后再扫描"
                return@launch
            }
            _busy.value = true
            val added = library.rescanShelf(shelfId)
            _busy.value = false
            _message.value = if (added > 0) "新增 $added 本" else "这个目录没有新书"
            books.backfillPendingMeta()
        }
    }

    fun rescanAll() {
        viewModelScope.launch {
            _busy.value = true
            val added = library.rescanAll()
            _busy.value = false
            _message.value = if (added > 0) "新增 $added 本" else "所有目录都是最新的"
            books.backfillPendingMeta()
        }
    }

    fun removeShelf(shelfId: Long, shelfName: String) {
        viewModelScope.launch {
            // 加密分组的记录一旦删除，密码包裹的密钥信息也一起没了，
            // 目录里的密文文件就永远解不开 —— 必须先解除加密。
            if (library.isShelfEncrypted(shelfId)) {
                _message.value = "已加密的分组必须先解除加密再移除，否则密文文件将永远无法解开"
                return@launch
            }
            // 组内还有单本加密的书同样不能删：书记录一没，书的锁信息也没了。
            val encryptedCount = library.countEncryptedBooks(shelfId)
            if (encryptedCount > 0) {
                _message.value = "目录里还有 $encryptedCount 本加密的书，请先解除加密再移除"
                return@launch
            }
            // 先清封面文件：书籍记录会被外键 CASCADE 删掉，但文件不会自己消失。
            val bookIds = library.booksOfShelf(shelfId).map { it.id }
            books.removeCachedFiles(bookIds)
            library.removeShelf(shelfId)
            _message.value = "已移除「$shelfName」"
        }
    }

    /** 手动锁定已加密且已解锁的分组：清掉内存密钥，列表回到不可见状态。 */
    fun lockShelf(shelfId: Long, shelfName: String) {
        viewModelScope.launch {
            library.lockShelf(shelfId)
            _message.value = "已锁定「$shelfName」"
        }
    }

    /** 锁定单本加密的书：清掉这本书在内存里的密钥，其它书不受影响。 */
    fun lockBook(book: BookEntity) {
        viewModelScope.launch {
            library.lockBook(book.id)
            _message.value = "已锁定「${book.title}」"
        }
    }

    /**
     * 从书架移除一本书。
     *
     * @param deleteFile 是否连手机里的原始文件一起删。删文件需要目录的写权限，
     *   缺权限时把请求挂到 [pendingPermission] 上由 UI 引导补授权。
     *   加密书的文件是密文，删除前要求输入密码验证（不解锁、不改加密状态）。
     */
    fun removeBook(book: BookEntity, deleteFile: Boolean = false) {
        viewModelScope.launch {
            if (deleteFile) {
                if (book.encrypted) {
                    _cryptoError.value = null
                    _pendingCrypto.value = CryptoRequest.DeleteEncryptedBook(book)
                    return@launch
                }
                deleteFileAndRecord(book)
                return@launch
            }

            books.removeBook(book)
            _message.value = "已从书架移除「${book.title}」"
        }
    }

    /**
     * 删除本地文件并清掉书记录。密文文件也一样：deleteDocument 只删文件不解密，
     * 所以单本/分组密文都能走这条路径。
     */
    private suspend fun deleteFileAndRecord(book: BookEntity) {
        when (library.deleteDocument(book)) {
            DeleteFileResult.NO_PERMISSION -> {
                val treeUri = library.treeUriOfShelf(book.shelfId)
                if (treeUri == null) {
                    _message.value = "找不到这本书所属的目录，无法删除文件"
                } else {
                    _pendingPermission.value = PendingPermission(book, treeUri)
                }
            }

            DeleteFileResult.FAILED -> {
                // 文件没删掉就保留记录，否则用户连重试的入口都没有了。
                _message.value = "删除本地文件失败，书架记录未改动"
            }

            DeleteFileResult.DELETED -> {
                books.removeBook(book)
                _message.value = "已删除「${book.title}」和本地文件"
            }
        }
    }

    /** 用户重新选过目录后，补授权并继续删除。 */
    fun retryDeleteWithFile(book: BookEntity, treeUri: Uri) {
        viewModelScope.launch {
            _pendingPermission.value = null
            if (!library.grantWriteAccess(treeUri)) {
                _message.value = "没有拿到写入权限，删除已取消"
                return@launch
            }
            deleteFileAndRecord(book)
        }
    }

    fun clearPendingPermission() {
        _pendingPermission.value = null
    }

    fun toggleShelf(shelfId: Long) {
        _expandedShelves.update { current ->
            if (shelfId in current) current - shelfId else current + shelfId
        }
    }

    /** 切换收藏。写库后 Room 的 Flow 会自动回流刷新列表，不需要手动改 UI 状态。 */
    fun toggleFavorite(book: BookEntity) {
        viewModelScope.launch {
            library.setFavorite(book.id, !book.isFavorite)
        }
    }

    fun onSearchQueryChange(value: String) {
        _searchQuery.value = value
    }

    fun clearSearch() {
        _searchQuery.value = ""
    }

    fun consumeMessage() {
        _message.value = null
    }
}
