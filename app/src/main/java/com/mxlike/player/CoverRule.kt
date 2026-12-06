package com.mxlike.player

/**
 * 「不显示封面的目录」规则匹配。纯逻辑，便于单测。
 *
 * - 默认只看当前这一层：名字命中，或路径正好以规则结尾（`sth/1` 这种写法）
 * - 打开「包含子目录」：整条路径包含规则就算
 * - 纯英文/数字规则按**词**匹配（`eva` 不会命中 `Evangelion`）；中文规则按包含
 */
internal object CoverRule {

    fun isBlocked(entryName: String, entryPath: String, rules: List<String>, includeSubdirs: Boolean): Boolean {
        if (rules.isEmpty()) return false
        val name = entryName.lowercase()
        val path = entryPath.trimEnd('/').lowercase()
        return rules.any { rule ->
            if (rule.isBlank()) return@any false
            val r = rule.lowercase()
            if (includeSubdirs) path.contains(r)
            else matchesToken(name, r) || endsWithToken(path, r)
        }
    }

    /**
     * 词匹配：中文规则直接按包含算（`私人` 要能命中 `私人收藏`）；
     * 英文/数字规则要求前后不是字母数字。
     */
    internal fun matchesToken(hay: String, rule: String): Boolean {
        if (hay == rule) return true
        if (rule.any { it.code > 0x2E80 }) return hay.contains(rule)
        var i = hay.indexOf(rule)
        while (i >= 0) {
            val beforeOk = i == 0 || !hay[i - 1].isLetterOrDigit()
            val end = i + rule.length
            val afterOk = end >= hay.length || !hay[end].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            i = hay.indexOf(rule, i + 1)
        }
        return false
    }

    /** 路径以规则结尾，且规则前面是边界（开头或非字母数字或 `/`）。 */
    internal fun endsWithToken(hay: String, rule: String): Boolean {
        if (!hay.endsWith(rule)) return false
        val start = hay.length - rule.length
        return start == 0 || !hay[start - 1].isLetterOrDigit() || hay[start - 1] == '/'
    }

    /** 把用户输入的一行规则拆成列表（去空行、去首尾空格，保留顺序）。 */
    fun parseRules(raw: String): List<String> =
        raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
}
