package com.takahashirinta.ncrust.player

import androidx.media3.common.Player
import com.takahashirinta.ncrust.QueueModes
import com.takahashirinta.ncrust.network.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「下一首 / 上一首该落到哪里」的唯一判定点（[PlaybackQueueLogic.stepNext] /
 * [PlaybackQueueLogic.stepPrevious]）。
 *
 * 抽出来的动因是 issue #36：系统媒体控件在后台失效时，需要 PlaybackService 在没有界面
 * （PlayerViewModel 已被回收、回调为 null）的情况下自己推进队列。如果后台另写一套模式
 * 分支，就一定会和界面分叉——所以判定只有这一份，界面的 `playNext` / `playPrevious`
 * 与后台兜底的 `backgroundNavigate` 都调它。
 */
class PlaybackQueueStepTest {

    private fun song(id: Long) = SongItem(
        id = id,
        name = "song$id",
        artists = null,
        album = null,
        duration = null
    )

    private val queue = listOf(song(5), song(1), song(3))

    // ---------- 下一首 ----------

    @Test
    fun `single repeats only on natural end but advances on manual next`() {
        assertEquals(
            PlaybackQueueLogic.Step.Repeat,
            PlaybackQueueLogic.stepNext(queue, 1, QueueModes.SINGLE, natural = true)
        )
        assertEquals(
            PlaybackQueueLogic.Step.Play(2),
            PlaybackQueueLogic.stepNext(queue, 1, QueueModes.SINGLE, natural = false)
        )
        // 单曲队列手动下一首回到自己（不能返回 None，否则按键像坏了）
        assertEquals(
            PlaybackQueueLogic.Step.Play(0),
            PlaybackQueueLogic.stepNext(listOf(song(7)), 0, QueueModes.SINGLE)
        )
    }

    @Test
    fun `shuffle walks the shuffled table and asks for a new round at its tail`() {
        val shuffled = listOf(1, 0, 2)
        assertEquals(
            PlaybackQueueLogic.Step.Play(0, 1),
            PlaybackQueueLogic.stepNext(queue, 1, QueueModes.SHUFFLE, shuffled, 0)
        )
        // 走到打乱表最后一位才是「一轮走完」
        assertEquals(
            PlaybackQueueLogic.Step.NewShuffleRound,
            PlaybackQueueLogic.stepNext(queue, 0, QueueModes.SHUFFLE, shuffled, 2)
        )
        // 打乱表缺失同样要新的一轮，不能拿队首顶替
        assertEquals(
            PlaybackQueueLogic.Step.NewShuffleRound,
            PlaybackQueueLogic.stepNext(queue, 1, QueueModes.SHUFFLE, emptyList(), 0)
        )
    }

    @Test
    fun `line stops at the tail while infinity asks for continuation`() {
        assertEquals(
            PlaybackQueueLogic.Step.Stop,
            PlaybackQueueLogic.stepNext(queue, 2, QueueModes.LINE)
        )
        assertEquals(
            PlaybackQueueLogic.Step.Continue,
            PlaybackQueueLogic.stepNext(queue, 2, QueueModes.INFINITY)
        )
        assertEquals(
            PlaybackQueueLogic.Step.Play(2),
            PlaybackQueueLogic.stepNext(queue, 1, QueueModes.LINE)
        )
    }

    @Test
    fun `cycle wraps at the tail`() {
        assertEquals(PlaybackQueueLogic.Step.Play(1), PlaybackQueueLogic.stepNext(queue, 0, QueueModes.CYCLE))
        assertEquals(PlaybackQueueLogic.Step.Play(0), PlaybackQueueLogic.stepNext(queue, 2, QueueModes.CYCLE))
    }

    // ---------- 上一首 ----------

    @Test
    fun `single previous restarts the current song without refetching it`() {
        // Restart 而不是 Play(current)：界面侧对它是 seekTo(0)，不该再走一次取链。
        assertEquals(
            PlaybackQueueLogic.Step.Restart,
            PlaybackQueueLogic.stepPrevious(queue, 1, QueueModes.SINGLE)
        )
    }

    @Test
    fun `infinity has no previous even in the middle of the queue`() {
        assertEquals(
            PlaybackQueueLogic.Step.None,
            PlaybackQueueLogic.stepPrevious(queue, 1, QueueModes.INFINITY)
        )
    }

    @Test
    fun `shuffle previous needs a walked-through table`() {
        val shuffled = listOf(1, 2, 0)
        assertEquals(
            PlaybackQueueLogic.Step.None,
            PlaybackQueueLogic.stepPrevious(queue, 1, QueueModes.SHUFFLE, shuffled, 0)
        )
        assertEquals(
            PlaybackQueueLogic.Step.Play(1, 0),
            PlaybackQueueLogic.stepPrevious(queue, 2, QueueModes.SHUFFLE, shuffled, 1)
        )
    }

    @Test
    fun `sequence previous wraps at the head and needs a real current index`() {
        assertEquals(PlaybackQueueLogic.Step.Play(2), PlaybackQueueLogic.stepPrevious(queue, 0, QueueModes.CYCLE))
        assertEquals(PlaybackQueueLogic.Step.None, PlaybackQueueLogic.stepPrevious(queue, -1, QueueModes.CYCLE))
        assertEquals(PlaybackQueueLogic.Step.None, PlaybackQueueLogic.stepPrevious(emptyList(), 0, QueueModes.CYCLE))
        assertEquals(PlaybackQueueLogic.Step.None, PlaybackQueueLogic.stepNext(queue, 9, QueueModes.CYCLE))
    }

    // ---------- 与"播放键重开"共用的一条边界 ----------

    @Test
    fun `restarting after the tail ended still needs a seek before play`() {
        // 队尾播完（STATE_ENDED）点播放键：needsRestartBeforePlay 为真，纯函数已锁。
        assertEquals(true, PlaybackQueueLogic.needsRestartBeforePlay(Player.STATE_ENDED, true))
    }
}
