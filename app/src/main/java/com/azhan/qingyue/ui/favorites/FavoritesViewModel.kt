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
     * 收藏的电子书。与首页「收藏」分组同源，只是这里全列出来。
     *
     * 锁定分组里收藏的书在这里同样隐藏 —— 收藏页不该成为绕过加密的旁门。
     * 摘录不受影响：那是用户亲手抄下来的文字，本身就有独立价值。
     */
    val favoriteBooks: StateFlow<List<BookEntity>> =
        combine(
            library.observeFavorites(),
            library.observeShelfLockStates(),
            library.unlockedShelfIds,
        ) { books: List<BookEntity>, shelves: List<ShelfEntity>, unlocked: Set<Long> ->
            val locked = shelves.asSequence()
                .filter { it.encrypted && it.id !in unlocked }
                .map { it.id }
                .toSet()
            books.filter { it.shelfId !in locked }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _tab = MutableStateFlow(FavoriteTab.CLIPS)
    val tab: StateFlow<FavoriteTab> = _tab.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    // ---------- 单本加密书的解锁（收藏页不做加密操作，只负责解锁阅读） ----------

    /** 非空时弹密码框。 */
    private val _pendingCrypto = MutableStateFlow<CryptoRequest?>(null)
    val pendingCrypto: StateFlow<CryptoRequest?> = _pendingCrypto.asStateFlow()

    private val _cryptoError = MutableStateFlow<String?>(null)
    val cryptoError: StateFlow<String?> = _cryptoError.asStateFlow()

    private val _cryptoBusy = MutableStateFlow(false)
    val cryptoBusy: StateFlow<Boolean> = _cryptoBusy.asStateFlow()

    /** 单本加密且已解锁的书 id。 */
    val unlockedBooks: StateFlow<Set<Long>> = library.unlockedBookIds

    /** 已解锁列表 id —— 列表解锁后组内密文书全部可读。 */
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
        viewModelScope.launch {
            _cryptoBusy.value = true
            _cryptoError.value = null
            val result = library.unlockBook(request.book.id, password)
            _cryptoBusy.value = false
            when (result) {
                is ShelfCryptoResult.Unlocked -> {
                    _pendingCrypto.value = null
                    _message.value = "已解锁「${request.book.title}」"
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
