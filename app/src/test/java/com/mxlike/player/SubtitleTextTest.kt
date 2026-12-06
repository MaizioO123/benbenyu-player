package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 字幕编码判定测试（GBK / Big5 / UTF-8 / UTF-16）。 */
class SubtitleTextTest {

    private fun gbk(text: String) = text.toByteArray(charset("GB18030"))
    private fun big5(text: String) = text.toByteArray(charset("Big5"))

    @Test
    fun `GBK 简体字幕被判为 GB18030 并转成 UTF-8`() {
        val bytes = gbk("1\r\n00:00:01,000 --> 00:00:02,000\r\n电台女声: 你是否坐得舒适?\r\n")
        val out = SubtitleText.toUtf8(bytes)
        assertNotNull(out)
        val text = String(out, Charsets.UTF_8)
        assertTrue(text.contains("电台女声"))
        assertTrue(text.contains("你是否坐得舒适"))
    }

    @Test
    fun `Big5 繁体字幕被判为 Big5 并转成 UTF-8`() {
        val bytes = big5("1\r\n00:00:01,000 --> 00:00:02,000\r\n電臺女聲: 你是否坐得舒適?\r\n")
        val out = SubtitleText.toUtf8(bytes)
        assertNotNull(out)
        val text = String(out, Charsets.UTF_8)
        assertTrue(text.contains("電臺女聲"), "实际解出：$text")
        assertTrue(text.contains("你是否坐得舒適"))
    }

    @Test
    fun `本来就是 UTF-8 的内容原样返回`() {
        val bytes = "字幕内容 abc".toByteArray(Charsets.UTF_8)
        val out = SubtitleText.toUtf8(bytes)
        assertNotNull(out)
        assertEquals("字幕内容 abc", String(out, Charsets.UTF_8))
    }

    @Test
    fun `UTF-8 BOM 会被去掉`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val body = "中文字幕".toByteArray(Charsets.UTF_8)
        val out = SubtitleText.toUtf8(bom + body)
        assertNotNull(out)
        assertEquals("中文字幕", String(out, Charsets.UTF_8))
    }

    @Test
    fun `UTF-16LE BOM 会被转换`() {
        val text = "繁体字幕"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        val out = SubtitleText.toUtf8(bytes)
        assertNotNull(out)
        assertEquals(text, String(out, Charsets.UTF_8))
    }

    @Test
    fun `空输入返回 null`() {
        assertNull(SubtitleText.toUtf8(ByteArray(0)))
    }

    @Test
    fun `纯 ASCII 不被破坏`() {
        val ascii = "1\n00:00:01,000 --> 00:00:02,000\nHello world\n".toByteArray(Charsets.US_ASCII)
        val out = SubtitleText.toUtf8(ascii)
        assertNotNull(out)
        assertEquals(String(ascii, Charsets.US_ASCII), String(out, Charsets.UTF_8))
    }
}
