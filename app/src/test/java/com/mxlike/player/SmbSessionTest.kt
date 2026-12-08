package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [SmbSession] 的纯逻辑回归：凭据放哪儿、什么时候回退、编码对不对。
 *
 * 这几条都踩过坑：凭据进 MRL 会出现在日志里（0.9.50 之前），
 * 而路径不编码则中文名/空格播不了。
 */
class SmbSessionTest {

    @Test
    fun `默认不把凭据写进播放 MRL`() {
        val s = SmbSession()
        s.setCredentials("nasuser", "secret")
        val mrl = s.playbackMrl("smb://192.168.1.211/public/movie/embya.mkv")
        assertEquals("smb://192.168.1.211/public/movie/embya.mkv", mrl)
        assertFalse(mrl.contains("nasuser"))
        assertFalse(mrl.contains("secret"))
        assertTrue(s.useMediaOptions)
    }

    @Test
    fun `回退模式才把凭据写回 URL 并且做编码`() {
        val s = SmbSession()
        s.setCredentials("nasuser", "p@ss word")
        s.enableUrlFallback()
        val mrl = s.playbackMrl("smb://192.168.1.211/public/movie/剧集 01.mkv")
        assertTrue(mrl.startsWith("smb://nasuser:p%40ss%20word@192.168.1.211/"), "实际：$mrl")
        assertTrue(mrl.endsWith("%E5%89%A7%E9%9B%86%2001.mkv"), "中文和空格要编码，实际：$mrl")
        assertFalse(s.useMediaOptions, "回退后不再走媒体选项")
    }

    @Test
    fun `字幕 MRL 始终带凭据`() {
        val s = SmbSession()
        s.setCredentials("nasuser", "secret")
        val mrl = s.subtitleMrl("smb://host/share/a.srt")
        assertEquals("smb://nasuser:secret@host/share/a.srt", mrl)
    }

    @Test
    fun `没有用户名时不走媒体选项`() {
        val s = SmbSession()
        s.setCredentials("", "")
        assertFalse(s.useMediaOptions)
        assertTrue(s.credentialLog() == null)
        assertEquals("smb://host/share/a.mkv", s.playbackMrl("smb://host/share/a.mkv"))
    }

    @Test
    fun `设置凭据会去掉用户名两端空格`() {
        val s = SmbSession()
        s.setCredentials("  nasuser  ", "secret")
        assertEquals("nasuser", s.user)
        assertEquals("secret", s.password)
    }

    @Test
    fun `回退标记一旦打开不会被后续设置凭据清掉`() {
        val s = SmbSession()
        s.setCredentials("nasuser", "secret")
        s.enableUrlFallback()
        s.setCredentials("nasuser", "secret")
        assertTrue(s.urlFallback, "本次会话保持回退，避免每次认证都重试一遍")
    }
}
