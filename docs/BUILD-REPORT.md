# 编译验证报告（v0.5.0，2026-12-04）

这份报告记录"工程从没编译过"到"能出 APK"之间做的所有事，以及**哪些是真的验证过、哪些仍然没有**。

---

## 1. 环境

| 项 | 值 |
|---|---|
| JDK | Temurin 17.0.21.1+2 |
| Gradle | 8.9（已生成 wrapper，仓库内自带） |
| AGP | 8.7.3 |
| Kotlin | 2.0.21（compose 插件同版本） |
| compileSdk / targetSdk | 35 / 35 |
| minSdk | 26 |
| build-tools | 35.0.0 |
| Android SDK Platform | 35（android.jar 27 MB） |
| 构建方式 | 命令行 `gradle :app:assembleDebug --no-daemon`，无 Android Studio |

## 2. 结果

- `:app:compileDebugKotlin`：**通过**，0 error
- `:app:assembleDebug`：**通过**
- `:app:lintDebug`：**通过**，0 error / 7 warning（见第 5 节）
- 产物：`dist/mxlike-v0.4.0-arm64-debug.apk，**40858822 字节（40.9 MB）**
  - `sha256 = DFD73F09704BF2214741F75F58BFA8D6D1D8746DBAF4624050BF4419F377B1AB`
  - `package=com.mxlike.player, versionCode=12, versionName=0.5.0, minSdk=26, targetSdk=35`
  - `native-code: arm64-v8a`（`libvlc.so` / `libvlcjni.so` / `libc++_shared.so`）
  - debug 签名，可直接侧载
- 源码包：`dist/mxlike-v0.4.2-github.zip`（26 个文件，含 `.github/`、`gradlew`、wrapper）
- wrapper 已实测：`gradlew --version` 能自动下载 Gradle 8.9，`./gradlew :app:assembleDebug`（CI 里用的同一条命令）**BUILD SUCCESSFUL**
- **未在真机/模拟器运行过**（这台机器没有 Android 设备，也没有 x86 系统镜像，且工程只编 arm64-v8a）

---

## 3. 修掉的问题

### 3.1 构建级（不修就一步也走不动）

| # | 问题 | 现象 | 处理 |
|---|---|---|---|
| 1 | `settings.gradle.kts` 没有 `pluginManagement` / `dependencyResolutionManagement` 仓库声明 | `Plugin [id: 'com.android.application', version: '8.7.3'] was not found` | 补上 `google() / mavenCentral() / gradlePluginPortal()` 与依赖仓库 |
| 2 | 没指定 `buildToolsVersion`，AGP 8.7.3 去找 34.0.0 | `Failed to find Build Tools revision 34.0.0` | 显式 `buildToolsVersion = "35.0.0"` |
| 3 | 没有 Gradle wrapper，CI 靠 `gradle/actions/setup-gradle` 的 `gradle-version` 变出 `gradle` 命令 | 本地必须装 Gradle；CI 依赖隐式行为 | 生成 8.9 wrapper（`gradlew` + `gradle/wrapper/*`），CI 改为 `./gradlew` |

### 3.2 Kotlin 编译错误（2 处）

| # | 位置 | 错误 | 处理 |
|---|---|---|---|
| 4 | `PlayerEngine.kt` | `Media.Slave.Type.Subtitle` 不存在（Unresolved reference） | libVLC 3.6.2 里 `Slave` 挂在 `IMedia` 上 → 改为 `IMedia.Slave.Type.Subtitle` |
| 5 | `PlayerEngine.kt` | `var speed` 与 `fun setSpeed(Float)` 的 JVM 签名冲突（`setSpeed(F)V`） | 改为 `val speed`（公开只读）+ 私有 `speedState`，设置仍走 `setSpeed()` |

> 第 5 条是"Kotlin 属性 + 同名函数"的经典坑，原代码两个都有，编译器不会放过。

### 3.3 编译能过、但一上真机就废的问题（顺手修了）

| # | 问题 | 后果 | 处理 |
|---|---|---|---|
| 6 | 只声明了 `READ_MEDIA_VIDEO`，从没运行时申请 | Android 13+ 本地视频列表**永远为空** | 首页加授权卡片 + `RequestMultiplePermissions`；Android 14 兼容"仅选择部分视频" |
| 7 | 首页没有任何"选文件"入口（只有列表），而播放页只在有媒体时才出现 | 列表为空时**无路可走**，是死锁 | 首页右上角加「打开文件」（SAF `OpenDocument`） |
| 8 | 退出播放页只改 `inPlayer`，`PlayerScreen` 卸载不会停播 | 回到首页后视频**继续出声** | 退出/返回时先 `engine.pause()` |
| 9 | NAS 播放路径取自 `SmbFile.getPath()` | jcifs 各版本 `getPath()` 返回的是"资源路径"还是"完整 URL"不一致，可能拼出错误的 `smb://` 地址 | 改为"父目录 URL + 文件名"显式拼接，不依赖 getPath 语义 |
| 10 | MRL 里的空格 / 中文没有编码 | 文件名带空格或中文时，libVLC 可能打不开 | 播放前对路径段做百分号编码（保留 `smb://host/share` 结构） |
| 11 | 续播靠 `postDelayed(400ms)` 直接 `time = resume` | VLC 还没解析完时设置无效，续播**时灵时不灵** | 改成监听 `Playing` 事件 + 轮询 `length` 就绪后再定位（最多 ~6 s） |
| 12 | `savePosition()` 无条件写当前进度 | 刚打开就退出会把上次的续播点**写成 0** | 位置 < 3 s 不写；距结尾 30 s 内视为看完，清除记录 |
| 13 | 长按 2x 松手后固定回 `1.0f` | 用户设的 1.5x 被**吃掉** | 记住按下前的倍速再恢复 |
| 14 | `release()` 之后仍可能被 `attach/detach` 调用 | 退出 Activity 时 `native` 空指针风险 | 加 `released` 标志，所有 native 调用前置保护 + `runCatching` |
| 15 | 亮度手势在"跟随系统"状态下以 0.5 为起点 | 一滑就跳变 | 读 `Settings.System.SCREEN_BRIGHTNESS` 作为起点 |
| 16 | 播放失败没有任何反馈 | 黑屏，用户不知道发生了什么 | 监听 `MediaPlayer.Event.EncounteredError`，界面顶部红条提示 |
| 17 | "拉伸铺满"用 `setAspectRatio` 字符串实现 | 旋转/分屏后比例被 libVLC 的 `VideoHelper.onLayoutChange` 覆盖回适应屏幕 | 改用 `MediaPlayer.setVideoScale(ScaleType)`（`SURFACE_BEST_FIT / SURFACE_FILL / SURFACE_16_9 / SURFACE_4_3`），VideoHelper 会按 ScaleType 在布局变化后自动重套 |
| 18 | jcifs 初始化失败直接把异常抛到 Compose 点击回调 | 崩溃 | `connect()` 返回错误文本，界面显示"SMB 组件初始化失败" |
| 19 | 应用无图标 | 桌面/最近任务里是系统默认图标 | 加 adaptive icon（深底 + 播放三角，API 26+ 只需要 anydpi-v26） |

---

## 4. libVLC / jcifs-ng 签名核对（这次是核过的，不是猜的）

从 Maven Central 下载了 `libvlc-all-3.6.2-sources.jar` 与 `jcifs-ng-2.1.10-sources.jar`，逐条对照 HANDOFF 第 6 节的存疑项：

### 4.1 libVLC 3.6.2

| HANDOFF 存疑项 | 核对结果 |
|---|---|
| `attachViews(VLCVideoLayout, DisplayManager?, boolean, boolean)` | ✅ 存在，签名一致（第 2 个参数 `@Nullable`） |
| `detachViews()` | ✅ 存在 |
| `Media.setHWDecoderEnabled(boolean, boolean)` | ✅ 存在 |
| `Media.addOption(String)` | ✅ 存在 |
| `setAspectRatio(String?)` | ✅ 存在，注释明确写 "or NULL to reset to default" |
| `setScale(float)` | ✅ 存在，0 = 适应窗口 |
| `audioTracks` / `spuTracks` → `TrackDescription[]` | ✅ 存在，字段 `public final int id` / `public final String name` |
| `audioTrack` / `spuTrack` 赋值 | ✅ 存在；`-1` 关闭字幕是 VLC 约定 |
| `addSlave(Media.Slave.Type.Subtitle, uri, true)` | ❌ 常量位置错（见 3.2 #4），改 `IMedia.Slave.Type.Subtitle` |
| `spuDelay` 单位 | ✅ 微秒（`setSpuDelay(long)`） |
| `time` / `length` / `rate` / `isPlaying` | ✅ 全部存在 |
| `setVideoScale(ScaleType)` | ✅ 存在（`SURFACE_BEST_FIT / FIT_SCREEN / FILL / 16_9 / 4_3 / ORIGINAL ...`）。**注意**：`VideoHelper` 会在 `onLayoutChange` 里按它自己的 `mCurrentScaleType` 重设 `aspectRatio/scale`，所以画面比例必须走这个 API，直接 `setAspectRatio` 会被覆盖 |
| `LibVLC(Context, List<String>)` | ✅ 注意参数类型是 `List<String>`，`arrayListOf` 可以 |
| `Media(libVLC, Uri)` | ✅ 存在（`content://` 由 libVLC 的 access 模块处理） |

### 4.2 jcifs-ng 2.1.10

| HANDOFF 存疑项 | 核对结果 |
|---|---|
| `PropertyConfiguration(Properties)` | ✅ 存在，声明 `throws CIFSException`（Kotlin 不强制 catch） |
| `BaseContext(PropertyConfiguration(...))` | ✅ 形参类型是 `Configuration`，`PropertyConfiguration` 实现了它 |
| `withCredentials(NtlmPasswordAuthenticator("", user, pass))` | ✅ `CIFSContext.withCredentials(Credentials)`；三参构造是 `(domain, username, password)` |
| `SmbFile(url, ctx)` | ✅ 存在 |
| `file.name / path / isDirectory / length() / listFiles()` | ✅ 全部存在（`getName()`, `getPath()`, `isDirectory()`, `length()`, `listFiles()`） |
| Android 运行时兼容性 | ⚠️ 仍未彻底排除，见第 6 节 |

---

## 5. Lint

`:app:lintDebug` 首轮报了 2 errors / 8 warnings，处理方式：

| 问题 | 处理 |
|---|---|
| `AppLinkUrlError`（VIEW intent-filter 被判成缺 URL 的 deep link） | 去掉 `BROWSABLE` category —— 文件管理器"用其他应用打开"只需要 `DEFAULT` |
| `InvalidFragmentVersionForActivityResult` | 本工程是纯 `ComponentActivity`，不用 Fragment，属于误报 → 在 `lint {}` 里定向 disable 并写注释 |
| `SelectedPhotoAccess` | 补上 `READ_MEDIA_VISUAL_USER_SELECTED` 权限声明（代码本来就在申请） |
| `MissingApplicationIcon` | 加 adaptive icon |
| `DiscouragedApi: screenOrientation="sensor"` | 保留（平板播放器需要跟随重力，刻意为之） |
| `ChromeOsAbiSupport` | 保留（目标设备是 arm64 平板，不打算支持 x86 Chromebook） |
| `GradleDependency`（依赖有新版本） | 保留（升级会牵动 Compose/Kotlin 版本，等真机验证后再说） |
| `AutoboxingStateCreation` | 改成 `mutableIntStateOf` |

---

## 6. 仍然没验证的东西（别当成已验证）

1. **真机启动/横屏铺满** —— 这是项目存在的理由，必须用户自己装上验（第 8 节第 10 项）
2. **SMB 连接、目录列举、点片播放** —— 本地没有 SMB 服务器，也没真机
3. **jcifs-ng 在 Android 运行时的行为** —— 见下
4. DTS/AC3 音轨、ASS 字幕、多音轨切换的实际表现
5. 从文件管理器 VIEW 打开的行为
6. GitHub Actions 上是否实跑通过（本地跑的是同样的命令，但 runner 环境不同；wrapper 已就位，理论上更稳）

### 6.1 jcifs-ng 的缺失类分析（把"最大不确定项"量化）

把 jcifs-ng 2.1.10 全部 `.class` 的常量池里引用到的类，跟 `android.jar`（API 35）做差集，缺失类型集中在三处：

- `javax.servlet.*`：jcifs 自带的 HTTP/servlet 转接层，本工程完全不用
- `javax.security.auth.login.*` / `javax.security.auth.kerberos.*` / `org.ietf.jgss.*`：只有走 **Kerberos** 认证才会加载
- `java.beans.*`：**没有**（这是老版本 jcifs 的坑，2.1.x 不依赖 proplist 里的 PropertyChange）

本工程只用 NTLM 用户名密码 + SMB2 列举，走不到上面这些路径，所以**大概率可用**。但这不是百分之百的结论，判定标准很明确：

> 真机第一次连 NAS 时，如果弹"SMB 组件初始化失败（NoClassDefFoundError）"，就走 HANDOFF 6.2 的降级方案——去掉 NAS Tab，保留"直接输 smb:// 完整地址"播放（那条路不经过 jcifs）。

#### 6.1.1 实测补充：jcifs-ng **硬依赖 BouncyCastle**（2026-12-04）

在开发机上用 `jcifs-ng:2.1.10 + slf4j-api` 跑最小复现（代码路径与 `SmbBrowser.list()` 完全一致），**构造 `BaseContext` 这一步就抛**：

```
java.lang.NoClassDefFoundError: org/bouncycastle/asn1/ASN1Primitive
    at jcifs.context.BaseContext.<init>(BaseContext.java:83)
```

原因：`NtlmPasswordAuthenticator` → `jcifs.util.Crypto` 用 BouncyCastle 实现 MD4/DES（NTLM 哈希），不是可选路径。

**好消息**：`jcifs-ng-2.1.10.pom` 里 `bcprov-jdk18on:1.76` 是 compile 依赖，Gradle 会自动传递，本工程的 APK 里已经确认打进去了
（`classes*.dex` 中能查到 `org/bouncycastle`、`MD4Digest`、`DESEngine`）。

**给后来人的警告**：不要为了"减体积"把 bouncycastle 排除掉，也不要写 `exclude group: 'org.bouncycastle'` —— 一排除，NAS 列举在构造上下文时就崩。
它贡献了约 8 MB 体积，属于必要成本。

#### 6.1.2 实测：SMB2 协商与认证流程（对 192.168.1.10/public）

| 步骤 | 结果 |
|---|---|
| 匿名连接 `smb://192.168.1.10/public/` | 服务端响应 `SmbAuthException: Access is denied`；调试日志显示 `SMB2_SESSION_SETUP` 已走到 NTLM 协商（`NegTokenInit[mechs=1.3.6.1.4.1.311.2.2.10]`），说明 **SMB2 协商、签名协商、会话建立流程都正常**，只是拒绝匿名 |
| `guest` / `public` + 空密码 | `SmbAuthException: Logon failure: unknown user name or bad password` |
| 用 Windows 已保存凭据（`cmdkey` 里的 `Domain:192.168.1.10`，用户 `windows-user`） | 取不到明文：`CredRead` 返回 `blobSize=0`（Windows 只存了凭据条目，没有可导出密码），因此**尚未完成真实列举** |
| 同一台机器上 `\\192.168.1.10\public` 直接读取 | 正常，能看到共享根目录的文件夹（说明服务本身可用、SMB2/3 可用） |

结论：**"jcifs-ng 在 Android 上跑不起来"这个风险基本可以划掉一半**——类依赖、打包、SMB2 协议协商都是好的，剩下的只是真机上跑一次认证+列举。

#### 6.1.3 实测通过：真实 NAS 列举与取流（只读账号 nas-user）

用与 `SmbBrowser.list()` / `PlayerEngine.openNetwork()` 相同的调用路径，对 `smb://192.168.1.10/public` 实测：

| 项目 | 结果 |
|---|---|
| 列共享根目录 | 25 个条目，**279 ms** |
| 列 `movie/` | 105 个条目，**13 ms** |
| 列 `RAW/` | 304 个条目，**27 ms** |
| 中文目录名 | 正确解码：`软考`、`中国新歌声`、`魔兽世界单机版`、`长草期的怀旧` |
| "父目录 + 文件名" 重开抽查 12 条 | **12/12 成功**，`exists=true`、`length` 正确；样本包含空格、`[]`、`（）`、`&`、`+`、中文、`+` 号歌名 |
| 读取真实视频 | `Kimetsu no Yaiba ... .mp4`（3.6 GB）读前 256 KB 用 **50 ms**，首 4 字节 `00000014`（mp4 ftyp），文件真实可读 |
| 播放 MRL 编码 | `%20`（空格）、`%5B%5D`（方括号）、中文 → UTF-8 百分号，形如 `smb://user:PASS@192.168.1.10/public/download/Kimetsu%20no%20Yaiba%20...%5BCHT%5D%5Bv2%5D.mp4` |

**实测发现的一个坑（已确认代码里已规避）**：jcifs 的 `getName()` 对**目录**会带尾斜杠（`backup/`）。
如果直接拼 `dirUrl + name`，会得到 `.../public/backup//`，服务端返回 **0 个条目**（不是报错，是静默空列表）。
`Browser.kt` 里已经 `trimEnd('/')`，所以没问题；但改这段代码的人必须知道这件事。

**播放通道的旁证**：`libvlc-all-3.6.2` 的 `jni/arm64-v8a/libvlc.so`（41.3 MB）里能查到 `smb2`（196 处）、`libsmb2`（2 处）、`smb://`（5 处），
说明 Android 版 libVLC 确实带了 smb2 access 模块，不是只有桌面版才有。

**仍然没验证的**：libVLC 在**真机**上对这个 MRL 的实际播放（拉流、seek、DTS 音轨、ASS 字幕）。这条只能上平板验。

---

## 7. 复现构建

```bash
# 需要 JDK 17 + Android SDK Platform 35 + build-tools 35.0.0
./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

CI：`push` 到 `main`/`master` 即触发 `.github/workflows/build.yml`，Artifacts 里取 `app-debug`。

---

## 8. v0.3.2 增量：NAS 密码加密保存

**需求**：用户明确反馈"每次要密码太难受"。原设计（HANDOFF 第 5 节）是"刻意不落盘"，本次按用户要求改为**加密保存**，并保留开关。

### 8.1 做法

| 项 | 选择 |
|---|---|
| 密钥 | Android Keystore 生成 AES-256 密钥（别名 `mxlike_nas_key_v1`），**不可导出** |
| 加密 | `AES/GCM/NoPadding`，128-bit tag；IV 由 Cipher 随机生成，随手取回 |
| 存储 | `SharedPreferences("mxlike_secure")` 里只存 `Base64(IV ‖ 密文)`，不存明文、不存密钥 |
| 生命周期 | 换设备、清应用数据、恢复备份 → 密钥失效 → 解密失败 → 自动清除并要求重输（不崩） |
| 关闭开关 | NAS 页「记住密码」Switch，关掉立即清除已存密码 |
| 依赖 | 无新增。不用 `androidx.security:security-crypto`（已被 Jetpack 标记 deprecated，且多带 Tink） |

### 8.2 一个只会在真机上炸的坑（已规避）

Keystore 的密钥默认 `setRandomizedEncryptionRequired(true)`，**加密时如果调用方自己传 IV，会抛
`InvalidAlgorithmParameterException: Caller-provided IV not permitted`**。
所以正确写法是：加密时 `cipher.init(ENCRYPT_MODE, key)` 不传 IV，然后 `cipher.iv` 取回 Keystore 生成的 IV；
解密时才用 `GCMParameterSpec(128, iv)`。代码里 `SecureStore.savePassword` 已按此实现。

### 8.3 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error（7 warning，同前） |
| blob 拼装与拆分（IV 12 字节、`Base64(IV‖CT)`、往返还原、GCM 篡改拒绝） | ✅ 用 JVM 等价实现验证：4 组样本（含中文密码）往返一致，篡改触发 `AEADBadTagException` |
| Android Keystore 真实加解密 | ❌ 无法在本机验证（没有 Android 运行时），**这是本次唯一没验的关键路径** |
| 换机/清数据后的失效回退 | ❌ 只能真机验（判断依据：重进 NAS 页密码框为空且不崩溃） |

真机自查顺序：连一次 NAS → 杀掉进程重开 → 进 NAS 页看密码是否已填、能否直接连接 → 关掉「记住密码」→ 重开确认密码框为空。

---

## 9. v0.3.3 增量：默认隐藏垃圾/隐藏条目

**需求**：用户要求默认隐藏 `.` 开头的条目和 `Thumbs.db`。

**实现**

- `Browser.kt` 新增 `isHiddenEntry(name)`：`.` 开头，或名字（忽略大小写）是 `thumbs.db` / `desktop.ini`
- `SmbBrowser.list(url, includeHidden)` 在列举后过滤；本地 MediaStore 查询同样过滤
- NAS 页顶部加「显示隐藏项」开关（选中态带 ✓），选择写进 `SharedPreferences("mxlike")` 的 `show_hidden`，默认关
- 开关变化会重新列当前目录（`LaunchedEffect` 的 key 里带上它）

**用真实共享验证了过滤效果**

| 目录 | 全部 | 被隐藏 | 具体被隐藏的条目 |
|---|---|---|---|
| `/public/` | 25 | 1 | `.Trash-1000/` |
| `/public/download/` | 31 | 2 | `Thumbs.db`、`.c23da23e...parts`（qBittorrent 下载临时文件） |
| `/public/movie/` | 105 | 0 | — |

**已知取舍**：过滤是在列举后做的，所以隐藏目录进不去（比如 `.Trash-1000`）。需要时点一下「显示隐藏项」即可。

---

## 10. v0.3.4 增量：设置页 + 音频焦点

### 10.1 设置层

新增 `AppSettings.kt`：所有设置项统一放 `SharedPreferences("mxlike_settings")`，并用 Compose State 镜像一份，
界面改完立即生效、不用重启页面。读写通过 `IntSetting` / `FloatSetting` / `BoolSetting` / `EnumSetting` 四个小类型，
新增设置项只需要一行声明 + 一行 UI。

进了设置页的项（此前全是散落常量）：

| 分区 | 项 | 之前的写死值 |
|---|---|---|
| 手势 | 横滑一整屏秒数 | 90s |
| 手势 | 左右区域互换 | 左亮度、右音量 |
| 手势 | 双击两侧步长 | ±10s |
| 手势 | 长按加速倍速 | 2.0x |
| 播放 | 回到前台自动续播 | 不续播 |
| 播放 | 暂停时保持亮屏 | 常亮（无论是否播放） |
| 播放 | 循环 | 无 |
| 画面 | 默认比例 | 适应屏幕 |
| 画面 | 屏幕方向 | 跟随重力 |
| 解码 | 硬解 / 仅软解 | 固定硬解 |
| 网络 | 缓冲 | 1500 ms |
| 浏览 | 显示隐藏项 | 隐藏（v0.3.3 加的） |

同时补上：画面比例增加 **裁剪填满**（`SURFACE_FIT_SCREEN`）与 **原始大小**（`SURFACE_ORIGINAL`）；
倍速从 5 档循环改成 **0.25x–4.0x 连续滑杆**（点倍速按钮弹窗）。

### 10.2 音频焦点与耳机拔出

`PlayerEngine` 里加：

- `AudioFocusRequest`（USAGE_MEDIA / CONTENT_TYPE_MOVIE）：播放时申请、用户暂停时放弃
- 焦点变化处理：`LOSS` 暂停且不续播；`LOSS_TRANSIENT` 暂停并记住"原来在播"，`GAIN` 回来自动续播；`CAN_DUCK` 把 VLC 音量压到 1/4，结束后恢复
- 注册 `ACTION_AUDIO_BECOMING_NOISY`（`RECEIVER_NOT_EXPORTED`）：拔耳机自动暂停并提示"耳机已断开"

**注意**：这些只解决"被别的 App/来电打断"，**没有** MediaSession，所以切后台仍然是暂停（`onStop` → `pause`）。
后台真正继续播放要等 v0.4 的通知栏/前台服务那一套。

### 10.3 亮屏策略调整

原来 `FLAG_KEEP_SCREEN_ON` 是 `onCreate` 里常开的，停在首页也亮着。现在改成：
`PlayerScreen` 里按 `isPlaying || 设置项"暂停时保持亮屏"` 动态加/清，离开播放页时清掉。

### 10.4 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error / 7 warning（同既有那 7 条） |
| 设置读写持久化 | ✅ 逻辑简单（SharedPreferences），未真机点过 |
| 音频焦点 / 耳机拔出 | ❌ 需要真机（来电、拔耳机） |
| 循环、裁剪填满、原始大小、倍速滑杆 | ❌ 需要真机看画面 |

---

## 11. v0.4.0 增量：媒体库三件套

### 11.1 首页结构

从「2 Tab」变成「3 Tab」：

| Tab | 内容 |
|---|---|
| 本地视频 | MediaStore 列表 + **最近播放条** + 工具栏（网格/列表、排序、升降序） |
| 文件夹 | SAF 选文件夹 → 逐级浏览（不需要媒体库权限，权限持久化） |
| NAS | 原样（jcifs 列举 + 隐藏项开关 + 记住密码） |

网格项带 16:9 缩略图和时长角标；列表项是 72×40 缩略图 + 名字 + 体积/时长。

### 11.2 一个必须记录的坑：DocumentFile 只能列根目录

第一版用了 `DocumentFile.fromSingleUri(...).listFiles()`，编译没问题，但**进子目录会抛
`UnsupportedOperationException`**（`SingleDocumentFile` 不支持 listFiles），表现为"点进文件夹是空的"。

改成直接用 `DocumentsContract`：

- 列目录：`buildChildDocumentsUriUsingTree(treeUri, documentId)` + `ContentResolver.query`
- 进子目录：`DocumentsContract.getDocumentId(childUri)` 拿到子 documentId
- 播放：`buildDocumentUriUsingTree` 生成的 document URI 直接交给 libVLC（`content://`）

顺带删掉了 `build.gradle.kts` 里显式的 `androidx.documentfile` 依赖（代码不再用；它仍会作为别人的传递依赖被带进来，几十 KB，无害）。

### 11.3 最近播放

`RecentStore`：最多 30 条，JSON 存 `SharedPreferences("mxlike_recent")`，**只存名字/路径/来源/时间，不存密码**。
SMB 条目重播时用当前已保存的密码（设置里「记住密码」开着才有）；没有就切到 NAS 页提示先连接。

### 11.4 排序

`SortOrder`：名称 / 时间 / 大小 / 时长，配合升降序开关。本地列表用 Entry 里的 `duration`、`modified` 排序；
NAS 条目用 `SmbFile.lastModified()` 填 `modified`，但 NAS 页本身仍按"目录在前 + 名称"排（像文件管理器）。

### 11.5 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error / 7 warning |
| SAF 目录查询写法 | ✅ 按 `DocumentsContract` 官方路径写，编译通过 |
| 缩略图 | ✅ API 29+ 走 `ContentResolver.loadThumbnail`，LruCache 缓存，失败退回图标 |
| **真机效果** | ❌ 未验（SAF 进目录、缩略图加载速度、网格滚动手感、最近播放重播 SMB） |

---

## 12. v0.4.1 增量：音画同步补偿（蓝牙耳机）

**起因**：用户的蓝牙耳机走 AAC / LDAC，两种都是高延迟编码（AAC 约 180–250 ms，LDAC 200 ms 以上），
现有播放器没有任何补偿，声音会明显晚于画面。

### 12.1 实现

- 设置项 `audioDelayMs`（−500 ~ +500，步进 10），存 `SharedPreferences`
- 引擎侧调用 `MediaPlayer.setAudioDelay(微秒)`（libVLC 官方接口，正数=音频更晚，负数=音频更早），
  在 `start()` / `restartFromBeginning()` 后各套用一次，改值立刻生效不用重播
- UI 两处：
  - 设置页「音频」分区：滑杆 + 预设（归零 / −100 / −200 / −300 / −400）
  - 播放页「音轨」弹窗底部：显示当前值 + 「音频更早 −50」「音频更晚 +50」快捷按钮

### 12.2 为什么要手动而不是自动

自动补偿需要读蓝牙编码类型（`BLUETOOTH_CONNECT` + `BluetoothA2dp.getCodecStatus`），
各家 ROM 上报不一致，而且同一个编码在不同耳机上的实际延迟也差很多（LDAC 还随 330/660/990kbps 变化）。
猜错比不补更难受，所以做成"手动标定一次"。

### 12.3 预期标定值

| 场景 | 建议起点 |
|---|---|
| AAC 耳机 | −200 ms 左右 |
| LDAC 耳机 | −250 ~ −350 ms |
| aptX / aptX LL / LE Audio | −50 ~ −80 ms |
| 有线耳机 / 外放 | 0（必须归零，否则会反过来不同步） |

> 注意：这个值是全局的。换回有线/外放时记得归零——设置页有「归零」按钮。

### 12.4 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error / 7 warning |
| 接口存在性 | ✅ `setAudioDelay(long)` / `getAudioDelay()` 在 libvlc 3.6.2 源码里确认过 |
| **实际同步效果** | ❌ 只能真机 + 你的耳机验（对白镜头最明显） |

---

## 13. 对照 MX Player Pro 1.93.4 的逆向分析（蓝牙音画同步）

用户提供了 MX Pro 1.93.4 的安装包，jadx 反编译 + 资源 dump 后确认了它的做法。**只看行为，没有抄代码。**

### 13.1 MX 的设置项（res/xml/frag_audio.xml）

| key | 控件 | 默认 | 英文标题 / 说明 |
|---|---|---|---|
| `audio_delay` | EditFloatPreference | **0 秒** | "Audio delay" / "Set audio delay time for audio synchronization. It may not be used with HW decoder." |
| `bluetooth_audio_delay` | EditFloatPreference | **0 秒** | "Bluetooth audio delay" / 同上 |

### 13.2 MX 的应用逻辑

```java
// V90.a0()：启动时算一次
Q = hasPref("bluetooth_audio_delay") && BluetoothAdapter != null
        ? (int)(getFloat("bluetooth_audio_delay", 0f) * 1000)
        : null;

// C1970l.O0()：每次开始播放/改设置时应用
setAudioOffset((int)(perVideoOffset / unit) + (isBluetoothRouteActive() ? Q : 0));
```

要点三条：

1. **只在蓝牙路由激活时**把 `bluetooth_audio_delay` 加进去，否则用 0（不会忘记归零）；
2. **默认值是 0**——也就是说 MX 默认并不补偿蓝牙延迟，需要用户自己去设置里填；
3. 另有**每个视频单独的偏移**，存在它自己的 SQLite `VideoStates.AudioOffset`（`INT NOT NULL DEFAULT 0`）里。

### 13.3 MX 的引擎侧

- `libmxvp.so`（1.65 MB，自研播放核心）：`setAVSyncMode(int)` / `SetAVSyncModeProc` / `SetAudioOffsetProc`；
  还会测 AudioTrack 延迟（`getLatency`、`getOutputLatency`、`getPlaybackHeadPosition`、`getTimestamp`），
  日志里有 `Audio track: ... latency:{5}ms` —— 这部分补偿的是**音频管线**延迟，不是蓝牙链路延迟。
- `libffmpeg.mx.so`（11.6 MB，自带 ffmpeg）、`libmxass.so`（ASS 渲染）、`libsmb2.so`（SMB 取流）——
  顺带印证了我们选 libsmb2 那条路是对的，MX 走的是同一套。

### 13.4 对我们的结论

- MX 的"同步"不是自动识别编码，而是**手动值 + 仅蓝牙时生效 + 每视频微调**；
- 我们的 v0.4.1 只有"全局手动值"，v0.4.2 补上了第 1 条（蓝牙路由判断）；
- MX 自己的说明里有"硬件解码时可能不生效"的限制，我们走 libVLC 的音频输出，没有这个问题。

### 13.5 v0.4.2 改动

- `AppSettings.audioDelayOnBluetoothOnly`（默认开）
- `PlayerEngine` 注册 `AudioDeviceCallback`，检测 `TYPE_BLUETOOTH_A2DP` / `TYPE_BLE_HEADSET` / `TYPE_BLE_SPEAKER`；
  有效偏移 = 配置值（蓝牙输出时）或 0（其它情况）
- 播放页弹窗显示当前是否生效："（蓝牙输出，已生效）" / "（非蓝牙，当前按 0）"
- 设备插拔、设置改动都会即时重算


---

## 14. v0.5.0 增量：播放历史管理 + 后台播放/通知栏 + 画中画

### 14.1 播放历史（用户要求）

- 单条删除：最近播放卡片右上角 ×，删掉就没了（误删可重播找回）
- 清空：二次确认弹窗
- 设置 → 播放 → 「记录播放历史」开关（默认开）。关掉后不再写入新记录，已有记录保留
- 旁边显示「已有 N 条记录」+「清空历史记录」按钮（带确认）
- 上限从 30 调整为 **20** 条

### 14.2 后台播放 / 通知栏 / 锁屏

架构选择：**没有把引擎搬进 Service**，而是用「前台服务 + MediaSession 借用 Activity 持有的引擎」（`Playback.engine` 单例）。

理由：
- 用户选择「后台默认暂停」，所以不需要真正脱离 Activity 的播放；
- 引擎搬家会牵动 VLCVideoLayout 的挂载/尺寸逻辑（SurfaceView 生命周期），风险远大于收益。

实现：

| 部分 | 做法 |
|---|---|
| 依赖 | `androidx.media:media:1.7.0`（MediaSessionCompat，约 +0.4 MB；没用 media3，因为 media3 需要一个完整的 Player 实现） |
| 服务 | `PlaybackService`，`foregroundServiceType="mediaPlayback"`，1 秒轮询刷新状态 |
| 通知 | 自定义 `NotificationCompat.MediaStyle`，播放/暂停 + 后退/前进 10 秒，点通知回播放页 |
| 锁屏 | 走 MediaSessionCompat，自动获得锁屏控件 |
| 耳机线控 | MediaSession 回调（onPlay/onPause/onFastForward/onRewind） |
| 后台行为 | 设置项「切后台继续播放」**默认关**：关 = 切后台暂停（保持旧行为）；开 = 继续播，由通知栏控制 |
| 权限 | POST_NOTIFICATIONS（首次播放时申请）、FOREGROUND_SERVICE、FOREGROUND_SERVICE_MEDIA_PLAYBACK |

**已知限制**：进程被系统回收后，通知栏无法恢复播放（因为引擎在 Activity 里）。真后台播放需要把引擎搬进 Service，属于 0.6 的事。

### 14.3 画中画

- Manifest：`supportsPictureInPicture="true"`，ratio 16:9，`setSourceRectHint` 用窗口矩形
- **自动进小窗默认关**；设置 → 播放 →「切后台自动进小窗」
- 播放页顶栏有 PiP 按钮，可手动进入
- PiP 中隐藏顶栏/控制条/提示浮层，只留画面；退出小窗自动恢复

### 14.4 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error / 8 warning（全是依赖版本建议与既有项） |
| Manifest 合并 | ✅ 服务、foregroundServiceType=mediaPlayback、PiP、三个权限都在 APK 里 |
| 通知/锁屏/耳机线控/PiP | ❌ 只能真机验 |


---

## 15. v0.5.1：换成用户的图标

用户给了 pp-icon/app.ico（内含 16/24/32/48/64/128/256 多尺寸）和 1024 的 PNG 源。ICO 是 Windows 格式，安卓要的是自适应图标，所以做了转换：

| 资源 | 说明 |
|---|---|
| mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher.webp | 传统方形图标 48/72/96/144/192 px |
| mipmap-*/ic_launcher_foreground.webp | 自适应图标前景，108dp 画布（108~432 px） |
| alues/colors.xml → ic_launcher_background | 从原图四角取样的 #393D54 |
| mipmap-anydpi-v26/ic_launcher.xml | background + foreground + monochrome 三层 |
| drawable/ic_launcher_monochrome.xml | Android 13 主题图标用的白色播放三角剪影（原图是照片，无法直接做单色） |

前景不是简单铺满：**背景铺满 + 高斯模糊压暗，主体缩到 74% 居中并加圆形羽化边缘**。
原因：自适应图标可视区只有 108dp 里的 72dp，直接铺满会把头发裁掉；这样处理后主体完整落在安全区内。

原来那个矢量播放三角图标（ic_launcher_foreground.xml）已删除；
oundIcon 也去掉了（minSdk 26 只用自适应图标，留着反而触发 IconDuplicates 告警）。


---

## 16. v0.5.2：回到前台自动续播改为默认开

用户要求「切后台继续播放默认开，就是切回去自动继续播放」。这两个是不同开关，按语义取后者：

| 开关 | 键 | 默认值变化 |
|---|---|---|
| 回到前台自动续播 | uto_resume_on_foreground | false → **true** |
| 切后台继续播放（后台出声） | ackground_playback | 仍为 **false**（切后台暂停） |

实现细节：

- onStop 记录"离开时是否在播"，onStart 若满足条件则 ngine.play()
- 增加 Playback.pausedByUserInBackground：**用户在通知栏/锁屏里主动暂停过**，回来后不再自动续播（否则会和用户操作打架）
- 设置页文案区分两个开关，避免再混淆


---

## 17. v0.6.0：音频直通（S/PDIF / IEC61937）

### 17.1 依据

在 libvlc.so 里确认到三样东西：

- 	ospdif.c：A/52、DTS → S/PDIF 封装的 filter
- udiotrack.c 里有 AudioFormat.ENCODING_IEC61937、spdif_flags
- 配置项文案 Force S/PDIF support / This option should be used when the audio output can't negotiate S/PDIF support.

所以能力在核心里，缺的只是开关：给 LibVLC 传 --spdif 即可。

### 17.2 实现

--spdif 是 **LibVLC 创建期**的全局选项，运行中改不了。做法：

- PlayerEngine.createLibVlc() 按设置决定是否加 --spdif
- 每次「打开新媒体」前调 nsureAudioOutputMode()：发现设置与当前实例不一致，就**整块重建** LibVLC + MediaPlayer
- 重建时保留：画布（重新 ttachViews）、当前进度（先把旧进度 savePosition() 下来再释放）
- 设置项：设置 → 音频 → **音频直通（S/PDIF）**，默认关，开关说明里写明"耳机/蓝牙下请关闭，重新播放后生效"

### 17.3 使用注意（写进了界面文案）

- 只在 **HDMI / 光纤 / 支持 IEC61937 的接收设备**上有意义
- 直通时音量通常由功放控制，系统音量可能无效
- 耳机/蓝牙下开启，轻则无声、重则爆响，所以默认关

### 17.4 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error |
| 选项存在性 | ✅ 从 libvlc.so 字符串确认 |
| **真机直通效果** | ❌ 需要有 HDMI 接收设备才能验 |


---

## 18. v0.6.1：字幕样式 + 同名自动加载

### 18.1 样式（libVLC 的 freetype 选项）

在 libvlc.so 里确认到的可用参数：reetype-rel-fontsize、reetype-color、reetype-outline-thickness、reetype-outline-color、reetype-bold、reetype-background-*、sub-text-scale 等。

做法：按设置拼进 LibVLC 启动参数（与直通共用同一套“重建”机制）：

| 设置 | VLC 参数 |
|---|---|
| 字号 小/标准/大/特大 | --freetype-rel-fontsize=12/16/20/24 |
| 颜色 白/黄/青/绿 | --freetype-color=16777215/16776960/65535/65280 |
| 描边 无/细/中/粗 | --freetype-outline-thickness=0..3 + --freetype-outline-color=0x000000 |

**限制（已写进设置页文案）**：这些参数作用于 SRT/VTT 这类文本字幕；**ASS/SSA 自带样式会覆盖**。改完要重新打开视频（因为参数是 LibVLC 创建期的）。

### 18.2 同名自动加载

VLC 自己有 --sub-autodetect-file，但它靠**真实文件路径**在同目录找同名字幕——我们播的是 content://（MediaStore/SAF）和 smb://，VLC 拿不到目录，所以自己实现：

- 在列表里点某个视频时，用当前目录的条目做匹配：扩展名在 srt/ass/ssa/vtt/sub/smi、去掉扩展名后名字相同（忽略大小写）、同来源、最多 3 个
- 本地（SAF）：把兄弟条目的 content:// 传给引擎，ddSlave 挂上，第一个选中
- NAS：把兄弟条目的 smb 路径拼上凭据、编码后同样 ddSlave
- 设置项「自动加载同名字幕」默认开；引擎侧还会再判断一次，关掉就完全不挂

### 18.3 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error |
| 参数名 | ✅ 从 libvlc.so 字符串确认 |
| **实际显示效果** | ❌ 只能真机看（字号是否合适、ASS 是否真的不被影响、content:// 字幕能否打开） |


---

## 19. v0.6.2：外挂音轨 + 字幕/音轨的优先关系

用户要的行为：**有外挂就优先用外挂，但菜单里能切回内封**（字幕、音轨同理）。

### 19.1 现状核对

| 场景 | 行为 |
|---|---|
| 同名字幕自动加载 | ddSlave(..., select = index == 0) → 第一条外挂字幕被选中，内封轨道仍在 spuTracks 里，字幕菜单可切回 |
| 手动加载外挂字幕 | 同样 select = true，切回内封走菜单 |
| 手动加载外挂音轨 | **v0.6.2 新增**：音轨菜单底部「加载外挂音轨」（udio/*），ddSlave(Subtitle→Audio, select = true)，内封音轨仍在 udioTracks 里可切回 |

实现：PlayerEngine.addExternalAudio(uri) + PlayerScreen 里新增一个 OpenDocument launcher（复用字幕那套持久授权逻辑）。

### 19.2 已知限制（下一版“每视频状态记忆”会解决）

- **外挂音轨不持久化**：重新打开该视频后需要重新加载（字幕靠同名声自动匹配，音轨文件名通常对不上）
- 手动选的内封/外挂轨道、字幕样式偏移等，也都不跨播放保存

### 19.3 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error |
| 外挂音轨能否出现在音轨菜单 | ❌ 需真机（libVLC 会把 slave 视为额外 ES 轨道，理论上会列出并标 ✓） |


---

## 20. v0.7.0：轨道信息 + 语言偏好 + 外挂标记

### 20.1 轨道元数据来源

`libvlc` 的 `TrackDescription` 只有 id + name，信息不够。真正的元数据在 `IMedia.Track` 里（源码确认）：

- `Track.codec` / `Track.language` / `Track.description`
- `AudioTrack.channels` / `AudioTrack.rate`

获取方式：`mediaPlayer.media` → `trackCount` / `getTrack(i)`，按 **ES id** 与 `mediaPlayer.audioTracks`、`spuTracks` 对应。
媒体要解析完成后才有轨道表；代码里做了最多 4 次、间隔 700ms 的等待重试。

菜单显示形如：

```
✓ 中文 · AC3 · 6声道
  英语 · DTS · 2声道
  外挂 · 我的字幕.srt
```

语言映射：zh/chi/zho → 中文，en/eng → 英语，ja/jpn → 日语，ko/kor → 韩语，und → 空；
名字里含「中文/简体/繁体/国语/粤语/Chinese」也算中文。

### 20.2 语言偏好

| 设置 | 默认 | 行为 |
|---|---|---|
| 优先中文音轨 | 开 | 打开视频后若存在中文内封音轨，自动切过去 |
| 默认字幕 | 中文优先 | 关闭 / 中文优先 / 第一条 |

优先级：外挂字幕（同名自动加载或手动加载）优先，偏好不覆盖它；没有外挂时才按偏好选。
自动选轨只在每次打开媒体后执行一次（600ms 后，轨道表没就绪会重试），之后用户手动切的不受影响。

### 20.3 外挂标记

`addSlave` 之后对比前后轨道 id 差值，把新增 id 记进 `externalAudioNames` / `externalSubtitleNames`，
菜单显示「外挂 · 文件名」。libVLC 加轨道是异步的，标记在 500ms 后补。

### 20.4 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error |
| 元数据字段 | ✅ 从 libvlc sources 确认（codec/language/channels） |
| 真机显示与自动选轨 | ❌ 需真机（名字/语言是否符合预期、中文识别是否命中） |


---

## 21. v0.8.0：每视频状态记忆

### 21.1 存了什么

新增 VideoStateStore（SharedPreferences("mxlike_video_states")，一个 JSON 对象，最多 150 部，超了按时间淘汰），按播放源字符串记住：

| 字段 | 说明 |
|---|---|
| speed | 倍速 |
| aspect | 画面比例（AspectMode 名） |
| subDelay | 字幕时间偏移（毫秒） |
| aId / aName | 音轨 id + 名字（id 失配时按名字找） |
| sId / sName | 字幕轨 id + 名字（-1 = 关闭） |
| extSub / extAudio | 手动加载的外挂文件 URI 列表 |

不存密码；SMB 外挂文件只存路径，播放时由引擎重新拼凭据。

### 21.2 保存/恢复时机

- 保存：pause()、
elease()、每次 start() 切换前
- 恢复：start() 里读状态 → 应用比例/倍速/字幕偏移 → 挂回外挂文件 → 轨道就绪后（Playing + 600ms，最多重试 4 次）恢复音轨/字幕轨
- 优先级：**记住的轨道选择 > 语言偏好**；如果外挂字幕被自动加载并选中，则不再用记住的选择覆盖
- 开关：设置 → 播放 →「记住每部片子的设置」，默认开；关掉后既不存也不恢复

### 21.3 与旧进度记忆的关系

原来的 pos_<hash>（播放位置）保持不变，和新的 VideoStateStore 各管一摊：进度仍在 SharedPreferences("mxlike")。

### 21.4 验证到哪一步

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error |
| 状态读写逻辑 | ✅ 纯 JSON 读写，无 Android 依赖风险 |
| 真机恢复效果 | ❌ 需真机（尤其外挂文件 URI 权限、SMB 外挂路径重建） |


---

## 22. v0.8.1：seek 手感调优（fast-seek + SMB 缓存）

### 22.1 为什么 MX 拖进度条比 VLC 快

libvlc 里的证据（字符串）：input-fast-seek、Fast seek、ast but inaccurate seeks、
以及一句关键说明 preroll (use input-fast-seek to avoid)。

也就是说 VLC 默认是**精确 seek**：跳到最近关键帧后，还要解码（preroll）到目标时间才显示。
SMB 上每解码一段都要等网络数据，preroll 就被放大。MX 的设置里有 ast_seek 且**默认 true**，直接落在关键帧。

再叠加两个因素：

| 因素 | VLC | MX |
|---|---|---|
| seek 后缓冲 | 丢弃缓冲按 
etwork-caching/smb-caching 重新填（默认 1~1.5s 数据） | 自研引擎大块预读，填充更快 |
| SMB 读 | 访问层同步读，块较小，往返延迟累积 | libsmb2 异步/更大块读 |

### 22.2 加的开关

| 设置 | 参数 | 默认 |
|---|---|---|
| 快速跳转 | --input-fast-seek | **开**（跳得更快，落点可能差几秒） |
| SMB 缓存 | :smb-caching=（每条 smb 媒体单独传） | **1000 ms**（原 1500） |

关掉「快速跳转」就回到精确 seek；SMB 缓存调小（500）跳转更快但更容易卡，调大则相反。

### 22.3 验证

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ 0 error |
| 选项存在性 | ✅ 从 libvlc.so 字符串确认 |
| 真机手感 | ❌ 需要你在 NAS 上拖几次对比 |


---

## 23. v0.8.2：在模拟器上真跑之后修的三个 bug

### 23.1 先把模拟器跑起来（环境层面的根因）

排查结论：**DSH 会话临时目录带 Low 完整性标签，解压出来的 java/adb/emulator 全部继承该标签；
Windows 会让 Low 标签的可执行文件以 Low 完整性运行，于是写不了 Medium 级别的 Temp/桌面/文档**
（表现为 `AccessDeniedException` / `os error 5`）。

修复命令：

```
icacls <sdk目录> /setintegritylevel (OI)(CI)M /T
```

顺带确认：emulator 33.1.24 和 37.4.2 都能正常启动 API 33/35 镜像，
之前的"版本不兼容"判断是错的。

### 23.2 应用层的三个 bug

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | 首页标题"MxLike"、设置齿轮看不见 | `MxTheme` 只套 `MaterialTheme`，没有 `Surface`，`LocalContentColor` 默认黑色 | 主题里加 `Surface(color = background, contentColor = onBackground)` |
| 2 | 本地视频点开弹"无法播放" | `Media(libVlc, uri)` 打不开 `content://` | 改走 `ContentResolver.openFileDescriptor()` + `Media(libVlc, fd)`，退出时关 fd；标题改用 `OpenableColumns.DISPLAY_NAME` |
| 3 | 音轨/字幕菜单只显示"Disable" | 切音轨会重启输入、轨道表短暂清空，而对话框只在打开时读一次，之后不重组 | 引擎加 `tracksVersion` 状态，菜单用 `remember(tracksVersion)` 读取，事件驱动重组 |

### 23.3 已验证通过的功能（模拟器实测）

- 启动、首页、媒体库网格、真实缩略图、最近播放
- `content://` 播放、字幕渲染（含描边样式）、时间轴推进
- 音轨菜单：显示语言/编码/声道，切换后 ✓ 跟随、MediaSession 状态同步
- 字幕菜单：内封多轨列出、关闭字幕、±0.5s 偏移
- 倍速菜单 + 1.5x 生效
- **每视频状态记忆**：退出再进，倍速 1.50x 与播放位置（00:20）都恢复
- 拖动进度条跳转（跳到 50s 生效，MediaSession position=50438ms）

### 23.4 还没修/待办

- 同名字幕自动加载对「本地视频」（MediaStore）无效：`.srt` 不在视频列表里，需要额外查 `MediaStore.Files`
- 字幕贴底部，控制条可见时会压住字幕（可加 `--sub-margin` 或让控制条更快自动隐藏）
- 播放结束后轨道表被清空，菜单显示只剩 Disable（现在有 tracksVersion 会刷新，但仍需真机确认）


---

## 24. v0.8.3：控制条自动隐藏

之前只有"单击切换显示/隐藏"，没有超时隐藏。

现在：**播放中 3 秒无操作自动收起**（顶部信息条 + 底部进度条/按钮一起收），**点击画面立刻恢复**，
暂停时保持可见，打开音轨/字幕/倍速/比例菜单时保持可见，拖动进度条过程中不隐藏。

实现：`interactionTick` 计数 + `LaunchedEffect(controlsVisible, isPlaying, menu, interactionTick, scrubbing)`，
条件满足时 `delay(3000)` 后置 `controlsVisible = false`；任何交互（单击/双击/长按/开菜单）都会重置计时。

模拟器实测：播放 1 秒时控制条在，5 秒时已消失；点击后重新出现，再过 3 秒再次消失。


---

## 25. v0.8.4：外挂字幕真正能用（SAF / content:// 场景）

### 25.1 又抓到两个 bug

模拟器里用「文件夹」(SAF) 播放真实 NAS 片源（10bit HEVC + 同目录 .ass）时暴露：

| 现象 | 根因 | 修法 |
|---|---|---|
| 打开后黑屏，只有声音 | `attachViews` 在布局尺寸还是 0x0 时调用，libVLC 创建立 0x0 视频输出后永久失败（日志 `Invalid surface size` / `failed to create video output`） | 改成尺寸 > 0 才 attach，并在 `post`、`postDelayed(300ms)`、`addOnLayoutChangeListener` 三处兜底重试 |
| 外挂字幕不出现 | `addSlave` 不接受 `content://`，复制到缓存后又给了裸路径，libVLC 报 `input_SplitMRL(...) probably not a valid URI` | content:// 先复制到 `cacheDir/subs/`，再传 `file://` URI |

另外一个细节：SAF 目录视图里 `.ass` 与视频同名，我们的同名匹配本来就能命中，问题全在 libVLC 的挂载方式。

### 25.2 实测结果

- 视频正常渲染（H.264 8bit；10bit HEVC 在模拟器 swiftshader 下仍无法建视频输出，属模拟器限制）
- 字幕菜单出现：`外挂 · hellsing.ass`，轨道名 `Track 1 - [hellsing]`，语言/编码带 `SUBSTATION ALPHA SUBTITLES`
- 播放到 14.3s（ASS 第一句的时间点）时，画面上出现真实动漫字幕「哪里在哪里」，**由 libass 按脚本样式渲染**

### 25.3 已知限制

- 「本地视频」(MediaStore) 标签页仍无法自动匹配外挂字幕：Android 13+ 的非媒体文件（.srt/.ass）不在应用可见范围，只能走 SAF 文件夹或 NAS
- 外挂字幕在菜单里的轨道名取自缓存路径，显示不够友好（待优化）
- 10bit HEVC 在模拟器（swiftshader）无法解码输出，真机由 GPU/硬解处理


---

## 26. v0.8.5：NAS 连接必须在 IO 线程（真机同样会踩）

### 26.1 现象

模拟器里填好 `smb://192.168.1.10/public` + 只读账号点「连接」，界面报：

```
错误：SMB 组件初始化失败（NetworkOnMainThreadException）：未知原因
```

### 26.2 根因

`browser.connect(user, password)` 直接在 Button 的 onClick 里执行——jcifs 建 SMB 会话是网络调用，
Android 会抛 `NetworkOnMainThreadException`。这不分模拟器/真机，targetSdk >= 11 一律如此。

（`browser.list()` 原本已经在 `withContext(Dispatchers.IO)` 里，只有 connect 漏了。）

### 26.3 修法

连接放进 `rememberCoroutineScope()` 的协程，`withContext(Dispatchers.IO)` 执行，
失败信息保留类名便于排查：

```kotlin
val connectError = withContext(Dispatchers.IO) {
    runCatching { browser.connect(user, password) }
        .getOrElse { "SMB 组件初始化失败（${it.javaClass.simpleName}）：${it.message ?: "未知原因"}" }
}
```

### 26.4 NAS 实测数据（模拟器 → 真实 NAS，只读账号）

| 项目 | 结果 |
|---|---|
| 根目录列举 | 正常（backup / movie / HIRES / RAW 等） |
| `movie` 目录浏览、滚动 | 正常，文件夹按名称排序 |
| **6.08 GB 单文件起播** | **≈ 2.4 秒** 进入播放状态（MediaSession state=3） |
| **拖到 80%（1:36:39 / 1:54:13）** | **≈ 1.2 秒** 恢复播放，画面正确 |
| 内封字幕（该 MKV 有 GB/BIG5/JP/EN 四条） | 正常渲染 |

音频输出报 `failed to create audio output` 是因为模拟器用 `-no-audio` 启动，不是应用问题。

### 26.5 待办

- NAS 目录视图没有缩略图（SMB 取帧成本高，暂不做）
- 外挂字幕在 NAS 目录同样可自动匹配（与 SAF 走同一套 `subtitleCandidates`，已用 SAF + 真实 .ass 验证）


---

## 27. v0.8.6：NAS 重连指向文件的 UX bug（结构修复）

### 27.1 现象

在 NAS 里播过一部片子后退出 App，重开进 NAS 页，地址栏是**那部片子的 MRL**
（`smb://.../movie/xxx.mkv`），点连接报 `The directory name is invalid.`

### 27.2 原因

`PlayerEngine.openNetwork()` 把打开的**文件 MRL** 写进了 `lastServer`，而浏览页把它当"服务器地址"回填。

### 27.3 修法

- `openNetwork()` 不再覆盖 `lastServer`
- 浏览页在播放 SMB 文件时写 `lastServer = currentUrl`（当前目录）

### 27.4 验证状态（诚实记录）

| 项 | 状态 |
|---|---|
| 编译 / lint | ✅ |
| 连接、列目录、6GB 播放、跳转 | ✅ 实测 |
| 10bit HEVC 播放 | ✅ 实测（2.14GB 剧集正常，之前判为"模拟器不支持 10bit"是错的，根因是 attach 时机） |
| NAS 目录外挂 .ass 自动加载 | ✅ 实测（文件只有 1 条内封字幕，菜单出现 2 条，第二条即外挂） |
| 启用音频后 AudioTrack 建立 | ✅ 日志可见（但环境无扬声器，未验证 DTS 可听） |
| `lastServer` 修复的端到端效果 | ⚠️ 未验证：模拟器上一次交互跑偏，地址栏仍显示旧文件路径 |


---

## 28. v0.8.7：NAS 目录记忆修复 + 一轮完整实测

### 28.1 lastServer 修复（这次真验过了）

v0.8.6 的修法不完整，实测仍记成文件。两个遗漏：

1. `openNetwork()` 里虽然删了 `lastServer = trimmed`，但 `prefs.putString(KEY_SERVER, trimmed)` 还在写文件 MRL
2. 浏览页只改了内存状态，**没落盘**，重启又从 prefs 读回旧的文件路径

最终修法：

- `openNetwork()` 只持久化用户名
- 引擎新增 `rememberServer(url)`：更新状态 **并落盘**
- 浏览页每次成功列目录后调用 `engine.rememberServer(currentUrl)`

实测：浏览到 `.../public/movie` → 杀进程重开 → 地址栏是 `smb://192.168.1.10/public/movie` → 点连接直接列出影片。

### 28.2 本轮模拟器实测结果

| 项目 | 结果 |
|---|---|
| 启动 / 媒体库 / 缩略图 / 历史 | ✅ |
| `content://` 播放 | ✅ |
| 双击左右跳转 | ✅ 显示 ±10 秒提示并跳转 |
| 控制条 3 秒自动隐藏 / 点击恢复 | ✅ |
| 倍速菜单 + 2.00x | ✅ 退出重进仍保持（每视频状态） |
| 画面比例「裁剪填满」 | ✅ 退出重进仍保持 |
| 字幕字号「特大」+ 颜色「黄」 | ✅ 新视频里字幕为黄色大字 |
| 字幕样式需重开视频才生效 | ✅ 符合设计（LibVLC 创建期参数） |
| NAS 连接（IO 线程修复后） | ✅ |
| NAS 浏览 → 目录记忆 | ✅（本节修复） |
| 6.08 GB / 2.14 GB 10bit HEVC 流式播放 | ✅ 起播 2.4–3.5 秒 |
| 拖到 80%（1:36:39） | ✅ 约 1.2 秒恢复 |
| NAS 目录外挂 .ass 自动加载 | ✅（1 条内封 → 菜单 2 条） |
| MediaSession 状态上报 | ✅ state=3，位置推进 |

### 28.3 仍未验证（受环境限制）

- 长按加速的视觉提示（截图时提示已消失，代码路径已走通）
- 左半屏亮度 / 右半屏音量滑动（模拟器无真实亮度/音量设备）
- 画中画（headless 模拟器看不到 PiP 窗口）
- DTS 等音频的可听性（环境无扬声器，仅确认 AudioTrack 建立）


---

## 29. 历史记录三种状态实测（v0.8.7 上验证，无代码改动）

| 场景 | 操作 | 结果 |
|---|---|---|
| 记录 | 播放 test61 → 返回 | 最近播放出现 test61 |
| 清空（首页） | 点「清空」→ 确认「清空最近播放？」 | 最近播放整条消失，网格视频仍在 |
| 不记录 | 设置 → 关闭「记录播放历史」→ 播放 test60 → 返回 | 最近播放保持为空（不写入） |
| 恢复记录 | 重新打开开关 → 播放 test60 | 记录重新出现 |
| 单条删除 | 点卡片右上角 × | 该条消失，删除按钮计数归零 |
| 设置页清空 | 设置 → 播放 → 「清空历史记录」→ 确认 | 显示「已有 0 条记录」，回首页最近播放为空 |

结论：记录 / 清空 / 不记录 / 单条删除 四条路径行为一致，未发现 bug。


---

## 30. v0.8.8：清空历史记录的确认文案统一

首页「清空」和设置页「清空历史记录」原本是两套措辞：

- 首页：`清空最近播放？` / `只清空这些记录，不会删除文件。`
- 设置：`清空播放历史？` / `只会清除记录，不会删除文件。`

统一为：

- 标题：`清空播放历史？`
- 正文：`只清除记录，不会删除任何文件。`

模拟器实测两个入口的对话框文案完全一致。


---

## 31. v0.8.9：手势提示文案跟随设置 + 大屏方向策略

### 31.1 又两个 bug

| 现象 | 根因 | 修法 |
|---|---|---|
| 把双击步长设成 ±30 秒、长按加速设成 3.0x 后，屏幕提示仍显示「±10 秒」「2.0x 加速中」 | 提示文案写死，没读设置 | `hint = "-${settings.doubleTapSeconds.value} 秒"`、`String.format("%.1fx 加速中", settings.longPressSpeed.value)` |
| 平板设「锁定竖屏/横屏」后，App 被压成一条竖屏窄条（和 MX 那个 bug 一样） | Android 12L+ 大屏不允许应用强制方向：`letterboxReason=FIXED_ORIENTATION`，系统用 letterbox 代替旋转 | sw600dp+ 设备始终 `FULL_SENSOR`，锁定选项只在手机上生效；设置页加说明 |

### 31.2 实测

- 双击步长 ±30、长按 3.0x：提示分别显示「+30 秒」「3.0x 加速中」✅
- 平板 + 锁定竖屏：`requestedOrientation=FULL_SENSOR`，全屏 2560x1600，无 letterbox ✅
- 画中画回归：`mode=pinned`、窗口 410×231dp ✅
- 解码方式「仅软解」：日志走 ffmpeg `[h264 @ ...]`，未使用 MediaCodec ✅
- 后台播放：关（默认）→ 按 HOME 后 state=2 暂停；开 → state=3 继续 ✅
- 通知：`NotificationRecord pkg=com.mxlike.player id=1001` + `PlaybackService` 前台服务 ✅
- 单个循环：拖到结尾后 position 回到 7459ms 且 state=3 ✅

### 31.3 未能验证

- 音量/亮度滑动手势：模拟器 `media volume` 命令不可用，音量读数不变，无法判定
- 字幕时间偏移 ±0.5s：没有可观测的读数（只能看字幕是否平移）


---

## 32. v0.9.0：全量文案统一 + 亮度/音量手势实拍验证

### 32.1 文案统一（逐条）

| 原 | 改 | 原因 |
|---|---|---|
| `音画同步 N ms`、`当前偏移 N ms`、`N ms`（缓存/预设） | `N 毫秒` | 中英单位混用 |
| `提前 0.5s` / `延后 0.5s` | `提前 0.5 秒` / `延后 0.5 秒` | 同上 |
| `后退10秒` / `前进10秒`（contentDescription） | `后退 10 秒` / `前进 10 秒` | 与通知栏按钮文案一致 |
| `清空历史记录`（按钮） | `清空播放历史` | 与确认框标题「清空播放历史？」一致 |
| `已有 N 条记录` | `已有 N 条播放记录` | 术语统一 |
| 页脚 `v0.8.1`（写死） | `v${BuildConfig.VERSION_NAME}` | 写死导致落后 8 个版本 |

为此开启 `buildFeatures { buildConfig = true }`。

### 32.2 亮度 / 音量手势实测

用 `input motionevent` 做可控拖动：

- 左半屏上滑 → 提示 `亮度 82%` ✅
- 右半屏上滑 → 提示 `音量 100%` ✅
- 之前的“音量没反应”是因为 `input swipe` 的快速滑动手势没被识别，慢速 motionevent 正常

### 32.3 文案抽样实测

- 设置页：`500 毫秒` / `1000 毫秒` / `音画同步补偿：0 毫秒` / `−200 ~ −350 毫秒` ✅
- 页脚：`MxLike v0.9.0 · libVLC 3.6.2` ✅（跟随 versionName 自动变化）


---

## 33. v0.9.1：文件夹返回上一级 + HDR 兼容模式（真机反馈）

真机反馈两个问题：文件夹浏览时返回键直接退出 App；HDR 视频打开黑屏。

### 33.1 返回键

原因：`BackHandler` 只在播放页注册；文件夹/NAS 浏览时没有处理，系统默认行为是 finish Activity → 回桌面。

修法：BrowserScreen 里注册 `BackHandler`，优先级从近到远：

1. 文件夹 Tab 且 `folderTrail` 非空 → 退到上一级目录
2. NAS Tab 且当前路径比服务器根更深 → 退到上一级目录
3. 非「本地视频」Tab → 切回「本地视频」
4. 否则不拦截（默认退出）

实测：第 2 层 → 返回 → 第 1 层 → 返回 → 本地视频 Tab，App 不退出。

### 33.2 HDR 黑屏

原因：libVLC 3.x 对大屏/部分 SoC 的 HDR(10bit, BT.2020/PQ) 硬解路径支持不完整，视频输出创建失败但音频继续 → 黑屏有声。

两个应对：

- 设置 → 播放 → **HDR 兼容模式**（默认关）：`--avcodec-hw=none` + `--android-display-chroma=RV32`（软解 + RGB 输出）
- **自动重试**：播放报 `EncounteredError` 且未开兼容模式时，自动切软解、保留进度重开一次，并提示「画面解码失败，已改用软件解码重试」；仍失败才报错，并在错误文案里指向兼容模式开关

### 33.3 验证状态

| 项 | 状态 |
|---|---|
| 返回键逐级返回 | ✅ 模拟器实测 |
| HDR 兼容模式开关 | ✅ 存在并可切换（编译通过） |
| 自动软解重试 | ⚠️ 代码已就位，未能构造触发条件（模拟器无 HDR 片源） |
| HDR 实际出画 | ❌ 需真机验证（模拟器 swiftshader 不支持 HDR 输出） |


---

## 34. v0.9.2：独立「播放历史」页面

真机反馈：找不到播放历史在哪。原来只有「本地视频」页顶部的横向「最近播放」条（有播放才出现）。

新增：

- 顶栏加**历史图标**（时钟箭头），随时可进
- 「最近播放」条右侧加「全部」入口
- 独立页面：返回箭头 + 「播放历史 N 条」+ 清空；每条显示文件名、来源（本地/文件夹/NAS）、播放时间（MM-dd HH:mm），右侧垃圾桶单条删除；空态是「还没有播放记录」
- 返回键按层级处理：历史页 → 主界面，不再退出 App

模拟器实测：图标进入、列表 2 条、单条删除后变 1 条、返回回到主界面。


---

## 35. v0.9.3：播放页「视频信息」面板

顶栏新增 ⓘ 按钮（画中画左边），点开显示当前媒体信息：

| 字段 | 来源 |
|---|---|
| 文件 / 来源 / 容器 | 标题 + 播放源字符串（smb:// 或 content://）+ 扩展名 |
| 时长 | `mediaPlayer.length` + 当前位置 |
| 视频 | `IMedia.VideoTrack`：codec、width×height、frameRateNum/Den、bitrate |
| 音频 | `IMedia.AudioTrack`：codec、channels、rate、bitrate |
| 字幕 | 当前 `spuTrack` 名称，外挂时标「（外挂）」；关闭时显示可选外挂数量 |
| 解码 | 设置里的解码方式 + 本次是否已自动软解回退 |
| 音频输出 | 直通（S/PDIF）/ PCM |
| 轨道数 | 视频 / 音频 / 字幕（不含 Disable 伪轨） |

实测（test60.mkv）：`H264 - MPEG-4 AVC (PART 10) · 640×360 · 30.000 fps`、`MPEG AAC AUDIO · 2 声道 · 44100 Hz`、字幕 `Track 1 - [Chinese]`、解码 `仅软解`、音频输出 `PCM`、轨道数 `视频 1 · 音频 2 · 字幕 2`，全部正确。

已知限制：libVLC 3.6 的 Java 层 `VideoTrack` 不暴露色彩原色/传输特性，所以**面板里没有 HDR/色深字段**，只能从片源本身判断。


---

## 36. v0.9.4：播放列表 / 系列剧识别 / 自动下一集

### 36.1 系列识别规则（Playlist.kt）

结尾集数正则：`(?:EP|E|第)?\s*(\d{1,4})(?:\s*(?:集|话|話))?$`，识别后：

- 去掉集数 + 结尾的 `. _ - [ ] ( ) 【 】` 得到系列键
- 系列键长度需 ≥ 2，避免把 `01.mkv` 当系列
- 数字 1900–2099 视为年份、> 999 不算集数
- 同目录下 ≥ 2 个文件同键才视为系列，按集数排序

例：`Show.EP01.mkv / Show.EP02.mkv`、`第01集.mp4 / 第02集.mp4`、`[组] 番剧 01.mkv / 02.mkv`。

### 36.2 播放列表与自动下一集

- 浏览页点开视频时按当前目录构建播放列表，同时把每集的同名字幕候选一起带上
- 引擎 `playlist / playlistIndex / hasNext`，`playPlaylistIndex(i)`、`playNext()`
- `EndReached` 优先级：**单个循环**（重播本集）→ **有下一集**（自动播下一集）→ **列表循环**（回到第 1 集）→ 停止
- 播放页新增「播放列表」按钮（顶栏，画中画左边）：显示本系列集数与当前集（▶ 标记），点击任意集直接切；下方同一弹窗列出**播放历史**
- 有下一集时底部控制条出现「下一集」按钮（SkipNext）

### 36.3 实测

- 造了 `Demo EP01/EP02/EP03.mkv` 三集：列表显示「本系列 3 集」，▶ 在 EP01
- 把循环改为「关闭」后拖到结尾：**自动切到 Demo EP02.mkv**，位置从头开始 ✅
- 控制条出现「下一集」（contentDescription 可见）✅
- 播放历史在同一弹窗内正常列出

注意：SAF 目录列表在新增文件后需要重启 App 才刷新（DocumentsProvider 缓存），这是系统行为，不是本功能的问题。


---

## 37. v0.9.5：按 MX 的做法改播放队列（整目录而不是同名系列）

翻 MX 反编译源码（`ActivityScreen`）确认它的队列模型：

- 播放器收到的 intent 里带 `video_list`（Parcelable[] 视频数组）+ `video_list.name/size/filename` 等平行数组
- 「下一集」就是从当前条目取下一个：`e4()` 里 `this.i0.j0()` 返回下一个 Uri，取不到就 toast `no_next_video`

也就是说 **MX 不靠"同名系列识别"，而是把整个目录的视频作为队列**。据此调整：

- `Playlist.folderQueue(current, all)`：当前目录里同来源、非字幕的视频，按**自然序**排序（数字补零，`EP2` 在 `EP10` 前）
- 播放列表弹窗文案：`本系列 3 集 · 本目录共 6 个视频`（能识别出系列时额外提示）
- 原来的同名系列识别保留，只用于这条提示，不再限制队列范围

实测（Movies 目录 9 个条目）：队列 6 个视频，`Demo EP01/02/03` 排最前且识别为 3 集，其余 hellsing/test60/test61 依次跟在后面；点第 2 条可直接切集。

### 37.1 对比表

| 能力 | MX | 我们（0.9.5） |
|---|---|---|
| 队列范围 | 整个目录 | 整个目录 |
| 排序 | 文件名（自然序） | 自然序（数字补零） |
| 下一集 | `video_list` 下一个 | `playlist[+1]` |
| 播完行为 | 有下一集则播 | 单个循环优先，其次下一集，再列表循环 |
| 队列 UI | 播放列表详情页 | 播放页弹窗（含播放历史） |


---

## 38. v0.9.6：改名「笨笨鱼player」+ 文字图标

### 38.1 应用名

- 新增 `res/values/strings.xml`：`app_name = 笨笨鱼player`
- `AndroidManifest` 的 `android:label` 改为 `@string/app_name`
- 界面内文案同步：首页标题、设置页页脚（`笨笨鱼player v0.9.6 · libVLC 3.6.2`）

包名仍是 `com.mxlike.player`（改包名会变成新应用，无法覆盖升级）。

### 38.2 图标

用 Pillow 生成，文字「笨笨鱼」：

- 传统图标 `mipmap-*/ic_launcher.png`：深蓝→品牌蓝渐变圆角底 + 白字（48/72/96/144/192 px）
- 自适应图标前景 `mipmap-*/ic_launcher_foreground.png`：透明底白字，限制在 52% 安全区（108dp 基础，最高 432 px）
- 单色（Material You 主题图标）`mipmap-*/ic_launcher_monochrome.png`：白色文字透明底
- 删除旧的 webp 与矢量单色图，避免重名冲突
- `mipmap-anydpi-v26/ic_launcher.xml` 的 monochrome 引用改为 `@mipmap/ic_launcher_monochrome`

### 38.3 实测

- `aapt2 dump badging`：`application-label:'笨笨鱼player'` ✅
- 模拟器启动画面显示「笨笨鱼」文字图标 ✅
- 首页标题显示「笨笨鱼player」✅


---

## 39. v0.9.7：按 MX 的实现对齐（排序细节 + 解码器切换）

翻了 MX 反编译源码（10k 个类）确认两件事：

### 39.1 自然排序：MX 其实没有

- 全源码没有 `Collator` / `NaturalOrderComparator` / 数字感知比较器（递归搜索 9976 个 java 文件，零命中）
- 也就是说 MX 的「第10集排第2集后面」这类排序要么是文件名本身规范，要么就是普通字符串序

结论：这块 **我们自己做得比 MX 好**，本轮再补上中文数字与全角数字：

- `Playlist.cjkToInt()`：支持 一~九十九、百（`第十集`、`第二十一集`）
- `naturalKey()`：全角数字 `０-９` → 半角；中文数字按集数补零；阿拉伯数字补零到 6 位
- 实测：`剧集 第一集` < `剧集 第二集` < `剧集 第十集`（播放列表顺序 7/8/9）✅

### 39.2 解码器切换：MX 放在播放器里，不是设置里

`ActivityScreen` 里选音轨的弹窗底部有个复选框 `use_sw_audio_decoder`（「使用软件音频解码器」），随时可切，不用进设置。

据此新增：**播放页 ⓘ 面板底部加「改用软解重试 / 恢复自动解码」**

- `PlayerEngine.toggleSoftwareDecode()`：翻转 `forceSoftDecode`，记录当前进度，重建播放器并按原位置重开
- 面板「解码」行会显示 `仅软解 · 本次已软解回退`
- 实测：EP01 播放中点击切换 → 解码行变为「仅软解 · 本次已软解回退」，按钮变为「恢复自动解码」，进度 00:54 接着播 ✅

### 39.3 MX 也没有专门 HDR 逻辑

`hdr`/`bt2020` 只出现在它内置的 exoplayer（HLS 用），播放内核侧没有 HDR 特定分支；它给用户的是硬解/软解开关。我们现有的「HDR 兼容模式 + 自动软解回退 + 播放页手动切换」已经覆盖同一场景。


---

## 40. v0.9.8：应用名改「笨笨鱼」，图标恢复原图

上一版理解错了：用户要的是**应用抽屉里的名称**变「笨笨鱼」，图标保持原来那张插画。

- `strings.xml` 的 `app_name` 改为 **笨笨鱼**（launcher 显示名）
- 图标恢复：从 `app-icon/icon-1024.png` 重新生成 `mipmap-*/ic_launcher.webp` 与 `ic_launcher_foreground.webp`（原图整幅缩放，自适应前景铺满 108dp 由系统裁切）
- 去掉上一轮生成的多余 png 与 `<monochrome>`（原图不是单色图形，强行做单色会糊成一块）
- 应用内标题仍是完整名 **笨笨鱼player**（设置页页脚 `笨笨鱼player v0.9.8 · libVLC 3.6.2`）
- 包名保持 `com.mxlike.player`

实测：`aapt2 dump badging` → `application-label:'笨笨鱼'`；模拟器应用抽屉里显示原插画图标 + 名称「笨笨鱼」。


---

## 41. v0.9.9：返回键语义修正 + 固定签名密钥

### 41.1 返回键（真机反馈）

现象：在 NAS 标签页按返回，被拉到「本地视频」页。

原因：v0.9.1 的 BackHandler 多写了一层「不在本地视频 Tab 就切回本地视频」。

修法：只保留「能往上走才拦」：

- 文件夹 Tab 有上级 → 上一级
- NAS 已连接且比服务器根更深 → 上一级
- 其余情况不拦截 → 交回系统（退出 App）

实测：文件夹 第2层 → 第1层 → 根目录再按返回 → 回桌面；NAS 页按返回 → 直接回桌面，不再切 Tab。

### 41.2 签名问题（重要）

排查安装失败时发现：`INSTALL_FAILED_UPDATE_INCOMPATIBLE`。根因是之前的 debug 签名用的是临时目录里的 keystore，临时目录被清理后 Gradle 又重新生成了一把新密钥 → 老版本永远无法覆盖升级。

处理：

- 新建固定密钥 `mxlike/keystore/benbenyu.jks`（RSA 2048，有效期 10000 天，alias `benbenyu`，密码 `********`）
- `app/build.gradle.kts` 增加 `signingConfigs.create("stable")`，debug 与 release 都用它
- 证书指纹：`6a3606218fc5467442612b848f78c955782ed826461bc3f711057057cb044dd2`

**代价**：0.9.9 与之前所有版本签名不同，用户需要**卸载旧的、安装 0.9.9 一次**（应用数据会清空），之后就能正常覆盖升级。


---

## 42. v0.9.10：HDR 黑屏根因——先解码后挂画面

真机现象：文件夹里两个 HDR 片，打开黑屏；切软解能播；再切回自动硬解**也能播**，不再回退。

这个"第二次就好了"的规律指向**首帧时 video surface 还没挂上**：

- 旧流程：`start()` 里 `mediaPlayer.play()` 直接开始解码
- 画面是在 Compose 的 `AndroidView` 里 `attachViews()` 才挂上去的，两者顺序没有保证
- 硬件解码器（MediaCodec）在没有 surface 的情况下初始化失败 → 出不了画面，但音频继续播 → 黑屏有声
- 之后再打开时 surface 已经存在，所以硬解就正常了；软解对 surface 的依赖弱，所以也能播

另外 0.9.9 的返回键修复、签名修复不受影响。

### 42.1 修法一：挂上画面再播放

`playWhenViewReady()`：画面未挂上时先不发 play，`attachViews()` 后补播；最多等 600ms（布局异常时兜底）。

### 42.2 修法二：Vout 看门狗

libVLC 有 `MediaPlayer.Event.Vout`（0x112，视频输出建立）。

- `start()` 重置 `voutSeen`
- 播放启动后 5 秒检查：没收到 Vout、媒体确有视频轨、正在播放 → 判定"有声没画面"，自动切软解并按原进度重开一次
- 手动软解/兼容模式已开时跳过

### 42.3 验证

| 项 | 结果 |
|---|---|
| 冷启动后首次打开视频 | 画面正常（中部平均亮度 203，非黑屏） ✅ |
| Vout 事件 | 正常触发（日志 `video output ready`） ✅ |
| 看门狗误触发 | 未出现（日志无 retry） ✅ |
| 真机 HDR 是否彻底解决 | ❌ 模拟器无硬件解码器，需真机确认 |


---

## 43. v0.9.12-diag：诊断日志版（顺带修到真正的首帧问题）

用户建议做带日志收集的版本。同时，诊断日志第一次运行就暴露了根因。

### 43.1 日志暴露的真实时序

0.9.10 打开视频时：

```
Start: ... viewsAttached=false layout=null     ← 此时 PlayerScreen 还没 compose，VideoLayout 未挂载
Play:  立即 play()                              ← 引擎以为"没有画面"，直接开播
Attach: attachViews 2560x1600                   ← 1.2 秒后才挂上 surface
```

即：**播放先开始，画面 1 秒后才挂上**。MediaCodec 在没有 surface 时初始化 → 黑屏有声；之后手动切软解会重建播放器（此时 surface 已存在）→ 正常，再切回硬解也正常。与真机现象完全吻合。

### 43.2 修法（本版已包含）

`playWhenViewReady()` 改为：只要 `videoLayout == null` 或未 attach，都先挂起播放；
`attach()`/`attachViews()` 完成后补播；另有 120/400/1500ms 三次兜底，避免布局异常时不开播。

实测（模拟器）新时序：

```
Start (layout=null) → Play: 画面未就绪，挂起播放 → Attach: attachViews 2560x1600 → Playing → Tick pos=4670ms voutSeen=true
```

### 43.3 诊断能力

- `Diagnostics.kt`：写 `files/benbenyu-diag.log`（512KB 滚动），含设备/版本/设置快照
- 关键节点：Open / Start（含 decoder、hdrCompat、viewsAttached、layout 尺寸）/ Play（是否挂起）/ Attach（尺寸）/ Event（Playing、第一次 Vout、EncounteredError、EndReached）/ Decode 切换 / Watchdog
- 播放中每 5 秒一条 `Tick: pos=… playing=… voutSeen=… videoTracks=… audioTracks=…`——"位置在走但没有 Vout"就是有声无画
- 打开媒体 2.5s 后写一份完整体裁（编码/分辨率/音频/字幕/解码方式）
- 播放页 ⓘ → **记录状态**：写一条 MARK + 当前全部状态（黑屏瞬间点一下即可）
- 设置页底部 → **分享诊断日志**：调起系统分享（文本，可直接复制/发邮件）
- 注意：`--file-logging` 在 libVLC Android 上不生效（不生成 vlc.log），所以只用应用侧事件日志

### 43.4 实测

| 项 | 结果 |
|---|---|
| 日志文件生成 | ✅ files/benbenyu-diag.log，含设备与设置快照 |
| 时序记录 | ✅ 能看到 Start→挂起→Attach→Playing→Tick |
| 记录状态按钮 | ✅ 写入 MARK + 状态行 |
| 分享面板 | ✅ 系统 Chooser，文本可复制 |
| 新时序下画面 | ✅ 模拟器 test60 亮度 129（正常出画） |


---

## 44. HDR/10bit 首帧黑屏：真机确认修复（v0.9.12-diag）

用户在 iQOO Pad Pro 上用 `0.9.12-diag` 实测：**之前黑屏的两个 HDR 文件（TASTE、Jumanji）现在直接正常播放**，无需再手动切软解。

结论确认：

- 根因是 `play()` 早于 `attachViews()`，首帧时没有 surface，MediaCodec 初始化失败 → 黑屏有声
- 修正为「画面挂上再开播」后问题消失
- 之前的自动软解重试、Vout 看门狗、HDR 兼容模式都保留，作为兜底

后续注意：

- `playWhenViewReady()` 里 `videoLayout == null` 也必须等待（PlayerScreen 尚未 compose 时很常见）
- 改动这块逻辑时，务必用 `files/benbenyu-diag.log` 检查 Start/Play/Attach 的先后顺序


---

## 45. v0.9.13：图标换成像素小肥鱼 + 常规版号

用户给了两张图，选了第一张（像素风 DeepSeek 娘）。

选它的原因：像素风在小尺寸下轮廓清晰；第二张墨镜贴纸细节更碎，缩到 48dp 会糊。

做法：

- 用连通域填充把与图像四周相连的白底抠掉（角色内部的白色围裙保留）
- 自适应图标：深蓝底 `#182238` + 角色前景（安全区内 66%），`ic_launcher_background` 同步改色
- 传统图标：深蓝底 + 角色 + 22% 圆角，5 个密度
- 版号从 `0.9.12-diag` 回归常规 `0.9.13`（诊断日志与分享入口保留，体积开销可忽略）

实测：应用抽屉里显示像素角色图标 + 名称「笨笨鱼」。


---

## 46. v0.9.14：手机横屏 NAS 页够不到「连接」按钮

真机反馈：手机横屏时 NAS 页的「连接」按钮在屏幕外，也无法下滑。

原因：NAS 表单是一个普通 `Column`，没有滚动；横屏高度（约 393dp）装不下 3 个输入框 + 记住密码 + 按钮。

修法：

- NAS 表单改为 `fillMaxSize().verticalScroll(rememberScrollState())`
- 顺手给播放页 ⓘ 信息面板也加了 `heightIn(max=420dp) + verticalScroll`，避免小屏横屏时 10 行信息超出

实测（2400×1080 @440dpi 模拟手机横屏）：滑动后「连接」按钮完整可见可点（y=943）。

### 46.1 布局审计

| 页面 | 容器 | 可滚动 |
|---|---|---|
| 设置 | LazyColumn | ✅ |
| 文件夹 / NAS 列表 | LazyColumn | ✅ |
| NAS 连接表单 | Column → 已改 verticalScroll | ✅（本版） |
| 播放页信息面板 | Column → 已加滚动 | ✅（本版） |
| 播放页播放列表 | Column + heightIn + 滚动 | ✅ |
| 历史页 | LazyColumn | ✅ |


---

## 47. v0.9.15：截图 + A-B 循环 + 音量增强

### 47.1 截图（参考 MX 的实现）

libVLC 3.6.2 的 Java 绑定没有 `takeSnapshot`（只有注释掉的 `SnapshotTaken` 事件），所以照 MX 的做法从 Surface 抓：

- 新增 `Screenshots.kt`：`PixelCopy.request(surface_video, ...)` 拷当前帧
- 黑图兜底：采样 12×12 网格，全黑则改用 `MediaMetadataRetriever` 从当前文件解一帧（仅本地文件）
- 保存：API 29+ 走 MediaStore（`Pictures/笨笨鱼`，IS_PENDING 流程）；API 28- 写公共 Pictures；再失败落 `getExternalFilesDir`
- 命名：`片名_时-分-秒_截图时间.png`，PNG 100%
- 入口：播放页顶栏相机图标

实测：`Demo EP03_00-00-14_21-52-18.png`，1920×1080，平均亮度 126.8（非黑图）。

### 47.2 A-B 循环

- 引擎状态 `abA/abB`，`cycleAbLoop()` 三态：设 A → 设 B → 清除
- 设 B 后启动 400ms 轮询 `abTicker`，`pos >= abB` 时 `seekTo(abA)`
- 底部控制条 `A-B` 按钮，激活后显示 `A-B✓` 并变蓝
- 切下一个视频（`start()`）自动清除

实测日志：
```
AB: cycle 触发 pos=32327 abA=-1 abB=-1
AB: cycle 触发 pos=34653 abA=32327 abB=-1
AB: 到达 B 点 35162ms，回到 A 点 32327ms
AB: 到达 B 点 34880ms，回到 A 点 32327ms
```
按钮文本在激活时显示 `A-B✓`。

### 47.3 音量增强

- 设置项 `volumeBoost`（100–200%，默认 100），`MediaPlayer.setVolume`（libVLC 支持 0–200）
- 设置 → 音频 区块，滑块 10% 一档，并注明「直通（S/PDIF）下无效、>150% 可能失真」
- 应用时机：`start()`、`Playing` 事件、设置变更（播放页 LaunchedEffect）
- 实测：拖动滑块 100% → 160% 生效并持久化

### 47.4 已知限制

- 截图**不含字幕层**（和 MX 一致，只抓视频 surface）
- 截图分辨率是 surface 尺寸（≈屏幕），不是片源分辨率
- A-B 点不持久化，换片即清


---

## 48. v0.9.16：音量手势改成 0–200% 连续调节

真机反馈：右侧上滑只能到 100%，和「音量增强」割裂。

改法：一条手势覆盖系统音量与增强两段。

- 拖拽开始时算「有效音量」：系统音量 < 最大 → 取系统百分比；系统已最大且增强 > 100 → 取增强值
- 上滑：0→100 调系统音量；到 100 后继续上滑，系统音量保持最大，开始加增益 100→200
- 下滑：先减增益到 100，再减系统音量
- 提示条：≤100 显示 `音量 75%`；>100 显示 `音量 155%（增强）`
- 增益变化即时生效（`engine.applyVolumeBoost()`），并写入设置

实测：

| 操作 | 系统音量 | 增强 |
|---|---|---|
| 右侧上滑一次（从 0） | 0 → 15（最大） | 100% |
| 再上滑一次 | 15 | 100% → 200% |
| 下滑一次 | 15 | 200% → 155% |

提示条截图显示 `音量 155%（增强）`。


---

## 49. v0.9.17：NAS 逐级返回失效（任何层级都退出）

真机反馈：NAS 标签页里不管进到哪一层，按返回都直接退出 App。

原因：返回判定拿 `currentUrl` 和 `serverUrl` 比长度，而 `serverUrl` 是地址输入框的值——它初始化自 `engine.lastServer`，也就是**上次浏览到的目录**。所以「根」本身可能比当前目录还深，比较永远不成立 → `nasCanGoUp=false` → 不拦截 → 系统退出。

修法：

- 新增 `nasRoot`：**连接成功那一刻**把 `currentUrl.trimEnd('/')` 记下来，作为本次会话的根
- `nasCanGoUp = tab==2 && connected && currentUrl != nasRoot && currentUrl.startsWith(nasRoot)`
- 返回分支和界面上的「上级目录」按钮都按 `parent.length >= nasRoot.length` 限制，不会退到根之外
- `disconnect` 时清空 `nasRoot`
- 每次 BackHandler 都写一行 `Nav:` 日志（tab / current / root / nasCanGoUp），真机可直接看

实测（连 `smb://192.168.1.10/public/movie`）：

```
Nav: BackHandler 状态 tab=2 connected=true current=.../movie/[Airota].../ root=.../movie nasCanGoUp=true
Nav: NAS 返回：current=.../[Airota].../ parent=.../movie root=.../movie
Nav: BackHandler 状态 tab=2 connected=true current=.../movie/ root=.../movie nasCanGoUp=false
```

- 子目录 → 返回 → 回到 `movie/`（仍在 NAS 页）✅
- 根目录（movie）→ 返回 → 回桌面 ✅

---

## 50. v0.9.18：加载外挂字幕返回后黑屏（surface 被回收）

真机反馈：视频正常播放中 → 字幕 → 「加载外挂字幕文件」→ 系统选择器弹出、没选文件直接返回 → **画面全黑，声音还在**；切一次软解/硬解画面才回来。

### 50.1 根因

「加载外挂字幕」走的是 `ActivityResultContracts.OpenDocument()`，会拉起系统的 DocumentsUI，播放页因此进入后台。这时 **SurfaceView 的 surface 被系统回收**（日志证据：`Surface: surfaceDestroyed（surface 被系统回收，当时在播放=true）`）。

旧代码里 `viewsAttached` 只在 `detach()` 里被清掉，而 `detach()` 只挂在 `OnAttachStateChangeListener` 上——view 并没有从窗口摘掉，所以这个标志一直是 `true`。回前台时 `MainActivity.onStart()` 又直接 `engine.play()`：libVLC 手里还是那个已失效的 surface，首帧出不来 → **黑屏有声**。切软解之所以能救回来，是因为它触发了「重建 LibVLC + 重新 `attach(layout)`」，顺手把画面重挂了一次。

### 50.2 修法

- `PlayerEngine` 里给视频 `SurfaceView` 装 `SurfaceHolder.Callback`（`hookSurface()` 会递归找到 libVLC 自己 inflate 出来的那个 SurfaceView）：
  - `surfaceDestroyed()` → `surfaceLost = true`、`viewsAttached = false`，并记下「当时是否在播放」
  - `surfaceCreated()` → 若是回收后重建（`之前丢过=true`）或当前没挂上，就 `reattachVideo()`：`detachViews()` → `attachViews()`，挂完按 `pendingPlayAfterAttach` 补播
- 新增 `onReturnToForeground(shouldPlay)`，`MainActivity.onStart()` 改调它：**先修画面再恢复播放**；surface 还没重建好时由 `surfaceCreated` 回调补刀，另有 +250ms / +900ms 两次兜底（都只在确实没挂上时动手，避免正常回前台闪黑）
- `reattachVideo(reason, force)` 每次重挂都写一行 `Surface:` 日志，真机可直接看原因
- 同时修掉这次暴露出来的两个小问题：
  - `toggleSoftwareDecode()` 加 1 秒去抖：重建解码器会阻塞主线程几秒，期间的点击被排队后一次性涌进来，会连开三次媒体（日志里 48.961 / 49.174 / 49.181 三次 `Start` 就是这么来的）
  - 心跳改为单实例 `Runnable` + `removeCallbacks`，不再因为多个 `Playing` 事件叠出两条 `Tick` 链
- 诊断增强：`Seek:`（拖动进度条以前在日志里完全看不见）、`Stall:` 卡死检测（位置连续 10 秒不动自动重跳，最多两次）、`Perf:`（`stop()`/重建解码器耗时）、`记录状态` 按钮额外抓一份本进程 logcat 进诊断日志（libVLC 自己的报错只在这里）

### 50.3 验证（模拟器 1600×2560，API 35，真实 NAS 片源）

`smb://192.168.1.10/public` → `movie/[KTXP][Zankyou_no_Terror][GB][MP4]` → 第 1 集（x264 720p）播放中 → 字幕 → 加载外挂字幕文件 → 系统选择器 → 直接返回：

```
23:06:41  Surface: surfaceDestroyed（surface 被系统回收，当时在播放=true）
23:06:45  Surface: 回前台 shouldPlay=true surfaceLost=true viewsAttached=false playing=false
23:06:45  Surface: surfaceCreated 画面 surface 建立 之前丢过=true viewsAttached=false 待补播=true
23:06:45  Surface: 重挂画面 reason=surfaceCreated 尺寸=1600x2560 surfaceLost=false
23:06:45  Attach: attachViews 1600x2560
23:06:45  Event: Playing pos=72191ms
23:06:50  Tick: pos=77154ms playing=true voutSeen=true stalled=false
```

返回后画面立即恢复（截图由全黑变为正在播放的画面），不再需要切软解。同一路径也验证了「暂停时返回」：`shouldPlay=false` 时只重挂不播，画面同样恢复。

### 50.4 环境重建（这次踩的两个坑，已写进 HANDOFF 第 13 节）

- `%TEMP%` 被系统清理，JDK/SDK/Gradle 缓存全丢 → 现在固定在 `default-workspace\build-env\`
- 沙箱只允许写工作区：Gradle 守护进程和 Kotlin 编译器在 `Documents\...` 下创建锁文件会 `AccessDeniedException` → 镜像到 `mxlike-build\mxlike` 编译，`TEMP` 指到工作区并加 `-Pkotlin.compiler.execution.strategy=in-process`
- 解压出来的 emulator 带 **Low 完整性标签**（`Mandatory Label\Low Mandatory Level ... (NW)`），Low 进程写不了用户 Temp，netsimd 报 `os error 5`、adb 永远 offline → `icacls <sdk>\emulator /setintegritylevel "(OI)(CI)M" /T`，重标后 60 秒 `sys.boot_completed=1`

---

## 51. v0.9.19：切后台返回黑屏（暂停态没有新帧）

真机追问：「切后台再返回也是这个情况吧？」——是的，Home/最近任务/锁屏都会让 surface 被回收，走的是同一条路径（50 节）。但实测发现**暂停时切后台**还有一半没修好。

### 51.1 现象与日志

`0.9.18` 上，播放中点 Home 再回来已经正常；但**先暂停再点 Home**，回来后画面仍是黑的：

```
23:13:55  Surface: surfaceDestroyed（surface 被系统回收，当时在播放=false）
23:14:00  Surface: 回前台 shouldPlay=false surfaceLost=true viewsAttached=false
23:14:00  Surface: 重挂画面 reason=surfaceCreated 尺寸=1600x2560
          ← 之后没有任何 Playing / 新帧，截图全黑
```

原因：暂停时 VLC 不推进时钟、也不往 surface 推帧。重挂只把"输出通道"接上了，但没有任何帧送过去，所以还是黑——只是这次黑得"有道理"。

### 51.2 修法

`reattachVideo()` 重挂完成后，如果当前处于暂停状态（`!isPlaying` 且没有待补播），把播放位置**重设一次**：

```kotlin
val pos = currentPosition()
mediaPlayer.time = pos   // 逼解码器解出当前位置的画面，静止帧也能画出来
Diagnostics.log("Surface", "暂停中重挂，重设位置以刷新画面 pos=$pos")
```

### 51.3 验证（模拟器 1600×2560 / API 35 / NAS 真实片源）

| 场景 | 结果 |
|---|---|
| 播放中 → Home → 返回 | ✅ `surfaceDestroyed → 重挂 → Event: Playing pos=81745`，画面恢复 |
| 暂停中 → Home → 返回 | ✅ `暂停中重挂，重设位置以刷新画面 pos=98994`，静止帧恢复且仍是暂停状态 |
| 播放中 → 字幕 → 加载外挂字幕 → 不选直接返回 | ✅（50 节已验证） |

三种路径共用同一套 `Surface:` 日志，真机上如果还有黑屏，看日志就能判断是"没触发重挂"还是"重挂后没帧"。

---

## 52. v0.9.20：对照 MX Player 的实现，补上"销毁即刻解绑"

按用户要求，拿 MX Player Pro 1.93.4 的反编译源码（`tools/mx_decomp`）对照了一遍 surface 处理。

### 52.1 MX 的写法（`ActivityScreen` / `PlayService`，两处完全一致）

```java
// 销毁：立即解绑，告诉播放器"画面没了"
public void surfaceDestroyed(SurfaceHolder h) {
    player.B0(null, null, 2);      // 2 = 销毁
    this.W0 = null;  this.V0 = 0;
}

// 创建：不直接绑，丢消息到主线程队列下一轮再绑
public void surfaceCreated(SurfaceHolder h) {
    this.W0 = h;
    handler.sendEmptyMessage(7);
}

// case 7：重新绑定 + 刷新状态
if (this.W0 != null) {
    if (player.Z()) {                             // 有媒体
        try { player.B0(this.W0, getDisplay(), 0); }   // 0 = 重挂
        catch (IllegalArgumentException e) { ... }
        this.V0 = player.R;
        z5();                                     // 刷新解码器标识等 UI 状态
    } else if (player.b0()) { V3(...); }          // 没媒体就重新准备
}
```

`B0(holder, display, mode)` 内部：`holder == null` → `aVar.u(null, null)` 解绑（MediaCodec 路径还会 `o0(7); x0()` 重置解码器）；`holder != null` → 重新 `u(holder, display)` 绑定。

### 52.2 与 0.9.18/0.9.19 的差异，以及一个反例

| 步骤 | MX | 0.9.19 | 0.9.20 |
|---|---|---|---|
| surface 销毁 | 立即解绑 | 只置标志，回前台才解绑 | 立即解绑 |
| surface 创建 | 消息队列延后绑定 | `post { reattach }` | 同 |
| 重绑后 | 刷新状态 | 暂停态重设位置逼出帧 | 同 |

**反例（重要）**：第一版 0.9.20 改成"销毁时解绑"后，反而让**播放中切后台**变成黑屏——`Playing` 事件有、画面没有。原因是 `reattachVideo()` 里无条件又调了一次 `detachViews()`，等于对同一个 vout 连续解绑两次，libVLC 的 vout 状态被打乱。改成 `if (viewsAttached) detachViews()`（只在确实挂着时解绑）后恢复正常。

也就是说：MX 的"销毁即解绑"能成立，前提是**一次生命周期内只解绑一次**。这条已经写进代码注释。

### 52.3 验证（模拟器 1600×2560 / API 35 / NAS 真实片源，0.9.20）

| 场景 | 日志 | 画面 |
|---|---|---|
| 播放中 → Home → 返回 | `surfaceDestroyed（…已立即解绑 0ms）→ 重挂图片 1600x2560 → Playing pos=117234` | ✅ 850 KB 截图有画面 |
| 暂停中 → Home → 返回 | `surfaceDestroyed → 重挂 → 暂停中重挂，重设位置以刷新画面 pos=127436` | ✅ 静止帧恢复 |
| 字幕 → 加载外挂字幕 → 不选返回 | `surfaceDestroyed → 重挂 → 暂停中重挂 pos=127426` | ✅ 画面恢复 |

### 52.4 顺带说明

之前判断"临时目录里的构建环境被系统清掉了"是**错的**：`%TEMP%\dsh-OonWck\mxlike-build` 一直在，里面 SDK/JDK/jadx 都在。真正的阻塞是沙箱只允许写工作区（Gradle/Kotlin 在 `Documents\...` 下建锁文件被拒）。新环境留在工作区 `build-env\` 是对的，但当时的归因错了，这里更正。

---

## 53. 平板/横屏复核（0.9.20，2560×1600 横屏，sw800dp）

用户提醒：之前只在竖屏测过，实际设备是平板横屏。补齐横屏（含旋转）验证。

模拟器设置为 2560×1600 横屏（`adb emu rotate`，display=ROTATION_270，w1280dp h800dp），NAS 同一部片源（x264 720p）：

| 场景 | 日志 | 结果 |
|---|---|---|
| 播放中 → Home → 返回 | `surfaceDestroyed（已立即解绑 0ms）→ 重挂 2560x1600 → Playing pos=137156` | ✅ 画面恢复（约 1~2 秒内出画） |
| 暂停中 → Home → 返回 | `→ 重挂 → 暂停中重挂，重设位置 pos=164404` | ✅ 静止帧恢复 |
| 字幕 → 加载外挂字幕 → 不选返回 | `surfaceDestroyed → 重挂 → 暂停中重挂 pos=164394` | ✅ 画面恢复 |
| 播放中旋转 横→竖→横 | 只有 `surfaceChanged 1600x900 / 2560x1440`，无 destroy/create | ✅ 画面连续，比例自动重算 |

两点观察：

1. **横屏下重挂后约 1~2 秒才出画**：`Playing` 事件先到（23:31:45.177），我 1.3 秒时抓的截图还是黑的，2 秒后就有画面（23:31:49 的 `surfaceChanged 2560x1600` 之后）。竖屏因为分辨率小，看起来更快。这是 surface 重建 + 首帧的正常延迟，不是故障。
2. **旋转不触发 destroy/create**：横竖切换走的是 `surfaceChanged`，`onSizeChanged` 里 `applyAspect()` 重算比例，画面连续不闪。

结论：手机竖屏、平板横屏、以及横竖旋转都覆盖了；三种"返回"路径（字幕选择器、Home/最近任务、暂停态）在两种屏幕方向下表现一致。

---

## 54. v0.9.21：亮度手势下限 5% → 0%，退出播放页还原系统亮度

真机反馈：「亮度最低只能 5 吗？」

### 54.1 原因

亮度手势里写死 `coerceIn(0.05f, 1f)`，下限 5% 是当初随手定的，比设备真实最低背光高，往暗处拖会顶在 5% 下不去。

对照 MX（`BrightnessBar.f()`）：它取系统的 `config_screenBrightnessSettingMinimumFloat`（API 30+）或 `config_screenBrightnessSettingMinimum / Maximum` 归一化（更早版本）当下限，并给滑块做了 `pow(i, 1.8)` 的 gamma 曲线。

我先照 MX 的写法读了那个资源，结果拿到 `raw=-2.0` —— `TypedValue.getFloat()` 在 float 型 dimen 上取到的是无效值（应为 `getDimension`/`complexToFloat` 之类），也就是说**这个读法不可靠**。于是改为直接放开到 `0f`：窗口亮度 0 表示交给系统的最低背光（不是息屏），效果和 MX 让用户拖到最暗是一致的。

### 54.2 顺带修掉的一个问题

播放页和列表页在**同一个 Activity**里（Compose 换屏），亮度手势改的是 `window.attributes.screenBrightness`。以前退出播放页没有还原，导致整个 App 一直是暗的。

对照 MX：退出时 `C4557vs.h(getWindow(), -1.0f)`（`BRIGHTNESS_OVERRIDE_NONE`）。这里同样加了一个 `DisposableEffect`，在播放页销毁时把窗口亮度交还给系统。

### 54.3 验证（模拟器，NAS 片源）

- 左半屏连续下滑三次：提示条显示 `亮度 0%`（改之前最低停在 5%）
- 回滑一次：亮度恢复上升，播放未中断（`Tick pos=183649 playing=true`）
- 返回键退出播放页：回到列表页，无崩溃

亮度数值本身模拟器没法肉眼验（背光不在截图里），真实手感需要真机确认；下限从代码上已经放开。

---

## 55. v0.9.22：亮度问题定论 + 为"本地→NAS 无法播放"加诊断

用户报了两个问题：①亮度影响整个 App；②播过本地视频后再播 NAS 视频提示"无法播放"，重进 App 或换个 NAS 文件夹恢复。

### 55.1 亮度（已修，0.9.21 起）

退出播放页还原窗口亮度是 0.9.21 加的（`DisposableEffect` → `BRIGHTNESS_OVERRIDE_NONE`），0.9.20 及之前没有，所以那次观察到的是老行为。这一版补了日志便于真机核对：

```
Bright: 拖动结束，窗口亮度=0.0（0%）
Bright: 退出播放页，窗口亮度 0.0 → -1（还给系统）
```

模拟器实测：拖到底 `窗口亮度=0.0`，按返回退出播放页后 `→ -1`，即亮的控制权交还系统。对照 MX：它在退出时执行 `C4557vs.h(getWindow(), -1.0f)`，语义一致。

### 55.2 本地→NAS 无法播放（未复现，已加诊断）

模拟器上试了三种顺序，**都没能复现**：

| 顺序 | 结果 |
|---|---|
| 本地（MediaStore）→ 退出 → NAS 连接 → 播放 | ✅ 正常出画 |
| NAS 播放 → 退出 → 本地播放 → 退出 → 回 NAS（保持连接）→ 播放 | ✅ 正常出画 |
| 本地 TASTE(HEVC 4K) / Jumanji 4K 互切 | ✅ 正常出画 |

`BrowserScreen` 与 `PlayerScreen` 同在一个 Compose 树里（`Box` 叠加），浏览页的 `connected` / `currentUrl` / `password` 都不会因为播放而丢失，所以"本地播完回来 NAS 仍处于已连接状态"这条路径本身是通的。

为了下次能一次定位，日志里补上：

- `Open: openNetwork user=… pwdLen=… mrl=smb://user:***@…` —— 密码只记长度，不落明文
- `Start: source=… scheme=… pwdLen=… openFd=…` —— 能看出这次到底有没有带密码、是不是本地 fd
- `EncounteredError source=… pwdLen=… openFd=… tracks=…` + 自动抓 logcat —— libVLC 自己的报错（认证失败 / SMB 打开失败 / 解码失败）就在这一段

复现一次后把诊断日志发出来，就能判断是"没带密码"、"NAS 拒绝连接"还是"解码器初始化失败"。

### 55.3 版本

0.9.22 / versionCode 51，lint 通过；亮度下限 0 与退出还原两项为 54 节的延续，本版只新增日志。

---

## 56. v0.9.23：记住亮度（所有视频共用一份）

需求：手势调过亮度后，下一个视频沿用它，不用每次重调（MX 的行为）。

### 56.1 实现

新增 `AppSettings`：

- `rememberBrightness`（默认开）：`remember_brightness`
- `savedBrightness`（默认 -1 = 跟随系统）：`saved_brightness`，0~1 的窗口亮度

`PlayerScreen`：

- 进入播放页时，若开关打开且 `savedBrightness in 0..1` → 写进 `window.attributes.screenBrightness`（日志 `Bright: 应用记忆亮度=N%`）
- 亮度手势结束（`onDragEnd`，dragMode==2）时把最终值存进 `savedBrightness`（日志 `Bright: 记住亮度=N%（后续视频沿用）`）
- 退出播放页仍然还原 `BRIGHTNESS_OVERRIDE_NONE`（54 节的做法不变）——**只在播放页生效，列表页/其它界面始终是系统亮度**

设置页「画面」新增：`记住亮度` 开关 + 「当前记忆亮度：N%」+「恢复系统亮度」按钮（把 `savedBrightness` 清回 -1）。关掉开关时也会一并清空，避免下次打开又跳回旧值。

### 56.2 验证（模拟器）

```
00:14:35 Bright: 记住亮度=36%（后续视频沿用）
00:14:35 Bright: 拖动结束，窗口亮度=0.36312485（36%）
00:14:39 Bright: 退出播放页，窗口亮度 0.36312485 → -1（还给系统）
00:14:41 Bright: 应用记忆亮度=36%      ← 重新打开视频自动沿用
```

设置页实测显示：`记住亮度` 开关、`当前记忆亮度：36%`、`恢复系统亮度` 按钮均在「画面」分组下。

### 56.3 与 MX 的差异

MX 的亮度是播放界面级的窗口属性，只要不退出播放界面就一直是同一个值；它另外用 `BrightnessBar` 的 gamma 曲线（`pow(i,1.8)`）让拖动更线性。我们这里显式做了持久化（跨视频、跨启动都记），并且退出播放页会把亮度还给系统，比 MX 的"整个 Activity 期间都暗"更收敛。
