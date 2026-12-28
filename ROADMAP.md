# 路线图

> 当前版本 **v1.0.0**（2026-12-28）。功能和技术债基本清完。
> 本文件只记**还没做**和**已决定不做**的；已完成的事写进 CHANGELOG，不在这里复述。

## 1.0 门槛（已满足，2026-12-28）

- [x] **连续 2 周日常使用无 P0/P1**：崩溃、无法返回、设置丢失、播放卡死、字幕/音轨错乱
  - **起算点：0.9.64（2026-12-14）**；2026-12-28 满 14 天，用户确认期间无 P0/P1
  - 12-14 之前的两个 P1 让 0.9.53 的起算作废：0.9.55/56 进度被覆盖；0.9.63/64 WMV 外挂字幕整类失效
  - P2（不计入门槛）：0.9.59 `.ts` 不能跳、0.9.60 播放列表混入种子、0.9.66 延迟回调跨片串字幕；P3：0.9.62 图标、0.9.65 缓存上限
- [x] **关键路径真机回归**（用户 2026-12-28 确认已在平板实际使用）：
  - NAS 大文件（>10 GB）播放与拖动
  - 断网重连、前后台切换
  - PiP、通知栏、锁屏
  - 外挂字幕（GBK / ASS）、多音轨切换
  - 列表位置记忆、短视频进度记忆
  - **A→B→A 两片进度互不污染**

已满足：从 0.9.x 覆盖升级不丢设置/进度（schema 未变）；**老系统冒烟 2026-12-08 放弃**（无设备）。

## 已完成的重构（留档，别再做第二遍）

| 项 | 版本 | 结果 |
|---|---|---|
| `PlaybackRecovery`（软解重试/卡死/假 EOF 状态机） | 0.9.51 | 引擎 12 处接入，10 个单测 |
| `SmbSession`（凭据 / MRL / 媒体选项 / 读字幕） | 0.9.54 | 凭据不进 MRL 与日志 |
| `SeekCoalescer` / `DurationKeeper` / `SubtitleText` / `SubtitleMatch` | 0.9.3x~ | 均有单测 |
| R8 + 资源收缩 | 0.9.50 | arm64 33.0 → 23.8 MB |
| 工具链（Gradle 9.9.3 / AGP 9.5.3 / Kotlin 2.5 / targetSdk 36） | 0.9.52 | — |
| 官网更新表脚本生成（`gen_site_changelog.py`） | 0.9.54 | 人工卖点优先，缺的从 CHANGELOG 取 |

## 待评估（都不着急，按需做）

### 1. 抽 `ProgressKeys`（进度 key / 「看完」判定）

把 `key()` / `positionKey()` / `nearEnd` 计算 / 旧 key 兼容抽成纯函数 + 6 条单测，约 40 行。
**评估结论（2026-12-08）：收益中等、风险极低、约 1 小时；暂不做**——0.9.55 修完后未再复发，
等再次出现进度类 bug 时优先做。

完整抽 `ProgressStore`（150~200 行）**不做**：只减 6% 行数，收益配不上回归成本。

### 2. `NasThumbnails` 协程化（`Dispatchers.IO.limitedParallelism`）

手写 worker 线程 + `Channel` + `Thread.sleep` 暂停，改成协程后 `cancelWarmUp()` 能真正取消。
**评估结论（2026-12-08）：暂不做**——卡住的问题已由「8 秒 deadline + close 抛 IOException」解决，
当前没有"离开目录后 CPU 还高"的症状；等下次必须动封面代码时顺带做。

### 3. DI（Hilt / Koin）

**不做**。单人项目二十来个类，收益是"别人接手好懂"。真要做也只做「构造参数显式化」，不上框架。

### 4. Media3 `MediaSessionService` —— 决定暂不做（2026-12-08）

替代现在的 `MediaSessionCompat` + 前台服务。要点：

- **不能换播放内核**：`ExoPlayer` 会丢掉 ASS 渲染、SMB 直连、AVI/TS 与冷门编码；可行路径只有
  `SimpleBasePlayer` 包一层 libVLC（约 400~600 行适配）
- 收益集中在蓝牙耳机/车机/锁屏（媒体键、锁屏卡片、Android Auto）
- 代价：放弃现在的自定义通知布局、前台服务与音频焦点重写、**必须真机验蓝牙**、约 2 个版本周期
- 现状够用：通知栏进度与媒体键实测正常（0.9.52 验过 `PLAYING → PAUSED`）
- 中间方案（真要动时先走这条）：保留 `PlaybackService` 与通知布局，只把 `MediaSessionCompat`
  换成 Media3 的 `MediaSession`，风险小一半
- **旁证**：拆 MX Player Pro 1.93.4 得到 `androidx/media3*` 命中 **0** 次，它用的是老包名
  `com.google.android.exoplayer2` + `MediaSessionCompat` + 自研 native 内核。说明「成熟播放器
  必须迁 Media3」不成立；差距在内核深度，不在会话层

### 5. i18n —— 决定不做（2026-12-08）

代码里约 600 处中文字面量，`strings.xml` 只有 `app_name`。使用者是自己的平板，无英文需求；
抽文案 + 翻译 + 每种语言回归约 3~4 个版本，收益与成本不成比例。

**不要在代码里预埋"以后要 i18n"的结构。** 以后真要做：先迁三个 Screen 的按钮/菜单/提示，
逻辑层错误消息改成资源 id 或错误码，再由 UI 翻译。

## 还没做的功能

- **锁屏儿童锁**（锁屏后禁止退出/切应用）
- **WebDAV / 目录浏览式 FTP**（现在只能按地址播单个文件，不能浏览目录）
  - ⚠️ **实现前必须先定 cleartext 策略**（2026-12-08 评估，见下）：manifest 里已删
    `usesCleartextTraffic`、也没有 `networkSecurityConfig`，targetSdk 36 下 **Java 侧 HTTP 客户端**
    （OkHttp / HttpURLConnection）访问 `http://` 会被系统直接拒，表现为"连不上、没有报错"
  - 注意边界：**libVLC 播放 `http://` 不受影响**（native socket，不走 NetworkSecurityPolicy），
    受限的只是将来用来列目录的 Kotlin/Java HTTP 层
  - 二选一：**A. 只支持 `https://`**；**B. 加 `networkSecurityConfig` 的
    `<base-config cleartextTrafficPermitted="true">`**（NSC 的 domain 是静态的，无法为运行时输入的
    任意主机开洞，所以 B 实际等于全局放行；内网自用播放器可接受，但要在 README 写明是有意为之）
- **投屏（DLNA / Chromecast）**
- **列表多选批量操作**

## 明确不做（含原因）

- **双指缩放 / 平移**：与现有手势（竖滑亮度/音量）冲突，MX 的手势才是基准
- **章节导航**：片源多为压制组的单文件，几乎不带章节
- **播放统计面板**：一个人用，不需要数据看板
- **预测性返回动效（`PredictiveBackHandler`）**：2026-12-08 评估后不做。targetSdk 36 默认启用预测性
  返回，我们用的是 legacy `BackHandler`，手势返回没有"预览上一屏"动画（观感上"滑一下硬切"），
  功能不受影响。要改得动三处 `BackHandler`——播放页退出、目录回上级（本地/NAS/历史三种状态）、
  设置子页，回归成本大于观感收益
- **浅色主题**：播放器的取向就是黑底
- **多语言 / i18n**：见上
- **Media3 / ExoPlayer 迁移**：见上
- **10bit HEVC 的视频封面**：系统 `MediaMetadataRetriever` 解不了 10bit 就退回图标。方案 A
  （播放时 `PixelCopy` 抓帧）只在"看过"之后才有封面、方案 B（离屏解码）要隐藏 SurfaceView
  + 多一个 LibVLC 实例，都不划算。多数片源（H.264/8bit）封面正常
- **Dolby Vision（尤其 profile 5）**：没有 HDR10 兼容层，需要 DV 专用硬解；libVLC 3.x 和 MX
  都不请求 `video/dolby-vision`，只能按普通 HEVC 解、画面偏色
