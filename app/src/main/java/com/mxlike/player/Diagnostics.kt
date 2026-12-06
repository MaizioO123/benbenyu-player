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

    /** 轮转时保留的尾部：超过上限只丢更老的，绝不丢掉"刚写进去的那几条"。 */
    private const val KEEP_TAIL_BYTES = 64 * 1024

    private const val SHARE_LIMIT = 200_000

    /** 分享时附带的"较早记录"（.1）节选长度。 */
    private const val SHARE_OLD_LIMIT = 60_000

    /** logcat 抓取上限：只保留相关行，避免一次记录就涨 200KB。 */
    private const val LOGCAT_LINES = 250
    private const val LOGCAT_LINE_MAX = 400

    /**
     * 抓 logcat 时只留这些关键词所在的行。
     *
     * 以前是全量抓 1200 行，一次「记录状态」就能涨 200KB，直接把文件推过 512KB 轮转，
     * 结果刚写的 MARK 被搬进 .1、当前文件只剩 logcat 噪声——用户看到的就是"日志是空的"。
     */
    private val LOGCAT_KEEP = listOf(
        "VLC", "vlc", "MediaCodec", "OMX", "c2.android",
        "AndroidRuntime", "FATAL", "ANR in", "ActivityManager",
        "mxlike", "libc", "SMB", "smb", "avcodec",
    )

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
            runCatching {
                val process = Runtime.getRuntime().exec(
                    arrayOf("logcat", "-d", "-v", "time", "-t", "1200"),
                )
                val text = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()
                val relevant = text.lineSequence()
                    .filter { it.isNotBlank() && !it.contains("MxDiag") }
                    .filter { line -> LOGCAT_KEEP.any { line.contains(it) } }
                    .map { maskCredentials(it) }
                    .map { if (it.length > LOGCAT_LINE_MAX) it.substring(0, LOGCAT_LINE_MAX) + "…" else it }
                    .toList()
                val kept = relevant.takeLast(LOGCAT_LINES)
                write("Logcat", "---- logcat 抓取开始（相关 " + relevant.size + " 行，保留 " + kept.size + " 行） ----")
                kept.forEach { write("Logcat", it) }
                write("Logcat", "---- logcat 抓取结束 ----")
            }.onFailure { write("Logcat", "抓取失败：" + it.message) }
        }.start()
    }

    fun vlcLogPath(context: Context): String =
        File(context.filesDir, "vlc.log").absolutePath

    /**
     * 分享诊断日志：**以文件形式发**，不再把十几万字符塞进 Intent。
     *
     * 起因：分享面板在某些机型上"点了完全没反应"，而文本长度随日志增长（实测 27 万字符），
     * 分享面板预览大文本容易失败；改成附件（FileProvider）后 payload 很小，各家面板都吃。
     * 仍然附带一小段摘要文本，便于直接看关键信息。
     */
    fun shareIntent(context: Context): Intent {
        val full = shareText(context)
        val subject = "笨笨鱼player 诊断日志"
        val file = runCatching {
            File(context.cacheDir, "diag-share.txt").apply { writeText(full) }
        }.getOrNull()
        if (file != null) {
            val uri = runCatching {
                androidx.core.content.FileProvider.getUriForFile(
                    context,
                    context.packageName + ".diagfile",
                    file,
                )
            }.getOrNull()
            if (uri != null) {
                return Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, subject)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, summaryText(full))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }.let { Intent.createChooser(it, "分享诊断日志") }
            }
        }
        // 退路：文件分享不可用时，发截断后的文本（限制 60KB，避免面板噎住）
        val text = if (full.length > 60_000) full.take(60_000) + "\n…（已截断，共 " + full.length + " 字符）" else full
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        return Intent.createChooser(intent, "分享诊断日志")
    }

    /** 分享时附带的摘要：关键记录段 + 当前大小，方便对方一眼看到重点。 */
    private fun summaryText(full: String): String {
        val head = full.substringBefore("---- 最近记录")
        return if (head.length > 8_000) head.take(8_000) + "\n…（完整内容见附件）" else head + "\n（完整内容见附件）"
    }

    fun shareText(context: Context): String {
        val sb = StringBuilder()
        val current = File(context.filesDir, FILE_NAME)
        val rotated = File(context.filesDir, FILE_NAME + ".1")
        sb.append("笨笨鱼player 诊断日志\n")
        sb.append("日志文件：").append(current.absolutePath).append("\n")
        sb.append("当前大小：").append(if (current.exists()) current.length() else 0).append(" 字节")
        sb.append("；较早记录：").append(if (rotated.exists()) rotated.length() else 0).append(" 字节\n\n")

        // 关键记录无论被轮转/截断到哪，都单独抽出来放最前：
        // 用户点了「记录状态」却没在分享内容里看到它，是最难受的体验。
        val keyLines = ArrayList<String>()
        val keyRe = Regex("MARK:|State:|Stall:|EndReached|Probe:|误报|EncounteredError")
        listOf(rotated, current).forEach { f ->
            if (f.exists()) {
                runCatching {
                    f.useLines { lines -> lines.filter { keyRe.containsMatchIn(it) }.forEach { keyLines.add(it) } }
                }
            }
        }
        if (keyLines.isNotEmpty()) {
            sb.append("---- 关键记录（共 ").append(keyLines.size).append(" 行，含全部打点/卡死/假结束/探测） ----\n")
            keyLines.takeLast(300).forEach { sb.append(it).append("\n") }
            sb.append("\n")
        }

        sb.append("---- 最近记录（本文件） ----\n")
        val appLog = runCatching { current.readText() }.getOrDefault("")
        if (appLog.length > SHARE_LIMIT) {
            sb.append("（更早的 ").append(appLog.length - SHARE_LIMIT).append(" 字符已省略）\n")
            sb.append(appLog.takeLast(SHARE_LIMIT))
        } else {
            sb.append(appLog)
        }

        // 轮转出去的旧记录也要带上：以前只读当前文件，轮转一次就整段消失
        if (rotated.exists()) {
            val oldText = runCatching { rotated.readText() }.getOrDefault("")
            if (oldText.isNotEmpty()) {
                sb.append("\n\n---- 较早记录（").append(FILE_NAME).append(".1 的末尾 ").append(SHARE_OLD_LIMIT).append(" 字符） ----\n")
                sb.append(if (oldText.length > SHARE_OLD_LIMIT) oldText.takeLast(SHARE_OLD_LIMIT) else oldText)
            }
        }

        val vlc = File(context.filesDir, "vlc.log")
        if (vlc.exists()) {
            val text = runCatching { vlc.readText() }.getOrDefault("")
            sb.append("\n---- vlc log (tail) ----\n")
            sb.append(if (text.length > SHARE_LIMIT) text.takeLast(SHARE_LIMIT) else text)
        }
        val raw = sb.toString()
        // 出口闸门：即使前面某一环漏了脱敏，这里也要拦住
        val known = runCatching { SecureStore.loadPassword(context) }.getOrDefault("")
        val guarded = guardSecrets(raw, listOf(known))
        if (guarded != raw) {
            write("Guard", "导出前发现疑似凭据，已替换为 ***（长度 " + raw.length + " → " + guarded.length + "）")
        }
        write(
            "Share",
            "生成分享文本 " + guarded.length + " 字符；关键记录 " + keyLines.size + " 行（" +
                if (keyLines.isEmpty()) "无" else "最早 " + keyLines.first().take(19) + "，最晚 " + keyLines.last().take(19) + "）",
        )
        return guarded
    }

    /** 把 URL 里的 `用户:密码@` 脱敏。诊断包里绝不能出现 NAS 密码。 */
    internal fun maskCredentials(text: String): String =
        text.replace(Regex("//[^/@\\s]+:[^/@\\s]+@"), "//***:***@")

    /**
     * 导出前的最后一道闸：**能离开设备的文本里不允许出现凭据**。
     *
     * 覆盖三类：URL 里的 `user:pass@`、`password=`/`pwd=` 后面的值、以及调用方给出的已知口令
     * （应用里用 SecureStore 里存着的 NAS 密码）。纯函数，便于单测。
     */
    internal fun guardSecrets(text: String, knownSecrets: List<String> = emptyList()): String {
        var out = maskCredentials(text)
        out = out.replace(Regex("(?i)(password|passwd|pwd)\\s*=\\s*[^\\s&\"'<>]+"), "$1=***")
        knownSecrets.filter { it.length >= 4 }.forEach { secret ->
            if (out.contains(secret)) out = out.replace(secret, "***")
        }
        return out
    }

    private fun write(tag: String, message: String) {
        val file = logFile ?: return
        val line = stamp.format(Date()) + " [" + Thread.currentThread().name + "] " + tag + ": " + maskCredentials(message)
        android.util.Log.d("MxDiag", line)
        synchronized(lock) {
            runCatching {
                if (file.exists() && file.length() > MAX_BYTES) {
                    // 以前是 renameTo(.1)：把当前文件整个搬走，刚写进去的 MARK 也跟着搬家，
                    // 而分享只读当前文件 → 用户看到"日志是空的"。
                    // 现在：.1 留一份完整旧文件，当前文件只保留尾部，绝不丢刚写的记录。
                    val old = File(file.parentFile, FILE_NAME + ".1")
                    runCatching {
                        old.delete()
                        file.copyTo(old, overwrite = true)
                        val tail = file.readText().takeLast(KEEP_TAIL_BYTES)
                        file.writeText("---- 更早的记录已移到 " + FILE_NAME + ".1 ----\n" + tail)
                    }
                }
                file.appendText(line + "\n")
            }
        }
    }
}
