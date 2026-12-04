package com.mxlike.player

import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断日志：把播放过程、解码器状态、surface 时序写进应用私有文件，
 * 用户可通过「分享诊断日志」把内容发出来。只记录状态，不记录画面/文件内容。
 */
object Diagnostics {

    private const val FILE_NAME = "benbenyu-diag.log"
    private const val MAX_BYTES = 512 * 1024L
    private const val SHARE_LIMIT = 200_000

    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val lock = Any()
    private var logFile: File? = null

    fun init(context: Context) {
        synchronized(lock) {
            if (logFile != null) return
            logFile = File(context.filesDir, FILE_NAME)
            val pkg = context.packageManager
            val info = runCatching {
                if (Build.VERSION.SDK_INT >= 28) {
                    pkg.getPackageInfo(context.packageName, 0).let {
                        it.versionName + " (" + it.longVersionCode + ")"
                    }
                } else {
                    @Suppress("DEPRECATION")
                    pkg.getPackageInfo(context.packageName, 0).let {
                        it.versionName + " (" + it.versionCode + ")"
                    }
                }
            }.getOrDefault("?")
            write("Diag", "===== app start =====")
            write(
                "Diag",
                "device=" + Build.MANUFACTURER + " " + Build.MODEL +
                    ", Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")" +
                    ", abis=" + Build.SUPPORTED_ABIS.joinToString(","),
            )
            write("Diag", "app=" + info)
        }
    }

    fun log(tag: String, message: String) {
        write(tag, message)
    }

    /** 用户手动打点：把当前播放状态一次性写下来，方便定位“就是这一刻黑屏”。 */
    fun mark(context: Context, note: String) {
        write("MARK", note)
    }

    fun rows(tag: String, rows: List<Pair<String, String>>) {
        rows.forEach { (label, value) -> write(tag, label + " = " + value) }
    }

    fun logPath(context: Context): String =
        File(context.filesDir, FILE_NAME).absolutePath

    /**
     * 抓一份本进程最近的 logcat 抄进诊断日志。
     *
     * libVLC 自己的报错（解码器初始化失败、读取超时、SMB 错误）只会进 logcat，
     * 不看这一段没法判断是"片源/网络卡了"还是"解码器出不来画面"。
     * 不需要权限：普通应用能读到自己进程的日志（logd 按 UID 放行）。
     */
    fun captureLogcat(@Suppress("UNUSED_PARAMETER") note: String = "") {
        Thread {
            write("Logcat", "---- logcat 抓取开始 ----")
            runCatching {
                val process = Runtime.getRuntime().exec(
                    arrayOf("logcat", "-d", "-v", "time", "-t", "1200"),
                )
                val text = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()
                val lines = text.lineSequence().filter { it.isNotBlank() && !it.contains("MxDiag") }
                val kept = ArrayList<String>()
                lines.forEach { kept.add(it) }
                kept.takeLast(900).forEach { write("Logcat", it) }
                write("Logcat", "---- logcat 抓取结束（" + kept.size + " 行） ----")
            }.onFailure { write("Logcat", "抓取失败：" + it.message) }
        }.start()
    }

    fun vlcLogPath(context: Context): String =
        File(context.filesDir, "vlc.log").absolutePath

    fun shareIntent(context: Context): Intent {
        val text = buildShareText(context)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "笨笨鱼player 诊断日志")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        return Intent.createChooser(intent, "分享诊断日志")
    }

    private fun buildShareText(context: Context): String {
        val sb = StringBuilder()
        sb.append("笨笨鱼player 诊断日志\n")
        sb.append("日志文件：").append(logPath(context)).append("\n\n")
        sb.append("---- app log ----\n")
        val appLog = runCatching { File(context.filesDir, FILE_NAME).readText() }.getOrDefault("")
        sb.append(if (appLog.length > SHARE_LIMIT) appLog.takeLast(SHARE_LIMIT) else appLog)
        val vlc = File(context.filesDir, "vlc.log")
        if (vlc.exists()) {
            val text = runCatching { vlc.readText() }.getOrDefault("")
            sb.append("\n---- vlc log (tail) ----\n")
            sb.append(if (text.length > SHARE_LIMIT) text.takeLast(SHARE_LIMIT) else text)
        }
        return sb.toString()
    }

    private fun write(tag: String, message: String) {
        val file = logFile ?: return
        val line = stamp.format(Date()) + " [" + Thread.currentThread().name + "] " + tag + ": " + message
        android.util.Log.d("MxDiag", line)
        synchronized(lock) {
            runCatching {
                if (file.exists() && file.length() > MAX_BYTES) {
                    val old = File(file.parentFile, FILE_NAME + ".1")
                    old.delete()
                    file.renameTo(old)
                }
                file.appendText(line + "\n")
            }
        }
    }
}
