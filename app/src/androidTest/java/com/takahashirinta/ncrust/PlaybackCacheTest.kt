package com.takahashirinta.ncrust

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.takahashirinta.ncrust.player.PlaybackCache
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/** 播放缓存的完整链路（spec/local-playback.md §3）：真实 SimpleCache + 可断网的假上游。 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class PlaybackCacheTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var online = true
    private var opens = 0
    private var originalLimitMb = 0

    private inner class FakeNetwork : BaseDataSource(true) {
        private var uri: Uri? = null
        private var remaining = 0L
        private var fill: Byte = 0

        override fun open(dataSpec: DataSpec): Long {
            if (!online) throw IOException("offline")
            opens++
            uri = dataSpec.uri
            // URL 形如 https://m.example/<字节数>/<填充值>
            fill = dataSpec.uri.pathSegments[1].toByte()
            remaining = dataSpec.uri.pathSegments[0].toLong() - dataSpec.position
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining, dataSpec.length)
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining == 0L) return C.RESULT_END_OF_INPUT
            val n = minOf(remaining, length.toLong()).toInt()
            buffer.fill(fill, offset, offset + n)
            remaining -= n
            return n
        }

        override fun getUri() = uri
        override fun close() { uri = null }
    }

    private val factory = PlaybackCache.dataSourceFactory(context, DataSource.Factory { FakeNetwork() })

    private fun key(songId: Long, level: String = "exhigh") = "v1:netease:$songId:$level:md5"

    private fun spec(url: String, key: String?) = DataSpec.Builder().setUri(url).setKey(key).build()

    private fun play(url: String, key: String?, maxBytes: Int = Int.MAX_VALUE): ByteArray {
        val source = factory.createDataSource()
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        try {
            source.open(spec(url, key))
            while (out.size() < maxBytes) {
                val n = source.read(buffer, 0, buffer.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, n)
            }
        } finally {
            source.close()
        }
        return out.toByteArray()
    }

    @Before
    fun setUp() {
        PlaybackCache.init(context)
        originalLimitMb = PlaybackCache.currentLimitMb
        PlaybackCache.setLimitMb(512)
        PlaybackCache.clear()
    }

    @After
    fun tearDown() {
        PlaybackCache.setLimitMb(originalLimitMb)
    }

    @Test
    fun fullyPlayedSongReplaysOffline() {
        val original = play("https://m.example/3000000/7", key(1))
        online = false
        val offline = PlaybackCache.findOffline(1, "exhigh")
        assertNotNull(offline)
        assertArrayEquals(original, play(offline!!.url, offline.cacheKey))
        assertEquals(1, opens)
    }

    @Test
    fun partiallyPlayedSongIsNotOfferedOffline() {
        play("https://m.example/3000000/7", key(1), maxBytes = 1_000_000)
        assertNull(PlaybackCache.findOffline(1, "exhigh"))
    }

    @Test
    fun levelsAndSongsDoNotMix() {
        play("https://m.example/1000/1", key(1, "standard"))
        play("https://m.example/1000/2", key(1, "lossless"))
        play("https://m.example/1000/3", key(12))
        online = false
        val offline = PlaybackCache.findOffline(1, "lossless")!!
        assertEquals("lossless", offline.level)
        assertEquals(2.toByte(), play(offline.url, offline.cacheKey)[0])
    }

    @Test
    fun requestsWithoutKeyOrWithCacheOffAreNotStored() {
        play("https://m.example/1000/1", null)
        assertEquals(0L, PlaybackCache.sizeBytes())
        PlaybackCache.setLimitMb(0)
        play("https://m.example/1000/1", key(1))
        PlaybackCache.setLimitMb(512)
        assertEquals(0L, PlaybackCache.sizeBytes())
    }

    @Test
    fun leastRecentlyPlayedSongIsEvictedFirst() {
        PlaybackCache.setLimitMb(3)
        val size = 1_200_000
        play("https://m.example/$size/1", key(1))
        play("https://m.example/$size/2", key(2))
        play("https://m.example/$size/1", key(1)) // 再听一遍 1，2 变成最久未用
        play("https://m.example/$size/3", key(3))
        assertTrue(PlaybackCache.sizeBytes() <= 3L * 1024 * 1024)
        assertNotNull(PlaybackCache.findOffline(1, "exhigh"))
        assertNull(PlaybackCache.findOffline(2, "exhigh"))
        assertNotNull(PlaybackCache.findOffline(3, "exhigh"))
    }

    @Test
    fun turningOffWhilePlayingOfflineKeepsPlayingThenFreesSpace() {
        play("https://m.example/12000000/7", key(1))
        play("https://m.example/1000/7", key(2))
        online = false
        val offline = PlaybackCache.findOffline(1, "exhigh")!!
        val source = factory.createDataSource()
        source.open(spec(offline.url, offline.cacheKey))
        val buffer = ByteArray(64 * 1024)
        var total = source.read(buffer, 0, buffer.size)
        PlaybackCache.setLimitMb(0)
        while (true) {
            val n = source.read(buffer, 0, buffer.size)
            if (n == C.RESULT_END_OF_INPUT) break
            total += n
        }
        assertEquals(12_000_000, total)
        source.close()
        assertEquals(0L, PlaybackCache.sizeBytes())
    }

    @Test
    fun corruptCacheIsDiscardedButNetworkErrorsKeepIt() {
        play("https://m.example/1000/1", key(1))
        val uri = Uri.parse("https://m.example/1000/1")
        PlaybackCache.discardAfterError(
            uri, key(1), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        assertNotNull(PlaybackCache.findOffline(1, "exhigh"))
        PlaybackCache.discardAfterError(uri, key(1), PlaybackException.ERROR_CODE_DECODING_FAILED)
        assertNull(PlaybackCache.findOffline(1, "exhigh"))
    }
}
