package com.mxlike.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.LruCache
import jcifs.CIFSContext
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select

/**
 * NAS 封面。
 *
 * libVLC 的 Java 绑定没有抓帧 API，所以走「系统解码器 + 自建 SMB 数据源」：
 * jcifs 的 [SmbRandomAccessFile] 提供随机读，包一层 [MediaDataSource] 交给
 * [MediaMetadataRetriever] 取帧。取样点按片长百分比走，并用亮度标准差挑
 * 「像正片」的一帧（详见 [grabFrame]）。
 *
 * 文件夹同样有封面：照 MX 的做法，用「目录里第一个视频」的帧当这个文件夹的图。
 * 只额外读一到两个目录（本层没有视频时才往自然序第一个子目录里看一层），
 * 不会在 NAS 上递归乱逛。
 *
 * 缓存分三层：内存 LruCache → 磁盘 JPEG（100MB LRU，90 天 TTL）→ 现场生成。
 * 视频失败项写 `.none` 标记，7 天内不再重试；空文件夹只在本进程内记住，
 * 因为用户随时可能往里放片。
 */
object NasThumbnails {

    private const val DIR_NAME = "thumbs"
    private const val MAX_DISK_BYTES = 200L * 1024 * 1024
    private const val TTL_MS = 90L * 24 * 3600 * 1000
    private const val NEGATIVE_TTL_MS = 24L * 3600 * 1000
    private const val THUMB_W = 480
    private const val THUMB_H = 270
    private const val READ_AHEAD = 1024 * 1024
    /**
     * 取样比例，按顺序尝试：0.25 是「正片刚进入剧情」，0.45/0.65/0.8 是兜底，
     * 0.12 放最后——那是 OP 刚结束、还常常挂着标题卡的位置。
     */
    private val SAMPLE_PCTS = floatArrayOf(0.25f, 0.45f, 0.65f, 0.80f, 0.12f)

    /**
     * NAS 上只取两个点。
     *
     * 每个采样点都是一次 seek + 读取；机械盘走 SMB 时单次要几秒，5 个点会把一张封面拖到十几秒。
     * 实测 2 个点仍能避开纯黑场/台标（分数不够时还会用 OPTION_CLOSEST 兜底）。
     */
    private val SAMPLE_PCTS_SMB = floatArrayOf(0.30f, 0.65f)

    private fun samplePctsFor(entry: Entry): FloatArray =
        if (entry.kind == EntryKind.SMB) SAMPLE_PCTS_SMB else SAMPLE_PCTS

    /** 亮度标准差到 32 就算「有内容的画面」，不用再试下一个点。 */
    private const val GOOD_SCORE = 32
    private const val RENDER_TIMEOUT_MS = 8_000L

    /**
     * 取帧工位数量：MMR 很重，同时最多跑 2 个。
     *
     * 这里曾经用「信号量 + 排队 10~20 秒」实现，结果在一个 91 个文件夹的目录里
     * 两趟只出 27 张、日志里 190 次排队超时——因为排队的协程会一直阻塞着 IO 线程，
     * 而滚走的卡片又不可能被唤醒。现在改成真·挂起队列：
     * 工位是固定线程，请求是挂起的 [CompletableDeferred]，卡片滚走就取消请求、
     * 队列里没开始的直接丢掉，既不白读 NAS，也不会互相饿死。
     */
    private const val WORKERS = 2

    /** 一次预热最多排多少张：500 个条目的目录不该全量预读。 */
    private const val WARM_LIMIT = 120

    /** 一次只给"可见 ±1 屏"这么多条排预热，其余等滚动停下再补（省电、不抢带宽）。 */
    internal const val WARM_WINDOW = 32

    /** 找「第一个视频」时最多往下几层（BDMV/STREAM 这类结构要三层）。 */
    private const val FIND_MAX_DEPTH = 3

    /** 找视频时最多列举几个目录，避免在大目录里乱翻。 */
    private const val FIND_BUDGET = 8

    private class Req(
        val context: Context,
        val entry: Entry,
        val cifs: CIFSContext,
        val result: CompletableDeferred<Bitmap?>,
        /** 0 = 界面正在等的（永不作废）；非 0 = 目录预热，换目录就整批作废。 */
        val scope: Long = 0L,
    )

    /** 界面正在等的请求（优先级高）。 */
    private val queue = Channel<Req>(Channel.UNLIMITED)

    /** 目录预热请求：进目录时把整列排进来，慢慢补，可见项会插到前面。 */
    private val warmQueue = Channel<Req>(Channel.UNLIMITED)

    /**
     * 当前预热的批次号。换目录 / 断开连接时 +1，
     * 旧批次还没开工的请求直接丢掉——不会在用户已经离开的目录上继续读 NAS。
     */
    @Volatile private var warmScope = 0L

    /** 已启动的 worker 数（含超时补的），用来兜住线程堆积。 */
    private val startedWorkers = java.util.concurrent.atomic.AtomicInteger(0)

    /** 线程上限：正常 2 个 + 最多再补 2 个。 */
    private const val MAX_WORKERS = 4

    /** 滚动中暂停封面生成：别和列表/滚动抢 SMB 带宽与 CPU。 */
    @Volatile
    private var paused = false
    private val warmSeq = AtomicLong(0L)

    /** 正在处理的 key → 等待结果（同一张图被重复请求时复用同一个 Deferred）。 */
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()

    private val poolStarted = AtomicBoolean(false)

    /**
     * 卡住的解码看门狗。
     *
     * MediaMetadataRetriever 遇到解不了的文件（模拟器上的 10bit HEVC 就是）
     * 可能一直不返回。超时就放弃这一项，并补一个工位，免得一个坏文件把整条队列拖死。
     */
    private val watchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "thumb-watchdog").apply { isDaemon = true }
    }

    /** 本会话里放弃过的 key（卡住或解不出帧），避免反复排同一个坑。 */
    private val skipped = HashSet<String>()

    /**
     * 「不显示封面的目录」规则（小写片段）。命中就不取帧、不读 NAS，
     * 列表里只显示文件夹/类型图标；浏览和播放完全不受影响。
     * 由设置页在值变化时推过来（见 BrowserScreen 的 LaunchedEffect）。
     */
    @Volatile private var blockedRules: List<String> = emptyList()

    /** 规则是否连子目录一起屏蔽；默认只作用命中的那一层。 */
    @Volatile private var blockedSubdirs: Boolean = false

    fun setBlockedRules(raw: String, includeSubdirs: Boolean) {
        blockedRules = StringSetting.parse(raw)
        blockedSubdirs = includeSubdirs
    }

    private fun isBlocked(entry: Entry): Boolean =
        CoverBlock.isBlocked(entry, blockedRules, blockedSubdirs)

    private val memory = object : LruCache<String, Bitmap>(32) {}

    /** 本次会话里判定失败过的 key，避免同一目录反复重试。 */
    private val negative = HashSet<String>()

    /**
     * 距上次清理缓存目录又写了几张封面。
     *
     * 以前每写一张都调一次 trim()：它会 listFiles + 对每个文件 stat + length。
     * 缓存上限 200 MB、单张 20~60 KB，攒到几千个文件后，浏览一个 32 项目录
     * 就是 32 次全目录扫描（十几万次 stat），纯属浪费。
     * 现在累计写满 TRIM_EVERY 张才清一次。
     */
    private val writesSinceTrim = java.util.concurrent.atomic.AtomicInteger(0)

    /** 每写这么多张封面才清理一次缓存目录。 */
    private const val TRIM_EVERY = 32

    private fun dir(context: Context): File =
        File(context.cacheDir, DIR_NAME).apply { mkdirs() }

    private fun key(entry: Entry): String {
        // 不带凭据：换账号看到同一个文件时仍然复用同一张图
        return entry.path + "|" + entry.size + "|" + entry.modified
    }

    private fun fileName(entry: Entry): String =
        Integer.toHexString(key(entry).hashCode()) + "_" + entry.size.toString(36)

    fun cached(context: Context, entry: Entry): Bitmap? {
        if (isBlocked(entry)) return null
        val k = key(entry)
        memory.get(k)?.let { return it }
        if (negative.contains(k)) return null
        val file = File(dir(context), fileName(entry) + ".jpg")
        if (!file.exists()) return null
        if (System.currentTimeMillis() - file.lastModified() > TTL_MS) {
            file.delete()
            return null
        }
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: return null
        memory.put(k, bitmap)
        return bitmap
    }

    /** 是否已经有缓存（决定列表要不要先显示占位动画）。 */
    fun hasCache(context: Context, entry: Entry): Boolean {
        if (isBlocked(entry)) return false
        return memory.get(key(entry)) != null || File(dir(context), fileName(entry) + ".jpg").exists()
    }

    /**
     * 取封面（视频取自己的帧，文件夹取里面第一个视频的帧）。
     *
     * **挂起**，可以直接在界面协程里等：真正的重活由后台工位线程按队列做。
     * 卡片滚出屏幕时协程被取消 → 请求跟着作废，排在队里的直接丢掉，不白读 NAS。
     * 拿不到就返回 null（调用方回退类型图标）。只对 SMB 条目生效。
     */
    suspend fun load(context: Context, entry: Entry, cifs: CIFSContext?): Bitmap? {
        if (entry.kind != EntryKind.SMB) return null
        if (isBlocked(entry)) return null
        cached(context, entry)?.let { return it }
        val k = key(entry)
        if (negative.contains(k) || skipped.contains(k)) return null
        if (cifs == null) return null
        ensurePool()
        // 同一张图可能被重复请求（重组、返回上一级），共用一次读取
        val result = pending.computeIfAbsent(k) { CompletableDeferred() }
        queue.trySend(Req(context, entry, cifs, result))
        return try {
            result.await()
        } finally {
            // 界面已经不关心了：取消这次请求，工位在开始干活前会跳过它
            if (!result.isCompleted) {
                result.cancel()
                pending.remove(k, result)
            }
        }
    }

    /** 起工位线程（只起一次；看门狗放弃一个卡住的工位后会再补一个）。 */
    private fun ensurePool() {
        if (poolStarted.compareAndSet(false, true)) {
            repeat(WORKERS) { spawnWorker() }
        }
    }

    /**
     * 目录预热：把整个目录的封面排进后台队列。
     *
     * 为什么需要它：取一张要 2~12 秒（机械盘 seek + SMB 往返），而用户在一屏上
     * 通常只停留几秒。只按「可见」触发的话，一个 91 个文件夹的目录滚一遍也就能出十几张。
     * 排进预热队列后，界面看到哪就先出哪张，其余的慢慢补齐，下次进来走缓存。
     *
     * @param entries 当前目录的条目（已在界面里排好序）
     */
    fun warmUp(
        context: Context,
        entries: List<Entry>,
        cifs: CIFSContext?,
        /** 只排这个下标区间（窗口化）；null 表示整个列表 */
        window: IntRange? = null,
    ) {
        if (cifs == null || entries.isEmpty()) return
        ensurePool()
        val scope = warmSeq.incrementAndGet()
        warmScope = scope
        var queued = 0
        for ((index, entry) in entries.withIndex()) {
            if (window != null && index !in window) continue
            if (entry.kind != EntryKind.SMB) continue
            if (!entry.isDir && !isVideoName(entry.name)) continue   // 字幕/iso/torrent 取不了帧
            if (isBlocked(entry)) continue                      // 用户屏蔽的目录不预热
            if (queued >= WARM_LIMIT) break
            val k = key(entry)
            if (negative.contains(k) || skipped.contains(k)) continue
            if (hasCache(context, entry)) continue
            var created = false
            val result = pending.computeIfAbsent(k) {
                created = true
                CompletableDeferred()
            }
            if (!created) continue          // 界面上已经在要这张了，别重复排
            if (warmQueue.trySend(Req(context, entry, cifs, result, scope)).isSuccess) queued++
        }
        if (queued > 0) Diagnostics.log("Thumb", "预热 " + queued + " 张（" + (entries.firstOrNull()?.path ?: "") + "）")
    }

    /**
     * 滚动开始/结束：滚动中暂停预热，停下后由调用方补当前可见窗口。
     *
     * 机械盘 + 2 路 1 MB 预读时，封面生成会把列举/滚动拖慢，也明显费电。
     */
    fun setPaused(value: Boolean) {
        if (paused != value) {
            paused = value
            Diagnostics.log("Thumb", if (value) "滚动中，暂停封面生成" else "滚动停止，恢复封面生成")
        }
    }

    /** 离开目录 / 断开 NAS：作废还没开始的预热请求。 */
    fun cancelWarmUp() {
        warmScope = warmSeq.incrementAndGet()
        // 离开目录时可能正好停在"滚动中"的状态，别把暂停状态留给下一个目录
        paused = false
    }

    private fun spawnWorker() {
        // 线程上限：以前每次超时都补一个，坏文件多了会越积越多、互相抢机械盘 IO
        if (startedWorkers.get() >= MAX_WORKERS) {
            Diagnostics.log("Thumb", "worker 已达上限 " + MAX_WORKERS + "，不再补")
            return
        }
        startedWorkers.incrementAndGet()
        Thread({
            while (true) {
                // 暂停时不取新任务：队列里的请求留着，恢复后继续
                if (paused) {
                    Thread.sleep(150)
                    continue
                }
                handle(nextRequest())
            }
        }, "thumb-worker").apply {
            isDaemon = true
            start()
        }
    }

    /** 先取界面在等的，再取预热的；两个都空就阻塞等任意一个有。 */
    private fun nextRequest(): Req {
        queue.tryReceive().getOrNull()?.let { return it }
        warmQueue.tryReceive().getOrNull()?.let { return it }
        return runBlocking {
            select {
                queue.onReceive { it }
                warmQueue.onReceive { it }
            }
        }
    }

    private fun handle(req: Req) {
        val k = key(req.entry)
        try {
            // 卡片滚走了（请求被取消）或已经换了目录：别再读 NAS 了
            if (!req.result.isActive) return
            if (req.scope != 0L && req.scope != warmScope) return
            req.result.complete(produce(req))
        } catch (t: Throwable) {
            Diagnostics.log("Thumb", "取封面异常 " + req.entry.name + "：" + (t.message ?: t.javaClass.simpleName))
            req.result.complete(null)
        } finally {
            pending.remove(k, req.result)
        }
    }

    /** 工位线程里的实际取图：缓存 → 找视频 → 取帧。 */
    private fun produce(req: Req): Bitmap? {
        val activeSource = java.util.concurrent.atomic.AtomicReference<SmbDataSource?>(null)
        val entry = req.entry
        val cifs = req.cifs
        cached(req.context, entry)?.let { return it }
        val k = key(entry)
        val settled = AtomicBoolean(false)
        val guard = watchdog.schedule({
            if (settled.compareAndSet(false, true)) {
                skipped.add(k)
                // 关键：真正把底层连接关掉，让卡在 native 里的读抛异常退出
                runCatching { activeSource.get()?.close() }
                spawnWorker()     // 这个工位大概率卡死了，补一个顶上
                Diagnostics.log("Thumb", "取封面超时（" + RENDER_TIMEOUT_MS / 1000 + "s），跳过：" + entry.name)
            }
        }, RENDER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        return try {
            val media = if (entry.isDir) firstVideoIn(entry, cifs) else entry
            // 文件夹封面：如果它里面第一个视频的封面已经有缓存，直接复刻一份，省一次解码
            if (entry.isDir && media != null) {
                cached(req.context, media)?.let { bitmap ->
                    memory.put(k, bitmap)
                    storeDisk(req.context, entry, bitmap)
                    Diagnostics.log("Thumb", "文件夹封面复用视频缓存 " + entry.name + " ← " + media.name)
                    return@produce bitmap
                }
            }
            if (media == null) {
                Diagnostics.log("Thumb", "文件夹里没有视频：" + entry.name)
                markNegative(req.context, entry, persist = false)
                null
            } else {
                renderTimed(req.context, cacheEntry = entry, media = media, cifs = cifs, activeSource = activeSource)
            }
        } finally {
            guard.cancel(false)
            settled.set(true)
        }
    }

    /**
     * 目录里的「第一个视频」。
     *
     * 先看本层；本层没有视频才往下找：按自然序进子目录，最多 [FIND_MAX_DEPTH] 层、
     * 总共只列举 [FIND_BUDGET] 个目录。这样 `剧名/Season 01/ep01.mkv`、
     * `电影/BDMV/STREAM/00001.m2ts` 这种结构都有封面，又不会在 NAS 上无限递归。
     */
    private fun firstVideoIn(dir: Entry, cifs: CIFSContext): Entry? {
        val started = System.currentTimeMillis()
        val direct = videosIn(dir, cifs)
        val found = if (direct.isNotEmpty()) direct.first()
        else descend(dir, cifs, 0, intArrayOf(FIND_BUDGET))
        Diagnostics.log(
            "Thumb",
            "文件夹封面找视频 " + (System.currentTimeMillis() - started) + "ms 本层=" + direct.size +
                " 命中=" + (found?.name ?: "无") + "：" + dir.name,
        )
        return found
    }

    private fun descend(dir: Entry, cifs: CIFSContext, depth: Int, budget: IntArray): Entry? {
        if (depth >= FIND_MAX_DEPTH) return null
        val subs = runCatching { listSmbDirectory(dir.path, cifs) }
            .getOrNull()
            ?.filter { it.isDir }
            ?.sortedWith(NATURAL_ORDER)
            ?: return null
        for (sub in subs) {
            if (budget[0] <= 0) return null
            budget[0]--
            val videos = videosIn(sub, cifs)
            if (videos.isNotEmpty()) return videos.first()
            descend(sub, cifs, depth + 1, budget)?.let { return it }
        }
        return null
    }

    private fun videosIn(dir: Entry, cifs: CIFSContext): List<Entry> =
        runCatching { listSmbDirectory(dir.path, cifs) }
            .getOrNull()
            ?.filter { !it.isDir && isVideoName(it.name) }
            ?.sortedWith(featureOrder(dir.name))
            .orEmpty()

    /** 取帧：把 [media] 的帧存到 [cacheEntry] 的缓存槽里（文件夹复用它里面视频的帧）。 */
    private fun renderTimed(
        context: Context,
        cacheEntry: Entry,
        media: Entry,
        cifs: CIFSContext,
        activeSource: java.util.concurrent.atomic.AtomicReference<SmbDataSource?>? = null,
    ): Bitmap? {
        val started = System.currentTimeMillis()
        val result = render(context, cacheEntry, media, cifs, activeSource)
        Diagnostics.log(
            "Thumb",
            "取帧 " + (System.currentTimeMillis() - started) + "ms " + (if (result != null) "ok" else "失败") +
                "：" + media.name,
        )
        return result
    }

    private fun render(
        context: Context,
        cacheEntry: Entry,
        media: Entry,
        cifs: CIFSContext,
        activeSource: java.util.concurrent.atomic.AtomicReference<SmbDataSource?>? = null,
    ): Bitmap? {
        val started = System.currentTimeMillis()
        var source: SmbDataSource? = null
        var retriever: MediaMetadataRetriever? = null
        return try {
            source = SmbDataSource(media.path, cifs)
            activeSource?.set(source)
            retriever = MediaMetadataRetriever()
            retriever.setDataSource(source)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            if (durationMs <= 0) {
                // 读不到时长多半是临时失败（NAS 忙/唤醒中），不写负缓存
                markNegative(context, cacheEntry, persist = false)
                null
            } else {
                val bitmap = grabFrame(retriever, media, durationMs)
                if (bitmap != null) {
                    memory.put(key(cacheEntry), bitmap)
                    storeDisk(context, cacheEntry, bitmap)
                    Diagnostics.log(
                        "Thumb",
                        (if (cacheEntry.isDir) "文件夹封面 " + cacheEntry.name + " ← " else "生成封面 ") +
                            media.name + " 用时 " + (System.currentTimeMillis() - started) + "ms",
                    )
                } else {
                    Diagnostics.log("Thumb", "解不出可用的帧，先用图标：" + media.name)
                    // 同上：只有"这次真的解不出来"，不代表以后也不行（换解码器/重试可能成功）
                    markNegative(context, cacheEntry, persist = false)
                }
                bitmap
            }
        } catch (t: Throwable) {
            Diagnostics.log(
                "Thumb",
                "取封面失败 " + media.name + "：" + (t.message ?: t.javaClass.simpleName),
            )
            markNegative(context, cacheEntry, persist = false)
            null
        } finally {
            runCatching { retriever?.release() }
            runCatching { source?.close() }
        }
    }

    /**
     * 取样点按**片长百分比**走，而不是固定「10~30 秒」。
     *
     * 固定秒数等于永远落在开头：动画前 1~2 分钟是 OP、标题卡、赞助商，实拍片前 1 分钟是
     * 厂标和台标（截图里 BLAME! 取到 NETFLIX 台标就是这么来的）。按比例从 25% 起取，
     * 基本都落在正片里；第一张就"有内容"时直接用，省掉多余的解码。
     *
     * 路径哈希只用来加一点点抖动（同一部片每次还是同一帧，缓存稳定）。
     */
    private fun grabFrame(retriever: MediaMetadataRetriever, media: Entry, durationMs: Long): Bitmap? {
        val jitter = (abs(media.path.hashCode()) % 41) / 1000f        // 0~4%
        var best: Bitmap? = null
        var bestScore = Int.MIN_VALUE
        val trace = StringBuilder()
        val pcts = samplePctsFor(media)
        for (base in pcts) {
            val pct = (base + jitter).coerceAtMost(0.9f)
            val t = (durationMs * pct).toLong().coerceAtLeast(1_000L)
            val frame = runCatching {
                retriever.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }.getOrNull() ?: continue
            val scaled = scale(frame)
            val score = contentScore(scaled)
            trace.append((pct * 100).toInt()).append('%').append('=').append(score).append(' ')
            if (score >= GOOD_SCORE) {
                Diagnostics.log("Thumb", "取样 " + media.name + " → " + trace)
                return scaled
            }
            if (score > bestScore) {
                bestScore = score
                best = scaled
            }
        }
        if (best == null) {
            // 关键帧都取不到时再试「就近帧」：某些编码/容器只有非关键帧能解
            for (base in samplePctsFor(media)) {
                val pct = (base + jitter).coerceAtMost(0.9f)
                val t = (durationMs * pct).toLong().coerceAtLeast(1_000L)
                val frame = runCatching {
                    retriever.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                }.getOrNull() ?: continue
                return scale(frame)
            }
        }
        Diagnostics.log("Thumb", "取样都不理想（" + bestScore + "）：" + media.name + " → " + trace)
        return best   // 实在都不理想（黑场、纯色卡）也留一张，总比图标强
    }

    /**
     * 「像不像正片画面」的粗略打分：亮度标准差越大，细节越多。
     *
     * 台标/标题卡的特征是**大片纯色**——黑底白字、白底 logo，标准差都很小；
     * 再加一条：极暗或极亮整体扣分。这里只做 24×14 个采样点，开销可以忽略。
     */
    private fun contentScore(bitmap: Bitmap): Int {
        val cols = 24
        val rows = 14
        var sum = 0L
        var sumSq = 0L
        var n = 0
        for (r in 0 until rows) {
            val y = ((bitmap.height * (r + 0.5f)) / rows).toInt().coerceIn(0, bitmap.height - 1)
            for (c in 0 until cols) {
                val x = ((bitmap.width * (c + 0.5f)) / cols).toInt().coerceIn(0, bitmap.width - 1)
                val p = bitmap.getPixel(x, y)
                val luma = ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                sum += luma
                sumSq += luma.toLong() * luma
                n++
            }
        }
        if (n == 0) return -1000
        val mean = sum / n
        val variance = (sumSq / n - mean.toDouble() * mean).coerceAtLeast(0.0)
        val sd = kotlin.math.sqrt(variance).toInt()
        val penalty = when {
            mean < 20 -> 200      // 黑场
            mean > 236 -> 60      // 纯白字幕卡
            else -> 0
        }
        return sd - penalty
    }

    private fun scale(source: Bitmap): Bitmap {
        val w = THUMB_W
        val h = (source.height.toFloat() * w / source.width).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(source, w, h.coerceAtMost(THUMB_H * 2), true) }
            .getOrDefault(source)
    }

    private fun storeDisk(context: Context, entry: Entry, bitmap: Bitmap) {
        val file = File(dir(context), fileName(entry) + ".jpg")
        val tmp = File(file.parentFile, file.name + ".tmp")
        runCatching {
            tmp.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        }
        if (writesSinceTrim.incrementAndGet() >= TRIM_EVERY) {
            writesSinceTrim.set(0)
            runCatching { trim(context) }
        }
    }

    /**
     * [persist] = false 只在本进程内记一笔：空文件夹随时可能被放进新片，
     * 不该让它 7 天没有封面。
     */
    private fun markNegative(context: Context, entry: Entry, persist: Boolean = true) {
        negative.add(key(entry))
        if (!persist) return
        runCatching { File(dir(context), fileName(entry) + ".none").writeText("") }
    }

    /** 超过 100MB 或超过 90 天没访问的文件会被清掉。 */
    private fun trim(context: Context) {
        val files = dir(context).listFiles() ?: return
        val now = System.currentTimeMillis()
        var total = 0L
        val alive = ArrayList<File>(files.size)
        for (f in files) {
            val age = now - f.lastModified()
            if (age > TTL_MS || (f.name.endsWith(".none") && age > NEGATIVE_TTL_MS)) {
                f.delete()
                continue
            }
            total += f.length()
            alive.add(f)
        }
        if (total <= MAX_DISK_BYTES) return
        // 从最久没访问的开始删，直到回到上限以内
        alive.sortBy { it.lastModified() }
        for (f in alive) {
            if (total <= MAX_DISK_BYTES) break
            total -= f.length()
            f.delete()
        }
    }

    fun cacheSizeBytes(context: Context): Long =
        dir(context).listFiles()?.sumOf { it.length() } ?: 0L

    fun cacheCount(context: Context): Int =
        dir(context).listFiles()?.count { it.name.endsWith(".jpg") } ?: 0

    fun clear(context: Context) {
        // 先把还在排队的请求作废，免得清完又被写回去
        cancelWarmUp()
        pending.values.forEach { it.cancel() }
        pending.clear()
        dir(context).listFiles()?.forEach { it.delete() }
        memory.evictAll()
        negative.clear()
        skipped.clear()
        writesSinceTrim.set(0)
    }
}

/** EP2 排在 EP10 前面：文件夹封面要稳定地落在「第 1 集」。 */
private val NATURAL_ORDER = compareBy<Entry>({ Playlist.naturalKey(it.name) }, { it.name.lowercase() })

/**
 * 挑「正片」用的顺序：与文件夹名重合越多越像正片，带集数的再靠前，
 * CM / NC / PV / 预告 这些特典和几十 MB 的小片子往后放，最后才按自然序。
 *
 * `[FLsnow][Prisma-Illya_Sekka][CMs]` 那种是纯自然序排到了前面；
 * `The.Martian.../RARBG.com.mp4` 这种是目录里混进了发布组的广告片。
 */
private fun featureOrder(folderName: String): Comparator<Entry> = compareBy(
    { featureRank(it, folderName) },
    { Playlist.naturalKey(it.name) },
    { it.name.lowercase() },
)

private fun featureRank(entry: Entry, folderName: String): Int {
    val base = entry.name.substringBeforeLast('.', entry.name).lowercase()
    var rank = 0
    rank -= 20 * nameOverlap(folderName, base)          // 和目录名重合的词越多越像正片
    if (Playlist.numberIn(entry.name) != null) rank -= 60
    if (isExtra(base)) rank += 80
    // 几十 MB 以下的多半是广告/花絮，除非目录里只有它
    if (entry.size in 1 until 20L * 1024 * 1024) rank += 40
    return rank
}

/** 目录名里 ≥4 字符的词，有几个出现在候选文件名里。 */
private fun nameOverlap(folderName: String, base: String): Int {
    val tokens = folderName.lowercase()
        .split(NON_WORD)
        .filter { it.length >= 4 && it.any { c -> !c.isDigit() } }
        .distinct()
    if (tokens.isEmpty()) return 0
    return tokens.count { it in base }.coerceAtMost(8)
}

private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

/** 被括号/横线/下划线包住的特典标记；必须独立成词，免得误伤 EDENS ZERO 这类标题。 */
private val EXTRA_TOKEN = Regex(
    """[\[\(（【\-_ .](cms?|ncop|nced|nc|pvs?|pv|previews?|teasers?|trailers?|samples?|menus?|credits?|sps?|op|ed)[\]\)）】\-_ .]"""
)

private val EXTRA_CJK = listOf("预告", "花絮", "特典", "片头", "片尾", "菜单", "字幕组招募")

private fun isExtra(baseName: String): Boolean =
    EXTRA_TOKEN.containsMatchIn(baseName) || EXTRA_CJK.any { it in baseName }

/**
 * 用 jcifs 的随机读实现 [MediaDataSource]。
 *
 * 带 1MB 读缓冲：MMR 通常顺序读一小段再跳一次，缓冲能显著减少 SMB 往返；
 * 大跳（去文件尾部找 moov）则直接 seek 重新填充。
 */
private class SmbDataSource(
    path: String,
    private val cifs: CIFSContext,
) : MediaDataSource() {

    private val file = SmbRandomAccessFile(path, "r", SmbFile.FILE_SHARE_READ, cifs)
    private val total = runCatching { file.length() }.getOrDefault(-1L)
    private val buffer = ByteArray(1024 * 1024)
    private var bufferStart = -1L
    private var bufferLength = 0
    private val lock = Any()
    @Volatile private var closed = false

    /** 超过这个时刻就认为"这次取帧已经超时"，后续读直接失败，让 worker 尽快释放。 */
    private val deadlineMs = System.currentTimeMillis() + 8_000L   // 与 NasThumbnails.RENDER_TIMEOUT_MS 一致

    private fun timedOut(): Boolean = System.currentTimeMillis() > deadlineMs

    override fun getSize(): Long = total

    override fun readAt(position: Long, out: ByteArray, offset: Int, size: Int): Int {
        if (closed) throw java.io.IOException("thumbnail source closed")
        // 必须抛异常：返回 -1 会被 MediaMetadataRetriever 当成"再试一次"，它会在 native 里空转
        if (timedOut()) throw java.io.IOException("thumbnail deadline exceeded")
        if (total in 0 until position) return -1
        synchronized(lock) {
            if (closed) return -1
            if (position < bufferStart || position + size > bufferStart + bufferLength) {
                if (!fill(position)) return -1
            }
            val local = (position - bufferStart).toInt()
            val available = bufferLength - local
            if (available <= 0) return -1
            val copy = minOf(size, available)
            System.arraycopy(buffer, local, out, offset, copy)
            return copy
        }
    }

    private fun fill(position: Long): Boolean {
        if (timedOut()) return false
        return try {
            file.seek(position)
            var read = 0
            while (read < buffer.size) {
                val n = file.read(buffer, read, buffer.size - read)
                if (n <= 0) break
                read += n
            }
            bufferStart = position
            bufferLength = read
            read > 0
        } catch (t: Throwable) {
            bufferStart = -1
            bufferLength = 0
            Diagnostics.log("Thumb", "SMB 读取失败 pos=" + position + "：" + (t.message ?: "?"))
            false
        }
    }

    override fun close() {
        closed = true
        runCatching { file.close() }
    }
}
