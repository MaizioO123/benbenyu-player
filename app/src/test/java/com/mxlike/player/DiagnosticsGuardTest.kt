package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 导出闸门：任何能离开设备的文本都不许带凭据。 */
class DiagnosticsGuardTest {

    @Test
    fun `URL 凭据被替换`() {
        val out = Diagnostics.guardSecrets("smb://alice:s3cret@host/share/a.mp4")
        assertFalse(out.contains("s3cret"))
        assertTrue(out.contains("//***:***@host"))
    }

    @Test
    fun `password 等号后面的值被替换`() {
        val out = Diagnostics.guardSecrets("user=alice password=hunter2 pwd: x")
        assertFalse(out.contains("hunter2"))
        assertTrue(out.contains("password=***"))
    }

    @Test
    fun `已知口令出现在任意位置都被替换`() {
        val out = Diagnostics.guardSecrets("连接串 hunter2 出现在正文里", listOf("hunter2"))
        assertFalse(out.contains("hunter2"))
        assertTrue(out.contains("***"))
    }

    @Test
    fun `太短的已知口令不参与替换（避免误伤）`() {
        val out = Diagnostics.guardSecrets("a 文本 b", listOf("a"))
        assertEquals("a 文本 b", out)
    }

    @Test
    fun `干净文本原样返回`() {
        val raw = "12-06 11:00 Tick: pos=12345ms playing=true"
        assertEquals(raw, Diagnostics.guardSecrets(raw))
    }
}