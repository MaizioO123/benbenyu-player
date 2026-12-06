package com.mxlike.player

/**
 * seek 节流状态机。纯逻辑（时间由调用方传入），便于单测。
 *
 * 语义是**节流**不是防抖：
 * - 空闲（距上次下发 > [settleMs]）→ 立刻下发
 * - 连点期间 → 只更新"待跳目标"，每 [windowMs] 真正下发一次，永远落最新目标
 *
 * 踩过的坑：写成防抖（每次请求都重置计时器）时，双击间隔 450ms 会让每个请求各占一个窗口，
 * 等于没有合并。
 */
internal class SeekCoalescer(
    val windowMs: Long = 250L,
    val settleMs: Long = 650L,
) {
    private var pending = -1L
    private var lastIssuedAt = 0L
    private var timerArmed = false

    /** 是否已经下发过至少一次。用标志位而不是"时间戳=0"来判断，避免基准为 0 时把第一次误判成连点。 */
    private var hasIssued = false

    /** 这一轮合并掉了多少个请求（供日志用）。 */
    var coalescedCount = 0
        private set

    /** 当前是否有排队中的目标。 */
    val hasPending: Boolean get() = pending >= 0

    val pendingTarget: Long get() = pending

    /** 是否已经有挂着的定时器（调用方据此决定要不要 postDelayed）。 */
    val isTimerArmed: Boolean get() = timerArmed

    fun reset() {
        pending = -1L
        lastIssuedAt = 0L
        timerArmed = false
        hasIssued = false
        coalescedCount = 0
    }

    /**
     * 提交一个跳转请求。
     * @return true = 应该立刻下发 [target]；false = 已排队，稍后由定时器触发 [fire]
     */
    fun offer(target: Long, now: Long): Boolean {
        if (!hasIssued || now - lastIssuedAt > settleMs) {
            // 不是连点：直接跳，并且清掉可能残留的排队状态
            pending = -1L
            coalescedCount = 0
            timerArmed = false
            return true
        }
        pending = target
        coalescedCount++
        if (!timerArmed) {
            timerArmed = true
            return false
        }
        // 已有定时器：只更新目标，不重置计时（这是"节流"的关键）
        return false
    }

    /** 定时器到点：取出待执行目标（-1 表示没有），并解除 armed 状态。 */
    fun fire(): Long {
        timerArmed = false
        val target = pending
        pending = -1L
        return target
    }

    /** 调用方在真正下发 seek 之后回报时间，供下一轮判断是否"连点"。 */
    fun markIssued(now: Long) {
        lastIssuedAt = now
        hasIssued = true
    }

    /** 取走并清零本轮合并计数。 */
    fun takeCoalescedCount(): Int {
        val n = coalescedCount
        coalescedCount = 0
        return n
    }
}
