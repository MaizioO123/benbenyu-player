package com.mxlike.player

import java.util.Locale

/** 播放列表条目（本地或 SMB）。 */
data class PlaylistItem(
    val title: String,
    val path: String,
    val isSmb: Boolean = false,
    val smbUser: String = "",
    val subtitles: List<String> = emptyList(),
)

/**
 * 把同一目录下「同名 + 数字后缀」的文件识别成一个系列，例如：
 *   Show.EP01.mkv / Show.EP02.mkv
 *   第01集.mp4 / 第02集.mp4
 *   [Group] Anime 01.mkv / [Group] Anime 02.mkv
 */
object Playlist {

    /** 结尾的集数：01、EP01、E01、第01集、01话 等。 */
    private val tailNumber = Regex("""(?:[Ee][Pp]?|第)?\s*(\d{1,4})(?:\s*(?:集|话|話))?\s*$""")

    fun seriesOf(current: Entry, all: List<Entry>): List<Entry> {
        if (current.isDir || all.size < 2) return emptyList()
        val key = seriesKey(current.name) ?: return emptyList()
        val same = all.filter { !it.isDir && seriesKey(it.name) == key }
        if (same.size < 2) return emptyList()
        return same.sortedBy { numberIn(it.name) ?: Int.MAX_VALUE }
    }

    /** 去掉集数后的系列名；识别不出集数返回 null。 */
    fun seriesKey(name: String): String? {
        val base = name.substringBeforeLast('.', name).trim()
        val match = tailNumber.find(base) ?: return null
        val number = match.groupValues[1].toIntOrNull() ?: return null
        // 1900~2099 当作年份，不算集数
        if (number in 1900..2099) return null
        if (number > 999) return null
        val stripped = base.substring(0, match.range.first)
            .trim()
            .trimEnd('.', '_', '-', ' ', '[', ']', '(', ')', '【', '】')
        if (stripped.length < 2) return null
        return stripped.lowercase(Locale.getDefault())
    }

    fun numberIn(name: String): Int? {
        val base = name.substringBeforeLast('.', name).trim()
        val match = tailNumber.find(base) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    private val subtitleExts = setOf("srt", "ass", "ssa", "vtt", "sub", "smi")

    /**
     * 当前目录下的视频队列（MX 的做法：整目录当一个播放列表，下一集就是下一个文件）。
     * 按自然序排序，`EP2` 排在 `EP10` 前面。
     */
    fun folderQueue(current: Entry, all: List<Entry>): List<Entry> {
        if (current.isDir) return emptyList()
        val media = all.filter {
            !it.isDir &&
                it.kind == current.kind &&
                it.name.substringAfterLast('.', "").lowercase(Locale.getDefault()) !in subtitleExts
        }
        if (media.size < 2) return emptyList()
        return media.sortedWith(compareBy({ naturalKey(it.name) }, { it.name.lowercase(Locale.getDefault()) }))
    }

    /** 中文数字 → 整数（一~九十九、百 的常见写法）。 */
    fun cjkToInt(text: String): Int? {
        if (text.isEmpty()) return null
        val digits = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        var section = 0
        var current = 0
        for (ch in text) {
            when {
                ch == '百' -> {
                    section += (if (current == 0) 1 else current) * 100
                    current = 0
                }
                ch == '十' -> {
                    current = (if (current == 0) 1 else current) * 10
                    section += current
                    current = 0
                }
                digits.containsKey(ch) -> current = digits.getValue(ch)
                else -> return null
            }
        }
        return (section + current).takeIf { it > 0 }
    }

    /** 数字段（阿拉伯/全角/中文）补零，保证 EP2 < EP10、第二集 < 第十集。 */
    fun naturalKey(name: String): String {
        var baseName = name.substringBeforeLast('.', name).lowercase(Locale.getDefault())
        baseName = baseName.map { ch -> if (ch in '０'..'９') ('0' + (ch - '０')) else ch }.joinToString("")
        baseName = Regex("""第([零〇一二两三四五六七八九十百]+)[集话話回]?""").replace(baseName) { m ->
            val n = cjkToInt(m.groupValues[1])
            if (n != null) "第" + n.toString().padStart(6, '0') else m.value
        }
        return Regex("""\d+""").replace(baseName) { m -> m.value.padStart(6, '0') }
    }

    fun toItems(entries: List<Entry>, smbUser: String, subtitlesOf: (Entry) -> List<String>): List<PlaylistItem> =
        entries.map { entry ->
            PlaylistItem(
                title = entry.name,
                path = entry.path,
                isSmb = entry.kind == EntryKind.SMB,
                smbUser = if (entry.kind == EntryKind.SMB) smbUser else "",
                subtitles = subtitlesOf(entry),
            )
        }
}
