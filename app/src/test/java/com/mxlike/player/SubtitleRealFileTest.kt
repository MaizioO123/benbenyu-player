package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 用**真实字幕文件**验证编码判定（0.9.33 修乱码时只有合成样本，这里补真文件）。
 *
 * 两份样本取自 NAS 上的《海盗电台》，没有做任何转码：
 * - `pirate-gb18030.srt`   ：简中，GB18030，首句「电台女声: 你是否坐得舒适?」
 * - `pirate-gb18030-tc.srt`：繁中，Big5，首句「電臺女聲: 你是否坐得舒適?」
 *   （同一份文件若按 GB18030 强行解码会出现约 6090 个私用区字符，所以投票应当选 Big5）
 */
class SubtitleRealFileTest {

    private fun fixture(name: String): ByteArray {
        val stream = javaClass.getResourceAsStream("/fixtures/$name")
        assertNotNull(stream, "找不到测试样本 $name")
        return stream.use { it.readBytes() }
    }

    /** 解出来的文本不该有替换符（U+FFFD）或私用区字符（U+E000–U+F8FF）——那就是乱码。 */
    private fun assertNoGarbage(text: String) {
        val bad = text.count { it == '\uFFFD' || it in '\uE000'..'\uF8FF' }
        assertTrue(bad == 0, "解出 $bad 个乱码字符（替换符/私用区）")
    }

    @Test
    fun `真实 GB18030 简体字幕能转成正确 UTF-8`() {
        val out = SubtitleText.toUtf8(fixture("pirate-gb18030.srt"))
        assertNotNull(out)
        val text = String(out, Charsets.UTF_8)
        assertNoGarbage(text)
        assertTrue(text.contains("电台女声"), "首句应为「电台女声」，实际开头：${text.take(80)}")
        assertTrue(text.contains("你是否坐得舒适"))
        assertTrue(text.contains("00:00:27,402"), "时间轴应当保留")
    }

    @Test
    fun `真实 Big5 繁体字幕按 Big5 解而不是被 GB18030 猜错`() {
        val out = SubtitleText.toUtf8(fixture("pirate-gb18030-tc.srt"))
        assertNotNull(out)
        val text = String(out, Charsets.UTF_8)
        assertNoGarbage(text)
        assertTrue(text.contains("電臺女聲"), "首句应为「電臺女聲」，实际开头：${text.take(80)}")
        assertTrue(text.contains("你是否坐得舒適"))
    }
}
