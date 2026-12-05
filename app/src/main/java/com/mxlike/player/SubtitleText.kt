package com.mxlike.player

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 字幕文本编码归一。
 *
 * libVLC 的 `subsdec` 默认按 UTF-8 解字幕，而中文外挂字幕大量是 **GBK/GB18030**（简体）
 * 或 **Big5**（繁体）——直接吃进去就是整片乱码（实测《海盗电台》的简体是 GB18030、
 * 繁体是 Big5）。这里自己判断编码，统一转成 UTF-8 再交给解码器。
 *
 * 判断顺序：
 * 1. UTF-8 BOM / UTF-16 BOM —— 直接认；
 * 2. 本身是合法 UTF-8 —— 不动它（.ass 样式表等）；
 * 3. 否则在 GB18030 与 Big5 之间按「常用汉字出现次数」投票，多的那个算对。
 */
internal object SubtitleText {

    /** 高频道汉字：解编码解错时基本不会命中它们，用来投票足够。 */
    private const val COMMON = "的是不了我你他这那个一在和有就都而与著或上下来了去说会要对可以为没道很"

    fun toUtf8(bytes: ByteArray): ByteArray? {
        if (bytes.isEmpty()) return null
        // UTF-8 BOM
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return bytes.copyOfRange(3, bytes.size)
        }
        // UTF-16 BOM
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE).toByteArray(Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE).toByteArray(Charsets.UTF_8)
        }
        if (isValidUtf8(bytes)) return bytes

        val gb = tryDecode(bytes, "GB18030")
        val big5 = tryDecode(bytes, "Big5")
        val text = when {
            gb == null && big5 == null -> return null
            big5 == null -> gb!!
            gb == null -> big5!!
            else -> if (score(big5) > score(gb)) big5 else gb
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    /** 是不是「像中文文本」：数常用字，再扣掉控制字符。 */
    private fun score(text: String): Int {
        var hits = 0
        for (ch in text) {
            if (ch in COMMON) hits++
        }
        return hits
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: CharacterCodingException) {
        false
    }

    private fun tryDecode(bytes: ByteArray, charset: String): String? = runCatching {
        Charset.forName(charset).newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()
}
