package com.takahashirinta.ncrust.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 通知重建的判据（[NotificationSignature]）。
 *
 * 这条判据只在真机上「看不出来」——通知重建快了慢了都不报错，只表现为切歌瞬间的主线程开销。
 * 所以把它抽成纯函数在 JVM 里钉住：内容没变必须给出同一个签名（跳过重建），任何一个显示字段
 * 变了必须给出不同签名（重建）。
 */
class NotificationSignatureTest {

    @Test
    fun `same content yields the same signature`() {
        val first = NotificationSignature.of("夜曲", "周杰伦", isPlaying = true, artworkHash = 7, color = 0xFF112233.toInt())
        val second = NotificationSignature.of("夜曲", "周杰伦", isPlaying = true, artworkHash = 7, color = 0xFF112233.toInt())
        assertEquals("内容没变时签名必须相同，否则通知会被无意义地重建", first, second)
    }

    @Test
    fun `each visible field changes the signature`() {
        val base = NotificationSignature.of("夜曲", "周杰伦", true, 7, 0xFF112233.toInt())
        assertNotEquals("标题", base, NotificationSignature.of("稻香", "周杰伦", true, 7, 0xFF112233.toInt()))
        assertNotEquals("歌手", base, NotificationSignature.of("夜曲", "方文山", true, 7, 0xFF112233.toInt()))
        assertNotEquals("播放态", base, NotificationSignature.of("夜曲", "周杰伦", false, 7, 0xFF112233.toInt()))
        assertNotEquals("封面", base, NotificationSignature.of("夜曲", "周杰伦", true, 8, 0xFF112233.toInt()))
        assertNotEquals("主色", base, NotificationSignature.of("夜曲", "周杰伦", true, 7, 0xFF445566.toInt()))
    }

    @Test
    fun `fields cannot bleed into each other`() {
        // 用分隔符拼接时最典型的坑：("a|b", "c") 与 ("a", "b|c") 不能给出同一个签名。
        assertNotEquals(
            NotificationSignature.of("a|b", "c", true, 0, 0),
            NotificationSignature.of("a", "b|c", true, 0, 0)
        )
    }
}
