package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 同名字幕匹配的回归测试。 */
class SubtitleMatchTest {

    @Test
    fun `完全同名命中`() {
        assertTrue(SubtitleMatch.isMatch("movie.mkv", "movie.srt"))
    }

    @Test
    fun `点分语言后缀命中`() {
        assertTrue(SubtitleMatch.isMatch("ep01.mkv", "ep01.chs.ass"))
        assertTrue(SubtitleMatch.isMatch("ep01.mkv", "ep01.zh-CN.srt"))
        assertTrue(SubtitleMatch.isMatch("ep01.mkv", "ep01.简体&英文.ass"))
    }

    @Test
    fun `下划线与空格后缀命中`() {
        assertTrue(SubtitleMatch.isMatch("ep01.mkv", "ep01_chs.srt"))
        assertTrue(SubtitleMatch.isMatch("ep01.mkv", "ep01 chs.srt"))
        assertTrue(SubtitleMatch.isMatch("ep01.mkv", "ep01[chs].srt"))
        assertTrue(SubtitleMatch.isMatch("ep01.mkv", "ep01(chs).srt"))
    }

    @Test
    fun `不同片子不命中`() {
        assertFalse(SubtitleMatch.isMatch("ep01.mkv", "ep02.chs.ass"))
        assertFalse(SubtitleMatch.isMatch("movie.mkv", "other.mkv.srt"))
    }

    @Test
    fun `非字幕扩展名不算字幕`() {
        assertFalse(SubtitleMatch.isMatch("ep01.mkv", "ep01.chs.mkv"))
        assertFalse(SubtitleMatch.isSubtitleFile("ep01.mkv"))
        assertTrue(SubtitleMatch.isSubtitleFile("ep01.ASS"))
    }

    @Test
    fun `空名字不命中`() {
        assertFalse(SubtitleMatch.isMatch("", "x.srt"))
        assertFalse(SubtitleMatch.isMatch("x.mkv", ""))
    }

    @Test
    fun `中文打分顺序`() {
        assertEquals(3, SubtitleMatch.chineseScore("x.chs.srt"))
        assertEquals(3, SubtitleMatch.chineseScore("x.简体.srt"))
        assertEquals(2, SubtitleMatch.chineseScore("x.中文.srt"))
        assertEquals(1, SubtitleMatch.chineseScore("x.cht.srt"))
        assertEquals(0, SubtitleMatch.chineseScore("x.eng.srt"))
    }

    @Test
    fun `多条候选时中文优先且最多三条`() {
        val picked = SubtitleMatch.pick(
            "ep01.mkv",
            listOf("ep01.eng.srt", "ep01.chs.ass", "ep01.cht.ass", "ep01.简体.srt", "ep02.chs.ass"),
        )
        assertEquals(3, picked.size)
        assertTrue(picked.contains("ep01.chs.ass"))
        assertFalse(picked.contains("ep02.chs.ass"))
    }

    @Test
    fun `少于等于三条时保持原顺序`() {
        val picked = SubtitleMatch.pick("ep01.mkv", listOf("ep01.cht.ass", "ep01.chs.ass"))
        assertEquals(listOf("ep01.cht.ass", "ep01.chs.ass"), picked)
    }
}
