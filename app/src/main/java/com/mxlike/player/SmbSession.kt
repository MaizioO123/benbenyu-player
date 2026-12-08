package com.mxlike.player

import android.net.Uri
import org.videolan.libvlc.Media

/**
 * 一次 NAS 会话：凭据、MRL 拼装、媒体选项、整文件读取。
 *
 * 从 [PlayerEngine] 抽出来的原因：这些状态以前散在 2000 行的引擎里，改一处要翻半个文件。
 * 行为保持完全一致，几条不能动的规则（都踩过坑）：
 *
 * - **默认不把凭据写进 MRL**：日志/诊断里任何 URL 都不该出现账号密码。
 *   凭据优先走 libVLC 的 `:smb-user` / `:smb-pwd` 媒体选项（3.6 实测可用）。
 * - **认证失败才回退**：某些环境媒体选项不生效，[enableUrlFallback] 之后改成把凭据塞回
 *   URL 的 authority 段；**回退标记一旦打开，本次会话不再回退回去**（否则每次失败都要重试一遍）。
 * - **给 VLC 的 MRL 要逐段编码**，而给 jcifs 的路径必须解回原始名（jcifs 不认 `%XX`）。
 */
internal class SmbSession {

    var user: String = ""
        private set

    var password: String = ""
        private set

    /** 凭据是否已回退成"塞进 URL"的兼容模式。 */
    var urlFallback: Boolean = false
        private set

    fun setCredentials(user: String, password: String) {
        this.user = user.trim()
        this.password = password
    }

    fun enableUrlFallback() {
        urlFallback = true
    }

    /** 凭据是否应该走媒体选项（而不是塞进 MRL）。 */
    val useMediaOptions: Boolean
        get() = user.isNotEmpty() && !urlFallback

    /** 播放用的 MRL：默认不带凭据，回退模式下才带。 */
    fun playbackMrl(path: String): String =
        SmbUrl.encodePath(
            SmbUrl.buildSmbMrl(
                path,
                if (urlFallback) user else "",
                if (urlFallback) password else "",
            ),
        )

    /**
     * 外挂字幕用的 MRL：始终带凭据。
     *
     * 字幕是 libVLC 自己按 MRL 去读的，没有"媒体选项"这条路径可走，所以这里保持历史行为。
     */
    fun subtitleMrl(path: String): String =
        SmbUrl.encodePath(SmbUrl.buildSmbMrl(path, user, password))

    /** 日志用：只给用户名和密码长度，绝不记密码本身。 */
    fun credentialLog(): String? =
        if (useMediaOptions) "user=" + user + " pwdLen=" + password.length else null

    fun applyMediaOptions(media: Media) {
        if (!useMediaOptions) return
        media.addOption(":smb-user=" + user)
        media.addOption(":smb-pwd=" + password)
    }

    /**
     * 用当前凭据读一个 SMB 文件（字幕都很小，整块读）。
     *
     * MRL 里带凭据就用 MRL 里的（回退模式/字幕路径），没有就用当前会话凭据（媒体选项模式）。
     * 路径里的 `%XX` 要逐段解回来——jcifs 不认编码。
     */
    fun readBytes(mrl: String): ByteArray? = runCatching {
        val rest = mrl.substringAfter("smb://", "")
        if (rest.isEmpty()) return null
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val authority = rest.substring(0, slash)
        val at = authority.lastIndexOf('@')
        val mrlUser = if (at >= 0) Uri.decode(authority.substring(0, at).substringBefore(':')) else ""
        val mrlPass = if (at >= 0) Uri.decode(authority.substring(0, at).substringAfter(':', "")) else ""
        val effectiveUser = if (mrlUser.isNotBlank()) mrlUser else user
        val effectivePass = if (mrlUser.isNotBlank()) mrlPass else password
        val rawPath = rest.substring(slash).split('/').joinToString("/") { seg ->
            if (seg.isEmpty()) seg else Uri.decode(seg)
        }
        val url = "smb://" + authority.substring(at + 1) + rawPath
        val base = jcifs.context.BaseContext(jcifs.config.PropertyConfiguration(SmbTimeouts.properties()))
        val cifs = if (effectiveUser.isBlank()) base
        else base.withCredentials(jcifs.smb.NtlmPasswordAuthenticator("", effectiveUser, effectivePass))
        jcifs.smb.SmbFile(url, cifs).openInputStream().use { it.readBytes() }
    }.getOrNull()
}
