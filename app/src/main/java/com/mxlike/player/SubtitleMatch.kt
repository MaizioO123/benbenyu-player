package com.mxlike.player

/**
 * 同名字幕匹配。纯逻辑，便于单测。
 *
 * 规则：字幕主名等于视频主名，或以视频主名开头且紧跟分隔符（`. _ - 空格 [ (`）。
 * 这样 `xxx.chs.ass`、`xxx.简体.srt`、`xxx.zh-CN.srt` 都算命中；
 * 而 `xxx 2.srt` 这种不会误挂到 `xxx.mp4` 上（中间隔着空格 + 数字……仍然算命中，
 * 这是 MX 的习惯，宁可多挂也不漏挂）。
 */
internal object SubtitleMatch {

    /** 约定：字幕文件扩展名（小写，不含点）。 */
    val SUBTITLE_EXTS = setOf("srt", "ass", "ssa", "vtt", "sub", "smi")

    /** 字幕名后面能直接跟的语言/版本后缀分隔符。 */
    val SUFFIX_SEPARATORS = setOf('.', '_', '-', ' ', '[', '(')

    /** 这个文件名是不是字幕文件。 */
    fun isSubtitleFile(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase() in SUBTITLE_EXTS

    /** 视频名与字幕文件名是否算"同名"。 */
    fun isMatch(videoName: String, subtitleFileName: String): Boolean {
        if (videoName.isBlank() || subtitleFileName.isBlank()) return false
        if (!isSubtitleFile(subtitleFileName)) return false
        val base = videoName.substringBeforeLast('.', videoName).lowercase()
        if (base.isEmpty()) return false
        val sub = subtitleFileName.substringBeforeLast('.', subtitleFileName).lowercase()
        return sub == base ||
            (sub.startsWith(base) && sub.getOrNull(base.length) in SUFFIX_SEPARATORS)
    }

    /** 中文/简繁字幕优先，用于多条候选时的排序。 */
    fun chineseScore(name: String): Int {
        val n = name.lowercase()
        return when {
            n.contains("简体") || n.contains("简中") || n.contains("chs") || n.contains("sc") -> 3
            n.contains("中文") || n.contains("中字") || n.contains("chinese") -> 2
            n.contains("繁体") || n.contains("cht") || n.contains("tc") -> 1
            else -> 0
        }
    }

    /** 从候选文件名里挑出要自动挂载的字幕（中文优先，最多 [max] 条，保持原顺序稳定）。 */
    fun pick(videoName: String, candidates: List<String>, max: Int = 3): List<String> {
        val matched = candidates.filter { isMatch(videoName, it) }
        if (matched.size <= max) return matched
        return matched.sortedByDescending { chineseScore(it) }.take(max)
    }
}
