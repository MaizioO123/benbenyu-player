package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackRecoveryTest {

    // ---------- 自动软解回退 ----------

    @Test
    fun `自动软解只在没切过且用户没干预时允许`() {
        val r = PlaybackRecovery()
        assertTrue(r.canAutoSoftRetry(hdrCompat = false, forceSoft = false))
        assertFalse(r.canAutoSoftRetry(hdrCompat = true, forceSoft = false))
        assertFalse(r.canAutoSoftRetry(hdrCompat = false, forceSoft = true))
    }

    @Test
    fun `自动软解只允许一次`() {
        val r = PlaybackRecovery()
        r.onAutoSoftRetry(12_000L)
        assertFalse(r.canAutoSoftRetry(hdrCompat = false, forceSoft = false))
        assertEquals(12_000L, r.takeResumeMs())
    }

    @Test
    fun `换片后可以重新自动软解一次`() {
        val r = PlaybackRecovery()
        r.onAutoSoftRetry(1_000L)
        r.resetForNewMedia()
        assertTrue(r.canAutoSoftRetry(hdrCompat = false, forceSoft = false))
        assertEquals(-1L, r.retryResumeMs)
    }

    // ---------- 手动切换节流 ----------

    @Test
    fun `手动切软解在 1 秒内被节流`() {
        val r = PlaybackRecovery()
        assertEquals(true, r.toggleManualSoft(nowMs = 10_000L, forceSoft = false, positionMs = 5_000L))
        assertNull(r.toggleManualSoft(nowMs = 10_500L, forceSoft = true, positionMs = 5_000L))
        assertEquals(false, r.toggleManualSoft(nowMs = 11_500L, forceSoft = true, positionMs = 5_100L))
    }

    @Test
    fun `手动切换会记录续播位置`() {
        val r = PlaybackRecovery()
        r.toggleManualSoft(nowMs = 1_000L, forceSoft = false, positionMs = 42_000L)
        assertEquals(42_000L, r.takeResumeMs())
        assertEquals(-1L, r.takeResumeMs(), "取过一次之后应该清空")
    }

    // ---------- 卡死恢复 ----------

    @Test
    fun `心跳连续两次不动才触发恢复`() {
        val r = PlaybackRecovery()
        assertFalse(r.onHeartbeatStalled())
        assertTrue(r.onHeartbeatStalled())
        assertEquals(1, r.stallRecoveryCount)
    }

    @Test
    fun `位置前进会清零未动的计数`() {
        val r = PlaybackRecovery()
        assertFalse(r.onHeartbeatStalled())
        r.onHeartbeatAdvanced()
        assertFalse(r.onHeartbeatStalled(), "前进过之后要重新数两次")
        assertEquals(0, r.stallRecoveryCount)
    }

    @Test
    fun `卡死恢复最多两次，之后只提示不重试`() {
        val r = PlaybackRecovery()
        repeat(2) {
            assertFalse(r.onHeartbeatStalled())
            assertTrue(r.onHeartbeatStalled())
        }
        // 第三次：哪怕连续不动也不再触发
        assertFalse(r.onHeartbeatStalled())
        assertFalse(r.onHeartbeatStalled())
        assertEquals(2, r.stallRecoveryCount)
    }

    // ---------- 假 EOF ----------

    @Test
    fun `假 EOF 只按中断救一次`() {
        val r = PlaybackRecovery()
        assertTrue(r.onBogusEnd(positionMs = 30_000L))
        assertEquals(30_000L, r.takeResumeMs())
        assertFalse(r.onBogusEnd(positionMs = 31_000L), "第二次应交给上层提示，避免死循环")
        assertEquals(1, r.bogusEndCount)
    }

    @Test
    fun `换片会重置假 EOF 计数`() {
        val r = PlaybackRecovery()
        r.onBogusEnd(1_000L)
        r.resetForNewMedia()
        assertTrue(r.onBogusEnd(2_000L))
    }
}
