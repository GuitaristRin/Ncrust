package com.takahashirinta.ncrust.player

import androidx.media3.common.Player
import com.takahashirinta.ncrust.QueueModes
import com.takahashirinta.ncrust.network.SongItem

/**
 * 播放队列与"播放器实际当前项"的纯映射逻辑。
 *
 * 设计原则（对应无缝播放的身份收敛）：播放模式只负责决定"下一个该是谁"，
 * 切歌后应用队列的当前位置一律以播放器回报的 mediaId 为准回查，绝不能靠
 * 自己再猜"播放器刚切到谁"——否则自然结束/错误重试/手动抢占会双重推进。
 *
 * 抽成纯函数便于在 JVM 层做单元测试。
 */
object PlaybackQueueLogic {

    /** 队列 + 当前索引的一次快照。纯值类型，便于单测与整块回写。 */
    data class QueueState(val queue: List<SongItem>, val currentIndex: Int)

    /** 从歌单中的指定歌曲开始，保留原顺序；重复 ID 只保留第一次出现。 */
    fun playlistStart(songs: List<SongItem>, startId: Long): QueueState {
        val queue = songs.filter { it.id > 0 }.distinctBy { it.id }
        return QueueState(queue, queue.indexOfFirst { it.id == startId })
    }

    /** 自然结束与手动下一首分开：单曲循环仅重复自然结束，LINE 始终不伪装首曲。 */
    fun advanceIndex(size: Int, index: Int, mode: Int, natural: Boolean): Int {
        if (index !in 0 until size) return -1
        if (mode == QueueModes.SINGLE && natural) return index
        if (mode in listOf(QueueModes.LINE, QueueModes.INFINITY) && index == size - 1) return -1
        return (index + 1) % size
    }

    fun newShuffleRound(size: Int, previous: Int, random: kotlin.random.Random = kotlin.random.Random.Default): List<Int> {
        val round = (0 until size).shuffled(random).toMutableList()
        if (round.size > 1 && round.first() == previous) {
            val other = round[1]; round[1] = round[0]; round[0] = other
        }
        return round
    }

    /**
     * 手动「下一首 / 上一首」的落点。
     *
     * 与 [advanceIndex] 分开的原因：单曲循环只在**自然结束**时重复当前曲，手动下一首仍然
     * 前进；把两件事塞进一个函数会让 `natural` 这个布尔值从"分支条件"变成"模式开关"，
     * 也是 #42 里手动/自然两条路径互相污染的老问题。
     *
     * 落点抽成纯值类型后，界面（MainScreen）与后台（PlaybackService 的兜底推进）走同一份
     * 判定，`spec/fixtures/queue` 的 `next` / `previous` 用例可以直接钉住它。
     */
    sealed interface Step {
        /** 播 [index]；[shuffledPosition] >= 0 表示同时把乱序游标移到该位置。 */
        data class Play(val index: Int, val shuffledPosition: Int = -1) : Step

        /** SHUFFLE 一轮已经走完：调用方生成新的乱序表并播它的首曲。 */
        data object NewShuffleRound : Step

        /** 回到当前曲开头（SINGLE 的「上一首」）。不重新取链，等价于播放器 `seekTo(0)`。 */
        data object Restart : Step

        /** 重新播一遍当前曲（SINGLE 自然结束的单曲循环）。 */
        data object Repeat : Step

        /** 队尾且 LINE：停下，保持末曲索引。 */
        data object Stop : Step

        /** 队尾且 INFINITY：交给 FM / 相似歌曲续播。 */
        data object Continue : Step

        /** 没有可去的曲目（空队列、索引非法、INFINITY 回退、乱序表首位回退）。 */
        data object None : Step
    }

    /**
     * 「下一首」该落到哪里。自然结束与手动下一首只在 SINGLE 上不同，其余模式完全一致。
     *
     * [natural] = true 时 SINGLE 返回 [Step.Repeat]；手动则返回下一首（单曲队列回到自己）。
     */
    fun stepNext(
        queue: List<SongItem>,
        currentIndex: Int,
        mode: Int,
        shuffledIndices: List<Int> = emptyList(),
        shuffledPosition: Int = 0,
        natural: Boolean = false
    ): Step {
        if (queue.isEmpty() || currentIndex !in queue.indices) return Step.None
        return when (mode) {
            QueueModes.SINGLE ->
                if (natural) Step.Repeat else Step.Play((currentIndex + 1) % queue.size)
            QueueModes.SHUFFLE -> {
                if (shuffledIndices.isEmpty() || shuffledPosition >= shuffledIndices.size - 1) {
                    Step.NewShuffleRound
                } else {
                    val nextPos = shuffledPosition + 1
                    val index = shuffledIndices.getOrElse(nextPos) { -1 }
                    if (index in queue.indices) Step.Play(index, nextPos) else Step.NewShuffleRound
                }
            }
            QueueModes.LINE ->
                if (currentIndex < queue.size - 1) Step.Play(currentIndex + 1) else Step.Stop
            QueueModes.INFINITY ->
                if (currentIndex < queue.size - 1) Step.Play(currentIndex + 1) else Step.Continue
            // CYCLE: 队尾回绕队首；单曲队列也走这里（重播自己）
            else -> Step.Play(if (currentIndex < queue.size - 1) currentIndex + 1 else 0)
        }
    }

    /**
     * 「上一首」该落到哪里。
     *
     * INFINITY（私人 FM / 相似无限）不可回退，返回 [Step.None]——与界面上禁用上一首一致，
     * 不能悄悄退化成"上一首猜一首"。
     */
    fun stepPrevious(
        queue: List<SongItem>,
        currentIndex: Int,
        mode: Int,
        shuffledIndices: List<Int> = emptyList(),
        shuffledPosition: Int = 0
    ): Step {
        if (queue.isEmpty() || currentIndex !in queue.indices) return Step.None
        if (mode == QueueModes.INFINITY) return Step.None
        return when (mode) {
            QueueModes.SINGLE -> Step.Restart
            QueueModes.SHUFFLE -> {
                if (shuffledPosition <= 0) {
                    Step.None
                } else {
                    val pos = shuffledPosition - 1
                    val index = shuffledIndices.getOrElse(pos) { -1 }
                    if (index in queue.indices) Step.Play(index, pos) else Step.None
                }
            }
            else -> Step.Play(if (currentIndex > 0) currentIndex - 1 else queue.size - 1)
        }
    }

    /**
     * 没有界面时（Activity 已被系统回收、`PlayerViewModel` 清空了媒体回调）的一次推进计划。
     *
     * 把「落盘的会话 + 播放器实际在播的歌」算成下一步动作，`PlaybackService.backgroundNavigate`
     * 只负责执行（取链 → 起播 → 落盘）。抽成纯函数是为了能在 JVM 里钉住：会话索引过期时要按
     * **实际在播的歌**回查（issue #32 的同一条不变量）、乱序一轮走完要换新表、LINE / INFINITY
     * 到队尾时无界面无处续播只能暂停。
     */
    sealed interface Plan {
        /** 播 [index]，并把乱序表 / 游标按给定值写回会话。 */
        data class Play(
            val queue: List<SongItem>,
            val index: Int,
            val shuffledIndices: List<Int>,
            val shuffledPosition: Int
        ) : Plan

        /** 回到当前曲开头（SINGLE 的「上一首」）。 */
        data object SeekStart : Plan

        /** 队尾且无处续播：暂停，保持末曲。 */
        data object Pause : Plan

        /** 没有可做的（空队列 / 没有上一首 / 没有下一首）。 */
        data object Ignore : Plan
    }

    fun planWithoutUi(
        session: PlaybackStateManager.PlaybackSession,
        actualSongId: Long?,
        forward: Boolean,
        natural: Boolean = false
    ): Plan {
        if (session.queue.isEmpty()) return Plan.Ignore
        // 会话索引可能是旧的（进程被杀前写的）：以播放器里真正在响的那首为准回查。
        val index = resolveCurrentIndex(session.queue, actualSongId, session.queueIndex)
        val shuffledIndices = session.shuffledIndices
        val shuffledPosition = session.shuffledPosition
        val step = if (forward) {
            stepNext(session.queue, index, session.playMode, shuffledIndices, shuffledPosition, natural)
        } else {
            stepPrevious(session.queue, index, session.playMode, shuffledIndices, shuffledPosition)
        }
        return when (step) {
            is Step.Play -> Plan.Play(
                session.queue,
                step.index,
                shuffledIndices,
                if (step.shuffledPosition >= 0) step.shuffledPosition else shuffledPosition
            )
            Step.NewShuffleRound -> {
                val round = newShuffleRound(session.queue.size, index)
                if (round.isEmpty()) Plan.Ignore
                else Plan.Play(session.queue, round.first(), round, 0)
            }
            Step.Repeat -> Plan.Play(session.queue, index, shuffledIndices, shuffledPosition)
            Step.Restart -> Plan.SeekStart
            Step.Stop, Step.Continue -> Plan.Pause
            Step.None -> Plan.Ignore
        }
    }

    /**
     * 把播放器回报的 [actualSongId] 映射回应用队列索引。
     * 映射不到（队列被外部替换/歌曲已移除）时退回 [fallbackIndex]，并夹到合法范围。
     */
    fun resolveCurrentIndex(
        queue: List<SongItem>,
        actualSongId: Long?,
        fallbackIndex: Int
    ): Int {
        if (queue.isEmpty()) return -1
        if (actualSongId != null && actualSongId > 0) {
            val mapped = queue.indexOfFirst { it.id == actualSongId }
            if (mapped >= 0) return mapped
        }
        return fallbackIndex.coerceIn(0, queue.size - 1)
    }

    /**
     * 乱序模式下，让 [shuffledIndices] 的游标对齐到实际播放项所在的队列索引。
     * 找不到时保留 [fallbackPosition]（夹到合法范围）。
     */
    fun realignShuffledPosition(
        shuffledIndices: List<Int>,
        mappedIndex: Int,
        fallbackPosition: Int
    ): Int {
        if (shuffledIndices.isEmpty()) return 0
        val pos = shuffledIndices.indexOf(mappedIndex)
        return if (pos >= 0) pos else fallbackPosition.coerceIn(0, shuffledIndices.size - 1)
    }

    /**
     * 「当前播放项的下一首该是谁」的唯一决策点。
     *
     * 预载、自然衔接后的再预载、点队列切歌后的预载三处旧实现各抄了一份同样的
     * `when (playMode)`，任何一处改动不同步都会让"预载的歌"与"队列表里显示的下一首"
     * 分叉。返回 -1 表示按当前模式没有下一首（LINE / INFINITY 的队尾），调用方
     * 必须当作"不预载"处理，不能拿它当"预载第一首"。
     */
    fun nextIndex(
        queue: List<SongItem>,
        currentIndex: Int,
        mode: Int,
        shuffledIndices: List<Int> = emptyList(),
        shuffledPosition: Int = 0
    ): Int {
        if (queue.isEmpty() || currentIndex !in queue.indices) return -1
        return when (mode) {
            QueueModes.SINGLE -> currentIndex
            QueueModes.SHUFFLE -> {
                if (shuffledIndices.isEmpty()) return -1
                val pos = shuffledPosition.coerceIn(0, shuffledIndices.size - 1)
                val nextPos = if (pos < shuffledIndices.size - 1) pos + 1 else 0
                shuffledIndices.getOrElse(nextPos) { -1 }
            }
            // 顺序线性 / 相似无限：队尾之外没有下一首（队尾的续播由各自的分支处理）
            QueueModes.LINE, QueueModes.INFINITY ->
                if (currentIndex < queue.size - 1) currentIndex + 1 else -1
            // CYCLE: 队尾回绕队首；单曲队列不预载自身，否则 [A,A] 自动衔接 = 假单曲循环
            else -> if (queue.size > 1) {
                if (currentIndex < queue.size - 1) currentIndex + 1 else 0
            } else -1
        }
    }

    /**
     * 「播放/继续」之前是否需要先把播放器从"播完了"拉回来。
     *
     * ExoPlayer 的 `play()` 只把 playWhenReady 置 true：`setPlayWhenReadyInternal` 只在
     * READY/BUFFERING 时启动渲染器，STATE_ENDED 没有分支（media3 1.4.1），所以队尾播完后
     * 点播放键什么都不会发生——必须先 seekTo(0)+prepare 才能重新起播。
     * STATE_IDLE 同理（出错后停在 IDLE 时 prepare 才是重试）。
     */
    fun needsRestartBeforePlay(playbackState: Int, hasCurrentItem: Boolean): Boolean {
        if (!hasCurrentItem) return false
        return playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE
    }

    /**
     * 删除队列中的一项，并按**歌曲身份**重新定位当前索引。
     *
     * 旧实现只做 `currentIndex >= size` 的 clamp：删掉当前歌**之前**的项后索引数值不变，
     * 于是一格一格地指向了原当前歌的后一首——不变量 `queue[current] == 正在播的歌`
     * 当场破坏，之后所有"下一首/预载谁"的决策都从错位的位置开始算（听着就是
     * "点的歌和实际播的不是同一首"）。删掉的正是当前歌本身时退化为槽位语义：
     * 后一首顶上该槽位，队尾则前移一格（见 spec/fixtures/queue/README.md）。
     */
    fun removeAt(queue: List<SongItem>, currentIndex: Int, removeIndex: Int): QueueState {
        if (removeIndex !in queue.indices) return QueueState(queue, currentIndex)
        val currentId = queue.getOrNull(currentIndex)?.id
        val newQueue = queue.toMutableList().also { it.removeAt(removeIndex) }
        if (newQueue.isEmpty()) return QueueState(newQueue, -1)
        if (currentIndex < 0) return QueueState(newQueue, -1)
        // 按身份回查当前歌；找不到说明删掉的就是当前歌本身 —— 此时才用槽位语义。
        val relocated = if (currentId != null) newQueue.indexOfFirst { it.id == currentId } else -1
        val newIndex = if (relocated >= 0) relocated else minOf(currentIndex, newQueue.size - 1)
        return QueueState(newQueue, newIndex)
    }
}
