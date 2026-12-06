package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 地址拼装/编码的回归测试。每条都对应一个真实出过的 bug。
 */
class SmbUrlTest {

    // ---------- 凭据注入 ----------

    @Test
    fun `普通 smb 地址会补上凭据`() {
        val out = SmbUrl.buildSmbMrl("smb://nas/share/movie.mkv", "user", "pass")
        assertEquals("smb://user:pass@nas/share/movie.mkv", out)
    }

    @Test
    fun `文件名里带 at 号时不能当成已有凭据`() {
        // 曾经的 bug：rest.contains("@") → 误判"已有凭据" → 匿名连接 → 整类文件播不了
        val url = "smb://nas/movie/a@b.mp4"
        val out = SmbUrl.buildSmbMrl(url, "user", "pass")
        assertEquals("smb://user:pass@nas/movie/a@b.mp4", out)
    }

    @Test
    fun `authority 里已有凭据时不重复添加`() {
        val url = "smb://alice:secret@nas/share/x.mkv"
        assertEquals(url, SmbUrl.buildSmbMrl(url, "user", "pass"))
    }

    @Test
    fun `用户名为空时原样返回`() {
        val url = "smb://nas/share/x.mkv"
        assertEquals(url, SmbUrl.buildSmbMrl(url, "", "pass"))
    }

    @Test
    fun `非 smb 协议不加 smb 凭据`() {
        val url = "http://nas:8080/x.mkv"
        assertEquals(url, SmbUrl.buildSmbMrl(url, "user", "pass"))
    }

    @Test
    fun `http 地址可以走通用凭据注入`() {
        val out = SmbUrl.withCredentials("http://nas:8080/movie.mkv", "u", "p")
        assertEquals("http://u:p@nas:8080/movie.mkv", out)
    }

    @Test
    fun `凭据里的特殊字符会被编码`() {
        val out = SmbUrl.buildSmbMrl("smb://nas/s/x.mkv", "u", "p@ss:w/rd")
        // 不能出现裸的 @ 或 / 破坏 authority
        assertTrue(out.startsWith("smb://u:"))
        assertTrue(out.contains("@nas/s/x.mkv"))
        assertEquals(1, out.substringBefore("/s/").count { it == '@' })
    }

    // ---------- 路径编码 ----------

    @Test
    fun `中文与空格被百分号编码且保留分隔符`() {
        val out = SmbUrl.encodePath("smb://nas/海盗 电台/x.mkv")
        assertEquals(
            "smb://nas/%E6%B5%B7%E7%9B%97%20%E7%94%B5%E5%8F%B0/x.mkv",
            out,
        )
    }

    @Test
    fun `方括号按 smb 惯例编码`() {
        val out = SmbUrl.encodePath("smb://nas/[FLsnow] x/ep01.mkv")
        assertEquals("smb://nas/%5BFLsnow%5D%20x/ep01.mkv", out)
    }

    @Test
    fun `没有 scheme 的字符串原样返回`() {
        assertEquals("/sdcard/x.mkv", SmbUrl.encodePath("/sdcard/x.mkv"))
    }

    @Test
    fun `编码不会动 scheme 与主机`() {
        val out = SmbUrl.encodePath("smb://user:p%40ss@nas/a b.mkv")
        assertTrue(out.startsWith("smb://user:p%40ss@nas/"))
        assertTrue(out.endsWith("a%20b.mkv"))
    }

    // ---------- 解码 ----------

    @Test
    fun `文件名解码能还原中文`() {
        assertEquals(
            "海盗电台.简体.srt",
            SmbUrl.decodedFileName("smb://nas/movie/%E6%B5%B7%E7%9B%97%E7%94%B5%E5%8F%B0.%E7%AE%80%E4%BD%93.srt"),
        )
    }

    @Test
    fun `文件名解码对未编码内容无副作用`() {
        assertEquals("ep01.mkv", SmbUrl.decodedFileName("smb://nas/ep01.mkv"))
    }

    @Test
    fun `编码解码可以来回`() {
        val raw = "海盗 电台 [BD] 01@1080p.mkv"
        assertEquals(raw, SmbUrl.percentDecode(SmbUrl.percentEncode(raw)))
    }

    @Test
    fun `percentEncode 保留 url 非保留字符`() {
        assertEquals("aZ09-_.!~*'()", SmbUrl.percentEncode("aZ09-_.!~*'()"))
    }

    @Test
    fun `percentEncode 编码斜杠与冒号`() {
        assertEquals("%2F%3A", SmbUrl.percentEncode("/:"))
    }
}
