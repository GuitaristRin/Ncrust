package com.takahashirinta.ncrust.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackCacheKeyTest {
    private fun key(level: String, id: Long = 42) = PlaybackCacheKey(id, level, "abc")

    @Test
    fun `key round trips and separates song, level and source file`() {
        val key = key("lossless")
        assertEquals("v1:netease:42:lossless:abc", key.toString())
        assertEquals(key, PlaybackCacheKey.parse(key.toString()))
        // 42 不能匹配到 421。
        assertTrue(!key("lossless", 421).toString().startsWith(PlaybackCacheKey.prefix(42)))
    }

    @Test
    fun `foreign or malformed keys are ignored`() {
        listOf("", "https://m.example/a.mp3", "v1:local:42:lossless:abc", "v1:netease:x:lossless:abc",
            "v1:netease:42:lossless:", "v1:netease:42:lossless").forEach {
            assertNull(it, PlaybackCacheKey.parse(it))
        }
    }

    @Test
    fun `offline prefers requested level, then best below, then lowest above`() {
        val all = listOf(key("standard"), key("exhigh"), key("hires"))
        assertEquals("exhigh", PlaybackCacheKey.pickOffline(all, "exhigh")?.level)
        assertEquals("exhigh", PlaybackCacheKey.pickOffline(all, "lossless")?.level)
        assertEquals("lossless",
            PlaybackCacheKey.pickOffline(listOf(key("hires"), key("lossless")), "higher")?.level)
        assertNull(PlaybackCacheKey.pickOffline(emptyList(), "lossless"))
    }
}
