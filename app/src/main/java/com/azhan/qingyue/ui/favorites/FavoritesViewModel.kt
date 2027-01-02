package com.azhan.qingyue.ui.favorites

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azhan.qingyue.data.local.BookEntity
import com.azhan.qingyue.data.local.ClipEntity
import com.azhan.qingyue.data.local.ShelfEntity
import com.azhan.qingyue.data.repo.LibraryRepository
import com.azhan.qingyue.data.repo.ShelfCryptoResult
import com.azhan.qingyue.ui.bookshelf.CryptoRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 收藏页的两个分类。 */
enum class FavoriteTab(val label: String) {
    CLIPS("文字片段"),
    BOOKS("电子书"),
}

/**
 * 收藏页。
 *
 * 片段和电子书是两种东西，但都属于「我特意留着的」，
 * 所以合在一个页面用 Tab 分开，而不是各做一个入口。
 */
class FavoritesViewModel(
    private val library: LibraryRepository,
) : ViewModel() {

    /** 文字片段，按收藏时间倒序（最近摘的排最前）。 */
    val clips: StateFlow<List<ClipEntity>> = library.observeClips()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 收藏的电子书。已锁定且本次会话未解锁的列表，其书目不在这里露出
     * （锁定列表的密码保护同样覆盖收藏页，解锁后自动恢复显示）。
     */
    val favoriteBooks: StateFlow<List<BookEntity>> =
        combine(
            library.observeFavorites(),
            library.observeShelfLockStates(),
            library.unlockedShelfIds,
        ) { books: List<BookEntity>, shelves: List<ShelfEntity>, unlocked: Set<Long> ->
            val lockedIds = shelves.asSequence()
                .filter { !it.salt.isNullOrEmpty() && it.id !in unlocked }
                .map { it.id }
                .toSet()
            books.filter { it.shelfId !in lockedIds }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _tab = MutableStateFlow(FavoriteTab.CLIPS)
    val tab: StateFlow<FavoriteTab> = _tab.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    // ---------- 加密书的解锁（收藏页不做加密操作，只负责解锁阅读） ----------

    private val _pendingCrypto = MutableStateFlow<CryptoRequest?>(null)
    val pendingCrypto: StateFlow<CryptoRequest?> = _pendingCrypto.asStateFlow()

    private val _cryptoError = MutableStateFlow<String?>(null)
    val cryptoError: StateFlow<String?> = _cryptoError.asStateFlow()

    private val _cryptoBusy = MutableStateFlow(false)
    val cryptoBusy: StateFlow<Boolean> = _cryptoBusy.asStateFlow()

    /** 已用密码解开过文件密钥的分组 id —— 会话内阅读加密书免重复输密码。 */
    val unlockedShelves: StateFlow<Set<Long>> = library.unlockedShelfIds

    fun openUnlockBook(book: BookEntity) {
        _cryptoError.value = null
        _pendingCrypto.value = CryptoRequest.UnlockBook(book)
    }

    fun dismissCrypto() {
        if (_cryptoBusy.value) return
        _pendingCrypto.value = null
        _cryptoError.value = null
    }

    fun submitCryptoPassword(password: String) {
        val request = _pendingCrypto.value ?: return
        if (_cryptoBusy.value) return
        if (request !is CryptoRequest.UnlockBook) return
        val bookTitle = request.book.title
        viewModelScope.launch {
            _cryptoBusy.value = true
            _cryptoError.value = null
            val result = library.unlockBook(request.book.id, password)
            _cryptoBusy.value = false
            when (result) {
                is ShelfCryptoResult.Unlocked -> {
                    _pendingCrypto.value = null
                    _message.value = "已解锁「$bookTitle」"
                }

                is ShelfCryptoResult.Failed -> _cryptoError.value = result.message
                else -> Unit
            }
        }
    }

    fun selectTab(value: FavoriteTab) {
        _tab.value = value
    }

    fun removeClip(clip: ClipEntity) {
        viewModelScope.launch {
            library.removeClip(clip.id)
            _message.value = "已删除这条摘录"
        }
    }

    /** 取消收藏某本书（收藏页里点星标）。 */
    fun toggleFavorite(book: BookEntity) {
        viewModelScope.launch {
            library.setFavorite(book.id, !book.isFavorite)
        }
    }

    fun consumeMessage() {
        _message.value = null
    }
}
