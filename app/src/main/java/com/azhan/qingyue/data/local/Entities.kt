package com.azhan.qingyue.data.local

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/** 书架：对应一个用户添加的本地文件夹。 */
@Entity(tableName = "shelves")
data class ShelfEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    /** 文件夹名，直接作为列表分组标题。 */
    val name: String,
    /** SAF 持久化授权的 tree uri。 */
    val treeUri: String,
    val addedAt: Long = System.currentTimeMillis(),
    val lastScanAt: Long = 0L,
    /**
     * 分组是否加密过（存在被改写成隐藏密文的书籍文件）。
     * 列表是否「已锁定」看 [salt] 是否已设置密码 —— 设置密码即锁定列表，
     * 与文件是否已经加密无关。
     *
     * `defaultValue` 必须显式声明且与 MIGRATION_3_4 的 SQL 一致 ——
     * `ALTER TABLE ADD COLUMN` 对 NOT NULL 列必须带 DEFAULT，
     * Room 校验迁移时会比对实体 schema 的默认值。
     */
    @ColumnInfo(defaultValue = "0")
    val encrypted: Boolean = false,
    /** 16 字节随机盐（Base64）。PBKDF2 派生 KEK 用。 */
    val salt: String? = null,
    /** 被密码包裹的文件密钥（Base64(IV + AES-GCM 密文)）。解密时才需要密码解开。 */
    val wrappedKey: String? = null,
    /** 被 Android Keystore 包裹的同一把文件密钥。加密时免密取用，密码不落盘。 */
    val deviceWrappedKey: String? = null,
    /** PBKDF2 迭代次数。 */
    @ColumnInfo(defaultValue = "0")
    val iterations: Int = 0,
)

/**
 * 书籍。documentUri 全局唯一 —— 同一文件被父子目录同时覆盖时只入库一次，
 * 归属首次添加的那个书架，避免重复条目和进度分裂。
 */
@Entity(
    tableName = "books",
    foreignKeys = [
        ForeignKey(
            entity = ShelfEntity::class,
            parentColumns = ["id"],
            childColumns = ["shelfId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [
        Index("shelfId"),
        Index(value = ["documentUri"], unique = true),
    ],
)
data class BookEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val shelfId: Long,
    val documentUri: String,
    val fileName: String,
    val title: String,
    val author: String? = null,
    /** "txt" / "epub" */
    val format: String,
    /** 封面缓存的本地绝对路径，TXT 一般为 null。 */
    val coverPath: String? = null,
    val charCount: Long = 0L,
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0L,
    /** 0f..1f */
    val progress: Float = 0f,
    /** 上次阅读位置，以正文字符偏移表示，与字号/行距无关，换设备也准。 */
    val lastOffset: Int = 0,
    val finished: Boolean = false,
    /** 元数据是否已解析（EPUB 需要解包才能拿到书名/作者/封面）。 */
    val metaLoaded: Boolean = false,
    /**
     * 是否收藏。收藏的书会在首页「收藏」分组里单独列一份。
     *
     * `defaultValue` 必须显式声明且与 MIGRATION_1_2 的 SQL 一致 ——
     * `ALTER TABLE ADD COLUMN` 对 NOT NULL 列必须带 DEFAULT，而 Room 校验迁移时
     * 会比对实体 schema 的默认值。两边不一致会在升级时抛 IllegalStateException。
     */
    @ColumnInfo(defaultValue = "0")
    val isFavorite: Boolean = false,
    /**
     * 这本书的文件是否已被加密成隐藏密文文件（`.<uuid>.qyenc`）。
     *
     * 密钥统一由**所属分组的锁定密码**管理：分组记录里存着被密码包裹的文件密钥
     * （[ShelfEntity.salt] / [ShelfEntity.wrappedKey] / [ShelfEntity.iterations]），
     * 无论整组加密还是单本加密，解锁、验证都用分组密码。分组可以只设密码
     * （用于以后加密单本）而不加密整个列表。
     */
    @ColumnInfo(defaultValue = "0")
    val encrypted: Boolean = false,
)

/** 书架分组查询结果。 */
data class ShelfWithBooks(
    @Embedded val shelf: ShelfEntity,
    @Relation(parentColumn = "id", entityColumn = "shelfId")
    val books: List<BookEntity>,
)

/**
 * 收藏的文字片段。
 *
 * **刻意不设到 books 的外键**：片段本身是有价值的摘录，用户把书从书架移除
 * （比如换了个目录重新添加）不该让摘录跟着消失。所以 [bookId] 只作为「能跳回去」
 * 的线索，另外冗余一份 [bookTitle] —— 书没了也还能看清这段是从哪本书摘的。
 *
 * [offset] 是片段起始处在这本书里的正文字符偏移，与阅读进度同一套坐标系，
 * 因此换字号、换设备后依然能准确定位。
 */
@Entity(tableName = "clips")
data class ClipEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val bookId: Long,
    val bookTitle: String,
    val chapterTitle: String? = null,
    val text: String,
    val offset: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)
