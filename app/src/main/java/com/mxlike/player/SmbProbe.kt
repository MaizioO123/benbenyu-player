package com.mxlike.player

import android.os.SystemClock
import java.net.URLDecoder
import java.util.Properties
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile

/**
 * 旁路探测：在"疑似读取失败"发生的那一刻，用**我们自己的** jcifs 连接去读同一个 SMB 文件。
 *
 * 目的不是修复，而是取证：
 * - jcifs 读成功 → NAS/网络是通的，问题出在 libVLC 自己的连接/状态
 * - jcifs 也失败 → 那一刻网络/NAS 确实不通
 *
 * 只写诊断日志，不参与播放逻辑。
 */
internal object SmbProbe {

    private const val TIMEOUT_MS = 8_000
    private const val CHUNK = 4 * 1024
    private const val TAIL_GAP = 14L * 1024 * 1024   // moov 一般在文件尾部这一段

    fun probe(mrl: String, note: String) {
        if (!mrl.startsWith("smb://", ignoreCase = true)) {
            Diagnostics.log("Probe", "$note：不是 SMB 源，跳过")
            return
        }
        Thread({
            val t0 = SystemClock.elapsedRealtime()
            var raf: SmbRandomAccessFile? = null
            try {
                val rest = mrl.substringAfter("smb://")
                val slash = rest.indexOf('/')
                if (slash <= 0) {
                    Diagnostics.log("Probe", "$note：地址解析失败")
                    return@Thread
                }
                val authority = rest.substring(0, slash)
                val at = authority.lastIndexOf('@')
                val user = if (at >= 0) URLDecoder.decode(authority.substring(0, at).substringBefore(':'), "UTF-8") else ""
                val pass = if (at >= 0) URLDecoder.decode(authority.substring(0, at).substringAfter(':', ""), "UTF-8") else ""
                val path = rest.substring(slash).split('/')
                    .joinToString("/") { seg -> if (seg.isEmpty()) seg else URLDecoder.decode(seg, "UTF-8") }
                val url = "smb://" + authority.substring(at + 1) + path

                val props = Properties().apply {
                    setProperty("jcifs.smb.client.responseTimeout", TIMEOUT_MS.toString())
                    setProperty("jcifs.smb.client.connTimeout", TIMEOUT_MS.toString())
                    setProperty("jcifs.smb.client.soTimeout", TIMEOUT_MS.toString())
                }
                val base = BaseContext(PropertyConfiguration(props))
                val ctx = if (user.isBlank()) base else base.withCredentials(NtlmPasswordAuthenticator("", user, pass))
                val file = SmbFile(url, ctx)

                val len = file.length()
                Diagnostics.log(
                    "Probe",
                    note + "：新建连接 length=" + len + " 用时 " + (SystemClock.elapsedRealtime() - t0) + "ms",
                )

                raf = SmbRandomAccessFile(file, "r")
                raf.open()
                val buf = ByteArray(CHUNK)

                val t1 = SystemClock.elapsedRealtime()
                raf.seek(0)
                val n1 = raf.read(buf, 0, CHUNK)
                Diagnostics.log("Probe", note + "：读文件头 " + n1 + " 字节，用时 " + (SystemClock.elapsedRealtime() - t1) + "ms")

                if (len > 2 * TAIL_GAP) {
                    val t2 = SystemClock.elapsedRealtime()
                    raf.seek(len - TAIL_GAP)
                    val n2 = raf.read(buf, 0, CHUNK)
                    Diagnostics.log(
                        "Probe",
                        note + "：读尾部(moov 区) " + n2 + " 字节，用时 " + (SystemClock.elapsedRealtime() - t2) + "ms",
                    )
                }
                Diagnostics.log("Probe", note + "：探测完成，总用时 " + (SystemClock.elapsedRealtime() - t0) + "ms → 网络与 NAS 正常")
            } catch (t: Throwable) {
                Diagnostics.log(
                    "Probe",
                    note + "：探测失败 " + t.javaClass.simpleName + " " + (t.message ?: "") +
                        "，用时 " + (SystemClock.elapsedRealtime() - t0) + "ms → 那一刻网络/NAS 不通",
                )
            } finally {
                runCatching { raf?.close() }
            }
        }, "smb-probe").start()
    }
}
