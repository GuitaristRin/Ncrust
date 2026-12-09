package com.takahashirinta.ncrust.player

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 睡眠定时器 / 定时停止播放（issue #38 的「定时播放」部分）。
 *
 * 为什么是单例而不是 `remember` 状态：定时器要在用户离开设置页、切歌、甚至旋转屏幕后
 * 继续计时，并且到点直接暂停播放（`PlayerViewModel` 是 Activity 级，回调由调用方在
 * [start] 时传入）。进程被杀后定时器消失——这符合预期：进程都不在了，播放也停了。
 *
 * 计时用 [SystemClock.elapsedRealtime]，不受系统时间调整影响；每 500ms 更新一次剩余
 * 时间（UI 以「分:秒」展示，1s 精度足够，500ms 让显示更跟手）。
 */
object SleepTimer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    private val _remainingMs = MutableStateFlow(0L)

    /** 剩余毫秒；0 表示未启用。 */
    val remainingMs: StateFlow<Long> = _remainingMs.asStateFlow()

    /** 最长可选的定时时长（分钟）。 */
    val minuteOptions = listOf(15, 30, 45, 60)

    /**
     * 启动（或替换）定时器。
     *
     * @param minutes 分钟数，<=0 视为取消
     * @param onFinish 到点后的动作（暂停播放）。回调在主线程执行。
     */
    fun start(minutes: Int, onFinish: () -> Unit) {
        cancel()
        if (minutes <= 0) return
        val totalMs = minutes * 60_000L
        val startedAt = SystemClock.elapsedRealtime()
        _remainingMs.value = totalMs
        job = scope.launch {
            while (isActive) {
                val left = totalMs - (SystemClock.elapsedRealtime() - startedAt)
                _remainingMs.value = left.coerceAtLeast(0L)
                if (left <= 0L) break
                delay(500L)
            }
            _remainingMs.value = 0L
            onFinish()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        _remainingMs.value = 0L
    }

    /** 剩余时间格式：`MM:SS`（超过一小时按总分钟数显示，如 `75:00`）。 */
    fun formatRemaining(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) + 999L) / 1000L
        return String.format(Locale.ROOT, "%02d:%02d", totalSeconds / 60, totalSeconds % 60)
    }
}
