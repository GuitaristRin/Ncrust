package com.takahashirinta.ncrust.account

/**
 * 「会话确已失效」的连续确认计数（纯逻辑，无 Android 依赖，JVM 单测直接跑）。
 *
 * 背景（GitHub #45）：单次业务码 301 不能作为清掉持久化 cookie 的依据。网易轮换 `MUSIC_U`
 * 之后，旧值会被部分需登录接口先拒绝；风控偶发也会回 301。旧实现「一次 301 就清 cookie」把
 * 这类瞬时状态变成永久登出，用户被迫重新登录。
 *
 * 现在的判定：只有 `account/get` 复核里**连续** [required] 次拿到「account 为空」才认为确已
 * 失效；中途任何一次 `Valid` 都会把计数清零。网络失败 / 非 200（`Unknown`）既不计入也不清零：
 * 它不是失效证据，也不该抹掉已有的失效证据。
 *
 * 线程安全：复核在 IO 协程里跑，登录 / 退出在主线程，计数可能并发访问，全部走锁。
 */
internal class ExpiryConfirmation(private val required: Int = 2) {

    private val lock = Any()
    private var consecutive = 0

    init {
        require(required >= 1) { "required 至少为 1" }
    }

    /**
     * `account/get` 明确失效一次。
     *
     * @return true 表示已达到确认阈值，调用方据此清掉持久化 cookie。
     */
    fun onAccountGetInvalid(): Boolean = synchronized(lock) {
        if (consecutive < required) consecutive++
        consecutive >= required
    }

    /** `account/get` 判为有效：会话已恢复，重新开始计数。 */
    fun onAccountGetValid() {
        synchronized(lock) { consecutive = 0 }
    }

    /** 无明确结论（网络失败 / 非 200）：保持计数不动。 */
    fun onInconclusive() = Unit

    /** 用户主动退出 / 重新登录成功：旧凭据的计数作废。 */
    fun reset() {
        synchronized(lock) { consecutive = 0 }
    }

    /** 当前连续失效次数（供日志使用，不含 cookie 内容）。 */
    fun consecutiveFailures(): Int = synchronized(lock) { consecutive }
}
