package com.takahashirinta.ncrust.player

import com.google.gson.JsonParser
import com.takahashirinta.ncrust.QueueModes
import com.takahashirinta.ncrust.network.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * spec/fixtures/queue/queue.json 是跨端（Android / Windows）队列语义的权威答案。
 *
 * 目前接入两族：`remove`（按身份重新定位当前索引）与 `next`/`previous`（前进/后退的落点）。
 * 其余 op 的实现仍在 MainScreen 的 Compose 局部函数里（`insertNext` / `append` / `move` 等），
 * 没有纯函数入口，等搬过来时再一起接入，所以本测试不假装覆盖它们。
 */
class PlaybackQueueSpecFixtureTest {

    private fun song(id: Long) = SongItem(
        id = id,
        name = "song$id",
        artists = null,
        album = null,
        duration = null
    )

    /** 单测工作目录取决于 Gradle 版本，逐个候选路径找；找不到就报错而不是跳过。 */
    private fun fixtureFile(): File {
        val candidates = listOf(
            File("spec/fixtures/queue/queue.json"),
            File("../spec/fixtures/queue/queue.json"),
            File("app/spec/fixtures/queue/queue.json")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 spec/fixtures/queue/queue.json；尝试过：" +
                candidates.joinToString { it.absolutePath })
    }

    @Test
    fun `remove cases match spec fixture`() {
        val cases = JsonParser.parseString(fixtureFile().readText()).asJsonArray
        var checked = 0
        for (element in cases) {
            val case = element.asJsonObject
            val id = case.get("id").asString
            val input = case.getAsJsonObject("input")
            val op = input.getAsJsonObject("op")
            if (op.get("type").asString != "remove") continue

            val queue = input.getAsJsonArray("queue").map { song(it.asLong) }
            val current = input.get("current").asInt
            val expect = case.getAsJsonObject("expect")

            val result = PlaybackQueueLogic.removeAt(queue, current, op.get("index").asInt)

            assertEquals(
                "$id: 队列内容",
                expect.getAsJsonArray("queue").map { it.asLong },
                result.queue.map { it.id }
            )
            assertEquals("$id: 当前索引", expect.get("current").asInt, result.currentIndex)
            checked++
        }
        assertTrue("夹具里应至少有 4 条 remove 用例，实际 $checked 条", checked >= 4)
    }

    @Test
    fun `remove out of range leaves queue untouched`() {
        val queue = listOf(song(1), song(2))
        val result = PlaybackQueueLogic.removeAt(queue, 1, 5)
        assertEquals(listOf(1L, 2L), result.queue.map { it.id })
        assertEquals(1, result.currentIndex)
    }

    private fun modeOf(name: String): Int = when (name) {
        "CYCLE" -> QueueModes.CYCLE
        "SINGLE" -> QueueModes.SINGLE
        "SHUFFLE" -> QueueModes.SHUFFLE
        "LINE" -> QueueModes.LINE
        "INFINITY" -> QueueModes.INFINITY
        else -> error("夹具里出现了未知播放模式：$name")
    }

    /**
     * 前进 / 后退这一族：`returned` 是夹具对"这一步落到哪首歌"的断言（null = 没有下一首）。
     * 判定在 [PlaybackQueueLogic.stepNext] / [PlaybackQueueLogic.stepPrevious]，界面与
     * 后台兜底共用（issue #36）。
     */
    @Test
    fun `next and previous cases match spec fixture`() {
        val cases = JsonParser.parseString(fixtureFile().readText()).asJsonArray
        var checked = 0
        for (element in cases) {
            val case = element.asJsonObject
            val id = case.get("id").asString
            val input = case.getAsJsonObject("input")
            val type = input.getAsJsonObject("op").get("type").asString
            if (type != "next" && type != "previous") continue

            val queue = input.getAsJsonArray("queue").map { song(it.asLong) }
            val current = input.get("current").asInt
            val mode = modeOf(input.get("mode").asString)
            val expect = case.getAsJsonObject("expect")

            val step = if (type == "next") {
                PlaybackQueueLogic.stepNext(queue, current, mode)
            } else {
                PlaybackQueueLogic.stepPrevious(queue, current, mode)
            }
            val resultIndex: Int
            val returned: Long?
            when (step) {
                is PlaybackQueueLogic.Step.Play -> {
                    resultIndex = step.index
                    returned = queue.getOrNull(step.index)?.id
                }
                PlaybackQueueLogic.Step.Repeat, PlaybackQueueLogic.Step.Restart -> {
                    resultIndex = current
                    returned = queue.getOrNull(current)?.id
                }
                else -> {
                    resultIndex = current
                    returned = null
                }
            }

            assertEquals("$id: 当前索引", expect.get("current").asInt, resultIndex)
            val expectedReturned = expect.get("returned").takeUnless { it.isJsonNull }?.asLong
            if (expectedReturned == null) {
                assertNull("$id: 不该返回任何歌（returned 应为 null）", returned)
            } else {
                assertEquals("$id: 返回的歌", expectedReturned.toLong(), returned!!.toLong())
            }
            checked++
        }
        assertTrue("夹具里 next/previous 用例应至少 8 条，实际 $checked 条", checked >= 8)
    }
}
