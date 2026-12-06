package com.mxlike.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 诊断日志脱敏：绝不能把 SMB 密码写进日志/分享内容。 */
class DiagnosticsMaskTest {

    @Test
    fun `URL 里的用户名密码被脱敏`() {
        val raw = "smb://alice:s3cret@192.168.1.10/share/a.mp4"
        val masked = Diagnostics.maskCredentials(raw)
        assertFalse(masked.contains("s3cret"), "密码不该出现：$masked")
        assertTrue(masked.contains("//***:***@192.168.1.10"))
    }

    @Test
    fun `多处凭据都会脱敏`() {
        val raw = "创建 s3cret@ 读取 smb://u:p@host/x 再 smb://u2:p2@host/y"
        val masked = Diagnostics.maskCredentials(raw)
        assertFalse(masked.contains("u:p@"))
        assertFalse(masked.contains("u2:p2@"))
    }

    @Test
    fun `没有凭据的内容原样保留`() {
        val raw = "smb://192.168.1.10/share/a.mp4 Track: pos=123"
        assertEquals(raw, Diagnostics.maskCredentials(raw))
    }

    @Test
    fun `命令行其它内容不受影响`() {
        val raw = "E/VLC stream: smb2_read_cb failed: -102 at //u:p@h/x"
        val masked = Diagnostics.maskCredentials(raw)
        assertTrue(masked.startsWith("E/VLC stream: smb2_read_cb failed"))
        assertFalse(masked.contains("u:p@"))
    }
}