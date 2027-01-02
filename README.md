# 轻阅 · 本地电子书阅读器

原生 Android 阅读器，Kotlin + Jetpack Compose，**零第三方解析库、零 DI 框架**。
只做一件事：把你手机里本地的 TXT / EPUB / MOBI / Markdown 读得舒服一点。

- 包名 `com.azhan.qingyue` ｜ minSdk 26（Android 8.0）｜ targetSdk 35
- 33 个主源码文件 + 4 个测试文件，约 7000 行
- release APK 约 **1.3 MB**

---

## 一、功能清单

### 1. 添加目录 → 按文件夹建书架

- 通过系统文件选择器（SAF）选择目录，**不需要申请任何存储权限**
- 唯一的网络用途是「检查更新」：`INTERNET` + `REQUEST_INSTALL_PACKAGES`，
  不点检查更新就不会有任何网络请求；阅读、解析、缓存全部离线
- 书架分组名 = 文件夹名；一个目录 = 一个分组
- 递归扫描子目录（最深 8 层），跳过隐藏目录
- 支持格式：**TXT / EPUB / MOBI / Markdown（.md / .markdown）**
- MOBI 支持无 DRM 的 MOBI 6：**PalmDOC LZ77 压缩已用真实文件实测通过**；
  HUFF/CDIC 压缩路径未经验证（无 DRM 的样本难找），遇到时会明确报错并建议转 EPUB；
  带 DRM 的 MOBI / AZW 不支持（这是格式限制，不是实现问题）
- Markdown 是**真渲染**，不是把 `#`、`**` 当普通字符显示：标题 H1–H6、无序/有序列表、
  引用、围栏代码块、水平线、粗体/斜体/行内代码/删除线/链接（链接只显示文字）。
  表格、图片、HTML 内联不做
- 组内**固定按文件名排序**（大小写不敏感）。读过的书不会跳到最前面 ——
  位置稳定比「最近在读」更重要，找书时不用每次重新扫一遍
- 首页目录列表**默认折叠**，点分组头展开；展开状态跨页面保留（进阅读页再返回不会丢）
- 顶部「最近阅读」显示最近 3 本，卡片右上角有星标，点一下即收藏 / 取消收藏
- **搜索**：顶部搜索框按书名 / 文件名 / 作者实时过滤，跨书架扁平列出结果
- **摘录**：阅读时长按一段文字后**拖动选择**范围（选中部分会高亮），松手浮现「收藏选中 N 字」按钮，点击即存
- **我的收藏页**（首页顶栏星标入口）：用 Tab 分开管理「文字片段」与「电子书」两种收藏。
  点摘录是**就地展开看全文**（摘录本身就是完整片段，不必跳回原书）
- **移除 / 删除**：书籍行右侧「⋮」里有两条——
  「从书架移除」只清记录、阅读进度、封面缓存与内存中的解析结果；
  「删除本地文件…」连手机里的原文件一起删，**必须再确认一次**（不可恢复）。
  分组头菜单的「移除目录」只清记录与缓存，不会批量删文件。
  删除文件需要目录的写权限；删之前会**先显式检查持久化授权**，缺读写就弹窗引导
  重新选一次该目录补授权（不再依赖「删失败」来发现没权限 —— DocumentFile.delete()
  会吞掉 SecurityException，1.3.21 及以前就是这么把引导弹窗吞掉的）。
  重新添加已有目录时也会**补持久化读写权限**，「重新添加」从此能真正修好授权。
- 重复添加同一目录不会建第二条记录，直接重扫
- **取消收藏有二次确认**：星标取消收藏（书架行 / 最近阅读 / 收藏页）都会先问一句，
  删除摘录同样要确认；加入收藏保持即时
- **列表锁定 / 文件加密**：列表锁定与文件加密是两件事 —— 先给列表设一次密码，
  之后加密免密、只有解密要密码 ——
  - **设置密码即锁定列表**：列表没密码时，点「设置密码…」或首次「加密整个列表 / 加密此书」
    会先引导设置密码（设完若因加密触发，会自动接着加密）。设置后列表立即显示
    🔒「已锁定」，不管列表下的文件是否加密；已有密码时再点「设置密码…」可重设密码。
    密码 PBKDF2-HMAC-SHA256（120_000 次迭代）派生 KEK 包裹随机文件密钥；同一把
    文件密钥另存一份被 Android Keystore 包裹的副本用于免密加密 —— 明文密码不落盘、
    **无法找回**；
  - **加密免密**：列表有密码后，「加密整个列表」和「加密此书」都直接执行，不再弹
    密码框。书籍文件被改写成 `.qyenc` 隐藏密文文件（AES-256-GCM，原文件删除），
    文件管理器里看不见也读不懂；
  - **卸载重装可恢复**：v2 密文文件自带恢复头（salt / 迭代次数 / 被密码包裹的文件密钥）
    与原文件名（放在 GCM 密文里），不依赖应用数据库。卸载重装后重新添加原目录，
    扫描会发现这些密文并显示为 🔒「加密文件」；输入原密码即可解锁阅读或还原为
    原文件名的明文。旧 v1 密文在升级后第一次解锁时会自动重写成 v2 格式；
  - **状态直观可见**：锁定列表的分组头显示 🔒「已锁定」，加密的书在书架 / 搜索 /
    最近阅读 / 收藏页里仍显示原位，带 🔒 与「已加密」文字；重扫不会把密文当新书
    多出条目；
  - **菜单只列可执行项**：列表没有密文时不显示「解除加密…」，全部已加密时不显示
    「加密整个列表」，还有密文时隐藏「移除书架」，避免点了没反应或报错；
  - **只有解密要密码**：点击 🔒 书或「解除加密…」时输入分组锁定密码 —— 解密到
    内存用于阅读（同一分组本次进程内免重复输入），或把密文还原成明文文件并删除密文。
    「解除加密」后锁定密码保留，之后还能继续一键加密；
  - **有加密文件的列表不允许被删除**（移除书架会拦截，防止锁信息随记录一起删掉
    导致密文永远解不开）；单本「删除本地文件…」直接删密文，不需解密；
  - 个别文件加密失败（如权限不足）不丢数据：失败的书保持明文，其余正常加密并报出
    失败名单
- **应用内更新**（设置 → 更新）：从 GitHub Releases 查最新版本、下载 APK 并交给系统安装器。
  下载过程有百分比、速度（500ms 滑动窗口）与剩余时间，可随时取消（半截文件会删掉）。
  只在点「检查更新」时联网；下载后会先比对签名，签名不一致（例如从 F-Droid 安装的）
  会明确说明原因，而不是丢一句系统级的「应用未安装」

### 2. 阅读

两种阅读方式，随时切换：

- **滚动**：竖向连续滚动，配自动滚屏
- **翻页**：左右翻页，正文按屏幕尺寸预分页

**阅读位置用「正文字符偏移」记录，不是页码** —— 切换阅读方式、改字号行距、换设备，
位置都不会丢。

**阅读锁**（顶栏锁图标）：锁上之后点击不再切工具栏、不能长按选字、系统返回（含手势返回）
也被吞掉。**翻页和滚动照常可用** —— 锁的是「退出」和「菜单」，不是阅读本身。
唯一的出口是底部那条「已锁定 · 长按解锁」（浮层）；必须长按才解开，轻碰不会。
适合单手举着手机、或者给小孩/别人看的时候用。

其他：

- **工具栏只在屏幕中间 40% 的区域响应点击**。整屏可点是误触的主要来源：
  拇指搭在边缘、滑动收尾多出来的一次点击，都会把菜单抖出来
- **正文区恒定全屏高度**：工具栏 / 锁定条 / 滚屏条都是浮层，显隐不改变正文高度——
  翻页模式只在打开时排一次版，之后怎么切都零重排（1100 万字的书重排一次要几十秒，
  这是大书流畅的关键）。工具栏显示时会盖住首尾一两行，收起即完整可见；
  滚动模式用底部留白让最后一行能滚出浮层
- **进度条可拖动**：拖到任意位置松手即跳转，按段落起点对齐；拖动过程只更新
  百分比，松手才真正定位（否则翻页模式会跟着手指反复重排）
- 目录跳转：EPUB 按 spine 章节；TXT 按章节标题正则识别。章节表存的是段落号，
  跳转前统一换算成字符偏移
- 进度保存做了防抖（停顿 600ms 才落库），快速滑动不会疯狂写库
- **打开速度**：解析结果落一份磁盘缓存（`files/doccache/`，上限 160MB 按最旧淘汰），
  首次打开正常解析并写入缓存，之后再打开同一本书只剩一次反序列化 ——
  大书（尤其 MOBI 的解压）从数秒降到零点几秒。缓存有效性靠源文件指纹
  （大小 + 修改时间）校验，文件被替换会自动失效重解析，不会读出错版内容

### 3. 排版与主题

- 五套主题：**羊皮纸 / 白天 / 护眼绿 / 夜间 / 纯黑**
- 可调：字号 13–26sp、行距 1.2–2.4、段间距 4–28dp、左右边距 10–44dp
- 修改后实时重排

### 4. 自动滚屏 / 自动翻页

- 滚动模式：按帧推进，速度与屏幕刷新率无关，**0.3x – 7x**
- 翻页模式：按间隔自动翻页（1x ≈ 4 秒/页）
- 手指触碰后暂停 2 秒再自动恢复，避免误触打断阅读节奏
- 滚到末尾自动停止
- 启动自动滚动时**自动收起工具栏**，正文不再被压住；停止入口是
  「轻点屏幕中间唤起工具栏 → 点暂停」，启动瞬间有一条短提示说明

### 5. 防熄屏（双闸门）

需求本身是矛盾的：既要阅读时不熄屏，又要避免「看着看着睡着，亮一整夜」。
用两条互相独立的闸门来解：

| 闸门 | 触发条件 | 行为 |
|---|---|---|
| **无操作** | 手动阅读时 N 分钟无触摸（默认 10 分钟） | 解除常亮，交还系统正常熄屏 |
| **连续亮屏** | 连续亮屏超上限（默认 30 分钟），手动/自动都算 | 停自动滚屏 + 解除常亮 + 弹窗询问 |

**第二条是必需的**：自动滚屏时用户本来就不碰屏幕，「无操作」永远为假，
只靠第一条根本拦不住「开着自动滚屏睡到天亮」。

三种模式可选：关闭 / 智能（推荐）/ 始终常亮。
用 `View.keepScreenOn` 实现，**不需要 WAKE_LOCK 权限**。

---

## 二、工程结构

```
reading/
├── settings.gradle.kts / build.gradle.kts / gradle.properties
├── gradle/libs.versions.toml           # 版本集中管理
├── gradlew / gradlew.bat / gradle/wrapper/
├── .github/workflows/build-apk.yml     # tag 触发构建 + 挂 Release
├── fdroid/metadata/                    # F-Droid 上架材料（非运行所需）
├── app/schemas/                        # Room 导出的建表快照，迁移校验的依据
└── app/src/
    ├── main/
    │   ├── AndroidManifest.xml
    │   ├── res/                         # 主题 + 自适应图标（纯矢量，无二进制图）
    │   └── java/com/azhan/qingyue/
    │       ├── QingYueApp.kt            # 手写依赖容器（唯一的"注入"处）
    │       ├── MainActivity.kt
    │       ├── data/
    │       │   ├── local/               # Room：shelves / books / clips 三张表
    │       │   │   ├── Entities.kt
    │       │   │   ├── LibraryDao.kt
    │       │   │   ├── BookSearch.kt     # 搜索匹配规则（纯函数，可直接测）
    │       │   │   └── QingYueDatabase.kt
    │       │   ├── parser/
    │       │   │   ├── BookModels.kt    # BookDocument：段落流 + 章节索引 + 字符偏移
    │       │   │   ├── TextUtils.kt     # 编码探测 / HTML 转纯文本 / 章节标题规则
    │       │   │   ├── TxtParser.kt
    │       │   │   ├── EpubParser.kt    # 零依赖：ZipInputStream + XmlPullParser
    │       │   │   ├── MobiParser.kt    # 零依赖：PDB 容器 + PalmDOC / HUFF-CDIC 解压
    │       │   │   └── MarkdownParser.kt # 块级 + 行内样式 → RichBlock
    │       │   ├── prefs/SettingsStore.kt # DataStore：主题 / 排版 / 常亮策略
    │       │   └── repo/
    │       │       ├── LibraryRepository.kt # SAF 扫描 + 书架排序 + 移除 + 分组加密
    │       │       ├── BookRepository.kt    # 加载 / 进度 / 封面 / 缓存清理 / 按需解密
    │       │       └── DocumentDiskCache.kt # 解析结果磁盘缓存（指纹校验，二次打开免解析）
    │       ├── security/                # 分组加密
    │       │   ├── ShelfCrypto.kt       # AES-256-GCM + PBKDF2 密钥包裹（纯函数，可测）
    │       │   └── CryptoSession.kt     # 已解锁密钥的内存会话（进程杀掉即锁定）
    │       ├── ui/
    │       │   ├── QingYueRoot.kt       # 导航（4 个路由，字符串路由）
    │       │   ├── theme/               # 五套阅读配色 + 亮暗外壳配色
    │       │   ├── neu/Neumorphic.kt    # 拟态设计系统（NeuSurface / NeuButton / 凹槽 / 滑块）
    │       │   ├── bookshelf/           # 书架页（分组 / 折叠 / 移除确认）
    │       │   ├── favorites/           # 我的收藏（摘录 / 电子书两个 Tab）
    │       │   ├── reader/
    │       │   │   ├── ReaderScreen.kt  # 滚动 / 翻页 / 摘录 / 自动滚屏 / 阅读锁
    │       │   │   ├── BookPaginator.kt # 按行装箱预分页
    │       │   │   ├── ReaderSettingsSheet.kt
    │       │   │   ├── ChapterSheet.kt
    │       │   │   └── ReaderViewModel.kt
    │       │   └── settings/SettingsScreen.kt
    │       └── util/
    │           ├── ScreenAwake.kt       # 防熄屏双闸门守卫
    │           └── Formatters.kt
    └── test/java/com/azhan/qingyue/     # 纯 JVM 单测：解析 / 搜索 / 选区
```
```

---

## 三、构建

### 环境要求

- JDK 17+（AGP 8.7.3 要求）
- Android SDK：`platforms;android-35`、`build-tools;35.0.0`

### 命令行

```bash
cd /path/to/reading

export JAVA_HOME="/path/to/jdk-17"
export ANDROID_HOME="/path/to/Android/sdk"
export PATH="$JAVA_HOME/bin:$PATH"

./gradlew :app:assembleRelease   # 1.3 MB，装机用
./gradlew :app:assembleDebug     # 16.8 MB，含完整符号，便于看崩溃堆栈
```

> 用 Android Studio 自带的 JDK/SDK 最省事，或者在 `local.properties` 里写
> `sdk.dir=/path/to/Android/sdk`。**JDK 用 17** —— AGP 8.7.3 的下限是 17，
> 更高的 JDK 本项目没有验证过，别在这上面浪费时间。

产物：

| 包 | 路径 | 体积 |
|---|---|---|
| release（推荐） | `app/build/outputs/apk/release/QingYue-1.3.26-release.apk` | **1.3 MB** |
| debug（便于看崩溃堆栈） | `app/build/outputs/apk/debug/QingYue-1.3.26-debug.apk` | 16.7 MB |

装到手机：

```bash
adb install -r app/build/outputs/apk/release/QingYue-1.3.26-release.apk
```

也可以直接把 APK 传到手机上点击安装（需要允许「安装未知来源应用」）。

### 签名

release 包用 `keystore/qingyue-release.jks` 签名：

- alias：`qingyue`
- store / key 密码：`qingyue2026`

**这是自签名测试证书，个人自用够用；要上架应用商店请换成你自己的 keystore 并妥善保管**
（丢了就没法覆盖升级）。

> 签名材料**不入库**：`.gitignore` 已忽略 `keystore/`、`keystore.properties`、
> `local.properties`、`build/`、`app/build/`、`*.apk`。

### GitHub Actions 自动编译

仓库自带 `.github/workflows/build-apk.yml`：**打 tag 才触发**（也可在 Actions 页手动触发）。

```bash
git tag v1.3.26          # 需以 v 开头，建议与 versionName 一致
git push origin v1.3.26  # 推上去即触发编译
```

产物有两个去处：

- **GitHub Release**（仅 tag 构建）：自动创建/更新对应 tag 的 Release，并把 APK
  作为附件挂上去，文件名形如 `QingYue-v1.3.26.apk`
  （**附件名必须纯 ASCII**：GitHub 会删掉 Release 资源名里的非 ASCII 字符）。
  已存在同名 Release 时会**覆盖**附件（`gh release upload --clobber`），可安全重跑。
- **Artifact**（tag 与手动触发都有）：名为 `qingyue-release-apk`，保留 90 天。

> 普通 `git push` 到 `main` **不会**触发编译（避免每次提交都跑一次构建）。
> 另注：GitHub 的 `if:` 表达式里不能用 `secrets` 上下文，所以工作流把
> 「有没有配密钥」的判断放在 shell 里做，secrets 只通过 `env` 注入。

签名有两种路径（决定 APK 能否安装）：

- **方式 A（推荐）**：仓库 `Settings → Secrets → Actions` 加 `KEYSTORE_BASE64`
  （本地执行 `base64 -i keystore/qingyue-release.jks` 得到）。
  APK 用与你本地**同一个** keystore 签名，版本更新可直接覆盖安装。
- **方式 B（零配置兜底）**：没配密钥时，工作流自动用 Android debug keystore 签名，
  APK **一样能安装**；但每次 CI 密钥不同，覆盖安装前需先卸载旧包。

`app/build.gradle.kts` 的 release signingConfig 优先读环境变量 `KEYSTORE_PATH` /
`KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`（CI 走这条），未设置则回落到
`keystore.properties`（本地走这条）。两条都没有时不配置签名 ——
release 会出未签名包，但 `assembleDebug` 仍能构建，**别人 clone 下来什么都不配也能跑**。

### Android Studio

直接 Open 项目根目录，等待 Gradle Sync 完成即可运行。

---

## 四、几个关键设计

### 1. 阅读位置用「字符偏移」而不是页码

进度以**正文字符偏移**表示。滚动和翻页两种模式共用同一个坐标系，
所以切换阅读方式、改字号行距、换设备，位置都不会丢。

代价是每次定位要做一次二分查找（`paragraphIndexForOffset`），可以忽略。

### 2. 测量与渲染必须共用同一份定义

翻页模式的分页高度是照着 `TextMeasurer` 的**测量结果**算的。
只要渲染时的字号、行距、首行缩进有一处不同，页面就会溢出或留白。

所以 `readerTextStyle()` / `readerSpacingBefore()` 是**测量与渲染共用**的顶层函数。
同理，`PageContent` 的内边距必须挂在外层 `BoxWithConstraints` 上 ——
否则分页会按「未扣除内边距」的高度计算，每页多塞一两行，最后一行就被切掉半截。

> 这类 bug 编译期发现不了，只能靠肉眼看出「半截行」这种细节。

### 3. EPUB 解析零第三方依赖

`ZipInputStream` 读条目 → `META-INF/container.xml` 找 OPF → 解析 manifest / spine →
按 spine 顺序把 XHTML 剥成纯文本。用系统 `XmlPullParser`，不引 epublib。

封面单独抽出来存 `filesDir/covers/`，用 `inSampleSize` 降采样后再落盘。

### 4. MOBI 解析的两个坑

MOBI 是 Palm Database 容器，正文用 LZ77 压缩。实现时踩了两个坑，都是拿真实文件试出来的：

- **输出缓冲必须跨 record 累积** —— LZ77 的 `dist` 会引用前一个 record 的字节，
  每个 record 单独起缓冲会在第一个跨块引用处越界。
- **每个 record 最多产出 `recordSize`（通常 4096）字节就该停** —— 压缩数据尾部还有 padding，
  继续解压会把 padding 当指令，吐出 `\x00\x83\x80\x80\x85` 这类杂散字节，
  总长度也会比 `textLength` 多出两千多字节。

验证方式：Project Gutenberg 的《Pride and Prejudice》（527 KB，PalmDOC 压缩）解压出
835,642 字节，与头部声明的 `textLength` 完全一致，尾部是干净的 `</body></html>`。

### 5. Markdown 为什么要先产出「块」而不是纯文本

其他格式（TXT / EPUB / MOBI）的解析终点都是纯文本，样式由阅读页统一给。
Markdown 不行 —— 它的样式信息在切段**之前**就存在了（`#` 是标题、`>` 是引用、
` ``` ` 是代码块）。如果先拍平成纯文本再切段，这些信息就丢了，用户只会看到一堆 `#` 和 `**`。

所以 `MarkdownParser` 直接产出 `RichBlock`（文本 + 块级样式 + 行内样式区间），
再由 `BookDocumentBuilder` 转成段落流。这样其他三种格式的切分逻辑一行都不用改。

行内样式用「字符区间」而不是 `AnnotatedString` 表示，是为了让 `data/parser` 层
保持纯 Kotlin、不依赖 Compose —— 渲染时才转成 `AnnotatedString`。

### 6. TXT 编码探测

BOM → 严格模式 UTF-8（`CodingErrorAction.REPORT`）→ GB18030 兜底。
比引 juniversalchardet 轻得多，对中文书源的准确率足够。

### 7. 拟态 UI 的物理约束

元素与背景同色，只靠「左上受光 + 右下背光」两个方向的阴影塑造体积。
所以每套主题必须**同时**给出 highlight / shadow 两色 —— 只给一个 elevation 做不出来。

- 外阴影画在背景色**之下**，内阴影画在背景色**之上**，顺序写反就看不见
- 拟态元素自带 `padding(elevation)` 预留阴影空间，占位比视觉面积大一圈是这套风格的固有代价
- 硬件加速下 `setShadowLayer` 对非文本绘制从 **API 28** 起才生效，
  更低版本会退化成扁平卡片（功能不受影响）

### 8. 应用外壳与阅读页用不同配色

外壳（书架 / 设置）只分亮 / 暗，阅读页才用完整阅读主题 ——
否则护眼绿、羊皮纸会铺满整个 App，书架页会显得脏。

### 9. 阅读页是单一高度，工具栏全是浮层

正文区恒定占满全部可用高度（状态栏 / 导航栏之外），顶栏、底栏、锁定条、
滚屏条**全部浮在文字上**，只做淡入淡出、不参与布局。

原因很硬：翻页模式的分页按「正文区高度」计算，高度变一次 = 整本重排一次
（1100 万字的书要几十秒）。1.3.13 及以前用「分栏占位」，工具栏显隐就重排，
是大书卡顿与发热的根源之一。改成单一高度后，分页结果永远有效。

代价要认：工具栏显示时会盖住首尾一两行。缓解措施：滚动模式给列表尾部留出
与浮层等高的空白（`bottomInset`），最后一行能滚出来；翻页模式收起工具栏
即可看到本页完整内容。**这是用户明确选择的取舍——排版稳定优先于「不遮挡」。**

阅读锁锁的仍是「会退出 / 会弹菜单」的输入：点击不切工具栏、不挂载长按选字、
`BackHandler(enabled = locked)` 吞掉系统返回；**翻页与滚动不动**。
解锁做成**长按屏幕任意位置**而不是点击，也不再有常驻的「长按解锁」按钮 ——
那个浮层会盖住最后一行，而解锁恰恰发生在你想看清读到哪的时候。

### 10. 图标：柔光拟态

图标不是画出来的插画，而是「同一块哑光材质上微微压出的一本书」：单一光源在左上、
阴影只落右下，靠明暗而不是描边分层；唯一的一点颜色是书签（低饱和陶土色）。
书页内缘向书脊下沉形成 V 形谷 —— 缩到 48px 仍能靠轮廓认出是摊开的书。

实现上用**位图**（5 个密度）而不是 VectorDrawable：矢量没有模糊，阴影只能靠多层
低透明度副本叠加，实测会在边缘露出「错位重影」，与柔光要求相悖。位图用真实高斯
模糊，代价是 APK 多了约 90KB。

### 11. 工具栏只认屏幕中间 40%

`centerTapToToggleBars` 用 `detectTapGestures` 拿到点击的 x 坐标，只在中段回调。
之前整屏可点（列表和每个段落都挂 `clickable`），阅读时拇指搭在边缘、
滑动收尾多出来的一次点击都会把工具栏抖出来 —— 这类误触没法靠「小心一点」解决，
只能缩小命中区域。段落上的 `clickable` 一并删掉，避免和容器各触发一次。

### 11. 章节表存段落号，跳转要的是字符偏移

`chapterStartIndices` 是「第几个段落」，而阅读位置、进度条、`seekTarget`
全用字符偏移。1.3.5 及以前直接把段落号当偏移传下去 —— 段落号远小于偏移量，
`paragraphIndexForOffset` 会二分到书首附近的段落，于是**每次目录跳转都像没生效**，
而且不报错。现在转换收在 `BookDocument.offsetOfChapter()` 一处，
调用方拿到的永远是偏移量。

### 12. 弹窗也用同一套材质

Material3 的 `AlertDialog` 自带一套圆角、字号和按钮，放进这个界面像外挂的。
`NeuDialog` 用 `NeuSurface` + `NeuButton` 重做，三个细节不能省：

- **自己画遮罩，并 `setDimAmount(0f)` 关掉窗口自带的 dim** —— 两套叠加在深色主题下会黑成一片
- **面板挂一个空 `onClick`**，吃掉面板内的点击，否则会冒泡到遮罩上把弹窗关掉
- 危险操作的确认按钮用固定的暗红 `DestructiveColor`，不跟主题强调色混在一起

菜单同理：Material3 默认的 `DropdownMenu` 容器是自己的 surface 色 + 4dp 小圆角 + tonal
叠色，在羊皮纸主题里弹出来一眼就是「系统的」。`NeuDropdownMenu` 把容器换成主题
surface、14dp 圆角、tonal 归零，外加一条和封面同款的细边框

---

## 五、已知限制

- **拟态阴影**在 Android 9（API 28）以下会退化成扁平卡片（`setShadowLayer` 的硬件加速限制）。
  功能不受影响，只是不好看。想彻底避免可以把 `minSdk` 提到 28。
- **EPUB 兼容性**按标准（EPUB 2 / 3）实现，对排版混乱的第三方书源未做充分验证。
- **MOBI 的 HUFF/CDIC 压缩**路径未经验证（无 DRM 的样本很难找）。遇到时会报明确错误
  并建议转 EPUB，**不会吐乱码**。PalmDOC 压缩（老书、Gutenberg 下载的）已实测通过。
- **带 DRM 的 MOBI / AZW** 无法解析 —— 这是格式限制，而且绕过 DRM 这件事本身也不该做。
- **TXT 章节识别**靠正则匹配「第 X 章」这类标题；没有章节标记的 TXT 会作为单章处理，
  不影响阅读，只是目录里只有一条。
- **超大文件**：超过 64 MB 的电子书会拒绝加载（`BookRepository.MAX_FILE_BYTES`）。
- 应用**不跟随系统深色模式**，配色完全由阅读主题控制。

---

## 六、验证状态

**已验证：**

- **1.3.26**：锁定状态与菜单体验 —— 设置密码即锁定列表（与文件是否加密无关），
  分组头显示 🔒「已锁定」、书籍显示 🔒「已加密」；菜单按实际状态只展示可执行项
  （无密文不显示解除加密、全部加密不显示加密整个列表、有密文隐藏移除书架）；
  「修改列表密码」统一简写为「设置密码」并修复重设密码时取旧密钥的逻辑
- **1.3.25**：v2 自描述密文（文件头带 salt / wrappedKey、密文内嵌原文件名）——
  卸载重装后重新添加目录即可发现加密文件并输入原密码恢复；旧 v1 密文在解锁时
  自动升级为 v2；`ShelfCryptoTest` 新增 v2 往返 / 重装恢复 / 重包裹 / 篡改 /
  路径穿越共 5 条用例（纯 JVM 验证）
- **1.3.24**：加密体验重构 —— 先设列表密码、之后加密免密（文件密钥经 Android
  Keystore 包裹）、只有解密要密码；加密状态直观可见（🔒）；重扫跳过密文；
  有加密文件的列表禁止移除；数据库 v4→v5 加 `deviceWrappedKey`
- **1.3.23**：分组锁定密码统一模型、删除前显式检查授权、取消收藏二次确认
  （CI 编译未通过的中间版本，已由 1.3.24 取代）
- **1.3.21**：`assembleDebug` / `assembleRelease`（R8 + 资源压缩）均构建通过；
  `testDebugUnitTest` 9 个测试类全绿；图标改为柔光拟态（5 密度位图 + 自适应图标）
- **1.3.20**：`assembleDebug` / `assembleRelease`（R8 + 资源压缩）均构建通过；
  `testDebugUnitTest` 9 个测试类全绿；更新下载加速度/剩余时间/取消
- **1.3.19**：`assembleDebug` / `assembleRelease`（R8 + 资源压缩）均构建通过；
  `testDebugUnitTest` 9 个测试类全绿（新增 `VersionCompareTest` 7 条：位数不等 /
  tag 前缀 / 字符串比较陷阱 / 预发布后缀）；应用内更新（GitHub Releases）
- **1.3.18**：`assembleDebug` / `assembleRelease`（R8 + 资源压缩）均构建通过；
  `testDebugUnitTest` 8 个测试类全绿；提示条改纯文字（加粗 + 背景色光晕）
- **1.3.17**：`assembleDebug` / `assembleRelease`（R8 + 资源压缩）均构建通过；
  `testDebugUnitTest` 8 个测试类全绿；提示条半透明 + 停留 1.8 秒
- **1.3.16**：`assembleDebug` / `assembleRelease`（R8 + 资源压缩）均构建通过；
  `testDebugUnitTest` 8 个测试类全绿；提示条改拟态样式（不再黑底）
- **1.3.15**：`assembleDebug` / `assembleRelease`（R8 + 资源压缩）均构建通过；
  `testDebugUnitTest` 8 个测试类全绿；最近阅读收藏 / 排序固定 / 长按解锁 / 去掉滚屏条
- **1.3.14**：`assembleDebug` / `assembleRelease`（R8 + 资源压缩）均构建通过；
  `testDebugUnitTest` 8 个测试类全绿（含对照测试：单遍 HTML 转文本 vs 旧正则链、
  逐行切章 vs split 实现，真实 835KB MOBI HTML 逐字节一致），
  含 `BookDocumentTest`（4 条断言，专门锁住「章节号 ≠ 字符偏移」这个回归）
- **1.3.13**：分页缓存 + 后台暂停排版 + 解析单遍化（1100 万字实测 1.5s→0.75s）
- **1.3.12**：MOBI 解压去装箱 + largeHeap，25MB 级大书解析不再卡死
- **1.3.11**：解析结果磁盘缓存，二次打开免解析；MOBI 解压去装箱，25MB 级大书不再卡死
- **1.3.10**：书架菜单换主题材质；解析结果磁盘缓存，二次打开免解析
- **1.3.9**：拟态确认弹窗 + 删除本地文件（二次确认）
- **1.3.8**：锁定条改为正文外的分栏，不再遮挡最后一行
- **1.3.7**：修复 1.3.6 锁定时禁用翻页的回归
- **1.3.6**：引入阅读锁、中间区域切工具栏、进度条拖动、书籍 / 目录移除
- **1.3.5**：`assembleDebug` / `assembleRelease` 均构建通过、零警告，签名经 `apksigner` 校验
- **MOBI 解析用真实文件跑通**（`MobiParserTest`，Project Gutenberg 的 527 KB 样本）：
  解出书名 `Pride and Prejudice`、作者 `Jane Austen`、63 个章节、835,642 字节正文，
  与头部声明的 `textLength` 完全一致，无空字节污染；另有 PalmDOC 全指令类别的
  合成样本测试（NUL / literal run / 空格折叠 / 跨 record 回抄）
- **Markdown 各块级 / 行内样式有单测覆盖**（`MarkdownParserTest`）：断言章节切分、
  9 种块级样式、4 种行内样式、样式区间不越界、链接 URL 被丢弃
- **搜索匹配规则有单测覆盖**（`BookSearchTest`）：大小写、作者字段、空关键词
- **选区换算有单测覆盖**（`ClipSelectionTest`）：区间越界、高亮与入库同源
- **HTML 转纯文本有对照测试**（`HtmlTextTest`）：单遍扫描实现与旧正则链
  （原样保留在测试里当基准）在合成样本 + 真实 835KB MOBI HTML 上逐字节一致
- **章节切分有对照测试**（`TxtParserEquivalenceTest`）：逐行扫描实现与旧的
  `split('\n')` 实现输出完全一致
- **解析缓存往返有单测覆盖**（`DocumentDiskCacheTest`）：序列化无损（文本 / 偏移 / 章节 /
  行内样式逐字段相等）、指纹不匹配作废、builder 版本升级作废、按上限淘汰最旧

**未验证：**

- **整机运行** —— 尚未在真机或模拟器上做过功能与视觉复核
- **本机构建的 release 包未签名** —— 构建机上没有 keystore，`assembleRelease` 出的是
  未签名包（`apksigner verify` 报 `Missing META-INF/MANIFEST.MF`）。
  要装机请用 `assembleDebug`，或在配好 `keystore.properties` / CI secrets 后重新打 release
- MOBI 的 HUFF/CDIC 压缩路径
- EPUB 对排版混乱的第三方书源的兼容性

建议装机后重点确认这几处：

- **翻页模式的分页高度** —— 每页底部是否被完整利用，有无半截行或异常留白
- **拟态阴影的实际观感** —— 尤其纯黑主题下对比度天然很弱
- **自动滚屏 7x 的速度手感**（基准值 10dp/s 是按「中文 400 字/分钟」估的）
- **1.3.6 – 1.3.24 新增**：锁定时翻页是否照常、手势返回是否真的被吞掉；长按解锁的手感；
  锁定条是否还会挡住正文最后一行；进度条拖到 100% 后是否落在末页；
  移除目录后封面缓存目录是否清空（`adb shell run-as com.azhan.qingyue ls files/covers`）

---

## 七、许可

本项目采用 **[Apache License 2.0](LICENSE)** 授权。

可自由使用、修改、分发（包括商用），需保留版权声明与许可副本。

> 版权行请按需替换为你自己的名字，例如在 `NOTICE` 或源文件头写
> `Copyright 2026 <你的名字>`。
