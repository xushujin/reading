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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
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

    // 列表锁定后必须先输密码：锁定且未解锁列表里的书（不管明文还是密文）点击都先弹解锁，
    // 解锁成功后自动打开阅读页。未锁定列表的加密书按单本密文兜底解锁。
    var pendingOpenBookId by remember { mutableStateOf<Long?>(null) }
    val openBook: (BookEntity) -> Unit = { book ->
        val shelf = shelves.firstOrNull { it.shelf.id == book.shelfId }?.shelf
        val shelfLocked = shelf != null && !shelf.salt.isNullOrEmpty()
        if (book.shelfId !in unlockedShelves && (shelfLocked || book.encrypted)) {
            pendingOpenBookId = book.id
            if (shelf != null && !book.encrypted) {
                viewModel.openUnlockShelf(shelf)
            } else {
                viewModel.openUnlockBook(book)
            }
        } else {
            pendingOpenBookId = null
            onOpenBook(book.id)
        }
    }

    // 解锁成功后，之前被拦下的那本书自动进入阅读页
    LaunchedEffect(unlockedShelves, pendingOpenBookId) {
        val id = pendingOpenBookId ?: return@LaunchedEffect
        val book = shelves.asSequence().flatMap { it.books }.firstOrNull { it.id == id }
        if (book != null && book.shelfId in unlockedShelves) {
            pendingOpenBookId = null
            onOpenBook(id)
        }
    }

    /** 按书的状态构造单本加密菜单：未加密给「加密此书」，密文给「解除加密…」。 */
    fun bookCryptoMenu(book: BookEntity): BookCryptoMenu? {
        if (book.encrypted) return BookCryptoMenu(decrypt = { viewModel.openDecryptBook(book) })
        val shelf = shelves.firstOrNull { it.shelf.id == book.shelfId }?.shelf ?: return null
        return BookCryptoMenu(encrypt = { viewModel.encryptBook(book, shelf) })
    }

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
                                    onClick = { openBook(book) },
                                    onToggleFavorite = { onToggleFavorite(book) },
                                    onRequestRemove = { deleteFile ->
                                        deleteFileChecked = deleteFile
                                        pendingBookRemoval = book
                                    },
                                    bookEncrypted = book.encrypted,
                                    cryptoMenu = bookCryptoMenu(book),
                                )
                            }
                        }
                    } else {
                        if (recent.isNotEmpty()) {
                            item(key = "recent-label") { GroupLabel("最近阅读") }
                            item(key = "recent-row") {
                                RecentRow(
                                    books = recent,
                                    onOpenBook = openBook,
                                    onToggleFavorite = onToggleFavorite,
                                )
                            }
                        }

                        // 收藏不再在首页单独成组 —— 顶栏已经有「我的收藏」入口，
                        // 首页再列一遍等于同一份数据有两个入口，反而不好找。

                        shelves.forEach { shelf ->
                            val locked = !shelf.shelf.salt.isNullOrEmpty()
                            val unlocked = shelf.shelf.id in unlockedShelves
                            // 锁定且未解锁的列表不展开、不展示书目；点击列表头弹密码框。
                            val expanded = shelf.shelf.id in expandedShelves && (!locked || unlocked)
                            val hasEncryptedBooks = shelf.books.any { it.encrypted }
                            val hasPlainBooks = shelf.books.any { !it.encrypted }
                            val requestUnlock: (() -> Unit)? = if (locked && !unlocked) {
                                { viewModel.openUnlockShelf(shelf.shelf, expandAfter = true) }
                            } else {
                                null
                            }
                            val onRemoveShelf: (() -> Unit)? = if (hasEncryptedBooks) {
                                null
                            } else {
                                { pendingShelfRemoval = shelf }
                            }
                            val onEncryptShelfAction: (() -> Unit)? = if (hasPlainBooks) {
                                { viewModel.encryptShelf(shelf.shelf) }
                            } else {
                                null
                            }
                            val onDecryptShelfAction: (() -> Unit)? = if (hasEncryptedBooks) {
                                { viewModel.openDecryptShelf(shelf.shelf) }
                            } else {
                                null
                            }
                            // 已锁定且已解锁：可以重新锁定。
                            val onLockAction: (() -> Unit)? = if (locked && unlocked) {
                                { viewModel.lockShelf(shelf.shelf) }
                            } else {
                                null
                            }
                            // 去掉锁定密码：任何已锁定状态都能操作（未解锁也可直接输密码确认）；
                            // 列表里还有密文时确认后会先自动解除加密，再清除锁定。
                            val onClearLockAction: (() -> Unit)? = if (locked) {
                                { viewModel.openClearLock(shelf.shelf) }
                            } else {
                                null
                            }
                            item(key = "shelf-${shelf.shelf.id}") {
                                GroupHeader(
                                    name = shelf.shelf.name,
                                    count = shelf.books.size,
                                    expanded = expanded,
                                    locked = locked,
                                    unlocked = unlocked,
                                    hasEncryptedBooks = hasEncryptedBooks,
                                    hasPlainBooks = hasPlainBooks,
                                    onToggle = {
                                        requestUnlock?.invoke()
                                            ?: viewModel.toggleShelf(shelf.shelf.id)
                                    },
                                    onUnlockShelf = requestUnlock,
                                    onRescan = { viewModel.rescan(shelf.shelf.id) },
                                    onRemove = onRemoveShelf,
                                    // 未锁定才有「锁定…」（设置密码即锁定）；已锁定不再出现设置密码。
                                    onSetPassword = if (locked) {
                                        null
                                    } else {
                                        { viewModel.openSetPassword(shelf.shelf) }
                                    },
                                    onLock = onLockAction,
                                    onClearLock = onClearLockAction,
                                    onEncryptShelf = onEncryptShelfAction,
                                    onDecryptShelf = onDecryptShelfAction,
                                )
                            }
                            if (locked && !unlocked) {
                                item(key = "shelf-locked-${shelf.shelf.id}") {
                                    LockedShelfHint(
                                        onClick = {
                                            viewModel.openUnlockShelf(
                                                shelf.shelf,
                                                expandAfter = true,
                                            )
                                        },
                                    )
                                }
                            }
                            if (expanded) {
                                items(shelf.books, key = { "book-${it.id}" }) { book ->
                                    BookRow(
                                        book = book,
                                        onClick = { openBook(book) },
                                        onToggleFavorite = { onToggleFavorite(book) },
                                        onRequestRemove = { deleteFile ->
                                            deleteFileChecked = deleteFile
                                            pendingBookRemoval = book
                                        },
                                        bookEncrypted = book.encrypted,
                                        cryptoMenu = bookCryptoMenu(book),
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
            val verb = when (progress.action) {
                "encrypt" -> "正在加密"
                "decrypt" -> "正在解除加密"
                else -> "正在升级加密格式"
            }
            val name = if (progress.currentName.isBlank()) "" else " · ${progress.currentName}"
            val total = progress.total.coerceAtLeast(1)
            BusyOverlay(
                label = "$verb ${progress.completed}/${progress.total}$name",
                progress = progress.completed.toFloat() / total,
            )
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
    // 解除加密 / 加密整列表会显示逐本进度遮罩，而 Dialog 是独立窗口会盖住遮罩 ——
    // 进度进行时先把密码框收起，结束后按结果决定：成功不再弹，密码错误会重新出现并带提示。
    if (cryptoProgress == null) {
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
 * 已设锁定密码的分组头部显示 🔒 与「已锁定」：
 * - 未解锁：菜单有「解锁列表…」与「去掉锁定密码…」（需密码确认），其它操作要解锁后才能用；
 * - 未锁定：菜单有「锁定…」（设密码并立即锁定）；
 * - 已锁定且已解锁：菜单有「锁定」（重新锁定）与「去掉锁定密码…」；
 *   列表里还有密文时，去掉密码会先把密文还原成明文（带进度条）再清除锁定；
 * - 其余按状态列出可执行项：有明文「加密整个列表」、有密文「解除加密…」、
 *   重新扫描、移除书架（有密文时隐藏）。
 */
@Composable
private fun GroupHeader(
    name: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    /** 列表已锁定（已设置锁定密码）。 */
    locked: Boolean = false,
    /** 本次会话已解锁该列表。 */
    unlocked: Boolean = false,
    /** 列表下还有密文文件（决定是否显示「解除加密」）。 */
    hasEncryptedBooks: Boolean = false,
    /** 列表下还有明文文件（决定是否显示「加密整个列表」）。 */
    hasPlainBooks: Boolean = false,
    onUnlockShelf: (() -> Unit)? = null,
    /** 未锁定列表的「锁定…」：设置锁定密码后立即锁定。 */
    onSetPassword: (() -> Unit)? = null,
    /** 已锁定且已解锁列表的「锁定」：清掉会话解锁状态，重新上锁。 */
    onLock: (() -> Unit)? = null,
    /** 已锁定列表的「去掉锁定密码…」：输入密码确认后移除锁定（有密文会先自动解密）。 */
    onClearLock: (() -> Unit)? = null,
    onRescan: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onEncryptShelf: (() -> Unit)? = null,
    onDecryptShelf: (() -> Unit)? = null,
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
        Text(
            text = "$count",
            fontSize = 12.sp,
            color = palette.textSecondary,
        )
        if (locked) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = "已锁定",
                tint = palette.accent,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = "已锁定",
                fontSize = 12.sp,
                color = palette.accent,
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
        val unlockOnly = locked && !unlocked
        val showMenu = if (unlockOnly) {
            onUnlockShelf != null || onClearLock != null
        } else {
            (!locked && onSetPassword != null) ||
                (locked && unlocked && onLock != null) ||
                onClearLock != null ||
                (hasPlainBooks && onEncryptShelf != null) ||
                (hasEncryptedBooks && onDecryptShelf != null) ||
                onRescan != null ||
                onRemove != null
        }
        if (showMenu) {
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
                    if (unlockOnly) {
                        onUnlockShelf?.let { action ->
                            DropdownMenuItem(
                                text = { Text("解锁列表…") },
                                onClick = { menuOpen = false; action() },
                            )
                        }
                        // 锁定未解锁时也能直接去掉锁定密码（仍需输入密码确认，不能绕过密码）。
                        onClearLock?.let { action ->
                            DropdownMenuItem(
                                text = { Text("去掉锁定密码…") },
                                onClick = { menuOpen = false; action() },
                            )
                        }
                    } else {
                        if (!locked) {
                            // 未锁定：设置锁定密码后立即进入锁定状态。
                            onSetPassword?.let { action ->
                                DropdownMenuItem(
                                    text = { Text("锁定…") },
                                    onClick = { menuOpen = false; action() },
                                )
                            }
                        } else {
                            // 已锁定且已解锁：可重新锁定或去掉锁定密码。
                            onLock?.let { action ->
                                DropdownMenuItem(
                                    text = { Text("锁定") },
                                    onClick = { menuOpen = false; action() },
                                )
                            }
                            onClearLock?.let { action ->
                                DropdownMenuItem(
                                    text = { Text("去掉锁定密码…") },
                                    onClick = { menuOpen = false; action() },
                                )
                            }
                        }
                        if (hasPlainBooks) {
                            onEncryptShelf?.let { action ->
                                DropdownMenuItem(
                                    text = {
                                        Text(if (locked) "加密整个列表" else "加密整个列表…")
                                    },
                                    onClick = { menuOpen = false; action() },
                                )
                            }
                        }
                        if (hasEncryptedBooks) {
                            onDecryptShelf?.let { action ->
                                DropdownMenuItem(
                                    text = { Text("解除加密…") },
                                    onClick = { menuOpen = false; action() },
                                )
                            }
                        }
                        onRescan?.let { action ->
                            DropdownMenuItem(
                                text = { Text("重新扫描") },
                                onClick = { menuOpen = false; action() },
                            )
                        }
                        onRemove?.let { action ->
                            DropdownMenuItem(
                                text = { Text("移除书架") },
                                onClick = { menuOpen = false; action() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 锁定且未解锁列表的提示行：点一下输入密码，解锁后展开书目。 */
@Composable
private fun LockedShelfHint(onClick: () -> Unit) {
    val palette = LocalReaderPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 38.dp, end = 22.dp, bottom = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = palette.accent,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "列表已锁定，点击输入密码查看书目",
            fontSize = 12.sp,
            color = palette.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RecentRow(
    books: List<BookEntity>,
    onOpenBook: (BookEntity) -> Unit,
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
                    onClick = { onOpenBook(book) },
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
                        if (book.encrypted) {
                            Spacer(Modifier.height(3.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "已加密",
                                    tint = palette.accent,
                                    modifier = Modifier.size(11.dp),
                                )
                                Spacer(Modifier.width(2.dp))
                                Text(
                                    text = "已加密",
                                    fontSize = 9.sp,
                                    color = palette.accent,
                                )
                            }
                        }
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
private fun BusyOverlay(label: String? = null, progress: Float? = null) {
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
                if (progress != null) {
                    // 逐本加密 / 解除加密：显示确定进度条，看得到还剩几本。
                    NeuProgress(
                        progress = progress,
                        modifier = Modifier.width(168.dp),
                    )
                } else {
                    CircularProgressIndicator(
                        color = palette.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(26.dp),
                    )
                }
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

