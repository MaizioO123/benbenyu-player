package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 时长冻结逻辑测试。 */
class DurationKeeperTest {

    @Test
    fun `解析完成前不冻结`() {
        val k = DurationKeeper()
        assertFalse(k.freezeIfReady(9_742_000L, parsed = false))
        assertFalse(k.isFrozen)
        assertEquals(9_742_000L, k.effective(9_742_000L))
    }

    @Test
    fun `解析完成后冻结并只冻一次`() {
        val k = DurationKeeper()
        assertTrue(k.freezeIfReady(9_742_000L, parsed = true))
        assertEquals(9_742_000L, k.frozenMs)
        // 后续再报不同的值也不覆盖
        assertFalse(k.freezeIfReady(11_000_000L, parsed = true))
        assertEquals(9_742_000L, k.frozenMs)
    }

    @Test
    fun `零值不冻结`() {
        val k = DurationKeeper()
        assertFalse(k.freezeIfReady(0L, parsed = true))
        assertFalse(k.isFrozen)
    }

    @Test
    fun `缓存值优先生效`() {
        val k = DurationKeeper()
        assertTrue(k.adoptCached(9_742_000L))
        assertFalse(k.freezeIfReady(1_000L, parsed = true))
        assertEquals(9_742_000L, k.effective(1_000L))
    }

    @Test
    fun `误报判定 离结尾一分钟以上才算提前`() {
        val k = DurationKeeper()
        k.forceSet(9_742_000L)
        assertTrue(k.looksPremature(4_959_000L))          // 1:22:39，明显提前
        assertFalse(k.looksPremature(9_700_000L))         // 差 42 秒，算正常收尾
        assertFalse(k.looksPremature(0L))
    }

    @Test
    fun `没有冻结值时不做提前判定`() {
        val k = DurationKeeper()
        assertFalse(k.looksPremature(1_000L))
    }

    @Test
    fun `报价偏差超过一成只记一次`() {
        val k = DurationKeeper()
        k.forceSet(9_742_000L)
        assertFalse(k.shouldLogMismatch(9_700_000L))      // 相差 < 10%
        assertTrue(k.shouldLogMismatch(11_000_000L))      // 相差 > 10%
        assertFalse(k.shouldLogMismatch(12_000_000L))     // 只记一次
    }

    @Test
    fun `短片不判价格偏差`() {
        val k = DurationKeeper()
        k.forceSet(30_000L)                               // 30 秒的片子
        assertFalse(k.shouldLogMismatch(60_000L))
    }

    @Test
    fun `重置后回到未冻结状态`() {
        val k = DurationKeeper()
        k.forceSet(1_000L)
        k.reset()
        assertFalse(k.isFrozen)
        assertTrue(k.freezeIfReady(2_000L, parsed = true))
    }
}
