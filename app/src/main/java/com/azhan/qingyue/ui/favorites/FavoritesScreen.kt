package com.azhan.qingyue.ui.favorites

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.azhan.qingyue.AppContainer
import com.azhan.qingyue.data.local.BookEntity
import com.azhan.qingyue.data.local.ClipEntity
import com.azhan.qingyue.ui.bookshelf.BookRow
import com.azhan.qingyue.ui.bookshelf.CryptoPasswordDialog
import com.azhan.qingyue.ui.neu.NeuDialog
import com.azhan.qingyue.ui.neu.NeuSnackbarHost
import com.azhan.qingyue.ui.neu.NeuSurface
import com.azhan.qingyue.ui.theme.LocalReaderPalette
import com.azhan.qingyue.util.formatRelativeTime

/**
 * 收藏页：把「文字片段」和「电子书」两种收藏放在一处，用 Tab 分开。
 *
 * 两者性质不同（一个是摘录、一个是整本书），但都是「我特意留着的」，
 * 分成两个入口反而要多记一个位置。
 */
@Composable
fun FavoritesScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit,
) {
    val viewModel: FavoritesViewModel = viewModel(
        factory = viewModelFactory {
            initializer { FavoritesViewModel(container.libraryRepository) }
        },
    )

    val palette = LocalReaderPalette.current
    val clips by viewModel.clips.collectAsState()
    val books by viewModel.favoriteBooks.collectAsState()
    val tab by viewModel.tab.collectAsState()
    val message by viewModel.message.collectAsState()
    val unlockedShelves by viewModel.unlockedShelves.collectAsState()
    val pendingCrypto by viewModel.pendingCrypto.collectAsState()
    val cryptoError by viewModel.cryptoError.collectAsState()
    val cryptoBusy by viewModel.cryptoBusy.collectAsState()

    val snackbarHost = remember { SnackbarHostState() }

    // 展开查看全文的摘录。摘录本身是完整片段，点一下就地展开即可
    var expandedIds by remember { mutableStateOf(setOf<Long>()) }

    // 取消收藏 / 删除摘录都先确认 —— 收藏是「特意留着」的东西，误触丢掉很难受
    var pendingUnfavorite by remember { mutableStateOf<BookEntity?>(null) }
    var pendingClipDelete by remember { mutableStateOf<ClipEntity?>(null) }
    val onToggleFavorite: (BookEntity) -> Unit = { book ->
        if (book.isFavorite) pendingUnfavorite = book else viewModel.toggleFavorite(book)
    }

    // 加密的书点击时若本会话还没解锁过密码，弹解锁框；解锁成功后自动打开阅读页
    var pendingOpenBook by remember { mutableStateOf<BookEntity?>(null) }
    val openBook: (BookEntity) -> Unit = { book ->
        if (book.encrypted && book.shelfId !in unlockedShelves) {
            pendingOpenBook = book
            viewModel.openUnlockBook(book)
        } else {
            pendingOpenBook = null
            onOpenBook(book.id)
        }
    }

    LaunchedEffect(unlockedShelves, pendingOpenBook) {
        val pending = pendingOpenBook ?: return@LaunchedEffect
        if (pending.shelfId in unlockedShelves) {
            pendingOpenBook = null
            onOpenBook(pending.id)
        }
    }

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbarHost.showSnackbar(text)
        viewModel.consumeMessage()
    }

    Scaffold(
        containerColor = palette.background,
        snackbarHost = { NeuSnackbarHost(snackbarHost) },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
        ) {
            FavoritesTopBar(onBack = onBack)

            TabSwitcher(
                current = tab,
                clipCount = clips.size,
                bookCount = books.size,
                onSelect = viewModel::selectTab,
            )

            Spacer(Modifier.height(4.dp))

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                when (tab) {
                    FavoriteTab.CLIPS -> {
                        if (clips.isEmpty()) {
                            item(key = "clips-empty") {
                                EmptyHint(
                                    title = "还没有摘录",
                                    detail = "阅读时长按一段文字，就能把它收藏到这里。",
                                )
                            }
                        } else {
                            items(clips, key = { "clip-${it.id}" }) { clip ->
                                ClipCard(
                                    clip = clip,
                                    expanded = expandedIds.contains(clip.id),
                                    onDelete = { pendingClipDelete = clip },
                                    onToggleExpanded = {
                                        expandedIds = if (expandedIds.contains(clip.id)) {
                                            expandedIds - clip.id
                                        } else {
                                            expandedIds + clip.id
                                        }
                                    },
                                )
                            }
                        }
                    }

                    FavoriteTab.BOOKS -> {
                        if (books.isEmpty()) {
                            item(key = "books-empty") {
                                EmptyHint(
                                    title = "还没有收藏的书",
                                    detail = "在书架上点书籍右侧的星标即可收藏。",
                                )
                            }
                        } else {
                            items(books, key = { "fav-${it.id}" }) { book ->
                                BookRow(
                                    book = book,
                                    onClick = { openBook(book) },
                                    onToggleFavorite = { onToggleFavorite(book) },
                                    bookEncrypted = book.encrypted,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 取消收藏的确认，与书架页同一套话术
    pendingUnfavorite?.let { book ->
        NeuDialog(
            title = "取消收藏？",
            message = "「${book.title}」会从收藏里移除。可以随时在书架上重新点星标收藏。",
            confirmLabel = "取消收藏",
            onConfirm = {
                pendingUnfavorite = null
                viewModel.toggleFavorite(book)
            },
            onDismiss = { pendingUnfavorite = null },
        )
    }

    // 删除摘录的确认。摘录是一次性的快照，删了就真没了
    pendingClipDelete?.let { clip ->
        NeuDialog(
            title = "删除这条摘录？",
            message = "「${clip.text.take(24)}${if (clip.text.length > 24) "…" else ""}」\n" +
                "删除后无法恢复。",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {
                pendingClipDelete = null
                viewModel.removeClip(clip)
            },
            onDismiss = { pendingClipDelete = null },
        )
    }

    // 单本加密书的解锁密码框（收藏页只有解锁，没有加密操作）
    pendingCrypto?.let { request ->
        CryptoPasswordDialog(
            request = request,
            busy = cryptoBusy,
            error = cryptoError,
            onDismiss = viewModel::dismissCrypto,
            onSubmit = viewModel::submitCryptoPassword,
        )
    }
}

@Composable
private fun FavoritesTopBar(onBack: () -> Unit) {
    val palette = LocalReaderPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = palette.textPrimary,
            )
        }
        Text(
            text = "我的收藏",
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary,
        )
    }
}

/** 两个分类的切换条。用拟态按钮，与设置页的分段控件观感一致。 */
@Composable
private fun TabSwitcher(
    current: FavoriteTab,
    clipCount: Int,
    bookCount: Int,
    onSelect: (FavoriteTab) -> Unit,
) {
    val palette = LocalReaderPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FavoriteTab.entries.forEach { entry ->
            val active = entry == current
            val count = if (entry == FavoriteTab.CLIPS) clipCount else bookCount

            NeuSurface(
                modifier = Modifier.weight(1f),
                cornerRadius = 14.dp,
                elevation = if (active) 3.dp else 5.dp,
                onClick = { onSelect(entry) },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${entry.label} $count",
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) palette.accent else palette.textPrimary,
                    )
                }
            }
        }
    }
}

/**
 * 一条摘录。
 *
 * 点击是**展开看全文**，不是跳回电子书 —— 摘录本身就是一个完整的内容片段，
 * 在这里直接读就够了；真要回到上下文另有入口。
 */
@Composable
private fun ClipCard(
    clip: ClipEntity,
    expanded: Boolean,
    onDelete: () -> Unit,
    onToggleExpanded: () -> Unit,
) {
    val palette = LocalReaderPalette.current
    NeuSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        cornerRadius = 16.dp,
        elevation = 6.dp,
        onClick = onToggleExpanded,
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 10.dp)) {
            Text(
                text = clip.text,
                fontSize = 14.sp,
                color = palette.textPrimary,
                lineHeight = 22.sp,
                // 收起时给 6 行预览，展开后不截断
                maxLines = if (expanded) Int.MAX_VALUE else 6,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(3.dp, 12.dp)
                        .background(palette.accent, RoundedCornerShape(2.dp)),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = buildSourceLine(clip),
                    fontSize = 11.sp,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除这条摘录",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

private fun buildSourceLine(clip: ClipEntity): String {
    val parts = mutableListOf(clip.bookTitle)
    clip.chapterTitle?.takeIf { it.isNotBlank() }?.let { parts += it }
    parts += formatRelativeTime(clip.createdAt)
    return parts.joinToString(" · ")
}

@Composable
private fun EmptyHint(title: String, detail: String) {
    val palette = LocalReaderPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 90.dp, start = 40.dp, end = 40.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = detail,
                fontSize = 12.sp,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
            )
        }
    }
}
