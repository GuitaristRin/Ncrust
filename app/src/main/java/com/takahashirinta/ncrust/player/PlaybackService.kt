package com.takahashirinta.ncrust.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession as M3MediaSession
import androidx.media3.session.SessionResult
import androidx.palette.graphics.Palette
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.takahashirinta.ncrust.MainActivity
import com.takahashirinta.ncrust.library.LibraryManager
import com.takahashirinta.ncrust.network.CoverUrls
import com.takahashirinta.ncrust.network.PlaylistApi
import com.takahashirinta.ncrust.network.SongItem
import com.takahashirinta.ncrust.ui.i18n.getSavedLanguageCode
import com.takahashirinta.ncrust.ui.i18n.stringsForCode
import kotlinx.coroutines.*

/**
 * 一次「当前播放曲目」的完整快照。元数据与音频同源于 ExoPlayer 的当前 MediaItem，
 * 不再靠单独的 pending 标量槽对位——这样 UI/通知显示的标题、封面、音质档位
 * 永远与真正在响的那一首一致，不会出现「元数据跳了音源没跳」。
 *
 * [auto] = 本次是 ExoPlayer 自己的自然衔接（MEDIA_ITEM_TRANSITION_REASON_AUTO）。
 * 手动 setMediaItem / 系统媒体控件与车机经 media3 会话 seek 过来的过渡不是 AUTO，
 * 那时应用队列并没有跟着推进，UI 层只能按身份回查索引。
 */
data class NowPlaying(
    val songId: Long,
    val title: String,
    val artist: String,
    val artwork: String,
    val actualLevel: String,
    val auto: Boolean = false
)

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    lateinit var player: ExoPlayer
    private var mediaSession: MediaLibrarySession? = null
    private var mediaSessionCompat: MediaSessionCompat? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var progressJob: Job? = null
    private var isServiceStarted = false
    private var currentArtworkUrl: String? = null
    private var currentArtworkBitmap: Bitmap? = null
    private var currentDominantColor: Int = 0xFF1DB954.toInt()
    // 封面加载代数: 每次 loadArtwork 自增, 完成时若代数已过期(期间又切了歌)
    // 则丢弃结果 —— 否则慢加载的上一首封面会覆盖新歌封面, 任务栏/锁屏
    // 显示上一首的图(切歌封面错位)。
    private var artworkGeneration = 0

    companion object {
        private const val TAG = "PlaybackService"
        // 输出路由摘要的缓存窗口：onAudioUnderrun 在播放线程上，不能每次都查系统设备表。
        private const val ROUTE_CACHE_MS = 5_000L
        // 车机浏览树节点 id。
        const val ROOT_ID = "ncrust_root"
        const val DAILY_ID = "ncrust_daily"
        const val FM_ID = "ncrust_fm"
        const val LIKED_ID = "ncrust_liked"

        // MediaItem extras：随 item 携带原始封面 URL 与实际音质档位。
        const val EXTRA_ARTWORK = "ncrust_artwork"
        const val EXTRA_ACTUAL_LEVEL = "ncrust_actual_level"

        var onProgressUpdate: ((Long, Long) -> Unit)? = null
        var onPlaybackEnded: (() -> Unit)? = null
        var onPlaybackNext: (() -> Unit)? = null
        var onPlaybackPrevious: (() -> Unit)? = null
        var onIsPlayingChanged: ((Boolean) -> Unit)? = null
        // Fired on the main thread when ExoPlayer reports a playback error (decode/source
        // failure). Carries the song id ExoPlayer was on; the ViewModel downgrades quality
        // and retries, so a device that can't decode e.g. 24-bit FLAC still gets sound.
        var onPlaybackError: ((Long) -> Unit)? = null
        // Fired on the main thread when ExoPlayer auto-transitions to a preloaded next item.
        // Carries the full metadata of the item that actually started (same source as audio).
        var onSongTransitioned: ((NowPlaying) -> Unit)? = null
        var onBufferingChanged: ((Boolean) -> Unit)? = null
        var mediaTitle: String = "Ncrust"
        var mediaArtist: String = ""
        var mediaSongId: Long? = null
        var instance: PlaybackService? = null
    }

    // 无缝预载的下一首封面位图，按 songId 存：preload_next 时提前加载，切换瞬间按
    // 当前 MediaItem 的 songId 精确取用，不会出现"新歌标题 + 上一首封面"的过渡窗口。
    private val preloadedArtworkBitmaps = LinkedHashMap<Long, Bitmap>()

    /**
     * 构造绑定完整身份的 MediaItem：mediaId = songId，携带标题/艺人/封面。
     * 播放器队列里每一项都自带身份，切歌时从 currentMediaItem 读取即可，不会串歌。
     */
    private fun buildMediaItem(
        songId: Long,
        url: String,
        title: String,
        artist: String,
        artwork: String
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title.ifEmpty { null })
            .setArtist(artist.ifEmpty { null })
            .setArtworkUri(artwork.takeIf { it.isNotEmpty() }?.let { Uri.parse(CoverUrls.large(it)) })
            .build()
        return MediaItem.Builder()
            .setMediaId(if (songId > 0) songId.toString() else url)
            .setUri(url)
            .setMediaMetadata(metadata)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.d("PlaybackService", "onCreate")

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(PlaybackCache.dataSourceFactory(this)))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            // 后台/熄屏播放时持有 partial wake lock，避免 CPU 休眠导致音频欠载
            // （听感是"炒豆子"爆鸣，严重时 AudioTrack 直接死掉、进度还在跑但没声）。
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // 弱网缓冲策略：默认 LoadControl 重缓冲后仅攒 5s 就续播，网络略慢于码率时
            // 会"播一点断一点"（拖带感）。这里拉高重缓冲续播阈值到 15s、并把目标缓冲
            // 扩到 30~60s，弱网下宁可多缓冲一小会儿，也不持续卡顿。
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs = */ 30_000,
                        /* maxBufferMs = */ 60_000,
                        /* bufferForPlaybackMs = */ 2_500,
                        /* bufferForPlaybackAfterRebufferMs = */ 15_000
                    )
                    .build()
            )
            // 动态调度是默认关闭的实验项：它把播放线程的 doSomeWork 从固定节拍改成「按渲染器
            // 下次可继续的时间点再唤醒」，于是 sink 补给时机取决于内核唤醒延迟 —— 熄屏 + 系统负载高
            // 时（深睡 cgroup、CPU 抢占）正是它掉链子的场景，实测表现为蓝牙 A2DP 断续。
            // 省电收益（约一个核的 10%）不值得用爆音换，保持关闭。
            .experimentalSetDynamicSchedulingEnabled(false)
            .build()

        // 音频 offload：把 MP3/AAC 解码交给硬件 DSP，熄屏长听时 CPU 可以真正睡下去。
        // 要求设备支持 offload 下的无缝衔接，不支持就自动退回软件解码——无缝播放不能为省电让路。
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(
                AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .setIsGaplessSupportRequired(true)
                    .build()
            )
            .build()

        // media3 MediaLibrarySession：对外暴露播放控制 + 浏览树，车机
        // （Android Automotive / Android Auto）据此发现应用并选歌。
        // 通知栏仍走 MediaSessionCompat，两者独立、互不干扰。
        mediaSession = MediaLibrarySession.Builder(this, player, libraryCallback()).build()

        mediaSessionCompat = MediaSessionCompat(this, "NcrustSession").apply {
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                        MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    Log.d(TAG, "media command play (legacy session)")
                    resumePlayback()
                }
                override fun onPause() {
                    Log.d(TAG, "media command pause (legacy session) playing=${player.isPlaying}")
                    player.pause()
                }
                override fun onSkipToNext() {
                    Log.d(TAG, "media command next (legacy session)")
                    navigateNext()
                }
                override fun onSkipToPrevious() {
                    Log.d(TAG, "media command previous (legacy session)")
                    navigatePrevious()
                }
                override fun onSeekTo(pos: Long) {
                    Log.d(TAG, "media command seekTo=$pos (legacy session)")
                    player.seekTo(pos)
                }
            })
            isActive = true
        }

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    // #29 观测点：走到末尾时播放器里还剩几项、当前是哪一首。若这里
                    // count==1（没有下一首预载项），说明"预载没成功/数据源没给歌"，
                    // 而不是"回调没到 UI 层"——配套看 MainScreen 的 songEnded /
                    // infinity continuation 两条日志即可区分。
                    Log.d(
                        "PlaybackService",
                        "STATE_ENDED count=${player.mediaItemCount} " +
                            "index=${player.currentMediaItemIndex} songId=${currentSongIdFromPlayer()}"
                    )
                    onPlaybackEndedOrFallback()
                }
                onBufferingChanged?.invoke(state == Player.STATE_BUFFERING)
                updatePlaybackState()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                onIsPlayingChanged?.invoke(isPlaying)
                PlaybackStateManager.updatePlayingState(this@PlaybackService, isPlaying)
                updatePlaybackState()
                updateNotify()
                // ticker 只在播放时存在：暂停后不再每 0.5s 唤醒一次（熄屏暂停时设备能真正进入深空闲）。
                // 停下前补发一次最终位置，免得进度条停在上一个 tick 的旧值。
                if (isPlaying) {
                    startProgressUpdates()
                } else {
                    progressJob?.cancel()
                    progressJob = null
                    onProgressUpdate?.invoke(player.currentPosition, player.duration)
                }
            }
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                // 暂停时没有 ticker：拖动进度 / 外部 seek 后要立刻把新位置推给界面与媒体会话。
                if (!player.isPlaying) {
                    onProgressUpdate?.invoke(player.currentPosition, player.duration)
                    updatePlaybackState()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                // 之前完全没有错误处理:解码/取流失败后播放器静默停在 IDLE,
                // UI 还显示"在播",实际既没声音也不跳歌。现在上报给 ViewModel
                // 降档重试,最低档仍失败则由 ViewModel 跳歌。
                val sid = currentSongIdFromPlayer()
                Log.e(
                    "PlaybackService",
                    "Playback error for songId=$sid code=${error.errorCodeName}: ${error.message}",
                    error
                )
                // 必须在上报之前：上报会触发重新取链，坏缓存还在的话又会读到同一份。
                player.currentMediaItem?.localConfiguration?.let {
                    PlaybackCache.discardAfterError(it.uri, it.customCacheKey, error.errorCode)
                }
                onPlaybackError?.invoke(sid)
            }
            override fun onMediaItemTransition(
                mediaItem: androidx.media3.common.MediaItem?,
                reason: Int
            ) {
                if (mediaItem == null) return
                // 当前项一变就以它为准刷新标题/封面/音质——元数据与音频同一个对象，
                // 不可能再出现"元数据跳了音源没跳"。applyNowPlaying 内部已负责
                // updatePlaybackState()/updateNotify()，不再重复调用。
                applyNowPlaying(mediaItem)
                val auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                Log.d(
                    "PlaybackService",
                    "mediaItemTransition reason=$reason auto=$auto mediaId=${mediaItem.mediaId} " +
                        "count=${player.mediaItemCount} index=${player.currentMediaItemIndex}"
                )
                // 清掉已播项，保持"当前项 + 至多一首预载项"的紧凑队列。只有自然衔接才需要清：
                // 手动 setMediaItem 是整表替换，列表里本来就只有一项。
                if (auto && player.currentMediaItemIndex > 0) {
                    player.removeMediaItem(0)
                }
                val extras = mediaItem.mediaMetadata.extras
                // 非 AUTO 的过渡（手动切歌、系统媒体控件/车机 seek）也要上报：否则 UI 的
                // currentSongId 停在上一首上，应用队列索引再也无法按音频事实回查（#32）。
                onSongTransitioned?.invoke(
                    NowPlaying(
                        songId = songIdOf(mediaItem),
                        title = mediaTitle,
                        artist = mediaArtist,
                        artwork = extras?.getString(EXTRA_ARTWORK).orEmpty(),
                        actualLevel = extras?.getString(EXTRA_ACTUAL_LEVEL).orEmpty(),
                        auto = auto
                    )
                )
            }
        })
        // 音频输出层故障（听感"哒哒哒"爆鸣，严重时 AudioTrack 死掉、进度照跑但没声）
        // 不会走 onPlayerError, 这里单独接住并交给 ViewModel 的降档重试处理。
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioSinkError(
                eventTime: AnalyticsListener.EventTime,
                audioSinkError: Exception
            ) {
                Log.e(
                    "PlaybackService",
                    "AudioSink error: ${audioSinkError.message} route=${outputRouteSummary()}",
                    audioSinkError
                )
                onPlaybackError?.invoke(currentSongIdFromPlayer())
            }

            /**
             * #34「蓝牙耳机卡顿」的唯一可靠观测点：每次音频欠载打一行，报障时只抓这一行就够判断方向。
             *
             * - `bufferSizeMs` 小、`elapsedSinceLastFeedMs` 也小 → 喂得及时但缓冲太浅，问题在网络取流。
             * - `elapsedSinceLastFeedMs` 大（几百 ms 以上）→ 音频线程长时间没被喂，通常是主线程被占
             *   或熄屏后 CPU 被省电策略压住，与网络无关；这时改缓冲参数没有用。
             * - `route` 里有 `BLUETOOTH_A2DP` 才说明确实走在蓝牙上；`rate` / `ch` 与源格式不同
             *   意味着输出侧在做重采样（A2DP 常见），那一路的欠载与网络无关。
             * 两首之间的自然切换也会出现少量欠载，所以只在连续出现时才算问题——日志本身带时间戳，
             * 值不值得管由抓包的人合并看。
             */
            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long
            ) {
                val format = player.audioFormat
                Log.w(
                    "PlaybackService",
                    "audio underrun songId=${currentSongIdFromPlayer()} " +
                        "buffer=${bufferSize}B/${bufferSizeMs}ms " +
                        "elapsedSinceLastFeed=${elapsedSinceLastFeedMs}ms " +
                        "playing=${player.isPlaying} mime=${format?.sampleMimeType ?: "-"} " +
                        "rate=${format?.sampleRate ?: 0} ch=${format?.channelCount ?: 0} " +
                        "route=${outputRouteSummary()}"
                )
            }
        })
        createNotificationChannel()
        startProgressUpdates()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        Log.d("PlaybackService", "onStartCommand action=${intent?.getStringExtra("action")}")

        when (intent?.getStringExtra("action")) {
            "preload_next" -> {
                val nextUrl = intent.getStringExtra("url") ?: return START_NOT_STICKY
                val nextSongId = intent.getLongExtra("songId", -1L)
                val title = intent.getStringExtra("title").orEmpty()
                val artist = intent.getStringExtra("artist").orEmpty()
                val artwork = intent.getStringExtra("artwork").orEmpty()
                val actualLevel = intent.getStringExtra("actualLevel").orEmpty()
                // 不变量：播放器只保留"当前项 + 至多一首预载项"。
                // 若上一次预载已被新预载取代，先清掉旧预载，避免队列里堆积多首"下一首"。
                while (player.mediaItemCount > 1) {
                    player.removeMediaItem(player.mediaItemCount - 1)
                }
                // 没有任何当前项时不预载：此时 addMediaItem 会让预载项成为当前项并自动开播。
                if (player.mediaItemCount != 1) {
                    Log.d("PlaybackService", "Skip preload, no current item: songId=$nextSongId")
                    return START_NOT_STICKY
                }
                // 同一首已在待播队列里就不再追加：重复项会让元数据/音频错位（旧实现 4 个
                // 预载入口 + 缓存命中仍入队，常见 [A,B,B] 队列，播到第二个 B 时元数据已跳到 C）。
                if (nextSongId > 0 && hasUpcomingMediaId(nextSongId)) {
                    Log.d("PlaybackService", "Skip duplicate preload: songId=$nextSongId")
                    return START_NOT_STICKY
                }
                // 提前加载下一首封面: 无缝切换瞬间任务栏直接是新图,
                // 不再出现"新歌标题 + 上一首封面"的过渡窗口
                if (artwork.isNotEmpty()) preloadArtwork(artwork, nextSongId)
                player.addMediaItem(buildMediaItem(
                    nextUrl, nextSongId, title, artist, artwork, actualLevel,
                    intent.getStringExtra("cacheKey")
                ))
                Log.d("PlaybackService", "Queued next: songId=$nextSongId")
                return START_NOT_STICKY
            }
            "pause" -> { player.pause() }
            "resume" -> { resumePlayback() }
            "stop" -> {
                PlaybackStateManager.clearState(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                mediaSessionCompat?.isActive = false
                mediaSessionCompat?.release()
                mediaTitle = "Ncrust"
                mediaArtist = ""
                mediaSongId = null
                currentArtworkBitmap = null
                currentArtworkUrl = null
                stopSelf()
                return START_NOT_STICKY
            }
            "seek" -> {
                val pos = intent.getLongExtra("position", 0L)
                player.seekTo(pos)
            }
            "previous" -> navigatePrevious()
            "next" -> navigateNext()
        }

        val url = intent?.getStringExtra("url")
        val title = intent?.getStringExtra("title")
        val artist = intent?.getStringExtra("artist")
        val artwork = intent?.getStringExtra("artwork")
        val songId = intent?.getLongExtra("songId", -1L) ?: -1L

        if (title != null) mediaTitle = title
        if (artist != null) mediaArtist = artist
        if (songId > 0) mediaSongId = songId

        if (artwork != null && artwork != currentArtworkUrl) {
            currentArtworkUrl = artwork
            loadArtwork(artwork)
        }

        if (url != null) {
            PlaybackStateManager.saveState(this, songId, mediaTitle, mediaArtist, currentArtworkUrl ?: "", true)
            // 手动切歌：整项替换播放列表，并绑定完整身份（mediaId + 元数据）。
            playUrl(
                url, songId, title ?: mediaTitle, artist ?: mediaArtist, artwork.orEmpty(),
                intent.getStringExtra("cacheKey")
            )
        } else if (!isServiceStarted && mediaTitle != "Ncrust") {
            updateNotify()
        }

        return START_NOT_STICKY
    }

    override fun onGetSession(controllerInfo: androidx.media3.session.MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaSession
    }

    /**
     * 车机浏览树：根 → 每日推荐 / 私人 FM / 我的收藏；文件夹 → 歌曲列表。
     * 车机点播时经 [onAddMediaItems] 把 song:<id> 解析成可播放 URL。
     */
    private fun libraryCallback() = object : MediaLibrarySession.Callback {
        /**
         * 系统媒体键 / 通知栏 / 蓝牙的「上一首/下一首」有两套会话可以落到这里：老的通知栏
         * 走 [mediaSessionCompat]，而 media3 这条会话默认把命令直接交给 ExoPlayer ——
         * `seekToNextMediaItem()` 只会在播放器内部那 1~2 个预载项之间移动，既绕过队列与
         * 播放模式，预载项不存在时更是「点了没反应」（issue #36 里 One UI 的媒体键会话
         * 正是在两条会话之间来回切换）。这里把两条会话统一收敛到 MainScreen 的队列推进。
         */
        override fun onPlayerCommandRequest(
            session: M3MediaSession,
            controller: M3MediaSession.ControllerInfo,
            @Player.Command playerCommand: Int
        ): Int = when (playerCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> {
                Log.d(TAG, "media command next (media3 session pkg=${controller.packageName})")
                navigateNext()
                SessionResult.RESULT_SUCCESS
            }
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> {
                Log.d(TAG, "media command previous (media3 session pkg=${controller.packageName})")
                navigatePrevious()
                SessionResult.RESULT_SUCCESS
            }
            else -> super.onPlayerCommandRequest(session, controller, playerCommand)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: M3MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(rootItem(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: M3MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            scope.launch {
                val children = runCatching { loadChildren(parentId) }.getOrDefault(emptyList())
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(children), params))
            }
            return future
        }

        override fun onAddMediaItems(
            mediaSession: M3MediaSession,
            controller: M3MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val future = SettableFuture.create<MutableList<MediaItem>>()
            scope.launch {
                future.set(mediaItems.map { runCatching { resolveMediaItem(it) }.getOrDefault(it) }.toMutableList())
            }
            return future
        }
    }

    private fun rootItem(): MediaItem = folderItem(ROOT_ID, "Ncrust")

    private fun folderItem(id: String, title: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .build()
        )
        .build()

    private fun songItem(song: SongItem): MediaItem = MediaItem.Builder()
        .setMediaId("song:${song.id}")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(song.name)
                .setArtist(song.artists?.joinToString("/") { it.name })
                .setArtworkUri(song.album?.picUrl?.takeIf { it.isNotEmpty() }?.let { Uri.parse(CoverUrls.large(it)) })
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build()
        )
        .build()

    private suspend fun loadChildren(parentId: String): List<MediaItem> {
        val s = stringsForCode(getSavedLanguageCode(this))
        return when (parentId) {
            ROOT_ID -> listOf(
                folderItem(DAILY_ID, s.dailySongsTitle),
                folderItem(FM_ID, s.fmRadioTitleGeneric),
                folderItem(LIKED_ID, s.tabLibrary)
            )
            DAILY_ID -> PlaylistApi.getDailyRecommendSongs().map { songItem(it) }
            FM_ID -> PlaylistApi.getPersonalFm().map { songItem(it) }
            LIKED_ID -> LibraryManager.getSavedSongs(this).map { songItem(it) }
            else -> emptyList()
        }
    }

    /** 车机点播：把 song:<id> 解析成当前音质档的可播放 URL。 */
    private suspend fun resolveMediaItem(item: MediaItem): MediaItem {
        if (item.localConfiguration != null) return item
        val songId = item.mediaId.removePrefix("song:").toLongOrNull() ?: return item
        // 取不到可播 URL（无版权 / 需会员）时保持不可播：绝不回退 outer/url 兜底
        // （那个端点返回 302→404 的 HTML，media3 会一直缓冲）。
        val result = SongUrlFetcher.fetch(songId, currentQualityLevel())
        val url = result.url ?: return item
        return item.buildUpon().setUri(url).setCustomCacheKey(result.cacheKey).build()
    }

    private fun currentQualityLevel(): String {
        val prefs = getSharedPreferences("ncrust_settings", 0)
        val levels = listOf("standard", "higher", "exhigh", "lossless", "hires", "jyeffect", "dolby")
        // 与 PlayerViewModel.playSong 一致：Wi-Fi 与移动网络各自一套档位偏好。
        // 后台兜底推进走的也是这条路，不能只在 Wi-Fi 档位上取。
        return if (isOnWifi()) {
            levels.getOrElse(prefs.getInt("wifi_quality", 3)) { "lossless" }
        } else {
            levels.getOrElse(prefs.getInt("mobile_quality", 1)) { "higher" }
        }
    }

    private fun isOnWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        return cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    // ---------- 输出路由摘要（#34 诊断用） ----------

    private var routeCache: String = "-"
    private var routeCachedAt = 0L

    /**
     * 当前**可能**在用的输出设备摘要（`BLUETOOTH_A2DP` / `SPEAKER` / `USB` …），只给日志用。
     *
     * 不用 `AudioTrack.routedDevice`：那要拿到 sink 内部实例，media3 没暴露。这里列出所有已连接
     * 的输出设备并优先报外接设备 —— 足以回答「出问题时到底走的是蓝牙还是扬声器」。
     *
     * 5 秒缓存：`onAudioUnderrun` 在播放线程上回调，卡顿风暴里不能每次都做一次系统调用。
     */
    private fun outputRouteSummary(): String {
        val now = SystemClock.elapsedRealtime()
        if (now - routeCachedAt < ROUTE_CACHE_MS) return routeCache
        val summary = try {
            val manager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val devices = manager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
            val builtIn = setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            val external = devices
                .filter { it.type !in builtIn }
                .mapNotNull { deviceTypeName(it.type) }
            val names = external.ifEmpty { devices.mapNotNull { deviceTypeName(it.type) } }
            names.distinct().joinToString("|").ifEmpty { "-" }
        } catch (e: Exception) {
            "-"
        }
        routeCache = summary
        routeCachedAt = now
        return summary
    }

    private fun deviceTypeName(type: Int): String? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "SPEAKER"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
        AudioDeviceInfo.TYPE_HEARING_AID -> "HEARING_AID"
        else -> null
    }

    /**
     * "播放 / 继续"。ExoPlayer 的 `play()` 只把 playWhenReady 置 true：内部实现
     * （media3 1.4.1 的 setPlayWhenReadyInternal）只在 READY/BUFFERING 时启动渲染器，
     * STATE_ENDED 没有分支——所以队尾播完后再点播放键**什么都不会发生**（issue #29 的
     * "点击播放键没有反应"），必须先 seekTo(0)+prepare 把播放器拉回可播状态。
     * STATE_IDLE 同理（取流失败后停在 IDLE 时，prepare 才是真正的重试）。
     * 判断本身抽成纯函数 PlaybackQueueLogic.needsRestartBeforePlay，已有 JVM 单测。
     */
    private fun resumePlayback() {
        if (PlaybackQueueLogic.needsRestartBeforePlay(player.playbackState, player.currentMediaItem != null)) {
            Log.d("PlaybackService", "resume: player state=${player.playbackState}, restarting from 0")
            player.seekTo(0)
            player.prepare()
        }
        player.play()
    }

    private fun playUrl(
        url: String,
        songId: Long,
        title: String,
        artist: String,
        artwork: String,
        cacheKey: String?
    ) {
        // 只记 songId：取链 URL 带签名参数；歌名是用户的听歌内容，而这份日志会被贴进公开 issue。
        Log.d("PlaybackService", "Playing: songId=$songId")
        // 手动切歌顶掉无缝队列，预载的下一首封面一并作废。
        preloadedArtworkBitmaps.clear()
        val mediaItem = buildMediaItem(url, songId, title, artist, artwork, "", cacheKey)
        player.setMediaItem(mediaItem)
        player.prepare()
        player.playWhenReady = true
    }

    // ---------- 系统媒体控件：下一首 / 上一首 ----------

    /**
     * 系统媒体控件（通知栏、锁屏、蓝牙 AVRCP、车机、耳机线控）送来的「下一首」。
     *
     * 有界面时交给 MainScreen 的队列推进（它才知道当前队列、播放模式、FM 续播与
     * 快照/通知等界面态）；界面已经不在了（Activity 在后台被系统回收 →
     * [com.takahashirinta.ncrust.ui.viewmodel.PlayerViewModel.onCleared] 清空全部回调）
     * 就走 [backgroundNavigate] 用落盘会话自己推进。
     *
     * 旧实现在回调为 null 时直接 `?.invoke()`，按键被静默吞掉而播放仍在前台服务里继续——
     * 这正是 issue #36「后台下一首没反应」最直接的一种解释：命令到了，能落地的人不在了。
     */
    private fun navigateNext() = navigate(forward = true)

    private fun navigatePrevious() = navigate(forward = false)

    /**
     * 一首播到自然结束。
     *
     * 有界面时交给 MainScreen（它才知道 FM 续播、界面提示与快照）；界面不在了就走同一条兜底，
     * **按自然结束的语义**（SINGLE 重复本曲，其余前进）—— 否则后台播到队尾就停住，而用户
     * 什么都没做错，只是 Activity 被系统回收过。
     */
    private fun onPlaybackEndedOrFallback() {
        val callback = onPlaybackEnded
        if (callback != null) {
            Log.d(TAG, "natural end -> ui")
            callback.invoke()
            return
        }
        Log.d(TAG, "natural end -> background (no ui callback)")
        backgroundNavigate(forward = true, natural = true)
    }

    private fun navigate(forward: Boolean) {
        val callback = if (forward) onPlaybackNext else onPlaybackPrevious
        if (callback != null) {
            Log.d(TAG, "navigate ${if (forward) "next" else "previous"} -> ui")
            callback.invoke()
            return
        }
        Log.d(TAG, "navigate ${if (forward) "next" else "previous"} -> background (no ui callback)")
        backgroundNavigate(forward)
    }

    /**
     * 没有界面时自己推进队列：会话（队列 + 索引 + 模式 + 乱序表）是整块落盘的，计划复用
     * [PlaybackQueueLogic.planWithoutUi]（内部就是 `stepNext` / `stepPrevious`），与界面走同一份规则。
     *
     * 已知的能力缺口，都是"没有界面就拿不到"的东西，选择降级而不是假装成功：
     *  - INFINITY 到队尾无处续播（续播要调 FM / 相似歌曲接口并由界面接管队列）→ 暂停；
     *  - 不再触发界面侧的预载、播放快照与 FM 标记变化；下次回到界面后由会话恢复对齐。
     */
    private fun backgroundNavigate(forward: Boolean, natural: Boolean = false) {
        scope.launch {
            val session = PlaybackStateManager.getSession(this@PlaybackService)
            if (session == null) {
                Log.d(TAG, "background navigate: no session, ignored")
                return@launch
            }
            val actualSongId = currentSongIdFromPlayer()
            val plan = PlaybackQueueLogic.planWithoutUi(
                session, actualSongId.takeIf { it > 0 }, forward, natural
            )
            Log.d(
                TAG,
                "background navigate forward=$forward natural=$natural actual=$actualSongId " +
                    "mode=${session.playMode} plan=${planSummary(plan)}"
            )
            when (plan) {
                PlaybackQueueLogic.Plan.Ignore -> return@launch
                PlaybackQueueLogic.Plan.SeekStart -> {
                    player.seekTo(0)
                    return@launch
                }
                // 队尾且无处续播（LINE / 无界面的 INFINITY）：保持末曲并暂停。
                PlaybackQueueLogic.Plan.Pause -> {
                    player.pause()
                    return@launch
                }
                is PlaybackQueueLogic.Plan.Play -> playBackgroundPlan(session, plan)
            }
        }
    }

    /**
     * 日志里只写计划的关键字段。
     *
     * `Plan.Play` 是 data class，`toString()` 会把**整个队列**（歌名 / 歌手 / 专辑 / 封面 URL）
     * 打进 logcat —— 真机上实测一行 8KB 以上，既是日志噪音，也把用户的曲库内容泄进了日志。
     */
    private fun planSummary(plan: PlaybackQueueLogic.Plan): String = when (plan) {
        is PlaybackQueueLogic.Plan.Play ->
            "Play(index=${plan.index} queue=${plan.queue.size} " +
                "shuffle=${plan.shuffledIndices.size}@${plan.shuffledPosition})"
        PlaybackQueueLogic.Plan.Ignore -> "Ignore"
        PlaybackQueueLogic.Plan.Pause -> "Pause"
        PlaybackQueueLogic.Plan.SeekStart -> "SeekStart"
    }

    private suspend fun playBackgroundPlan(
        session: PlaybackStateManager.PlaybackSession,
        plan: PlaybackQueueLogic.Plan.Play
    ) {
        val song = plan.queue.getOrNull(plan.index)
        if (song == null) {
            Log.w(TAG, "background navigate: target ${plan.index} out of range")
            return
        }
        val title = song.name
        val artist = song.artists?.joinToString("/") { it.name } ?: ""
        val artwork = song.album?.picUrl ?: ""
        val result = runCatching { SongUrlFetcher.fetch(song.id, currentQualityLevel(), song.privilege) }
            .getOrNull()
        val url = result?.url
        if (url == null) {
            Log.w(TAG, "background navigate: songId=${song.id} has no playable url, keep current")
            return
        }
        // 先落盘索引再起播：播放器 setMediaItem 之后 onMediaItemTransition 会把
        // "真正在响的歌"写回单曲状态，两者指向同一首。
        PlaybackStateManager.saveSession(
            this,
            session.copy(
                queueIndex = plan.index,
                shuffledIndices = plan.shuffledIndices,
                shuffledPosition = plan.shuffledPosition
            )
        )
        playUrl(url, song.id, title, artist, artwork, result.cacheKey)
    }

    /**
     * 构造自包含的 MediaItem：标题/歌手/封面/音质档位都挂在 item 上，与音频同源。
     * 这样无论自动 gapless 交接还是手动切歌，UI/通知都能从当前 item 直接取到正确元数据。
     */
    private fun buildMediaItem(
        url: String,
        songId: Long,
        title: String,
        artist: String,
        artwork: String,
        actualLevel: String,
        cacheKey: String?
    ): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_ARTWORK, artwork)
            putString(EXTRA_ACTUAL_LEVEL, actualLevel)
        }
        return MediaItem.Builder()
            .setMediaId(songId.takeIf { it > 0 }?.toString().orEmpty())
            .setUri(url)
            .setCustomCacheKey(cacheKey)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title.ifEmpty { "Ncrust" })
                    .setArtist(artist)
                    .setArtworkUri(artwork.takeIf { it.isNotEmpty() }?.let { Uri.parse(CoverUrls.large(it)) })
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    /** 当前真正在响的歌曲 id（来自 ExoPlayer 当前 item，而非任何缓存槽）。 */
    private fun currentSongIdFromPlayer(): Long =
        player.currentMediaItem?.let { songIdOf(it) }?.takeIf { it > 0 } ?: (mediaSongId ?: -1L)

    /**
     * 播放项的 songId。车机浏览树的 id 形如 "song:<id>"，播放项 id 形如 "<id>"，两种都解析。
     * 之前 onMediaItemTransition 只认裸数字 id，车机播进来的项会上报 songId=-1，
     * UI 便无法把"正在响的歌"对回应用队列。
     */
    private fun songIdOf(item: MediaItem): Long =
        item.mediaId.toLongOrNull()
            ?: item.mediaId.removePrefix("song:").toLongOrNull()
            ?: -1L

    /**
     * 当前播放曲目快照（来自 ExoPlayer 当前 item）。供 UI 层在 Activity 重建后与
     * 仍在播放的 Service 对齐歌词/封面/音质——避免用持久化的过期 song 字段。
     */
    fun currentNowPlaying(): NowPlaying? {
        val item = player.currentMediaItem ?: return null
        val songId = item.mediaId.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val md = item.mediaMetadata
        return NowPlaying(
            songId = songId,
            title = md.title?.toString() ?: mediaTitle,
            artist = md.artist?.toString() ?: mediaArtist,
            artwork = md.extras?.getString(EXTRA_ARTWORK).orEmpty(),
            actualLevel = md.extras?.getString(EXTRA_ACTUAL_LEVEL).orEmpty()
        )
    }

    /** 当前 item 之后是否已排入同一首歌（用于拦截重复 addMediaItem）。 */
    private fun hasUpcomingMediaId(songId: Long): Boolean {
        val id = songId.toString()
        for (i in player.currentMediaItemIndex + 1 until player.mediaItemCount) {
            if (player.getMediaItemAt(i).mediaId == id) return true
        }
        return false
    }

    /** 以当前 MediaItem 为准刷新通知栏/锁屏的标题、歌手、封面与音质。 */
    private fun applyNowPlaying(item: MediaItem) {
        val songId = songIdOf(item)
        val md = item.mediaMetadata
        mediaTitle = md.title?.toString() ?: "Ncrust"
        mediaArtist = md.artist?.toString() ?: ""
        mediaSongId = songId.takeIf { it > 0 }
        val artwork = md.extras?.getString(EXTRA_ARTWORK).orEmpty()
        if (artwork.isNotEmpty() && artwork != currentArtworkUrl) {
            currentArtworkUrl = artwork
            val preloaded = preloadedArtworkBitmaps.remove(songId)
            if (preloaded != null) {
                currentArtworkBitmap = preloaded
                scope.launch(Dispatchers.Main) {
                    updatePlaybackState()
                    updateNotify()
                }
            } else {
                // 回退异步加载; 旧位图保留到新封面加载完, 加载完成由 metadata 位图引用比较触发换图
                loadArtwork(artwork)
            }
        }
        updatePlaybackState()
        updateNotify()
    }

    /**
     * 提前把下一首封面加载进 [preloadedArtworkBitmaps]（按 songId 索引，不入当前位图）。
     * 无缝切换瞬间按 item 的 songId 精确取用，消除任务栏封面过渡窗口。
     */
    private fun preloadArtwork(url: String, songId: Long) {
        if (songId <= 0 || url.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            try {
                val result = Coil.imageLoader(this@PlaybackService).execute(
                    ImageRequest.Builder(this@PlaybackService)
                        .data(CoverUrls.large(url))
                        .size(1024, 1024)
                        // 明确取可读的 ARGB 位图，MediaSession / Palette 可直接复用；
                        // 不再为每首歌无条件复制一整张 4MiB 像素缓冲。
                        .bitmapConfig(Bitmap.Config.ARGB_8888)
                        .build()
                )
                if (result is SuccessResult) {
                    val bitmap = (result.drawable as BitmapDrawable).bitmap
                    withContext(Dispatchers.Main) {
                        preloadedArtworkBitmaps[songId] = bitmap
                        // 只保留最近几首，避免长时间播放累积位图。
                        while (preloadedArtworkBitmaps.size > 4) {
                            val oldest = preloadedArtworkBitmaps.keys.first()
                            preloadedArtworkBitmaps.remove(oldest)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("PlaybackService", "Preload artwork failed", e)
            }
        }
    }

    private fun loadArtwork(url: String) {
        // 旧位图**保留**到新封面加载完成再整体换掉(用户决策: 等它加载完再
        // 更换过去)——切歌瞬间不清图, 任务栏不会出现空图/系统保留旧图的
        // 不确定窗口; 加载完成后由 metadata 去重的位图引用比较触发重发。
        val gen = ++artworkGeneration
        scope.launch(Dispatchers.IO) {
            try {
                val imageLoader = Coil.imageLoader(this@PlaybackService)
                val request = ImageRequest.Builder(this@PlaybackService)
                    .data(CoverUrls.large(url))
                    // 锁屏/任务栏的媒体卡片是大尺寸位图(通常 1000px+), 512px 源会被
                    // 放大糊掉; 走图床 1080 缩略 + 1024 目标一起
                    .size(1024, 1024)
                    .allowHardware(false)
                    .bitmapConfig(Bitmap.Config.ARGB_8888)
                    .build()
                val result = imageLoader.execute(request)
                // 加载期间又切了歌: 丢弃过期结果, 防止慢网下上一首封面覆盖新歌
                if (gen != artworkGeneration) return@launch
                if (result is SuccessResult) {
                    val bitmap = (result.drawable as BitmapDrawable).bitmap
                    currentArtworkBitmap = bitmap
                    // 立即重发 metadata(不等 500ms 心跳): 新封面尽快上任务栏
                    scope.launch(Dispatchers.Main) {
                        updatePlaybackState()
                        updateNotify()
                    }

                    Palette.from(bitmap).generate { palette ->
                        // palette 回调是异步的, 同样做代数校验
                        if (gen != artworkGeneration) return@generate
                        palette?.getDominantColor(0xFF1DB954.toInt())?.let {
                            currentDominantColor = it
                        }
                        scope.launch(Dispatchers.Main) {
                            updateNotify()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("PlaybackService", "Load artwork failed", e)
            }
        }
    }

    // 上一次 setMetadata 时的 title/artist/duration 快照，用于跳过等值重发
    private var lastMetadataTitle: String? = null
    private var lastMetadataArtist: String? = null
    private var lastMetadataDuration: Long = -1L
    private var lastMetadataArtwork: String? = null
    // 上一次 setMetadata 的 ART 位图引用。光比 URL 不够: 位图是异步换的,
    // URL 换新但位图还是旧的、或位图换新但 URL 已同步 —— 用引用比较,
    // 只要位图实例变了就重发, 保证任务栏封面最终切到新歌
    private var lastMetadataBitmap: Bitmap? = null

    // setPlaybackState 去重：state 未变且距上次刷新 < STATE_MIN_INTERVAL_MS 时跳过
    // 位置精度对锁屏/通知条完全足够，跨进程 Binder 每次 1~3 ms，低端机 4Hz IPC 就吃满
    private var lastPlaybackStateInt: Int = -1
    private var lastPlaybackStateSentAt: Long = 0L
    private val STATE_MIN_INTERVAL_MS = 900L

    private fun updatePlaybackState() {
        val state = if (player.isPlaying) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }

        val position = player.currentPosition
        val dur = if (player.duration > 0) player.duration else 0L

        val now = System.currentTimeMillis()
        val stateChanged = state != lastPlaybackStateInt
        if (stateChanged || now - lastPlaybackStateSentAt >= STATE_MIN_INTERVAL_MS) {
            mediaSessionCompat?.setPlaybackState(
                PlaybackStateCompat.Builder()
                    .setState(state, position, 1f)
                    .setActions(
                        PlaybackStateCompat.ACTION_PLAY or
                                PlaybackStateCompat.ACTION_PAUSE or
                                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                                PlaybackStateCompat.ACTION_SEEK_TO or
                                PlaybackStateCompat.ACTION_PLAY_PAUSE
                    )
                    .setBufferedPosition(dur)
                    .build()
            )
            lastPlaybackStateInt = state
            lastPlaybackStateSentAt = now
        }

        // Metadata 只在 title/artist/duration/封面变化时重发——旧实现每 250ms 都要走一遍
        // MediaMetadataCompat.Builder + 跨进程 IPC 到系统 MediaSession，纯浪费。
        // 位图用**引用**比较: 实例变了(新封面加载完成)就重发, 同图不重发。
        if (mediaTitle != lastMetadataTitle || mediaArtist != lastMetadataArtist ||
            dur != lastMetadataDuration || currentArtworkUrl != lastMetadataArtwork ||
            currentArtworkBitmap !== lastMetadataBitmap
        ) {
            val builder = android.support.v4.media.MediaMetadataCompat.Builder()
                .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_TITLE, mediaTitle)
                .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ARTIST, mediaArtist)
                .putLong(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_DURATION, dur)
            // 系统任务栏/锁屏的媒体卡优先读 MediaSession 的 ART 位图——不放进来的话
            // 系统退化用低清来源, 封面在任务栏上就是模糊的
            currentArtworkBitmap?.let {
                builder.putBitmap(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ART, it)
            }
            mediaSessionCompat?.setMetadata(builder.build())
            lastMetadataTitle = mediaTitle
            lastMetadataArtist = mediaArtist
            lastMetadataDuration = dur
            lastMetadataArtwork = currentArtworkUrl
            lastMetadataBitmap = currentArtworkBitmap
        }
    }

    private fun startProgressUpdates() {
        progressJob?.cancel()
        // 未在播放时不起循环：由 onIsPlayingChanged(true) 再启动。
        if (!player.isPlaying) return
        progressJob = scope.launch {
            while (isActive && player.isPlaying) {
                onProgressUpdate?.invoke(player.currentPosition, player.duration)
                // 不再每 tick 推 updatePlaybackState()：PlaybackStateCompat 已带
                // setState(state, position, speed=1f)，锁屏/通知会按速度自己外推位置；每 ~900ms 一次的
                // 跨进程 Binder 写只会让锁屏媒体卡片每秒被两个 session 各刷几次。位置跳变仍由
                // onPositionDiscontinuity / onPlaybackStateChanged 主动推。
                // 500 ms tick：歌词滚动/进度条精度感知不到差异，但把 UI 层 4Hz
                // 广播降到 2Hz，PlayerViewModel 的三个 StateFlow / SlimProgressBar
                // 每秒重绘次数直接减半，低端机主线程 snapshot 广播压力显著下降
                delay(500)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "ncrust_playback",
                "Ncrust 音乐播放",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "正在播放的音乐"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    // 上一次真正发出去的通知内容签名，见 NotificationSignature。
    // 置 null 表示下一次必须重建（服务重建 / 通知被系统清掉时都走这条路）。
    private var lastNotificationKey: String? = null

    private fun updateNotify() {
        val key = NotificationSignature.of(
            title = mediaTitle,
            artist = mediaArtist,
            isPlaying = player.isPlaying,
            artworkHash = System.identityHashCode(currentArtworkBitmap),
            color = currentDominantColor
        )
        // 内容没变就不重建：切歌瞬间 onIsPlayingChanged 与 applyNowPlaying 会各调一次，
        // 每次都要装配 PendingIntent 与位图，主线程上的这点开销正是 #34 里「掉帧」的候选。
        if (isServiceStarted && key == lastNotificationKey) {
            Log.d(TAG, "notification unchanged, skip rebuild")
            return
        }
        try {
            val n = buildNotification()
            if (!isServiceStarted) {
                startForeground(1, n)
                isServiceStarted = true
            } else {
                getSystemService(NotificationManager::class.java)?.notify(1, n)
            }
            lastNotificationKey = key
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update notification", e)
        }
    }

    private fun buildNotification(): Notification {
        val isPlaying = player.isPlaying

        val builder = NotificationCompat.Builder(this, "ncrust_playback")
            .setContentTitle(mediaTitle)
            .setContentText(mediaArtist)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(
                PendingIntent.getActivity(this, 0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
            .addAction(android.R.drawable.ic_media_previous, "上一首", buildPI("previous"))
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "暂停" else "播放",
                buildPI(if (isPlaying) "pause" else "resume")
            )
            .addAction(android.R.drawable.ic_media_next, "下一首", buildPI("next"))
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSessionCompat?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )            .setColor(currentDominantColor)
            .setColorized(true)

        if (currentArtworkBitmap != null) {
            builder.setLargeIcon(currentArtworkBitmap)
        }

        return builder.build()
    }

    private fun buildPI(action: String): PendingIntent {
        val i = Intent(this, PlaybackService::class.java).apply { putExtra("action", action) }
        return PendingIntent.getService(this, action.hashCode(), i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun onBind(intent: Intent?): IBinder? {
        return super.onBind(intent)
    }

    override fun onDestroy() {
        Log.d("PlaybackService", "onDestroy")
        instance = null
        isServiceStarted = false
        progressJob?.cancel()
        // Do NOT null the companion callbacks here — the ViewModel registers them once and
        // they must survive a service stop/restart cycle (e.g. stopSelf then play again).
        // ViewModel.onCleared() is responsible for clearing them when the ViewModel dies.
        currentArtworkBitmap = null
        mediaSession?.release()
        mediaSessionCompat?.isActive = false
        mediaSessionCompat?.release()
        player.release()
        scope.cancel()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.d("PlaybackService", "onTaskRemoved")
        stopForeground(STOP_FOREGROUND_REMOVE)
        mediaSessionCompat?.isActive = false
        mediaSessionCompat?.release()
        mediaTitle = "Ncrust"
        mediaArtist = ""
        mediaSongId = null
        currentArtworkBitmap = null
        currentArtworkUrl = null
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }
}
