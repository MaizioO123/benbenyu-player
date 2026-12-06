package com.mxlike.player

/**
 * 时长冻结器。纯逻辑，便于单测。
 *
 * 规则：
 * - 优先采用缓存（上次播放冻结下来的值，同一文件下次直接可用）
 * - 否则在 libVLC **解析完成（Vout）之后**取一次它报的 `length`，之后冻结、不再改
 * - 之后如果观测到明显不同的报价（>10%），只允许记一次日志，不改判据
 *
 * 为什么冻结：这个值用来判断"EndReached 是真播完还是误报"、进度条百分比、续播位置，
 * 必须稳定；而 libVLC 在网络源上的报价可能前后不一致。
 */
internal class DurationKeeper {

    var frozenMs: Long = 0L
        private set

    var mismatchLogged: Boolean = false
        private set

    val isFrozen: Boolean get() = frozenMs > 0

    fun reset() {
        frozenMs = 0L
        mismatchLogged = false
    }

    /** 采用缓存值；返回是否采纳。 */
    fun adoptCached(cachedMs: Long): Boolean {
        if (cachedMs <= 0) return false
        frozenMs = cachedMs
        mismatchLogged = false
        return true
    }

    /**
     * 在"解析完成"的时机尝试冻结。
     * @param rawMs libVLC 当前报的总时长
     * @param parsed 解析是否已完成（Vout 之后为 true）
     * @return true 表示这次调用完成了冻结（调用方可以顺手持久化）
     */
    fun freezeIfReady(rawMs: Long, parsed: Boolean): Boolean {
        if (frozenMs > 0) return false
        if (!parsed) return false
        if (rawMs <= 0) return false
        frozenMs = rawMs
        mismatchLogged = false
        return true
    }

    /** 覆盖给测试/特殊路径用（例如外部确认的真实时长）。 */
    fun forceSet(ms: Long) {
        if (ms <= 0) return
        frozenMs = ms
        mismatchLogged = false
    }

    /** 是否该记录一次"报价与冻结值不符"的诊断日志（只会返回 true 一次）。 */
    fun shouldLogMismatch(rawMs: Long): Boolean {
        if (mismatchLogged) return false
        if (frozenMs <= 0 || rawMs <= 0) return false
        if (frozenMs <= 60_000L) return false          // 太短的片子不判，避免误报
        if (kotlin.math.abs(rawMs - frozenMs) <= frozenMs / 10) return false
        mismatchLogged = true
        return true
    }

    /** 对外暴露的时长：冻结值优先，否则用报价。 */
    fun effective(rawMs: Long): Long = if (frozenMs > 0) frozenMs else rawMs

    /** 判断给定位置是否"离结尾还很远"（用于 EndReached 误报判定）。 */
    fun looksPremature(positionMs: Long, marginMs: Long = 60_000L): Boolean {
        val total = frozenMs
        if (total <= 0) return false
        if (positionMs <= 0) return false
        return positionMs < total - marginMs
    }
}
