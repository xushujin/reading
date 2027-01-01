package com.azhan.qingyue.ui.bookshelf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.azhan.qingyue.AppContainer
import com.azhan.qingyue.R
import com.azhan.qingyue.data.local.BookEntity
import com.azhan.qingyue.data.local.ShelfWithBooks
import com.azhan.qingyue.ui.neu.NeuSnackbarHost
import com.azhan.qingyue.ui.neu.NeuButton
import com.azhan.qingyue.ui.neu.NeuDropdownMenu
import com.azhan.qingyue.ui.neu.NeuDialog
import com.azhan.qingyue.ui.neu.NeuIconButton
import com.azhan.qingyue.ui.neu.NeuProgress
import com.azhan.qingyue.ui.neu.NeuSurface
import com.azhan.qingyue.ui.neu.NeuSwitch
import com.azhan.qingyue.ui.theme.LocalReaderPalette
import com.azhan.qingyue.util.formatCharCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun BookshelfScreen(
    container: AppContainer,
    onOpenBook: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFavorites: () -> Unit,
) {
    val viewModel: BookshelfViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                BookshelfViewModel(container.libraryRepository, container.bookRepository)
            }
        },
    )

    val palette = LocalReaderPalette.current
    val shelves by viewModel.shelves.collectAsState()
    val recent by viewModel.recent.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val message by viewModel.message.collectAsState()
    val expandedShelves by viewModel.expandedShelves.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val searchResults by viewModel.searchResults.collectAsState()
    val snackbarHost = remember { SnackbarHostState() }

    // 删除一律先确认：书可以重新扫描回来，但阅读进度、封面缓存和「已读」状态
    // 一旦清掉就回不来了。删本地文件还要再确认一次 —— 那是不可恢复的操作。
    var pendingBookRemoval by remember { mutableStateOf<BookEntity?>(null) }
    var pendingShelfRemoval by remember { mutableStateOf<ShelfWithBooks?>(null) }
    var deleteFileChecked by remember { mutableStateOf(false) }
    var pendingFileDeletion by remember { mutableStateOf<BookEntity?>(null) }

    // 取消收藏会丢掉一个「特意留着」的标记，加一次确认；加入收藏保持即时。
    var pendingUnfavorite by remember { mutableStateOf<BookEntity?>(null) }
    val onToggleFavorite: (BookEntity) -> Unit = { book ->
        if (book.isFavorite) pendingUnfavorite = book else viewModel.toggleFavorite(book)
    }

    val pendingPermission by viewModel.pendingPermission.collectAsState()
    val pendingCrypto by viewModel.pendingCrypto.collectAsState()
    val cryptoError by viewModel.cryptoError.collectAsState()
    val cryptoBusy by viewModel.cryptoBusy.collectAsState()
    val cryptoProgress by viewModel.cryptoProgress.collectAsState()
    val unlockedShelves by viewModel.unlockedShelves.collectAsState()

    // 老书架只持久化过读权限，删文件会失败。这里让用户重新选一次同一个目录来补授权，
    // 选完直接把待删的那本书接着删掉，不用用户再走一遍菜单。
    val grantFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        val pending = pendingPermission
        if (uri != null && pending != null) {
            viewModel.retryDeleteWithFile(pending.book, uri)
        } else {
            viewModel.clearPendingPermission()
        }
    }

    val pickFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> uri?.let(viewModel::addShelf) }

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
            ShelfTopBar(
                bookCount = shelves.sumOf { it.books.size },
                shelfCount = shelves.size,
                onAdd = { pickFolder.launch(null) },
                onOpenFavorites = onOpenFavorites,
                onSettings = onOpenSettings,
            )

            if (shelves.isEmpty()) {
                EmptyShelf(onAdd = { pickFolder.launch(null) })
            } else {
                SearchField(
                    query = searchQuery,
                    onQueryChange = viewModel::onSearchQueryChange,
                    onClear = viewModel::clearSearch,
                )

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    if (searchQuery.isNotBlank()) {
                        // 搜索态：跨书架扁平列出命中结果，不再按文件夹分组
                        if (searchResults.isEmpty()) {
                            item(key = "search-empty") { EmptySearchHint(searchQuery) }
                        } else {
                            item(key = "search-label") {
                                GroupLabel("找到 ${searchResults.size} 本")
                            }
                            items(searchResults, key = { "search-${it.id}" }) { book ->
                                BookRow(
                                    book = book,
                                    onClick = { onOpenBook(book.id) },
                                    onToggleFavorite = { onToggleFavorite(book) },
                                    onRequestRemove = { deleteFile ->
                                        deleteFileChecked = deleteFile
                                        pendingBookRemoval = book
                                    },
                                )
                            }
                        }
                    } else {
                        if (recent.isNotEmpty()) {
                            item(key = "recent-label") { GroupLabel("最近阅读") }
                            item(key = "recent-row") {
                                RecentRow(
                                    books = recent,
                                    onOpenBook = onOpenBook,
                                    onToggleFavorite = onToggleFavorite,
                                )
                            }
                        }

                        // 收藏不再在首页单独成组 —— 顶栏已经有「我的收藏」入口，
                        // 首页再列一遍等于同一份数据有两个入口，反而不好找。

                        shelves.forEach { shelf ->
                            val expanded = shelf.shelf.id in expandedShelves
                            val locked = shelf.shelf.encrypted && shelf.shelf.id !in unlockedShelves
                            item(key = "shelf-${shelf.shelf.id}") {
                                GroupHeader(
                                    name = shelf.shelf.name,
                                    count = shelf.books.size,
                                    expanded = expanded,
                                    encrypted = shelf.shelf.encrypted,
                                    locked = locked,
                                    onToggle = {
                                        if (locked) viewModel.openUnlock(shelf.shelf) else viewModel.toggleShelf(shelf.shelf.id)
                                    },
                                    onRescan = { viewModel.rescan(shelf.shelf.id) },
                                    onRemove = { pendingShelfRemoval = shelf },
                                    onEncrypt = { viewModel.openEncrypt(shelf.shelf) },
                                    onUnlock = { viewModel.openUnlock(shelf.shelf) },
                                    onLock = { viewModel.lockShelf(shelf.shelf.id, shelf.shelf.name) },
                                    onDecrypt = { viewModel.openDecrypt(shelf.shelf) },
                                )
                            }
                            if (expanded && !locked) {
                                items(shelf.books, key = { "book-${it.id}" }) { book ->
                                    BookRow(
                                        book = book,
                                        onClick = { onOpenBook(book.id) },
                                        onToggleFavorite = { onToggleFavorite(book) },
                                        onRequestRemove = { deleteFile ->
                                            deleteFileChecked = deleteFile
                                            pendingBookRemoval = book
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 加密 / 解除加密进行中：整屏进度遮罩（此时不弹密码框）
        val progress = cryptoProgress
        if (progress != null) {
            val verb = if (progress.action == "encrypt") "正在加密" else "正在解除加密"
            val name = if (progress.currentName.isBlank()) "" else " · ${progress.currentName}"
            BusyOverlay("$verb ${progress.completed}/${progress.total}$name")
        } else if (busy) {
            BusyOverlay()
        }
    }

    // 第一步：移除确认。开关决定是否连本地文件一起删；打开时还要再确认一次。
    pendingBookRemoval?.let { book ->
        NeuDialog(
            title = if (deleteFileChecked) "删除本地文件？" else "从书架移除？",
            message = if (deleteFileChecked) {
                "「${book.title}」会从书架消失，并删除手机里的原文件；" +
                    "阅读进度和封面缓存一并清除。\n下一步还会再确认一次。"
            } else {
                "「${book.title}」会从书架消失，阅读进度和封面缓存一并清除。" +
                    "手机里的原文件不会被删除。"
            },
            confirmLabel = if (deleteFileChecked) "下一步" else "移除",
            onConfirm = {
                pendingBookRemoval = null
                if (deleteFileChecked) {
                    pendingFileDeletion = book
                } else {
                    viewModel.removeBook(book, deleteFile = false)
                }
            },
            onDismiss = { pendingBookRemoval = null },
            extra = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "同时删除本地文件",
                            fontSize = 13.sp,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "文件将从手机存储中永久删除",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    NeuSwitch(
                        checked = deleteFileChecked,
                        onCheckedChange = { deleteFileChecked = it },
                    )
                }
            },
        )
    }

    // 第二步：删文件的最终确认。不可恢复的操作单独一屏，避免手滑。
    pendingFileDeletion?.let { book ->
        NeuDialog(
            title = "确认永久删除？",
            message = "「${book.title}」将从手机存储中永久删除，无法恢复。\n" +
                "如果这个目录是旧版本添加的，系统可能会先要求你重新授权一次。",
            confirmLabel = "永久删除",
            destructive = true,
            onConfirm = {
                pendingFileDeletion = null
                viewModel.removeBook(book, deleteFile = true)
            },
            onDismiss = { pendingFileDeletion = null },
        )
    }

    // 移除整个目录的确认。目录只清记录与缓存，不会删整夹文件 ——
    // 一次删掉几十本书的风险太大，单本删除才提供「连文件一起删」。
    pendingShelfRemoval?.let { shelf ->
        NeuDialog(
            title = "移除目录？",
            message = "「${shelf.shelf.name}」下的 ${shelf.books.size} 本书会从书架消失，" +
                "阅读进度和封面缓存一并清除。\n" +
                "手机里的原文件不会被删除，重新添加该目录即可再扫回来（进度不保留）。",
            confirmLabel = "移除",
            onConfirm = {
                pendingShelfRemoval = null
                viewModel.removeShelf(shelf.shelf.id, shelf.shelf.name)
            },
            onDismiss = { pendingShelfRemoval = null },
        )
    }

    // 目录缺写权限（旧版本只授过读、或系统回收了授权）时，删文件前引导补一次授权。
    pendingPermission?.let { pending ->
        NeuDialog(
            title = "需要目录的写入权限",
            message = "系统没有这个目录的写入权限 —— 可能是旧版本添加时只授过读取，" +
                "也可能授权被系统回收了。重新选择一次该目录即可恢复，" +
                "然后会继续删除「${pending.book.title}」。",
            confirmLabel = "去授权",
            onConfirm = { grantFolder.launch(Uri.parse(pending.treeUri)) },
            onDismiss = { viewModel.clearPendingPermission() },
        )
    }

    // 取消收藏的确认。加收藏是即时可逆的，取消收藏丢掉的是「特意留着」的状态。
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

    // 分组加密的密码对话框（加密 / 解锁 / 解除加密共用）。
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
private fun ShelfTopBar(
    bookCount: Int,
    shelfCount: Int,
    onAdd: () -> Unit,
    onOpenFavorites: () -> Unit,
    onSettings: () -> Unit,
) {
    val palette = LocalReaderPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp),
        ) {
            Text(
                text = stringResource(R.string.app_name),
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (shelfCount == 0) "还没有添加目录" else "$shelfCount 个目录 · $bookCount 本",
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
        }
        NeuIconButton(onClick = onOpenFavorites, size = 42.dp) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = "我的收藏",
                tint = palette.accent,
                modifier = Modifier.size(20.dp),
            )
        }
        NeuIconButton(onClick = onAdd, size = 42.dp) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = "添加本地目录",
                tint = palette.accent,
                modifier = Modifier.size(20.dp),
            )
        }
        NeuIconButton(onClick = onSettings, size = 42.dp) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "设置",
                tint = palette.textSecondary,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun EmptyShelf(onAdd: () -> Unit) {
    val palette = LocalReaderPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        NeuSurface(cornerRadius = 30.dp, elevation = 10.dp) {
            Box(
                modifier = Modifier.size(88.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(38.dp),
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        Text(
            text = "书架还是空的",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "添加一个本地文件夹，\n里面的 TXT / EPUB 会自动出现在这里。",
            fontSize = 13.sp,
            color = palette.textSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp,
        )
        Spacer(Modifier.height(26.dp))
        NeuButton(onClick = onAdd, highlighted = true) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("添加本地目录", color = Color.White, fontSize = 14.sp)
        }
    }
}

@Composable
private fun GroupLabel(text: String) {
    val palette = LocalReaderPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp, 16.dp)
                .background(palette.accent, RoundedCornerShape(3.dp)),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary,
        )
    }
}

/**
 * 分组头。目录分组与收藏分组共用 ——
 * 收藏没有「重新扫描 / 移除」这类操作，传 null 就不显示菜单。
 *
 * 加密分组在锁定时：头部显示锁图标、点击弹解锁而不是展开书目；
 * 菜单按「未加密 / 已锁定 / 已解锁」三种状态给出对应的加密操作。
 */
@Composable
private fun GroupHeader(
    name: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    /** 分组已加密（无论是否解锁）。锁定与否由 [locked] 表达。 */
    encrypted: Boolean = false,
    locked: Boolean = false,
    onRescan: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onEncrypt: (() -> Unit)? = null,
    onUnlock: (() -> Unit)? = null,
    onLock: (() -> Unit)? = null,
    onDecrypt: (() -> Unit)? = null,
) {
    val palette = LocalReaderPalette.current
    var menuOpen by remember { mutableStateOf(false) }
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "groupArrow",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 8.dp, top = 10.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggle,
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp, 16.dp)
                .background(palette.accent, RoundedCornerShape(3.dp)),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = name,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (locked) {
            // 锁定态：书目数也一起藏起来（数字本身没什么，但一眼分得出「锁着」）
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = "已加密锁定",
                tint = palette.accent,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = "已加密",
                fontSize = 12.sp,
                color = palette.accent,
            )
        } else {
            Text(
                text = "$count",
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ExpandMore,
            contentDescription = if (expanded) "折叠" else "展开",
            tint = palette.textSecondary,
            modifier = Modifier
                .padding(start = 4.dp)
                .size(18.dp)
                .rotate(arrowRotation),
        )
        if (onRescan != null || onRemove != null || onEncrypt != null) {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                NeuDropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    if (locked) {
                        // 锁定态：解锁、解除加密；移除由 ViewModel 拦截并提示
                        if (onUnlock != null) {
                            DropdownMenuItem(
                                text = { Text("解锁…") },
                                onClick = {
                                    menuOpen = false
                                    onUnlock()
                                },
                            )
                        }
                    } else if (encrypted && onLock != null) {
                        // 已加密且已解锁：锁定回去、解除加密
                        DropdownMenuItem(
                            text = { Text("锁定") },
                            onClick = {
                                menuOpen = false
                                onLock()
                            },
                        )
                    }
                    if (onDecrypt != null) {
                        DropdownMenuItem(
                            text = { Text("解除加密…") },
                            onClick = {
                                menuOpen = false
                                onDecrypt()
                            },
                        )
                    }
                    if (onRescan != null && !locked) {
                        DropdownMenuItem(
                            text = { Text("重新扫描") },
                            onClick = {
                                menuOpen = false
                                onRescan()
                            },
                        )
                    }
                    if (onEncrypt != null && !encrypted) {
                        DropdownMenuItem(
                            text = { Text("加密列表…") },
                            onClick = {
                                menuOpen = false
                                onEncrypt()
                            },
                        )
                    }
                    if (onRemove != null) {
                        DropdownMenuItem(
                            text = { Text("移除书架") },
                            onClick = {
                                menuOpen = false
                                onRemove()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentRow(
    books: List<BookEntity>,
    onOpenBook: (Long) -> Unit,
    onToggleFavorite: (BookEntity) -> Unit,
) {
    val palette = LocalReaderPalette.current
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(books, key = { "recent-${it.id}" }) { book ->
            Box(modifier = Modifier.width(100.dp)) {
                NeuSurface(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 14.dp,
                    elevation = 6.dp,
                    onClick = { onOpenBook(book.id) },
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BookCover(book = book, modifier = Modifier.size(54.dp, 72.dp))
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = book.title,
                            fontSize = 11.sp,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            lineHeight = 15.sp,
                        )
                    }
                }
                // 星标自己消费点击，不会连带触发「打开这本书」
                IconButton(
                    onClick = { onToggleFavorite(book) },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 2.dp, end = 2.dp)
                        .size(30.dp),
                ) {
                    Icon(
                        imageVector = if (book.isFavorite) {
                            Icons.Rounded.Star
                        } else {
                            Icons.Rounded.StarBorder
                        },
                        contentDescription = if (book.isFavorite) "取消收藏" else "加入收藏",
                        tint = if (book.isFavorite) {
                            palette.accent
                        } else {
                            palette.textSecondary.copy(alpha = 0.55f)
                        },
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/** 搜索输入框。拟态外观，与整页风格保持一致。 */
@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    val palette = LocalReaderPalette.current

    NeuSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        cornerRadius = 16.dp,
        elevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 14.sp, color = palette.textPrimary),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 11.dp),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(
                            text = "搜索书名、作者",
                            fontSize = 14.sp,
                            color = palette.textSecondary,
                        )
                    }
                    inner()
                },
            )
            if (query.isNotEmpty()) {
                IconButton(onClick = onClear, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清除搜索",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }
}

/** 搜索无结果时的提示。 */
@Composable
private fun EmptySearchHint(keyword: String) {
    val palette = LocalReaderPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 64.dp, start = 36.dp, end = 36.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "没有找到与「$keyword」匹配的书",
            fontSize = 13.sp,
            color = palette.textSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
        )
    }
}

@Composable
private fun BusyOverlay(label: String? = null) {
    val palette = LocalReaderPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.10f)),
        contentAlignment = Alignment.Center,
    ) {
        NeuSurface(cornerRadius = 22.dp, elevation = 8.dp) {
            Column(
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    color = palette.accent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(26.dp),
                )
                if (!label.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 分组加密的密码对话框：加密（设密码 + 确认）、解锁、解除加密三种请求共用。
 *
 * 校验失败时对话框留在原地显示错误 —— 确认按钮只是回调，关不关由调用方决定。
 */
@Composable
private fun CryptoPasswordDialog(
    request: CryptoRequest,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var password by remember(request) { mutableStateOf("") }
    var confirm by remember(request) { mutableStateOf("") }
    var localError by remember(request) { mutableStateOf<String?>(null) }

    val isEncrypt = request is CryptoRequest.Encrypt
    val title = when (request) {
        is CryptoRequest.Encrypt -> "加密「${request.shelf.name}」"
        is CryptoRequest.Unlock -> "解锁「${request.shelf.name}」"
        is CryptoRequest.Decrypt -> "解除加密「${request.shelf.name}」"
    }
    val desc = when (request) {
        is CryptoRequest.Encrypt ->
            "目录里的电子书会被 AES-256 加密成隐藏的密文文件，原文件删除；" +
                "解锁前书目不可见。\n\n密码不保存、无法找回 —— 忘记密码将无法恢复这些书。"
        is CryptoRequest.Unlock ->
            "输入密码后才能看到这个分组的书目并阅读。"
        is CryptoRequest.Decrypt ->
            "解除加密会把密文还原成原来的明文文件并删除密文。\n\n需要输入当前密码确认。"
    }
    val shownError = localError ?: error
    val message = if (shownError.isNullOrBlank()) desc else "$desc\n\n$shownError"

    NeuDialog(
        title = title,
        message = message,
        confirmLabel = if (busy) "处理中…" else when (request) {
            is CryptoRequest.Encrypt -> "开始加密"
            is CryptoRequest.Unlock -> "解锁"
            is CryptoRequest.Decrypt -> "解除加密"
        },
        onConfirm = {
            when {
                isEncrypt && password.length < 4 -> localError = "密码至少需要 4 位"
                isEncrypt && password != confirm -> localError = "两次输入的密码不一致"
                password.isEmpty() -> localError = "请输入密码"
                else -> onSubmit(password)
            }
        },
        onDismiss = onDismiss,
        extra = {
            Column {
                NeuPasswordField(
                    value = password,
                    onValueChange = { password = it; localError = null },
                    hint = if (isEncrypt) "设置密码（至少 4 位）" else "密码",
                    enabled = !busy,
                )
                if (isEncrypt) {
                    Spacer(Modifier.height(10.dp))
                    NeuPasswordField(
                        value = confirm,
                        onValueChange = { confirm = it; localError = null },
                        hint = "再输入一次密码",
                        enabled = !busy,
                    )
                }
            }
        },
    )
}

/** 密码输入框：拟态材质 + 密文显示。 */
@Composable
private fun NeuPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    enabled: Boolean = true,
) {
    val palette = LocalReaderPalette.current
    NeuSurface(cornerRadius = 12.dp, elevation = 3.dp) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(fontSize = 14.sp, color = palette.textPrimary),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            cursorBrush = SolidColor(palette.accent),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text(hint, fontSize = 14.sp, color = palette.textSecondary)
                }
                inner()
            },
        )
    }
}
