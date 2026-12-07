package com.mxlike.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.ViewGroup
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 截图：和 MX Player 一样用 PixelCopy 拷贝视频 SurfaceView 的像素。
 *
 * libVLC 3.x 的 Java 绑定没有 takeSnapshot，所以只能从 Surface 抓。
 * 抓不到（部分机型硬件叠加层会返回黑图）时，退回用 MediaMetadataRetriever
 * 从当前文件解一帧（仅本地文件可用）。
 */
object Screenshots {

    private const val ALBUM = "笨笨鱼"

    // 读 SurfaceView 的宽高、以及 PixelCopy 本身都要求在主线程；显式标注后 lint 的 ThreadConstraint 才放行
    @androidx.annotation.MainThread
    fun capture(
        context: Context,
        layout: ViewGroup?,
        fallbackUri: Uri?,
        positionMs: Long,
        title: String,
        onDone: (String) -> Unit,
    ) {
        // 后台取帧/写文件，完成后把结果切回主线程（调用方多半是 UI 按钮的回调）
        val done: (String) -> Unit = { msg -> Handler(Looper.getMainLooper()).post { onDone(msg) } }
        val bg = { block: () -> Unit -> Thread(block, "screenshot-io").start() }
        val surfaceView = layout?.let {
            val id = context.resources.getIdentifier("surface_video", "id", context.packageName)
            if (id == 0) null else it.findViewById<SurfaceView>(id)
        }
        if (surfaceView == null || surfaceView.width <= 0 || surfaceView.height <= 0) {
            bg { captureFromRetriever(context, fallbackUri, positionMs, title, done) }
            return
        }
        val bitmap = runCatching {
            Bitmap.createBitmap(surfaceView.width, surfaceView.height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            bg { captureFromRetriever(context, fallbackUri, positionMs, title, done) }
            return
        }
        runCatching {
            PixelCopy.request(
                surfaceView,
                bitmap,
                { result ->
                    if (result == PixelCopy.SUCCESS && !isMostlyBlack(bitmap)) {
                        bg { saveBitmap(context, bitmap, title, positionMs, done) }
                    } else {
                        Diagnostics.log("Shot", "PixelCopy 失败或黑图 result=$result，改走解码取帧")
                        bg { captureFromRetriever(context, fallbackUri, positionMs, title, done) }
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }.onFailure {
            Diagnostics.log("Shot", "PixelCopy 抛异常：" + it.message)
            bg { captureFromRetriever(context, fallbackUri, positionMs, title, done) }
        }
    }

    @androidx.annotation.WorkerThread
    private fun captureFromRetriever(
        context: Context,
        uri: Uri?,
        positionMs: Long,
        title: String,
        onDone: (String) -> Unit,
    ) {
        if (uri == null) {
            onDone("截图失败：拿不到画面")
            return
        }
        val bitmap = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                retriever.getFrameAtTime(
                    positionMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                )
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
        if (bitmap == null) {
            onDone("截图失败：解码取帧失败")
        } else {
            saveBitmap(context, bitmap, title, positionMs, onDone)
        }
    }

    private fun isMostlyBlack(bitmap: Bitmap): Boolean {
        var dark = 0
        var total = 0
        val stepX = (bitmap.width / 12).coerceAtLeast(1)
        val stepY = (bitmap.height / 12).coerceAtLeast(1)
        var y = stepY / 2
        while (y < bitmap.height) {
            var x = stepX / 2
            while (x < bitmap.width) {
                val c = bitmap.getPixel(x, y)
                val lum = ((c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)) / 3
                if (lum < 12) dark++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && dark == total
    }

    @androidx.annotation.WorkerThread
    private fun saveBitmap(
        context: Context,
        bitmap: Bitmap,
        title: String,
        positionMs: Long,
        onDone: (String) -> Unit,
    ) {
        val name = fileName(title, positionMs)
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/" + ALBUM,
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri == null) error("MediaStore 插入失败")
                resolver.openOutputStream(uri)?.use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) error("PNG 压缩失败")
                } ?: error("无法打开输出流")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                Diagnostics.log("Shot", "已保存到相册 Pictures/" + ALBUM + "/" + name)
                onDone("已保存到相册：Pictures/" + ALBUM + "/" + name)
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    ALBUM,
                )
                if (!dir.exists() && !dir.mkdirs()) error("目录创建失败")
                val file = File(dir, name)
                FileOutputStream(file).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) error("PNG 压缩失败")
                }
                Diagnostics.log("Shot", "已保存 " + file.absolutePath)
                onDone("已保存：" + file.absolutePath)
            }
        }.onFailure {
            // 兜底：存到应用外部目录，至少不丢
            runCatching {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "")
                dir.mkdirs()
                val file = File(dir, name)
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                Diagnostics.log("Shot", "相册保存失败(" + it.message + ")，已存 " + file.absolutePath)
                onDone("已存到应用目录：" + file.absolutePath)
            }.onFailure { e2 ->
                onDone("截图保存失败：" + e2.message)
            }
        }
        bitmap.recycle()
    }

    private fun fileName(title: String, positionMs: Long): String {
        val base = title.substringBeforeLast('.').ifBlank { "snapshot" }
            .replace(Regex("""[\\\\/:*?"<>|]"""), "_")
            .take(60)
        val time = SimpleDateFormat("HH-mm-ss", Locale.US).format(Date())
        val pos = SimpleDateFormat("mm-ss", Locale.US)
        val totalSec = positionMs / 1000
        val stamp = String.format(Locale.US, "%02d-%02d-%02d", totalSec / 3600, totalSec % 3600 / 60, totalSec % 60)
        return base + "_" + stamp + "_" + time + ".png"
    }
}
