package com.mxlike.player

/**
 * SMB / 网络地址的拼装与编码。**纯逻辑，不含任何 Android 依赖**，便于单元测试。
 *
 * 这里每一条规则都对应过线上 bug，改动前先看 [SmbUrlTest]：
 * - 文件名里带 `@` 不能被当成"已经有凭据"（否则整类文件播不了）
 * - URL 里的 `%20` 不能再编码成 `%2520`（否则签名链接/中文名 404）
 */
internal object SmbUrl {

    /** Android `Uri.encode` 保留的字符：字母数字 + `-_.!~*'()`。 */
    private const val UNRESERVED_EXTRA = "-_.!~*'()"

    /**
     * 把凭据塞进 URL 的 authority 段（`scheme://user:pass@host/path`）。
     *
     * 只判断 authority 段里有没有 `@`：路径里带 `@`（文件名 `a@b.mp4`）不算已有凭据。
     */
    fun withCredentials(input: String, user: String, password: String): String {
        if (user.isEmpty()) return input
        val sep = input.indexOf("://")
        if (sep < 0) return input
        val schemeEnd = sep + 3
        val rest = input.substring(schemeEnd)
        val authorityEnd = rest.indexOf('/').let { if (it < 0) rest.length else it }
        if (rest.substring(0, authorityEnd).contains("@")) return input
        return input.substring(0, schemeEnd) + percentEncode(user) + ":" + percentEncode(password) + "@" + rest
    }

    /** SMB 专用：同上，但要求 `smb://` 前缀。 */
    fun buildSmbMrl(input: String, user: String, password: String): String {
        if (user.isEmpty()) return input
        if (!input.startsWith("smb://", ignoreCase = true)) return input
        return withCredentials("smb://" + input.substring("smb://".length), user, password)
    }

    /** 把路径里的空格/中文按 RFC 编码，保留 scheme、authority 与 `/` 分隔符。 */
    fun encodePath(url: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val pathStart = url.indexOf('/', schemeEnd + 3)
        if (pathStart < 0) return url
        val head = url.substring(0, pathStart)
        val path = url.substring(pathStart)
        return head + path.split('/').joinToString("/") { seg ->
            if (seg.isEmpty()) seg else percentEncode(seg)
        }
    }

    /** MRL 最后一段是百分号编码的，显示前解回来。 */
    fun decodedFileName(raw: String): String = percentDecode(raw.substringAfterLast('/'))

    /** 等价于 Android `Uri.encode(s)`：只保留字母数字与 `-_.!~*'()`。 */
    internal fun percentEncode(s: String): String {
        val out = StringBuilder(s.length * 2)
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch.isLetterOrDigit() && c < 128 || (c < 128 && UNRESERVED_EXTRA.indexOf(ch) >= 0)) {
                out.append(ch)
            } else {
                out.append('%')
                out.append(HEX[c shr 4])
                out.append(HEX[c and 0x0F])
            }
        }
        return out.toString()
    }

    /** 等价于 Android `Uri.decode(s)`（UTF-8 百分号解码）。 */
    internal fun percentDecode(s: String): String {
        if (s.indexOf('%') < 0) return s
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hi = hexValue(s[i + 1])
                val lo = hexValue(s[i + 2])
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            // 非百分号序列：按 UTF-8 原样写入（可能连续多字节）
            val str = c.toString()
            bytes.write(str.toByteArray(Charsets.UTF_8))
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private val HEX = "0123456789ABCDEF".toCharArray()
}
