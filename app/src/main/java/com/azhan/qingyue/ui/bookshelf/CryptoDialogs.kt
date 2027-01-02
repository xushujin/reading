package com.azhan.qingyue.ui.bookshelf

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.azhan.qingyue.data.local.BookEntity
import com.azhan.qingyue.data.local.ShelfEntity
import com.azhan.qingyue.ui.neu.NeuDialog
import com.azhan.qingyue.ui.neu.NeuSurface
import com.azhan.qingyue.ui.theme.LocalReaderPalette

/**
 * 需要弹密码框的请求。
 *
 * 加密（整列表 / 单本）**不需要密码**，直接执行，所以不在这些请求里 ——
 * 只有「锁定」「解锁阅读」「解除加密」「去掉锁定密码」才弹框。
 */
sealed interface CryptoRequest {
    /**
     * 设置分组锁定密码（列表随即进入已锁定状态，与文件是否加密无关）。
     * [thenEncryptShelf] / [thenEncryptBookId] 表示设完密码紧接着免密加密整列表或指定书
     * （用于「列表还没密码就点加密」的引导）。
     */
    data class SetPassword(
        val shelf: ShelfEntity,
        val thenEncryptShelf: Boolean = false,
        val thenEncryptBookId: Long? = null,
    ) : CryptoRequest

    /** 输入密码解锁阅读（不还原文件，只是把文件密钥放进内存会话并解锁这个列表）。 */
    data class UnlockShelf(
        val shelf: ShelfEntity,
        /** 从列表头 / 锁定提示点开的：解锁成功后自动展开这个列表。 */
        val expandAfter: Boolean = false,
    ) : CryptoRequest
    data class UnlockBook(val book: BookEntity) : CryptoRequest

    /** 输入密码解除加密（把密文还原成明文文件）。 */
    data class DecryptShelf(val shelf: ShelfEntity) : CryptoRequest
    data class DecryptBook(val book: BookEntity) : CryptoRequest

    /** 去掉列表锁定密码：输入当前锁定密码确认，清掉锁定信息（有密文会先自动解密）。 */
    data class ClearLock(val shelf: ShelfEntity) : CryptoRequest
}

/** 需要设置新密码（出现「再输入一次」确认框）的请求。 */
private val CryptoRequest.needsConfirm: Boolean
    get() = when (this) {
        is CryptoRequest.SetPassword -> true
        else -> false
    }

/**
 * 加密相关的密码对话框：设置密码、解锁阅读、解除加密共用。
 * 校验失败时对话框留在原地显示错误，关不关由 ViewModel 的状态决定。
 */
@Composable
internal fun CryptoPasswordDialog(
    request: CryptoRequest,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var password by remember(request) { mutableStateOf("") }
    var confirm by remember(request) { mutableStateOf("") }
    var localError by remember(request) { mutableStateOf<String?>(null) }

    val isSetPassword = request.needsConfirm
    val title = when (request) {
        is CryptoRequest.SetPassword -> "锁定「${request.shelf.name}」"
        is CryptoRequest.ClearLock -> "去掉锁定密码「${request.shelf.name}」"
        is CryptoRequest.UnlockShelf -> "解锁「${request.shelf.name}」"
        is CryptoRequest.UnlockBook ->
            if (request.book.format.isBlank()) "解锁加密文件"
            else "解锁「${request.book.title}」"
        is CryptoRequest.DecryptShelf -> "解除加密「${request.shelf.name}」"
        is CryptoRequest.DecryptBook ->
            if (request.book.format.isBlank()) "解除加密文件"
            else "解除加密「${request.book.title}」"
    }
    val desc = when (request) {
        is CryptoRequest.SetPassword ->
            "设置锁定密码后，这个列表会立即进入锁定状态并收起，查看书目需要输入密码。" +
                "\n\n之后加密整个列表或某本书都不再需要输入密码，只有解密（阅读加密书 / 解除加密）时才需要。" +
                "密码不保存、无法找回 —— 忘记密码将无法解开加密文件。" +
                "但加密文件自带恢复信息：卸载重装后重新添加原目录，输入这个密码即可恢复。" +
                if (request.thenEncryptShelf) "\n\n锁定后会立即加密整个列表。"
                else if (request.thenEncryptBookId != null) "\n\n锁定后会立即加密这本书。"
                else ""
        is CryptoRequest.UnlockShelf ->
            "输入列表锁定密码，解锁后查看这个列表里的书目并阅读。" +
                "\n\n卸载重装后重新添加原目录，也可以在这里输入原密码恢复。"
        is CryptoRequest.UnlockBook ->
            if (request.book.format.isBlank()) {
                "输入原分组密码，解开这个加密文件并找回原来的书名。" +
                    "\n\n卸载重装后重新添加目录时，也是在这里输入原密码恢复。"
            } else {
                "输入分组锁定密码，解锁后即可阅读这本书。"
            }
        is CryptoRequest.DecryptShelf ->
            "解除加密会把列表里的密文还原成原来的明文文件并删除密文，密码保留。" +
                "\n\n需要输入分组锁定密码确认。"
        is CryptoRequest.DecryptBook ->
            "解除加密会把这本书的密文还原成明文文件并删除密文。\n\n" +
                "需要输入分组锁定密码确认。"
        is CryptoRequest.ClearLock ->
            "去掉锁定密码后，这个列表不再需要密码就能查看和阅读书目。\n\n" +
                "需要输入当前锁定密码确认。列表里还有加密文件时，会先自动解除加密" +
                "（把密文还原成原文件，可能需要一点时间），再清除锁定密码。"
    }
    val shownError = localError ?: error
    val message = if (shownError.isNullOrBlank()) desc else "$desc\n\n$shownError"

    NeuDialog(
        title = title,
        message = message,
        confirmLabel = if (busy) "处理中…" else when (request) {
            is CryptoRequest.SetPassword ->
                if (request.thenEncryptShelf || request.thenEncryptBookId != null) "锁定并加密"
                else "锁定"
            is CryptoRequest.UnlockShelf, is CryptoRequest.UnlockBook -> "解锁"
            is CryptoRequest.DecryptShelf, is CryptoRequest.DecryptBook -> "解除加密"
            is CryptoRequest.ClearLock -> "去掉锁定密码"
        },
        onConfirm = {
            when {
                isSetPassword && password.length < 4 -> localError = "密码至少需要 4 位"
                isSetPassword && password != confirm -> localError = "两次输入的密码不一致"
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
                    hint = if (isSetPassword) "设置密码（至少 4 位）" else "分组锁定密码",
                    enabled = !busy,
                )
                if (isSetPassword) {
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
internal fun NeuPasswordField(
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
                    Text(
                        hint,
                        fontSize = 14.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start,
                    )
                }
                inner()
            },
        )
    }
}
