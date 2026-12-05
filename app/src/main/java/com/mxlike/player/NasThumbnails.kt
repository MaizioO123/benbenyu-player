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
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * NAS 视频封面。
 *
 * libVLC 的 Java 绑定没有抓帧 API，所以走「系统解码器 + 自建 SMB 数据源」：
 * jcifs 的 [SmbRandomAccessFile] 提供随机读，包一层 [MediaDataSource] 交给
 * [MediaMetadataRetriever] 取帧。取帧位置策略照抄 MX：随机落在 10~30 秒，
 * 遇到黑帧按 duration/5 往后挪，最多试 5 次。
 *
 * 缓存分三层：内存 LruCache → 磁盘 JPEG（100MB LRU，30 天 TTL）→ 现场生成。
 * 失败项写 `.none` 标记，7 天内不再重试。
 */
object NasThumbnails {

    private const val DIR_NAME = "thumbs"
    private const val MAX_DISK_BYTES = 100L * 1024 * 1024
    private const val TTL_MS = 30L * 24 * 3600 * 1000
    private const val NEGATIVE_TTL_MS = 7L * 24 * 3600 * 1000
    private const val THUMB_W = 480
    private const val THUMB_H = 270
    private const val READ_AHEAD = 1024 * 1024
    private const val TIMEOUT_MS = 8_000L
    private const val CANDIDATES = 5

    /** 同时只跑 2 个取帧任务：MMR 很重，列表快速滚动时不能无限开线程。 */
    private val slots = Semaphore(2)

    private val memory = object : LruCache<String, Bitmap>(32) {}

    /** 本次会话里判定失败过的 key，避免同一目录反复重试。 */
    private val negative = HashSet<String>()

    private fun dir(context: Context): File =
        File(context.cacheDir, DIR_NAME).apply { mkdirs() }

    private fun key(entry: Entry): String {
        // 不带凭据：换账号看到同一个文件时仍然复用同一张图
        return entry.path + "|" + entry.size + "|" + entry.modified
    }

    private fun fileName(entry: Entry): String =
        Integer.toHexString(key(entry).hashCode()) + "_" + entry.size.toString(36)

    fun cached(context: Context, entry: Entry): Bitmap? {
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
    fun hasCache(context: Context, entry: Entry): Boolean =
        memory.get(key(entry)) != null || File(dir(context), fileName(entry) + ".jpg").exists()

    /**
     * 取封面。**阻塞**，必须在 IO 线程调用；拿不到就返回 null（调用方回退类型图标）。
     * 只对 SMB 视频生效。
     */
    fun load(context: Context, entry: Entry, cifs: CIFSContext?): Bitmap? {
        if (entry.isDir || entry.kind != EntryKind.SMB) return null
        cached(context, entry)?.let { return it }
        val k = key(entry)
        if (negative.contains(k)) return null
        if (cifs == null) return null
        // 并发满了就排队等（最多 10 秒）：可见项要都能轮到，不能直接放弃
        if (!slots.tryAcquire(10, TimeUnit.SECONDS)) return null
        val started = System.currentTimeMillis()
        var source: SmbDataSource? = null
        var retriever: MediaMetadataRetriever? = null
        return try {
            source = SmbDataSource(entry.path, cifs)
            retriever = MediaMetadataRetriever()
            retriever.setDataSource(source)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            if (durationMs <= 0) {
                markNegative(context, entry)
                null
            } else {
                val bitmap = grabFrame(retriever, entry, durationMs)
                if (bitmap != null) {
                    memory.put(k, bitmap)
                    storeDisk(context, entry, bitmap)
                    Diagnostics.log(
                        "Thumb",
                        "生成封面 " + entry.name + " 用时 " + (System.currentTimeMillis() - started) + "ms",
                    )
                } else {
                    markNegative(context, entry)
                }
                bitmap
            }
        } catch (t: Throwable) {
            Diagnostics.log("Thumb", "取封面失败 " + entry.name + "：" + (t.message ?: t.javaClass.simpleName))
            markNegative(context, entry)
            null
        } finally {
            runCatching { retriever?.release() }
            runCatching { source?.close() }
            slots.release()
        }
    }

    /**
     * 依次尝试若干个时间点，跳过几乎全黑的帧（片头黑场、淡入）。
     * 第一个点用路径哈希决定，保证同一部片每次取到同一帧、缓存稳定。
     */
    private fun grabFrame(retriever: MediaMetadataRetriever, entry: Entry, durationMs: Long): Bitmap? {
        val base = (10_000L + abs(entry.path.hashCode()) % 20_000L).coerceAtMost(durationMs / 3)
        val step = (durationMs / 5).coerceAtMost(10_000L)
        var t = base
        var best: Bitmap? = null
        for (i in 0 until CANDIDATES) {
            val frame = runCatching {
                retriever.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }.getOrNull()
            if (frame == null) {
                t += step
                continue
            }
            val scaled = scale(frame)
            if (!isTooDark(scaled)) return scaled
            if (best == null) best = scaled
            t += step
        }
        return best   // 全是黑帧就用第一张，总比没有强
    }

    private fun scale(source: Bitmap): Bitmap {
        val w = THUMB_W
        val h = (source.height.toFloat() * w / source.width).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(source, w, h.coerceAtMost(THUMB_H * 2), true) }
            .getOrDefault(source)
    }

    /** 采样 8x8 个点判断是不是黑场。 */
    private fun isTooDark(bitmap: Bitmap): Boolean {
        var sum = 0L
        var count = 0
        val stepX = (bitmap.width / 8).coerceAtLeast(1)
        val stepY = (bitmap.height / 8).coerceAtLeast(1)
        var y = stepY / 2
        while (y < bitmap.height) {
            var x = stepX / 2
            while (x < bitmap.width) {
                val c = bitmap.getPixel(x, y)
                sum += (c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)
                count++
                x += stepX
            }
            y += stepY
        }
        if (count == 0) return true
        return sum / (count * 3) < 18      // 平均亮度低于 18/255 视为黑场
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
        runCatching { trim(context) }
    }

    private fun markNegative(context: Context, entry: Entry) {
        negative.add(key(entry))
        runCatching { File(dir(context), fileName(entry) + ".none").writeText("") }
    }

    /** 超过 100MB 或超过 30 天没访问的文件会被清掉。 */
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
        dir(context).listFiles()?.forEach { it.delete() }
        memory.evictAll()
        negative.clear()
    }
}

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

    override fun getSize(): Long = total

    override fun readAt(position: Long, out: ByteArray, offset: Int, size: Int): Int {
        if (closed) return -1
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
