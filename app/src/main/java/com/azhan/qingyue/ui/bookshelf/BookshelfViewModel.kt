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
     * 加密不再隐藏列表 —— 加密的书仍显示在原位，带 🔒 标记直观看出哪些被加密
     * （阅读时才需要输入密码）。
     */
    val shelves: StateFlow<List<ShelfWithBooks>> = library.observeShelves()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 首页「最近阅读」只展示最近 3 本。
     * 已锁定且本次会话还没解锁的列表，其书目不出现在这里。
     */
    val recent: StateFlow<List<BookEntity>> =
        combine(
            library.observeRecent(12),
            library.observeShelfLockStates(),
            library.unlockedShelfIds,
        ) { books: List<BookEntity>, shelves: List<ShelfEntity>, unlocked: Set<Long> ->
            val lockedIds = shelves.asSequence()
                .filter { !it.salt.isNullOrEmpty() && it.id !in unlocked }
                .map { it.id }
                .toSet()
            books.filter { it.shelfId !in lockedIds }.take(3)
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
        combine(shelves, library.unlockedShelfIds, _searchQuery) {
                groups: List<ShelfWithBooks>, unlocked: Set<Long>, query: String ->
            if (query.isBlank()) {
                // 空查询直接短路，不必遍历全部书籍
                emptyList()
            } else {
                groups.asSequence()
                    // 已锁定且未解锁的列表不参与搜索，避免绕过密码看到里面的书名。
                    .filter { group ->
                        group.shelf.salt.isNullOrEmpty() || group.shelf.id in unlocked
                    }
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

    // ---------- 分组 / 单本加密 ----------

    /** 非空时弹密码对话框（设置密码 / 解锁阅读 / 解除加密）。 */
    private val _pendingCrypto = MutableStateFlow<CryptoRequest?>(null)
    val pendingCrypto: StateFlow<CryptoRequest?> = _pendingCrypto.asStateFlow()

    /** 密码对话框里显示的错误（密码错误、密码过短等）。 */
    private val _cryptoError = MutableStateFlow<String?>(null)
    val cryptoError: StateFlow<String?> = _cryptoError.asStateFlow()

    private val _cryptoBusy = MutableStateFlow(false)
    val cryptoBusy: StateFlow<Boolean> = _cryptoBusy.asStateFlow()

    /** 加密 / 解除加密的逐本进度，仓库层是单例，直接透传。 */
    val cryptoProgress: StateFlow<CryptoProgress?> = library.cryptoProgress

    /** 已用密码解开过文件密钥的分组 id —— 会话内阅读加密书免重复输密码。 */
    val unlockedShelves: StateFlow<Set<Long>> = library.unlockedShelfIds

    /** 锁定列表：弹框设置锁定密码，确认后列表立即进入锁定状态并收起。 */
    fun openSetPassword(shelf: ShelfEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.SetPassword(shelf)
    }

    /** 重新锁定已解锁的列表：清掉本次会话的密钥，立刻回到需要密码的状态。 */
    fun lockShelf(shelf: ShelfEntity) {
        viewModelScope.launch {
            library.lockShelf(shelf.id)
            _expandedShelves.update { it - shelf.id }
            _message.value = "已锁定「${shelf.name}」"
        }
    }

    /** 去掉列表锁定密码：弹框输入当前密码确认（有密文会先自动解除加密）。 */
    fun openClearLock(shelf: ShelfEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.ClearLock(shelf)
    }

    /** 加密整个列表：已有密码直接免密执行；没密码先引导设密码再自动加密。 */
    fun encryptShelf(shelf: ShelfEntity) {
        if (shelf.salt.isNullOrEmpty()) {
            _cryptoError.value = null
            _pendingCrypto.value = CryptoRequest.SetPassword(shelf, thenEncryptShelf = true)
            return
        }
        viewModelScope.launch {
            _busy.value = true
            val result = library.encryptShelf(shelf.id)
            _busy.value = false
            reportCryptoResult(result, shelf.name, "加密")
        }
    }

    /** 加密单本书：已有密码直接免密执行；没密码先引导设密码再自动加密这本书。 */
    fun encryptBook(book: BookEntity, shelf: ShelfEntity) {
        if (shelf.salt.isNullOrEmpty()) {
            _cryptoError.value = null
            _pendingCrypto.value = CryptoRequest.SetPassword(shelf, thenEncryptBookId = book.id)
            return
        }
        viewModelScope.launch {
            _busy.value = true
            val result = library.encryptBook(book.id)
            _busy.value = false
            reportCryptoResult(result, book.title, "加密")
        }
    }

    fun openUnlockShelf(shelf: ShelfEntity, expandAfter: Boolean = false) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.UnlockShelf(shelf, expandAfter = expandAfter)
    }

    fun openUnlockBook(book: BookEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.UnlockBook(book)
    }

    fun openDecryptShelf(shelf: ShelfEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.DecryptShelf(shelf)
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

    /** 统一把仓库结果转成提示语；失败时不清请求，对话框留在原地可重试。 */
    private fun reportCryptoResult(result: ShelfCryptoResult, targetName: String, action: String) {
        when (result) {
            is ShelfCryptoResult.PasswordSet -> {
                _pendingCrypto.value = null
                _message.value = "已锁定「$targetName」"
            }

            is ShelfCryptoResult.LockRemoved -> {
                _pendingCrypto.value = null
                _message.value = "已去掉「$targetName」的锁定密码"
            }

            is ShelfCryptoResult.Encrypted -> {
                _pendingCrypto.value = null
                _message.value = when {
                    result.failed.isEmpty() && result.count == 1 ->
                        "已加密「$targetName」（原文件已替换为密文）"

                    result.failed.isEmpty() ->
                        "已加密「$targetName」，共 ${result.count} 本（原文件已替换为密文）"

                    result.count == 0 -> "${action}失败：「${result.failed.first()}」"
                    else ->
                        "已加密 ${result.count} 本，${result.failed.size} 本失败：" +
                            "「${result.failed.first()}」"
                }
            }

            is ShelfCryptoResult.Unlocked -> {
                _pendingCrypto.value = null
                _message.value = "已解锁「$targetName」"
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
                        "已还原 ${result.count} 本，仍有 ${result.failed.size} 本未还原：" +
                            "「${result.failed.first()}」"
                }
            }

            is ShelfCryptoResult.Failed -> _cryptoError.value = result.message
        }
    }

    fun submitCryptoPassword(password: String) {
        val request = _pendingCrypto.value ?: return
        if (_cryptoBusy.value) return
        // 先把目标名与执行动作解出来：协程里不再依赖 request 的 smart cast。
        val targetName = when (request) {
            is CryptoRequest.SetPassword -> request.shelf.name
            is CryptoRequest.UnlockShelf -> request.shelf.name
            is CryptoRequest.UnlockBook -> request.book.title
            is CryptoRequest.DecryptShelf -> request.shelf.name
            is CryptoRequest.DecryptBook -> request.book.title
            is CryptoRequest.ClearLock -> request.shelf.name
        }
        viewModelScope.launch {
            _cryptoBusy.value = true
            _cryptoError.value = null
            val result: ShelfCryptoResult = when (request) {
                is CryptoRequest.SetPassword -> {
                    val set = library.setShelfPassword(request.shelf.id, password)
                    if (set is ShelfCryptoResult.PasswordSet) {
                        when {
                            request.thenEncryptShelf -> library.encryptShelf(request.shelf.id)
                            request.thenEncryptBookId != null -> library.encryptBook(request.thenEncryptBookId)
                            else -> set
                        }
                    } else {
                        set
                    }
                }

                is CryptoRequest.UnlockShelf -> library.unlockShelf(request.shelf.id, password)
                is CryptoRequest.UnlockBook -> library.unlockBook(request.book.id, password)
                is CryptoRequest.DecryptShelf -> library.decryptShelf(request.shelf.id, password)
                is CryptoRequest.DecryptBook -> library.decryptBook(request.book.id, password)
                is CryptoRequest.ClearLock -> library.clearShelfPassword(request.shelf.id, password)
            }
            _cryptoBusy.value = false
            reportCryptoResult(result, targetName, "加密")
            // 从列表头 / 锁定提示触发的解锁：成功后直接展开该列表查看书目。
            if (result is ShelfCryptoResult.Unlocked) {
                if (request is CryptoRequest.UnlockShelf && request.expandAfter) {
                    _expandedShelves.update { it + request.shelf.id }
                }
            }
            // 设置密码即锁定：把之前的展开状态也清掉，解锁后从头展开。
            if (result is ShelfCryptoResult.PasswordSet && request is CryptoRequest.SetPassword) {
                _expandedShelves.update { it - request.shelf.id }
            }
            // 去掉锁定密码后直接展开列表，立刻看到书目。
            if (result is ShelfCryptoResult.LockRemoved && request is CryptoRequest.ClearLock) {
                _expandedShelves.update { it + request.shelf.id }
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
                result.recoveredCount > 0 && result.addedCount > result.recoveredCount ->
                    "已从「${result.shelfName}」添加 ${result.addedCount} 本，" +
                        "其中 ${result.recoveredCount} 个加密文件待输入密码解锁"
                result.recoveredCount > 0 ->
                    "在「${result.shelfName}」发现 ${result.recoveredCount} 个加密文件，" +
                        "展开列表输入原密码即可解锁或解密"
                result.addedCount == 0 -> "「${result.shelfName}」里没有新的电子书"
                else -> "已从「${result.shelfName}」添加 ${result.addedCount} 本"
            }
            if (result.isSuccess) books.backfillPendingMeta()
        }
    }

    fun rescan(shelfId: Long) {
        viewModelScope.launch {
            // 扫描会跳过 .qyenc 密文，加密过的列表重扫也不会多出条目或重复占位，
            // 所以菜单始终可执行：新放进目录的明文书也能正常扫进来。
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
            // 还有密文的列表不能移除：书记录一没，密文文件就永远解不开 ——
            // 必须先解除加密（菜单在 UI 上也会对这类列表隐藏「移除书架」）。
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

    /**
     * 从书架移除一本书。
     *
     * @param deleteFile 是否连手机里的原始文件一起删。删文件需要目录的写权限，
     *   缺权限时把请求挂到 [pendingPermission] 上由 UI 引导补授权。
     *   加密书的「原始文件」是隐藏密文，删除不需要解密。
     */
    fun removeBook(book: BookEntity, deleteFile: Boolean = false) {
        viewModelScope.launch {
            if (deleteFile) {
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
