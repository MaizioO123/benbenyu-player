package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 「不显示封面的目录」规则匹配测试。 */
class CoverRuleTest {

    @Test
    fun `英文规则按词匹配，不会误伤相似词`() {
        // 曾经的 bug：规则 eva 把 Evangelion 也屏蔽了
        assertTrue(CoverRule.isBlocked("EVA", "smb://nas/movie/EVA/", listOf("eva"), false))
        assertFalse(CoverRule.isBlocked("Evangelion", "smb://nas/movie/Evangelion/", listOf("eva"), false))
    }

    @Test
    fun `中文规则按包含匹配`() {
        assertTrue(CoverRule.isBlocked("私人收藏", "smb://nas/movie/私人收藏/", listOf("私人"), false))
    }

    @Test
    fun `规则为空不屏蔽`() {
        assertFalse(CoverRule.isBlocked("EVA", "smb://nas/movie/EVA/", emptyList(), false))
    }

    @Test
    fun `只看当前层时子目录不受影响`() {
        val child = "smb://nas/movie/EVA/Season1/"
        assertFalse(CoverRule.isBlocked("Season1", child, listOf("eva"), includeSubdirs = false))
    }

    @Test
    fun `勾选包含子目录后子目录也命中`() {
        val child = "smb://nas/movie/EVA/Season1/"
        assertTrue(CoverRule.isBlocked("Season1", child, listOf("eva"), includeSubdirs = true))
    }

    @Test
    fun `路径结尾写法可以指向某一层`() {
        assertTrue(CoverRule.isBlocked("任何名字", "smb://nas/movie/private/", listOf("movie/private"), false))
    }

    @Test
    fun `大小写不敏感且忽略尾部斜杠`() {
        assertTrue(CoverRule.isBlocked("eVa", "smb://nas/MOVIE/Eva/", listOf("EVA"), false))
        assertTrue(CoverRule.isBlocked("x", "smb://nas/x/", listOf("X"), false))
    }

    @Test
    fun `空规则行被忽略`() {
        assertEquals(listOf("魔戒", "eva"), CoverRule.parseRules("  魔戒 \n\n  eva  \n"))
    }
}
