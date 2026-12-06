package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * seek 节流状态机测试。
 *
 * 这两天的返工就是因为"防抖 vs 节流"搞错了，这里把行为钉死：
 * - 空闲 → 立即下发
 * - 连点 → 只排队，不重置计时；定时器到点下发最新目标
 */
class SeekCoalescerTest {

    @Test
    fun `空闲时立即下发`() {
        val c = SeekCoalescer()
        assertTrue(c.offer(10_000L, now = 100_000L))
        assertEquals(0, c.coalescedCount)
    }

    @Test
    fun `连点时不立即下发而是排队`() {
        val c = SeekCoalescer()
        assertTrue(c.offer(10_000L, 100_000L))
        c.markIssued(100_000L)
        assertFalse(c.offer(20_000L, 100_300L))    // 300ms 后：属于连点
        assertTrue(c.hasPending)
        assertEquals(20_000L, c.pendingTarget)
        assertTrue(c.isTimerArmed)
    }

    @Test
    fun `连点期间多次请求只更新目标，不重复挂定时器`() {
        val c = SeekCoalescer()
        c.offer(10_000L, 100_000L)
        c.markIssued(100_000L)
        assertFalse(c.offer(11_000L, 100_200L))
        assertTrue(c.isTimerArmed)
        assertFalse(c.offer(12_000L, 100_400L))
        assertFalse(c.offer(13_000L, 100_600L))
        assertEquals(13_000L, c.pendingTarget)
        assertEquals(3, c.coalescedCount)
    }

    @Test
    fun `定时器到点拿到的是最新目标`() {
        val c = SeekCoalescer()
        c.offer(10_000L, 100_000L)
        c.markIssued(100_000L)
        c.offer(11_000L, 100_200L)
        c.offer(22_000L, 100_400L)
        assertEquals(22_000L, c.fire())
        assertFalse(c.hasPending)
        assertFalse(c.isTimerArmed)
    }

    @Test
    fun `超过稳定窗口后恢复立即下发`() {
        val c = SeekCoalescer()
        c.offer(10_000L, 100_000L)
        c.markIssued(100_000L)
        assertTrue(c.offer(99_000L, 100_000L + 700L))   // > settleMs(650)
    }

    @Test
    fun `计时基准为刚开机时第一次也立即下发`() {
        val c = SeekCoalescer()
        // elapsedRealtime 很小（刚开机）时不能被误判成连点
        assertTrue(c.offer(5_000L, now = 10L))
    }

    @Test
    fun `重置后状态干净`() {
        val c = SeekCoalescer()
        c.offer(10_000L, 100_000L)
        c.markIssued(100_000L)
        c.offer(20_000L, 100_100L)
        c.reset()
        assertFalse(c.hasPending)
        assertFalse(c.isTimerArmed)
        assertEquals(0, c.coalescedCount)
        // 重置后视为空闲，下一次立即下发
        assertTrue(c.offer(30_000L, 100_200L))
    }

    @Test
    fun `取走合并计数后清零`() {
        val c = SeekCoalescer()
        c.offer(1L, 0L)
        c.markIssued(0L)
        c.offer(2L, 100L)
        c.offer(3L, 200L)
        assertEquals(2, c.takeCoalescedCount())
        assertEquals(0, c.coalescedCount)
    }

    @Test
    fun `fire 后没有目标时返回负数`() {
        val c = SeekCoalescer()
        assertEquals(-1L, c.fire())
    }
}
