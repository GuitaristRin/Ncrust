package com.takahashirinta.ncrust.lyric

import androidx.compose.runtime.Immutable

@Immutable
data class LrcLine(
    val timeMs: Long,
    val text: String
)

object LrcParser {
    /** `[MM:SS]`、`[MM:SS.mm]` 或 `[MM:SS.mmm]`；两位毫秒按十毫秒解释。 */
    private val timestamp = Regex("""\[([0-9]{2}):([0-9]{2})(?:\.([0-9]{2,3}))?\]""")

    fun parse(lrcText: String): List<LrcLine> {
        val lines = mutableListOf<LrcLine>()

        for (raw in lrcText.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue

            // 行首连续出现的时间戳全部生效：`[00:01.00][00:02.00]word` 是同一句歌词
            // 挂在两个时间点上，每个时间戳各生成一行。
            val times = mutableListOf<Long>()
            var index = 0
            while (true) {
                val match = timestamp.matchAt(line, index) ?: break
                times.add(
                    match.groupValues[1].toLong() * 60_000L +
                        match.groupValues[2].toLong() * 1_000L +
                        milliseconds(match.groupValues[3])
                )
                index = match.range.last + 1
            }
            if (times.isEmpty()) continue

            // 剩余部分才是正文；行中间或末尾出现的 `[..]` 不属于行首连续时间戳，原样保留。
            val text = line.substring(index).trim()
            if (text.isEmpty()) continue
            for (time in times) {
                lines.add(LrcLine(time, text))
            }
        }

        return lines.sortedBy { it.timeMs }
    }

    /** 省略毫秒（`[MM:SS]`）按 0ms；两位毫秒按十毫秒展开（`03` → 30ms）。 */
    private fun milliseconds(raw: String): Long {
        if (raw.isEmpty()) return 0L
        val value = raw.toLong()
        return if (raw.length == 2) value * 10 else value
    }
}
