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
 * 弹密码框的加密请求。分组级与书籍级共用一个对话框 —— 同一套拟态材质，
 * 校验失败时留在原地显示错误，关不关由 ViewModel 的状态决定。
 */
sealed interface CryptoRequest {
    // ---------- 分组级 ----------

    /** 加密整个列表。setup = true 表示分组还没有锁定密码，先设置它。 */
    data class Encrypt(val shelf: ShelfEntity, val setup: Boolean) : CryptoRequest
    data class Unlock(val shelf: ShelfEntity) : CryptoRequest
    data class Decrypt(val shelf: ShelfEntity) : CryptoRequest

    // ---------- 书籍级（用分组锁定密码加密 / 解锁 / 删除这一本） ----------

    /** 加密一本书。setup = true 表示分组还没有锁定密码，先设置它。 */
    data class EncryptBook(val book: BookEntity, val setup: Boolean) : CryptoRequest
    data class UnlockBook(val book: BookEntity) : CryptoRequest
    data class DecryptBook(val book: BookEntity) : CryptoRequest

    /**
     * 删除加密书的密文文件前的密码验证：不解锁、不改动任何加密状态，
     * 只确认你知道分组锁定密码 —— 密文一旦删除，有密码也无法恢复。
     */
    data class DeleteEncryptedBook(val book: BookEntity) : CryptoRequest
}

/** 需要设置新密码（出现「再输入一次」确认框）的请求。 */
private val CryptoRequest.needsConfirm: Boolean
    get() = when (this) {
        is CryptoRequest.Encrypt -> setup
        is CryptoRequest.EncryptBook -> setup
        else -> false
    }

/**
 * 分组 / 单本加密的密码对话框：加密（设密码 + 确认）、解锁、解除加密、
 * 删除密文验证共用。校验失败时对话框留在原地显示错误。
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
        is CryptoRequest.Encrypt ->
            if (request.setup) "设置「${request.shelf.name}」的锁定密码并加密" else "加密「${request.shelf.name}」"
        is CryptoRequest.Unlock -> "解锁「${request.shelf.name}」"
        is CryptoRequest.Decrypt -> "解除加密「${request.shelf.name}」"
        is CryptoRequest.EncryptBook ->
            if (request.setup) "设置分组锁定密码，加密「${request.book.title}」" else "加密「${request.book.title}」"
        is CryptoRequest.UnlockBook -> "解锁「${request.book.title}」"
        is CryptoRequest.DecryptBook -> "解除加密「${request.book.title}」"
        is CryptoRequest.DeleteEncryptedBook -> "删除「${request.book.title}」"
    }
    val desc = when (request) {
        is CryptoRequest.Encrypt ->
            if (request.setup) {
                "先给这个分组设置**锁定密码**（之后加密列表或单本书都用它）。" +
                    "然后组内未加密的书会被 AES-256 加密成隐藏的密文文件，原文件删除，" +
                    "解锁前书目不可见。\n\n密码不保存、无法找回 —— 忘记密码将无法恢复这些书。"
            } else {
                "输入分组锁定密码，组内未加密的书会被 AES-256 加密成隐藏的密文文件，" +
                    "原文件删除；解锁前书目不可见。\n\n密码不保存、无法找回 —— 忘记密码将无法恢复这些书。"
            }
        is CryptoRequest.Unlock ->
            "输入分组锁定密码后才能看到这个分组的书目并阅读。"
        is CryptoRequest.Decrypt ->
            "解除加密会把组内的密文还原成明文文件并删除密文。锁定密码会保留，" +
                "之后还可以继续加密。\n\n需要输入当前密码确认。"
        is CryptoRequest.EncryptBook ->
            if (request.setup) {
                "这个分组还没有锁定密码，先设置一个（之后加密列表或其它书都用它）。" +
                    "然后这本书会被 AES-256 加密成隐藏的密文文件，原文件删除；解锁前无法阅读，" +
                    "列表里仍显示这本书（带锁标记）。其它书不受影响。\n\n" +
                    "密码不保存、无法找回 —— 忘记密码将无法恢复这本书。"
            } else {
                "输入分组锁定密码，这本书会被加密成隐藏的密文文件，原文件删除；" +
                    "解锁前无法阅读，列表里仍显示这本书（带锁标记）。其它书不受影响。"
            }
        is CryptoRequest.UnlockBook ->
            "输入分组锁定密码解锁这本书。"
        is CryptoRequest.DecryptBook ->
            "解除加密会把这本书的密文还原成明文文件并删除密文。\n\n" +
                "需要输入分组锁定密码确认。"
        is CryptoRequest.DeleteEncryptedBook ->
            "这个文件是密文，删除后将永久无法恢复 —— 即使有密码也找不回内容。\n\n" +
                "输入分组锁定密码确认你知道它，然后会删除文件。其它书与加密状态都不受影响。"
    }
    val shownError = localError ?: error
    val message = if (shownError.isNullOrBlank()) desc else "$desc\n\n$shownError"

    NeuDialog(
        title = title,
        message = message,
        confirmLabel = if (busy) "处理中…" else when (request) {
            is CryptoRequest.Encrypt -> if (request.setup) "设置密码并加密" else "开始加密"
            is CryptoRequest.Unlock -> "解锁"
            is CryptoRequest.Decrypt -> "解除加密"
            is CryptoRequest.EncryptBook -> if (request.setup) "设置密码并加密" else "开始加密"
            is CryptoRequest.UnlockBook -> "解锁"
            is CryptoRequest.DecryptBook -> "解除加密"
            is CryptoRequest.DeleteEncryptedBook -> "验证并删除"
        },
        destructive = request is CryptoRequest.DeleteEncryptedBook,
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
