package com.mxlike.player

/**
 * 软解重试 / 卡死恢复 / 假 EOF 的**策略状态机**。
 *
 * 这些规则原本散在 `PlayerEngine` 里（几十个可变字段之一），是最容易出"玄学 bug"的一块：
 * 什么时候允许自动切软解、什么时候算看完了、心跳多久算卡死、假 EOF 允许重试几次。
 * 抽出来之后可以像 [SeekCoalescer] / [DurationKeeper] 一样直接写测试。
 *
 * 本类只负责**决策与计数**，不碰 libVLC、不碰 SharedPreferences：
 * 调用方（PlayerEngine）负责真正停顿、切解码器、重开媒体。
 */
class PlaybackRecovery(
    /** 用户手动切软解的节流窗口：太快的重复点击忽略。 */
    private val softToggleMinIntervalMs: Long = 1_000L,
    /** 心跳判定卡死后，最多自动恢复几次。 */
    private val maxStallRecoveries: Int = 2,
    /** 假 EOF 最多按"中断"处理几次（默认只救一次，避免死循环）。 */
    private val maxBogusEnds: Int = 1,
) {
    /** 本次媒体是否已经自动切过一次软解（只切一次，避免来回抖）。 */
    var softRetryAttempted: Boolean = false
        private set

    /** 待恢复的播放位置；-1 表示没有。 */
    var retryResumeMs: Long = -1L
        private set

    /** 这次媒体已经出现过几次"假 EOF"。 */
    var bogusEndCount: Int = 0
        private set

    /** 连续心跳里位置没动了几次。 */
    var stallTicks: Int = 0
        private set

    /** 已经因为卡死自动恢复过几次。 */
    var stallRecoveryCount: Int = 0
        private set

    private var lastSoftToggleAtMs: Long = Long.MIN_VALUE

    /** 换片 / 重新 start() 时重置。 */
    fun resetForNewMedia() {
        softRetryAttempted = false
        retryResumeMs = -1L
        bogusEndCount = 0
        stallTicks = 0
        stallRecoveryCount = 0
    }

    /**
     * 能不能"自动"切软解：没切过、用户没开 HDR 兼容、当前也不是强制软解。
     * 条件都满足时调用方应调 [onAutoSoftRetry] 记录这次行为。
     */
    fun canAutoSoftRetry(hdrCompat: Boolean, forceSoft: Boolean): Boolean =
        !softRetryAttempted && !hdrCompat && !forceSoft

    /** 记录一次自动软解回退，并要求从 [positionMs] 续播。 */
    fun onAutoSoftRetry(positionMs: Long) {
        softRetryAttempted = true
        retryResumeMs = positionMs
    }

    /**
     * 用户手动切软解/恢复自动解码。
     *
     * @return 切换后的目标状态；被节流时返回 `null`（调用方保持原状态）。
     */
    fun toggleManualSoft(nowMs: Long, forceSoft: Boolean, positionMs: Long): Boolean? {
        if (lastSoftToggleAtMs != Long.MIN_VALUE && nowMs - lastSoftToggleAtMs < softToggleMinIntervalMs) {
            return null
        }
        lastSoftToggleAtMs = nowMs
        retryResumeMs = positionMs
        return !forceSoft
    }

    /** 取出并清空待恢复位置（没有则返回 -1）。 */
    fun takeResumeMs(): Long {
        val value = retryResumeMs
        retryResumeMs = -1L
        return value
    }

    /** 手动要求下次启动定位到 [positionMs]（例如假 EOF 重开）。 */
    fun requestResumeAt(positionMs: Long) {
        retryResumeMs = positionMs
    }

    /** 心跳：位置前进了。 */
    fun onHeartbeatAdvanced() {
        stallTicks = 0
    }

    /**
     * 心跳：位置没有前进。
     *
     * @return 是否应该触发一次"卡死恢复"（连续没动够久且还有恢复额度）。
     */
    fun onHeartbeatStalled(): Boolean {
        stallTicks++
        if (stallTicks < STALL_TICKS_BEFORE_RECOVERY) return false
        if (stallRecoveryCount >= maxStallRecoveries) return false
        stallRecoveryCount++
        stallTicks = 0
        return true
    }

    /**
     * 遇到一次 EndReached，但距离总时长还很远（误报）。
     *
     * @return true 表示应该按"播放中断"重开并回到原位置；false 表示已经救过，交给上层提示。
     */
    fun onBogusEnd(positionMs: Long): Boolean {
        if (bogusEndCount >= maxBogusEnds) return false
        bogusEndCount++
        retryResumeMs = positionMs
        return true
    }

    companion object {
        /** 连续几次心跳位置不动才算卡死（心跳间隔约 5 秒）。 */
        const val STALL_TICKS_BEFORE_RECOVERY = 2
    }
}
