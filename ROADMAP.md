# 路线图

记录「现在不做什么、以后可能做什么、以及为什么」——这些决定不能只留在对话里。

当前版本见 `gradle.properties` 的 `APP_VERSION`；逐版改动见 [CHANGELOG.md](CHANGELOG.md)。

## 1.0 门槛（进行中）

- 连续 2 周日常使用无 P0/P1：崩溃、无法返回、设置丢失、播放卡死、字幕/音轨错乱
- 关键路径在真机上回归一遍：NAS 大文件（>10 GB）播放与拖动、断网重连、前后台切换、
  PiP、通知栏、外挂字幕（GBK/ASS）、多音轨切换、列表位置记忆、短视频进度记忆
- ~~至少一台 Android 8–10 老系统冒烟~~ —— **2026-12-08 放弃**：没有设备可测。
  minSdk 26 保留为构建约束，但不再把老系统冒烟当 1.0 门槛；真遇到老设备报错再单独处理
- 从 0.9.x 覆盖升级不丢设置/进度（schema 未变，成立）

## 1.0 之后（按优先级）

### 1. 抽 `PlaybackRecovery`（纯状态机 + 单测）—— beta2 进行中

把 `forceSoftDecode` / `softRetryAttempted` / `retryResumeMs` / `lastSoftToggleAtMs`
这套软解重试逻辑从 `PlayerEngine`（约 2000 行）里提出来。这块最容易出玄学 bug，
独立后可以像 `SeekCoalescer` / `DurationKeeper` 一样写测试。

状态：`PlaybackRecovery.kt` + `PlaybackRecoveryTest.kt`（10 个用例）已落地，**尚未接入引擎**；
beta2 的工作是把 `PlayerEngine` 里的软解/卡死/假 EOF 状态改由它接管，并做回归。

### 2. 抽 `SmbSession`，并尝试把凭据移出 MRL

`smbUser` / `smbPassword` / `currentSmbPath` 与 `SmbUrl` 调用集中管理。

用 libVLC 的 `:smb-user=` / `:smb-pwd=` 媒体选项代替 `smb://user:pass@host/path`。

**已完成（2026-12-08）**：实测 libVLC 3.6 支持这两个选项，SMB 播放正常，
日志里的 MRL 不再包含账号密码。保留了兜底：万一某个环境认证失败，出错时自动回退成
"凭据塞回 URL"重试一次（`smbCredentialsInUrlFallback`）。原 `SmbSession` 抽取尚未做，
目前只有 `smbUser`/`smbPassword`/`currentSmbPath` 三个字段，收益不大。

### 3. R8 + `shrinkResources`

能显著减包，但要为 libVLC（JNI）、jcifs-ng（反射 + SLF4J）写 keep 规则，
且必须真机跑一遍播放/字幕/SMB 再合。不进 1.0 门槛。

### 4. 工具链升级（一起升，不单独试）

AGP 9 / Kotlin 2.2 / Gradle 9 / targetSdk 36 放在一次升级里做。
**`compileSdk 36` 不能单独试**：AGP 8.7.3 官方只支持到 35，单独设 36 会被 lint 拦（`abortOnError=true`）。

### 5. i18n —— 2026-12-08 决定不做

代码里约 600 处中文字面量，`strings.xml` 只有 `app_name`。

**决定：不做多语言，界面保持中文**（使用者是自己的平板，没有英文用户需求；抽 600 条文案
+ 翻译 + 每种语言回归测试，工期 3~4 个版本，收益与成本不成比例）。

以后如果真要做，顺序记在这里：先迁三个 Screen 的按钮/菜单/提示，逻辑层的错误消息改成
资源 id 或错误码，再由 UI 翻译。**不要在代码里预埋"以后要 i18n"的结构**。

### 6. Media3 `MediaSessionService` —— 2026-12-08 决定暂不做

替代现在的 `MediaSessionCompat` + 前台服务。为一个通知栏换整套媒体会话，收益与风险都要算。

**决定：暂不做，改动太大**。要点存档：

- **不能换播放内核**：`ExoPlayer` 会丢掉 ASS 渲染、SMB 直连、AVI/TS 与冷门编码。
  可行路径只有 `SimpleBasePlayer` 包一层 libVLC（约 400~600 行适配）
- 收益集中在蓝牙耳机/车机/锁屏：规范的媒体键、锁屏卡片、Android Auto
- 代价：通知栏要放弃现在的自定义紧凑布局、前台服务与音频焦点重写、**必须真机验蓝牙**、
  约 2 个版本周期，且第一版容易在蓝牙/锁屏留边角问题
- 现状实测够用：通知栏进度与媒体键都正常（0.9.52 验过 `PLAYING → PAUSED`）
- 中间方案（真要动时先走这条）：保留 `PlaybackService` 与通知布局，只把
  `MediaSessionCompat` 换成 Media3 的 `MediaSession`，风险小一半

**旁证（2026-12-08 拆 MX Player Pro 1.93.4 APK 得到）**：MX 也没有上 Media3。
`classes.dex` 里 `androidx/media3*` 命中 **0** 次，用的是老包名
`com.google.android.exoplayer2`（103 处）+ `MediaSessionCompat`（24 处）+ `androidx.media`（20 处）；
播放主体是自研 native 内核（`libmxvp.so` / `libffmpeg.mx.so` / `libmxass.so` / `libsmb2.so`）。
也就是说「成熟播放器必须迁 Media3」不成立——我们和 MX 是同一路线（自带内核 + MediaSessionCompat），
差距在内核深度（MX 有自己的解码/渲染管线），不在会话层。

### 7. 其它工程化

协程化（`Dispatchers.IO.limitedParallelism`）、DI（Hilt/Koin）、关键 UI 状态 `rememberSaveable`。

### 8. 官网 changelog 自动生成

现在 `docs/index.html` 的 6 行更新表是人写的「卖点」，不是 CHANGELOG 原文，自动生成会掉质量。
要做也得先定义"从 changelog 里挑哪句当卖点"。

## 还没做的功能

- 锁屏儿童锁
- WebDAV / 目录浏览式 FTP 源（现在只能按地址播单个文件）
- 投屏（DLNA / Chromecast）
- 列表多选批量操作

## 明确不做（含原因）

- **双指缩放 / 平移**：与现有手势（竖滑亮度/音量）冲突，MX 的手势才是基准
- **章节导航**：片源多为压制组的单文件，几乎不带章节
- **播放统计面板**：一个人用，不需要数据看板
- **多语言 / i18n**：界面就写中文，不抽 `strings.xml`（2026-12-08 决定）。为此不做
  `values-en/`、不改造约 600 处字面量；如将来有英文用户需求再单独评估
- **10bit HEVC 的视频封面**（2026-12-08 决定接受现状）：系统 `MediaMetadataRetriever`
  解不了 10bit 就退回图标。方案 A（播放时 `PixelCopy` 抓帧）只在"看过"之后才有封面、
  方案 B（离屏解码）要隐藏 SurfaceView + 多一个 LibVLC 实例，都不划算。
  多数片源（H.264/8bit）封面正常，10bit 无封面可接受；若将来重提，先确认平板是否真解不了
- **Media3 / ExoPlayer 迁移**：换内核会丢 ASS/SMB/冷门格式；只换会话层（`SimpleBasePlayer`
  包 libVLC）收益集中在蓝牙/车机，改动面大（2026-12-08 决定暂不做，详见「1.0 之后」第 6 条）
- **浅色主题**：播放器的取向就是黑底
- **Dolby Vision（尤其 profile 5）**：没有 HDR10 兼容层，需要 DV 专用硬解；
  libVLC 3.x 和 MX 都不请求 `video/dolby-vision`，只能按普通 HEVC 解、画面偏色
