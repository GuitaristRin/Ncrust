package com.takahashirinta.ncrust.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import com.takahashirinta.ncrust.account.QualityLadder
import java.io.File
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap

/**
 * 播放缓存的键（规则见 `spec/local-playback.md` §3）。
 *
 * [fingerprint] 是服务端给的文件 md5：同一首歌同一档位也可能换源文件，少了它，两个版本的
 * 字节会拼进同一份缓存。取链 URL 带会过期的签名，不能当键。
 */
internal data class PlaybackCacheKey(val songId: Long, val level: String, val fingerprint: String) {
    override fun toString() = "${prefix(songId)}$level:$fingerprint"

    companion object {
        private const val VERSION = "v1:netease"

        fun prefix(songId: Long) = "$VERSION:$songId:"

        fun parse(raw: String): PlaybackCacheKey? {
            val parts = raw.split(':')
            if (parts.size != 5 || "${parts[0]}:${parts[1]}" != VERSION) return null
            val songId = parts[2].toLongOrNull() ?: return null
            if (parts[3].isEmpty() || parts[4].isEmpty()) return null
            return PlaybackCacheKey(songId, parts[3], parts[4])
        }

        /** 离线时选哪一份：请求的档位优先，其次不高于它的最高档，再次才是更高的最低档。 */
        fun pickOffline(candidates: List<PlaybackCacheKey>, requestedLevel: String): PlaybackCacheKey? {
            val requested = QualityLadder.indexOf(requestedLevel)
            return candidates.firstOrNull { it.level == requestedLevel }
                ?: candidates.filter { QualityLadder.indexOf(it.level) <= requested }
                    .maxByOrNull { QualityLadder.indexOf(it.level) }
                ?: candidates.minByOrNull { QualityLadder.indexOf(it.level) }
        }
    }
}

/**
 * 边播边存的媒体缓存（issue #44）：用户显式开启才工作，私有目录、有容量上限、按最近使用淘汰。
 *
 * 只缓存完整权益的歌（试听片段没有键）；只有**每个字节都在**的条目才会离线播放，而且只在取链
 * 因网络失败时启用——服务端明确答复不可播时不拿缓存绕过。
 */
@OptIn(UnstableApi::class)
object PlaybackCache {
    private const val TAG = "PlaybackCache"
    private const val PREF_LIMIT_MB = "playback_cache_mb"
    private const val OFFLINE_SCHEME = "ncrust-cache"

    /** 设置页的可选上限（MB）；0 = 关闭，也是默认值。 */
    val limitOptionsMb = listOf(0, 512, 1024, 2048, 4096)

    data class Offline(val url: String, val cacheKey: String, val level: String)

    private lateinit var appContext: Context
    private val evictor = LimitedLruEvictor()

    // 正在被播放器读取的键：清理时跳过，免得把读到一半的文件抽走。
    private val openKeys = ConcurrentHashMap<String, Int>()

    @Volatile
    private var cache: SimpleCache? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        evictor.maxBytes = limitMb * BYTES_PER_MB
    }

    private const val BYTES_PER_MB = 1024L * 1024L

    private val prefs get() = appContext.getSharedPreferences("ncrust_settings", Context.MODE_PRIVATE)

    private val limitMb: Int
        get() = if (::appContext.isInitialized) prefs.getInt(PREF_LIMIT_MB, 0) else 0

    // 不放 cacheDir：系统会在空间紧张时从背后删文件；也不随系统备份上传。
    private val directory get() = File(appContext.noBackupFilesDir, "playback_cache")

    val currentLimitMb: Int get() = limitMb

    /** 首次使用才建库；同一目录每个进程只能有一个 [SimpleCache]。 */
    private fun openCache(): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(directory, evictor, StandaloneDatabaseProvider(appContext)).also { cache = it }
    }

    /** 改容量上限；缩小立即淘汰，0 = 停用并清空。会读写磁盘，在 IO 线程调用。 */
    fun setLimitMb(mb: Int) {
        prefs.edit().putInt(PREF_LIMIT_MB, mb).apply()
        evictor.maxBytes = mb * BYTES_PER_MB
        if (mb == 0) clear() else evictor.trim(openCache())
    }

    /** 清空缓存，正在读取的那首除外。会读写磁盘，在 IO 线程调用。 */
    fun clear() {
        if (cache == null && !directory.exists()) return
        runCatching {
            val cache = openCache()
            cache.keys.toList().filterNot(openKeys::containsKey).forEach(cache::removeResource)
        }.onFailure { Log.w(TAG, "clear failed", it) }
    }

    fun sizeBytes(): Long = when {
        !::appContext.isInitialized -> 0L
        cache != null -> openCache().cacheSpace
        else -> directory.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
    }

    /** 取链因网络失败时，找一份完整的缓存顶上；没有就返回 null。 */
    fun findOffline(songId: Long, requestedLevel: String): Offline? {
        if (limitMb == 0) return null
        return runCatching {
            val cache = openCache()
            val complete = cache.keys
                .filter { it.startsWith(PlaybackCacheKey.prefix(songId)) && isComplete(cache, it) }
                .mapNotNull(PlaybackCacheKey::parse)
            PlaybackCacheKey.pickOffline(complete, requestedLevel)?.let {
                Offline("$OFFLINE_SCHEME:$songId", it.toString(), it.level)
            }
        }.onFailure { Log.w(TAG, "offline lookup failed", it) }.getOrNull()
    }

    private fun isComplete(cache: Cache, key: String): Boolean {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return length > 0 && cache.isCached(key, 0, length)
    }

    /**
     * 播放出错后丢掉这份缓存，让重试回到网络。断网造成的错误不算：那时缓存的部分是好的。
     * 离线条目则一律丢，否则降档重试会反复拿到同一份坏数据。
     */
    fun discardAfterError(uri: Uri?, cacheKey: String?, errorCode: Int) {
        if (cacheKey == null) return
        val badData = errorCode in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED until
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
        if (!badData && uri?.scheme != OFFLINE_SCHEME) return
        runCatching { cache?.removeResource(cacheKey) }
            .onFailure { Log.w(TAG, "discard failed", it) }
    }

    /** 带键且缓存已开启的请求走缓存，其余直连（试听、关闭缓存时行为与以前完全一致）。 */
    fun dataSourceFactory(
        context: Context,
        upstream: DataSource.Factory = DefaultDataSource.Factory(context)
    ) = DataSource.Factory { SwitchingDataSource(upstream) }

    private class SwitchingDataSource(private val upstreamFactory: DataSource.Factory) : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private val direct by lazy { upstreamFactory.createDataSource().withListeners() }

        // 整个生命周期复用同一个实例：它要记住「缓存出过错」，重试时才会绕开缓存。
        private val cached by lazy {
            CacheDataSource.Factory()
                .setCache(openCache())
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
                .withListeners()
        }
        private var active: DataSource? = null
        private var openKey: String? = null

        private fun <T : DataSource> T.withListeners() = also { listeners.forEach(it::addTransferListener) }

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
        }

        override fun open(dataSpec: DataSpec): Long {
            val key = dataSpec.key?.takeIf { limitMb > 0 }
            if (key != null) {
                openKeys.merge(key, 1, Int::plus)
                openKey = key
            }
            return (if (key != null) cached else direct).also { active = it }.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = active?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            active?.responseHeaders ?: emptyMap()

        override fun close() {
            try {
                active?.close()
            } finally {
                active = null
                openKey?.let { key ->
                    openKey = null
                    val stillOpen = openKeys.computeIfPresent(key) { _, n -> if (n > 1) n - 1 else null }
                    // 播放途中关掉了缓存：清理时跳过了这首，读完补删。
                    if (stillOpen == null && limitMb == 0) runCatching { cache?.removeResource(key) }
                }
            }
        }
    }

    /** media3 自带的 LRU 淘汰器上限不可变，而设置页要能随时改。 */
    private class LimitedLruEvictor : CacheEvictor {
        @Volatile
        var maxBytes = 0L
        private var totalBytes = 0L
        private val spans = TreeSet<CacheSpan>(
            compareBy<CacheSpan> { it.lastTouchTimestamp }.then(naturalOrder())
        )

        /** SimpleCache 的回调都在它自己的锁里；外部触发的淘汰也要拿同一把锁。 */
        fun trim(cache: Cache) = synchronized(cache) { evict(cache, 0) }

        override fun requiresCacheSpanTouches() = true
        override fun onCacheInitialized() = Unit

        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
            if (length != C.LENGTH_UNSET.toLong()) evict(cache, length)
        }

        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            spans += span
            totalBytes += span.length
            evict(cache, 0)
        }

        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            spans -= span
            totalBytes -= span.length
        }

        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
            onSpanRemoved(cache, oldSpan)
            onSpanAdded(cache, newSpan)
        }

        private fun evict(cache: Cache, requiredBytes: Long) {
            // 0 = 已停用：由 clear() 负责清空，它会跳过正在读的那首；这里淘汰会连它一起删。
            if (maxBytes == 0L) return
            while (totalBytes + requiredBytes > maxBytes && spans.isNotEmpty()) {
                cache.removeSpan(spans.first())
            }
        }
    }
}
