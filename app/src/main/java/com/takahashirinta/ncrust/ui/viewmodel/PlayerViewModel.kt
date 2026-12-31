package com.takahashirinta.ncrust.ui.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.takahashirinta.ncrust.account.EntitlementReason
import com.takahashirinta.ncrust.account.PlaybackEntitlement
import com.takahashirinta.ncrust.account.PlaybackNotice
import com.takahashirinta.ncrust.account.PlaybackNoticeTracker
import com.takahashirinta.ncrust.account.SessionMonitor
import com.takahashirinta.ncrust.account.SessionState
import com.takahashirinta.ncrust.account.SongPrivilege
import com.takahashirinta.ncrust.account.classifyPlayback
import com.takahashirinta.ncrust.lyric.LrcLine
import com.takahashirinta.ncrust.lyric.LrcParser
import com.takahashirinta.ncrust.lyric.LyricsCache
import com.takahashirinta.ncrust.network.RetrofitClient
import com.takahashirinta.ncrust.player.PlaybackService
import com.takahashirinta.ncrust.player.PlaybackStateManager
import com.takahashirinta.ncrust.player.PlayReporter
import com.takahashirinta.ncrust.player.SongUrlFetcher
import com.takahashirinta.ncrust.player.SongUrlResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PlayerViewModel(application: Application) : AndroidViewModel(application) {
    val isPlaying = MutableStateFlow(false)
    val currentPosition = MutableStateFlow(0L)
    val duration = MutableStateFlow(0L)
    val progress = MutableStateFlow(0f)
    val lyrics = MutableStateFlow<List<LrcLine>>(emptyList())
    // 当前 lyrics 内容所属的歌曲 id：-1 = 尚无(切歌后旧歌词只是渐隐过渡, 不算就绪)。
    // 让 UI 的 "lyricsReady" 判断基于"歌词属于当前歌", 而非"有没有歌词数组"——
    // 否则切歌后旧歌词残留会被误判为就绪, 把无歌词的新歌切回歌词视图显示旧歌词。
    val lyricsSongId = MutableStateFlow(-1L)
    // 外文歌词的译文(tlyric),Spotify 式渲染在原句下方。
    val translatedLyrics = MutableStateFlow<List<LrcLine>>(emptyList())
    // 歌词是否仍在加载中(网络往返未返回)。UI 用它区分「真的没歌词」与「还没加载出来」:
    // 加载中或成功为空 → 全屏默认大封面、歌词按钮置灰;加载出非空 → 自动切回歌词视图。
    val lyricsLoading = MutableStateFlow(false)
    // 服务端明确答复"这首歌没有歌词"(code==200 且 lrc 为空)的歌曲 id。
    // 与「请求失败 / 尚未加载」严格区分：失败时保持 -1，歌词按钮仍可点（触发重试），
    // 避免一次网络抖动就把按钮永久置灰、必须切歌才能恢复。
    val lyricsNoContentSongId = MutableStateFlow(-1L)
    // 设置页开关:是否显示歌词翻译。默认开——外文歌直接看到双语,中文歌 tlyric 为空不受影响。
    val showLyricsTranslation = MutableStateFlow(true)

    val isBuffering = MutableStateFlow(false)
    // Emits true when the current song enters the preload window (last 20 s).
    val needsPreload = MutableStateFlow(false)

    val currentSongId = MutableStateFlow<Long?>(null)
    val currentSongName = MutableStateFlow<String?>(null)
    val currentSongArtist = MutableStateFlow<String?>(null)
    val currentSongArtwork = MutableStateFlow<String?>(null)

    private var onSongEndedCallback: (() -> Unit)? = null
    private var onSongNextCallback: (() -> Unit)? = null
    private var onSongPreviousCallback: (() -> Unit)? = null
    // 参数 = 本次过渡是否为 ExoPlayer 自然衔接（AUTO）。UI 层据此决定"队列索引能不能
    // 拿模式推断兜底"：非 AUTO（手动/系统控件/车机 seek）时应用队列并没有推进。
    private var onSongTransitionedCallback: ((Boolean) -> Unit)? = null
    private var onUnplayableCallback: (() -> Unit)? = null
    private var playJob: Job? = null
    private var preloadJob: Job? = null

    // 防止同一首歌重复上报播放行为。
    private var lastReportedSongId = -1L
    // 同理防止同一首歌重复上报「开始播放」（startplay）。
    private var lastStartReportedSongId = -1L

    // Incremented on every explicit playSong call; lets preloadNextSong detect staleness.
    private var songPlayVersion = 0

    val currentQualityIndex = MutableStateFlow(3)
    private val qualityApiLevels = listOf("standard", "higher", "exhigh", "lossless", "hires", "jyeffect", "dolby")

    // ---------- 账号权益（试听 / 音质封顶 / 不可播） ----------
    // 当前歌是"45 秒试听片段"：迷你条与全屏播放器的音质徽标改显示「试听」，
    // 且**不上报完整播放**（否则试听也算收听，污染推荐）。
    val currentIsTrial = MutableStateFlow(false)
    private val _notice = MutableStateFlow<PlaybackNotice?>(null)
    /** 一次性提示（Toast），由界面渲染成对应语言并调用 [clearNotice]。 */
    val notice: StateFlow<PlaybackNotice?> = _notice.asStateFlow()
    // 提示的去重/合并规则（每首试听一次、每进程封顶一次、连续跳过合并）。
    private val noticeTracker = PlaybackNoticeTracker()

    // 播放出错(如设备解码不了 24-bit FLAC / 高采样率)时自动降档重试的阶梯。
    // 每出错一次降一档,到 standard 仍失败才跳歌:保证「有声音,或跳歌」,绝不静默卡住。
    private val qualityRetryLadder = listOf("dolby", "jyeffect", "hires", "lossless", "exhigh", "higher", "standard")
    // 上一次交给 PlaybackService 的 URL 的实际档位(fetch 内部可能已降级)。
    private var lastPlayedLevel = ""
    // 当前歌的歌曲详情 privilege：降档重试会重新取链，判定要用同一份权益信息。
    private var lastSongPrivilege: SongPrivilege? = null
    // 已处理过的出错点 (songId@level),配合时间窗防止同一错误反复触发重试。
    private var lastErrorKey = ""
    private var lastErrorHandledAt = 0L

    private var gaplessEnabled = false
    // 进入当前歌最后 60 秒即触发下一首预载: 取链(网络往返)+ ExoPlayer 准备/buffer
    // 需要充足时间, 20s 碰到慢网络/冷缓存会来不及, 无缝退化成硬切。
    private val PRELOAD_THRESHOLD_MS = 60_000L

    // Song ID most recently requested by playSong; lets a concurrent preload detect a same-song race.
    private var latestPlaySongId = -1L

    private data class PreloadCacheEntry(
        val result: SongUrlResult,
        // 取链时用的请求档位:播放失败降档重试时,只有档位一致才允许命中缓存,
        // 避免把上一档(可能播不出声)的 URL 原样放回播放器。
        val requestedLevel: String,
        val timestamp: Long = System.currentTimeMillis()
    )
    private val preloadCache = mutableMapOf<Long, PreloadCacheEntry>()
    private val CACHE_TTL_MS = 5 * 60 * 1_000L
    // Prevents duplicate preload launches for the same song while one is in flight.
    private var currentlyPreloadingSongId = -1L

    init {
        refreshGaplessSetting()
        // 从设置读歌词翻译开关(默认开);设置页切换时经 setLyricsTranslation 实时生效。
        showLyricsTranslation.value = getApplication<Application>()
            .getSharedPreferences("ncrust_settings", 0)
            .getBoolean("lyrics_translation", true)

        PlaybackService.onProgressUpdate = { pos, rawDuration ->
            // 没有媒体时 ExoPlayer 报 TIME_UNSET（极大的负数）。统一成 0，即「还没加载」：
            // 否则剩余时间显示乱码，togglePlayPause 也会对空播放器发 resume。
            val dur = rawDuration.coerceAtLeast(0L)
            currentPosition.value = pos
            duration.value = dur
            progress.value = if (dur > 0) pos.toFloat() / dur.toFloat() else 0f

            // 播放行为上报: 进度达 80% 视为"听完",每首歌只上报一次。
            // 试听片段（45 秒）不算听完——否则"只听了半首"也会喂给推荐体系。
            val sid = currentSongId.value ?: -1L
            if (sid > 0 && sid != lastReportedSongId && !currentIsTrial.value &&
                PlayReporter.reachedCompletion(pos, dur)
            ) {
                lastReportedSongId = sid
                PlayReporter.reportPlay(sid, pos, isWifi = isOnWifi())
            }

            // Signal the preload window once per song (guarded by !needsPreload.value).
            if (gaplessEnabled && dur > 0 && pos > 1_000L && !needsPreload.value) {
                val remaining = dur - pos
                if (remaining in 1L..PRELOAD_THRESHOLD_MS) {
                    needsPreload.value = true
                }
            }
        }
        PlaybackService.onPlaybackEnded = {
            // 自然播放结束时,若尚未上报则补一条 playend。试听片段的自然结束同样不上报。
            val sid = currentSongId.value ?: -1L
            if (sid > 0 && sid != lastReportedSongId && !currentIsTrial.value) {
                lastReportedSongId = sid
                PlayReporter.reportPlay(sid, duration.value, isWifi = isOnWifi())
            }
            onSongEndedCallback?.invoke()
        }
        // 系统手动切歌不算自然结束：不补报整首播放，单曲循环也必须前进。
        PlaybackService.onPlaybackNext = { onSongNextCallback?.invoke() }
        PlaybackService.onPlaybackPrevious = { onSongPreviousCallback?.invoke() }
        PlaybackService.onIsPlayingChanged = { playing -> isPlaying.value = playing }
        PlaybackService.onBufferingChanged = { buffering -> isBuffering.value = buffering }
        // ExoPlayer 主线程回调。播放失败 → 降档重试,而不是无声地停在 IDLE。
        PlaybackService.onPlaybackError = { sid -> handlePlaybackError(sid) }

        // Called on the main thread by ExoPlayer's onMediaItemTransition (AUTO reason).
        // 元数据由 PlaybackService 从真正开始播放的 MediaItem 读出，与音频同源。
        PlaybackService.onSongTransitioned = { now ->
            Log.d("PlayerViewModel", "songTransitioned auto=${now.auto} songId=${now.songId}")
            if (now.songId > 0) {
                resetLyricsForNewSong()
                currentSongId.value = now.songId
                currentSongName.value = now.title
                currentSongArtist.value = now.artist
                currentSongArtwork.value = now.artwork.ifEmpty { null }
                // 无缝衔接过来的歌不重新取链，试听标记从取链时的记录里还原；
                // 首听（playSong 已提示过）不再重复提示，由 PlaybackNoticeTracker 去重。
                restoreTrialState(now.songId)
                // 「开始播放」这一步的上报放在试听状态还原之后：试听片段不发（见 reportStartplay）。
                reportStartplay(now.songId)
                // 音质档位同样取自当前 MediaItem 的 extras，与标题/封面同源，
                // 因此三者绝不会互相错位（旧的全局预载槽推断正是错位来源）。
                if (now.actualLevel.isNotEmpty()) {
                    lastPlayedLevel = now.actualLevel
                    currentQualityIndex.value =
                        qualityApiLevels.indexOf(now.actualLevel).coerceAtLeast(0)
                }
                PlaybackStateManager.saveState(
                    getApplication(), now.songId, now.title, now.artist, now.artwork, true
                )
                viewModelScope.launch { fetchLyrics(now.songId) }
            }
            needsPreload.value = false
            onSongTransitionedCallback?.invoke(now.auto)
        }

        // 恢复当前曲目：优先以「仍在播放的 Service 的真实当前 item」为准——Activity 冷重建
        // 而 Service 已无缝切到下一首时，持久化的 song 字段是过期的，若用它会导致歌词/封面
        // 与正在响的歌错位。Service 不在（进程被杀）才回退到持久化的会话单曲字段。
        val svc = PlaybackService.instance
        val live = runCatching { svc?.currentNowPlaying() }.getOrNull()
        val savedState = PlaybackStateManager.getState(getApplication())
        if (live != null) {
            resetLyricsForNewSong()
            currentSongId.value = live.songId
            currentSongName.value = live.title
            currentSongArtist.value = live.artist
            currentSongArtwork.value = live.artwork
            if (live.actualLevel.isNotEmpty()) {
                lastPlayedLevel = live.actualLevel
                currentQualityIndex.value =
                    qualityApiLevels.indexOf(live.actualLevel).coerceAtLeast(0)
            }
            viewModelScope.launch { fetchLyrics(live.songId) }
        } else if (savedState != null) {
            resetLyricsForNewSong()
            currentSongId.value = savedState.songId
            currentSongName.value = savedState.songName
            currentSongArtist.value = savedState.songArtist
            currentSongArtwork.value = savedState.songArtwork
            if (savedState.songId > 0) {
                viewModelScope.launch { fetchLyrics(savedState.songId) }
            }
        }

        // Activity 冷重建但前台 Service 还活着的场景：不能盲写 isPlaying=false，
        // 否则 UI 显示暂停但音频还在响，用户要点多次按钮才能让状态与音频对齐。
        // 直接从 live service 拉真值，同时把 duration/position 一并同步——
        // 否则 500ms 心跳到来前 duration=0，togglePlayPause 会误走全量 playSong 分支导致重取 URL。
        if (svc != null) {
            runCatching {
                val p = svc.player
                isPlaying.value = p.isPlaying
                val livePos = p.currentPosition
                val liveDur = p.duration
                if (liveDur > 0) {
                    currentPosition.value = livePos
                    duration.value = liveDur
                    progress.value = livePos.toFloat() / liveDur.toFloat()
                }
            }
        } else {
            isPlaying.value = false
        }
    }

    fun setOnSongEndedCallback(callback: () -> Unit) { onSongEndedCallback = callback }
    fun setOnSongNextCallback(callback: () -> Unit) { onSongNextCallback = callback }
    fun setOnSongPreviousCallback(callback: () -> Unit) { onSongPreviousCallback = callback }
    fun setOnSongTransitionedCallback(callback: (Boolean) -> Unit) { onSongTransitionedCallback = callback }
    fun setOnUnplayableCallback(callback: () -> Unit) { onUnplayableCallback = callback }

    /**
     * 切歌时立即清空旧歌词并置加载态。
     *
     * 上一版为了 Crossfade 渐隐而保留旧歌词, 切歌后最多 3 秒还挂着上一首的歌词,
     * 用户观感是"还停在旧歌"或"无歌词状态前闪一下旧歌词"——prog 长专整张连播时
     * 非常明显。这里直接清空: 旧歌词不再显示, 新歌词由 fetchLyrics 就绪后
     * PlayerCard 自动切回歌词视图; 确无歌词则由大封面盖住。
     */
    private fun resetLyricsForNewSong() {
        lyrics.value = emptyList()
        translatedLyrics.value = emptyList()
        lyricsLoading.value = true
        // 旧歌词是渐隐过渡素材, 不属于新歌; 在"当前歌歌词就绪"判定里立即失效
        lyricsSongId.value = -1L
        lyricsNoContentSongId.value = -1L
    }

    fun resetPreloadFlag() { needsPreload.value = false }

    fun refreshGaplessSetting() {
        val prefs = getApplication<Application>().getSharedPreferences("ncrust_settings", 0)
        // 默认关闭（1.4.0 起）：预载续播仍会偶发元数据/音源错位，在真机上不能算可靠，
        // 所以改为用户显式开启的实验特性。默认值改动只影响**从未设过这个键**的设备；
        // 老用户之前点开的开关值仍被尊重，不静默改变他们的现状。
        gaplessEnabled = prefs.getBoolean("gapless_playback", false)
    }

    /** 设置页开关:歌词翻译开/关。写 SharedPreferences + 更新 StateFlow,播放器立即可见。 */
    fun setLyricsTranslation(enabled: Boolean) {
        showLyricsTranslation.value = enabled
        getApplication<Application>().getSharedPreferences("ncrust_settings", 0)
            .edit().putBoolean("lyrics_translation", enabled).apply()
    }

    private fun isOnWifi(): Boolean {
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    /**
     * 开始播一首就发 startplay（听歌打卡的第一步，让这首歌进「最近播放」）。
     *
     * 挂点就是切歌回调 [PlaybackService.onSongTransitioned]：手动切歌（非 AUTO）与无缝衔接（AUTO）
     * 都经过它，正好是"这一首真的开始播了"的时刻；预载阶段不能发（可能早一分钟）。
     *
     * 与其他上报同一条抑制规则：试听片段不发 —— 45 秒片段不该进「最近播放」，
     * 用的就是 [currentIsTrial] 这个判定，不另立一套。
     */
    private fun reportStartplay(songId: Long) {
        if (songId <= 0 || songId == lastStartReportedSongId || currentIsTrial.value) return
        lastStartReportedSongId = songId
        // startplay 的字段里没有 wifi（参考实现如此），所以这里不传网络状态。
        PlayReporter.reportStart(songId)
    }

    /**
     * 设置项「非会员遇到 VIP 歌曲」：true = 播放试听片段（默认），false = 直接跳过。
     * 每次播放都现读：设置页改完立刻生效，不需要额外的状态同步。
     */
    private fun trialPlaybackEnabled(): Boolean =
        getApplication<Application>().getSharedPreferences("ncrust_settings", 0)
            .getBoolean("vip_trial_playback", true)

    /** 判定输入里的 `sessionValid`：`Unknown`（尚未判定/网络失败）不算 Valid。 */
    private fun sessionValid(): Boolean = SessionMonitor.state.value is SessionState.Valid

    private fun entitlementFor(result: SongUrlResult): PlaybackEntitlement = classifyPlayback(
        requestedLevel = result.requestedLevel,
        sessionValid = sessionValid(),
        item = result.item,
        privilege = result.privilege
    )

    /**
     * 记录判定结果里"以后还要用"的部分：无缝衔接过来的歌不重新取链，
     * [restoreTrialState] 靠这条记录把试听标记还原回来。
     */
    private fun recordTrialInfo(songId: Long, entitlement: PlaybackEntitlement) {
        if (entitlement !is PlaybackEntitlement.Trial) return
        noticeTracker.recordTrial(songId, entitlement.seconds, entitlement.reason)
    }

    /**
     * 无缝衔接到 [songId] 时还原试听状态：徽标显示「试听」，并在该歌**首次真正开始播**时提示一次。
     * 提示刻意放在这里而不是预载阶段——预载可以比实际起播早一分钟。
     */
    private fun restoreTrialState(songId: Long) {
        currentIsTrial.value = noticeTracker.isTrial(songId)
        noticeTracker.trialNoticeOnStart(songId)?.let { _notice.value = it }
    }

    /**
     * 把判定结果兑现到播放与界面，返回 true = 可以继续播放这首。
     *
     * - `unavailable`：提示原因并让调用方跳歌（绝不回退 outer/url 兜底）。
     * - `trial`：按设置决定播放试听片段还是跳过；播放时提示一次并标记 [currentIsTrial]。
     * - `full`：清掉试听标记；被封顶时同一进程只提示一次（徽标显示实际档位由
     *   `currentQualityIndex` 负责）。
     */
    private fun applyEntitlement(
        songId: Long,
        songName: String,
        entitlement: PlaybackEntitlement
    ): Boolean {
        when (entitlement) {
            is PlaybackEntitlement.Unavailable -> {
                emitSkip(songId, songName, entitlement.reason)
                return false
            }
            is PlaybackEntitlement.Trial -> {
                recordTrialInfo(songId, entitlement)
                if (!trialPlaybackEnabled()) {
                    Log.i("PlayerViewModel", "trial skipped by setting songId=$songId")
                    emitSkip(songId, songName, entitlement.reason)
                    return false
                }
                noticeTracker.notePlayableStarted()
                currentIsTrial.value = true
                noticeTracker.trialNoticeOnStart(songId)?.let { _notice.value = it }
                return true
            }
            is PlaybackEntitlement.Full -> {
                currentIsTrial.value = false
                noticeTracker.notePlayableStarted()
                noticeTracker.cappedNotice(
                    songId = songId,
                    level = entitlement.cappedTo.orEmpty(),
                    reason = entitlement.cappedReason ?: EntitlementReason.VIP
                )?.let { _notice.value = it }
                return true
            }
        }
    }

    /** 跳过一首不可播的歌：提示「已跳过《歌名》：原因」，连续多首合并成一条。 */
    private fun emitSkip(songId: Long, songName: String, reason: EntitlementReason) {
        currentIsTrial.value = false
        val notice = noticeTracker.skipNotice(songId, songName, reason)
        Log.i(
            "PlayerViewModel",
            "skip songId=$songId reason=${reason.wire}"
        )
        _notice.value = notice
    }

    /** 界面提示已展示：清掉当前提示，等待下一条。 */
    fun clearNotice() {
        _notice.value = null
    }

    fun playSong(
        songId: Long,
        title: String = "",
        artist: String = "",
        artworkUrl: String = "",
        quality: String = "",
        privilege: SongPrivilege? = null
    ) {
        songPlayVersion++
        val fetchVersion = songPlayVersion
        latestPlaySongId = songId
        needsPreload.value = false
        refreshGaplessSetting()

        val prefs = getApplication<Application>().getSharedPreferences("ncrust_settings", 0)
        val selectedQuality = if (quality.isNotEmpty()) quality
        else if (isOnWifi()) qualityApiLevels.getOrElse(prefs.getInt("wifi_quality", 3)) { "lossless" }
        else qualityApiLevels.getOrElse(prefs.getInt("mobile_quality", 1)) { "higher" }
        val qIdx = qualityApiLevels.indexOf(selectedQuality).coerceAtLeast(0)
        currentQualityIndex.value = qIdx

        // Fast path: URL was preloaded and cached for THIS requested level — skip network round-trip.
        // 缓存条目带档位:播放失败降档重试时,绝不会把上一档(可能已证明播不出声)的 URL 原样喂回。
        val cachedEntry = preloadCache[songId]?.takeIf {
            it.requestedLevel == selectedQuality && System.currentTimeMillis() - it.timestamp <= CACHE_TTL_MS
        }
        Log.d(
            "PlayerViewModel",
            "playSong id=$songId quality=$selectedQuality cacheHit=${cachedEntry != null}"
        )
        if (cachedEntry != null) {
            val result = cachedEntry.result
            val entitlement = entitlementFor(result)
            val url = result.url
            if (url == null || !applyEntitlement(songId, title, entitlement)) {
                // 试听被设置成"直接跳过"时走同一条跳歌路径；用 launch 而不是直接回调，
                // 免得连续多首不可播时把调用栈越堆越深。
                viewModelScope.launch(Dispatchers.Main) { onUnplayableCallback?.invoke() }
                return
            }
            lastSongPrivilege = privilege
            lastPlayedLevel = result.actualLevel ?: lastPlayedLevel
            val actualIdx = qualityApiLevels.indexOf(result.actualLevel).coerceAtLeast(0)
            currentQualityIndex.value = actualIdx
            resetLyricsForNewSong()
            currentSongId.value = songId
            currentSongName.value = title
            currentSongArtist.value = artist
            currentSongArtwork.value = artworkUrl
            val intent = Intent(getApplication(), PlaybackService::class.java).apply {
                putExtra("url", url)
                putExtra("cacheKey", result.cacheKey)
                putExtra("title", title)
                putExtra("artist", artist)
                putExtra("artwork", artworkUrl)
                putExtra("songId", songId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                getApplication<Application>().startForegroundService(intent)
            else
                getApplication<Application>().startService(intent)
            isPlaying.value = true
            viewModelScope.launch { fetchLyrics(songId) }
            PlaybackStateManager.saveState(getApplication(), songId, title, artist, artworkUrl, true)
            return
        }
        lastSongPrivilege = privilege

        playJob?.cancel()
        playJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = SongUrlFetcher.fetch(songId, selectedQuality, privilege)
                val entitlement = entitlementFor(result)
                val url = result.url
                // 取链期间若有更新的 playSong / 预载接管发生(版本号已前进),
                // 本次结果作废: 再发一次 "url" intent 会让 ExoPlayer setMediaItem
                // 把同一首歌重播一遍 —— 就是"听起来像拖带"的卡顿。
                // 也要在拿到判定结果**之前**作废：否则过期的这次取链会替用户已经切到的那首
                // 发一条"已跳过/试听"提示，甚至把新歌跳掉。
                if (fetchVersion != songPlayVersion) return@launch
                if (url == null || !applyEntitlement(songId, title, entitlement)) {
                    // 无版权 / 需会员 / 试听被设置成跳过：交给 MainScreen 跳下一首。
                    // 绝不回退 https://music.163.com/song/media/outer/url（302→404 的 HTML，
                    // ExoPlayer 拿到非音频流会无限缓冲）。
                    Log.w("PlayerViewModel", "songId=$songId not playable: $entitlement")
                    withContext(Dispatchers.Main) { onUnplayableCallback?.invoke() }
                    return@launch
                }
                val actualIdx = qualityApiLevels.indexOf(result.actualLevel).coerceAtLeast(0)
                resetLyricsForNewSong()
                // 歌词请求异步化: 旧实现在这里顺序等待(失败退避最坏 3s+),
                // 开播被歌词请求拖住, 慢网络/风控下"点了没反应"。切到 launch 后
                // 播放立即开始, 歌词就绪了再自动切回歌词视图。
                viewModelScope.launch { fetchLyrics(songId) }
                withContext(Dispatchers.Main) {
                    lastPlayedLevel = result.actualLevel ?: lastPlayedLevel
                    currentQualityIndex.value = actualIdx
                    currentSongId.value = songId
                    currentSongName.value = title
                    currentSongArtist.value = artist
                    currentSongArtwork.value = artworkUrl

                    val intent = Intent(getApplication(), PlaybackService::class.java).apply {
                        putExtra("url", url)
                        putExtra("cacheKey", result.cacheKey)
                        putExtra("title", title)
                        putExtra("artist", artist)
                        putExtra("artwork", artworkUrl)
                        putExtra("songId", songId)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                        getApplication<Application>().startForegroundService(intent)
                    else
                        getApplication<Application>().startService(intent)
                    isPlaying.value = true
                }
            } catch (e: Exception) {
                Log.e("PlayerViewModel", "fetchUrl failed", e)
            }
        }
    }

    /**
     * 播放出错(如设备解码器不认 24-bit FLAC / 高采样率,或拿到坏链接)时的降档重试。
     * ExoPlayer 主线程回调;每出错一次沿 qualityRetryLadder 降一档重新取链播放,
     * 到 standard 仍失败才交由 MainScreen 跳歌。同一 (songId@level) 3 秒内只处理一次,
     * 防止解码器反复报错触发重试风暴。
     */
    private fun handlePlaybackError(songId: Long) {
        if (songId <= 0 || songId != currentSongId.value) return
        val level = lastPlayedLevel.ifEmpty {
            qualityApiLevels.getOrElse(currentQualityIndex.value) { "lossless" }
        }
        val key = "${songId}@$level"
        val now = System.currentTimeMillis()
        if (key == lastErrorKey && now - lastErrorHandledAt < 3_000L) return
        lastErrorKey = key
        lastErrorHandledAt = now

        val idx = qualityRetryLadder.indexOf(level)
        val nextLevel = when {
            idx in 0 until qualityRetryLadder.size - 1 -> qualityRetryLadder[idx + 1]
            // 服务端可能返回阶梯之外的档位(如 sky/jymaster),从无损起往下试,不能直接跳歌。
            idx < 0 -> "lossless"
            else -> null // 已是 standard,无档可降
        }
        if (nextLevel == null) {
            Log.w("PlayerViewModel", "lowest tier also failed for songId=$songId, skipping")
            onUnplayableCallback?.invoke()
            return
        }
        Log.w("PlayerViewModel", "playback error at level=$level for songId=$songId, retrying at $nextLevel")
        playSong(
            songId,
            title = currentSongName.value ?: "",
            artist = currentSongArtist.value ?: "",
            artworkUrl = currentSongArtwork.value ?: "",
            quality = nextLevel,
            privilege = lastSongPrivilege
        )
    }

    fun preloadNextSong(
        songId: Long,
        title: String,
        artist: String,
        artworkUrl: String,
        allowCurrent: Boolean = false,
        // 歌曲详情的 privilege，供取链结果判定（无版权靠 privilege.st）。
        privilege: SongPrivilege? = null
    ) {
        // Dedup: skip only if the SAME song is already being fetched/in queue.
        // 不能因 URL 已缓存而整体跳过——缓存意味着"省的再取链", 但下一首仍需
        // addMediaItem 入 ExoPlayer 队列才能无缝切换; 否则缓存命中时直接 return,
        // ExoPlayer 队列永远只有当前一首, 播完必然走 songEnded→playNext 硬切(= 无缝失效)。
        if (currentlyPreloadingSongId == songId) {
            Log.d("PlayerViewModel", "preload skipped (already in flight): id=$songId")
            return
        }
        // 把当前正在播的歌再入队(除单曲循环由 MainScreen 显式 allowCurrent 外)——
        // 队尾回绕/单曲队列等边界会让 [A,A] 自动过渡成"假单曲循环"。
        if (!allowCurrent && songId == currentSongId.value && songId > 0) {
            Log.d("PlayerViewModel", "preload skipped (same as playing song): id=$songId")
            return
        }

        val capturedVersion = songPlayVersion
        preloadJob?.cancel()
        currentlyPreloadingSongId = songId
        preloadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val prefs = getApplication<Application>().getSharedPreferences("ncrust_settings", 0)
                if (!prefs.getBoolean("gapless_playback", false)) {
                    currentlyPreloadingSongId = -1L
                    return@launch
                }
                val quality = if (isOnWifi())
                    qualityApiLevels.getOrElse(prefs.getInt("wifi_quality", 3)) { "lossless" }
                else
                    qualityApiLevels.getOrElse(prefs.getInt("mobile_quality", 1)) { "higher" }
                // 缓存命中(同档 + TTL 内)则跳过网络, 但仍走下方入队路径。
                val cacheHit = preloadCache[songId]?.takeIf {
                    it.requestedLevel == quality &&
                        System.currentTimeMillis() - it.timestamp <= CACHE_TTL_MS
                }
                val result = cacheHit?.result ?: SongUrlFetcher.fetch(songId, quality, privilege)
                val entitlement = entitlementFor(result)
                if (result.url == null) {
                    // 预加载失败：可能无版权/无订阅，忽略即可，等当前歌结束时由 songEnded 跳歌
                    // （提示由真正尝试播放的那次 playSong 发，避免"还没轮到就先报跳过"）。
                    currentlyPreloadingSongId = -1L
                    return@launch
                }
                // 试听 + 设置成"直接跳过"：不要预载进 ExoPlayer，否则无缝衔接会绕过设置直接播出来。
                if (entitlement is PlaybackEntitlement.Trial && !trialPlaybackEnabled()) {
                    Log.i("PlayerViewModel", "preload skipped (trial + skip setting): id=$songId")
                    currentlyPreloadingSongId = -1L
                    return@launch
                }
                // 记录试听时长/原因：无缝衔接时不重新取链，靠它还原"这首是试听"。
                // 提示放在真正起播时（onSongTransitioned），此处不发。
                recordTrialInfo(songId, entitlement)
                withContext(Dispatchers.Main) {
                    currentlyPreloadingSongId = -1L
                    // Store in cache regardless of staleness — URL is valid even if a new song started.
                    preloadCache[songId] = PreloadCacheEntry(result, quality)
                    if (capturedVersion != songPlayVersion) {
                        // playSong was called while this fetch was in flight.
                        // If it was for THIS same song and hasn't completed its own fetch, take over.
                        if (songId == latestPlaySongId && currentSongId.value != songId) {
                            // 接管 = 一次新的开播动作: 版本号前进, 让并发 playSong 的
                            // 取链结果在 fetchVersion 检查处作废, 杜绝二次 setMediaItem 重播。
                            songPlayVersion++
                            playJob?.cancel()
                            val idx = qualityApiLevels.indexOf(result.actualLevel).coerceAtLeast(0)
                            currentQualityIndex.value = idx
                            lastPlayedLevel = result.actualLevel ?: lastPlayedLevel
                            if (!applyEntitlement(songId, title, entitlement)) {
                                viewModelScope.launch(Dispatchers.Main) { onUnplayableCallback?.invoke() }
                                return@withContext
                            }
                            resetLyricsForNewSong()
                            currentSongId.value = songId
                            currentSongName.value = title
                            currentSongArtist.value = artist
                            currentSongArtwork.value = artworkUrl
                            val intent = Intent(getApplication(), PlaybackService::class.java).apply {
                                putExtra("url", result.url)
                                putExtra("cacheKey", result.cacheKey)
                                putExtra("title", title)
                                putExtra("artist", artist)
                                putExtra("artwork", artworkUrl)
                                putExtra("songId", songId)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                                getApplication<Application>().startForegroundService(intent)
                            else
                                getApplication<Application>().startService(intent)
                            isPlaying.value = true
                            viewModelScope.launch { fetchLyrics(songId) }
                            PlaybackStateManager.saveState(getApplication(), songId, title, artist, artworkUrl, true)
                        }
                        return@withContext
                    }
                    // Normal path: add to ExoPlayer queue for gapless auto-transition.
                    // 元数据随 item 一起入队，切换时由服务端从 item 读回。
                    val intent = Intent(getApplication(), PlaybackService::class.java).apply {
                        putExtra("action", "preload_next")
                        putExtra("url", result.url)
                        putExtra("cacheKey", result.cacheKey)
                        putExtra("title", title)
                        putExtra("artist", artist)
                        putExtra("artwork", artworkUrl)
                        putExtra("songId", songId)
                        putExtra("actualLevel", result.actualLevel.orEmpty())
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                        getApplication<Application>().startForegroundService(intent)
                    else
                        getApplication<Application>().startService(intent)
                    Log.d("PlayerViewModel", "Preload enqueued: songId=$songId")
                }
            } catch (e: CancellationException) {
                // 被下一次预载取消：**不能**在这里清 currentlyPreloadingSongId——
                // 取消发生在"新的预载已经把自己的 id 写进去"之后，清掉就把新预载的在途
                // 标记误删了，同一首歌会被重复预载（旧的 catch (Exception) 就吞了它）。
                throw e
            } catch (e: Exception) {
                currentlyPreloadingSongId = -1L
                Log.w("PlayerViewModel", "Preload failed for songId=$songId", e)
            }
        }
    }

    fun fetchLyricsForSong(songId: Long) {
        viewModelScope.launch { fetchLyrics(songId) }
    }

    // 同一首歌的歌词请求只允许一个在途(playSong / onSongTransitioned / 冷启动恢复
    // 会并发发起, 不打去重会瞬间打 3×n 个请求, 触发服务端限流反而更拉胯)。
    private var lyricsFetchingSongId = -1L

    private suspend fun fetchLyrics(songId: Long) {
        if (lyricsFetchingSongId == songId) return
        lyricsFetchingSongId = songId
        lyricsLoading.value = true
        try {
            // 先查本地缓存：命中则直接呈现，不再打网络（歌词几乎不变）。
            // 这是进程被杀重进时歌词能秒回、且不受冷启动风控/限流影响的关键。
            val cached = LyricsCache.get(getApplication(), songId)
            if (cached != null) {
                if (currentSongId.value == songId) {
                    // 解析是 CPU 活(逐行正则), 放 Default 上跑, 别让主线程在切歌瞬间
                    // 一边处理重组一边解 LRC。
                    // 原文与译文一起解析、一起发布：译文晚一拍到会把整页歌词往下顶。
                    val (lrc, tlyric) = withContext(Dispatchers.Default) {
                        LrcParser.parse(cached.lrc) to LrcParser.parse(cached.tlyric)
                    }
                    if (currentSongId.value != songId) return
                    translatedLyrics.value = tlyric
                    if (cached.lrc.isNotEmpty()) {
                        lyrics.value = lrc
                        lyricsSongId.value = songId
                    } else {
                        // 缓存里就是"确无歌词"，保持按钮置灰语义
                        lyricsNoContentSongId.value = songId
                    }
                }
                Log.d("PlayerViewModel", "fetchLyrics cache hit id=$songId lrc=${cached.lrc.length}")
                return
            }
            // 失败重试(最多 4 次, 递增退避): 冷启动时 AppWarmup 与恢复请求同时在
            // 打网络, 歌词请求的瞬时超时/限流不该让歌词永久消失。关键是**响应层面的
            // 失败也要重试** —— 服务端风控(-460/-462)或需登录(301)返回的 code!=200
            // 响应里 lrc 为空, 旧实现当成"这首歌没歌词"直接结束, 用户必须切歌才能
            // 重新触发加载; 这些失败码是瞬时的, 退避重试大概率能拿到真歌词。
            // code==200 是服务端的权威答复(有歌词或无歌词), 不再重试。
            repeat(4) { attempt ->
                try {
                    val lyricResponse = RetrofitClient.api.getLyric(id = songId)
                    val code = lyricResponse.code
                    val lrcText = lyricResponse.lrc?.lyric ?: ""
                    val tlyricText = lyricResponse.tlyric?.lyric ?: ""
                    if (code != 200 && attempt < 3) {
                        Log.w("PlayerViewModel", "fetchLyrics unsettled songId=$songId code=$code, retry ${attempt + 1}")
                        delay(700L + attempt * 400L)
                        return@repeat
                    }
                    // 只缓存 code==200 的权威结果(有歌词/确无歌词)。code!=200 是瞬时
                    // 失败(风控/需登录), 不写缓存也不置"确无歌词", 按钮保持可点可重试。
                    if (code == 200) {
                        LyricsCache.put(getApplication(), songId, lrcText, tlyricText)
                    }
                    // 只在本请求仍是"当前歌"时写入——恢复路径与 playSong 的并发请求
                    // 返回乱序时, 旧请求不得覆盖新歌的歌词/译文
                    if (currentSongId.value == songId && code == 200) {
                        // 同上: 解析放 Default, 避免网络返回后在主线程解 LRC。
                        val (lrc, tlyric) = withContext(Dispatchers.Default) {
                            LrcParser.parse(lrcText) to LrcParser.parse(tlyricText)
                        }
                        // 解析期间可能已经切歌：不能把旧歌的歌词写给新歌。
                        if (currentSongId.value != songId) return
                        translatedLyrics.value = tlyric
                        if (lrcText.isNotEmpty()) {
                            lyrics.value = lrc
                            // 有歌词：标记为"当前歌的歌词就绪"（供 UI 自动回切歌词视图）
                            lyricsSongId.value = songId
                            lyricsNoContentSongId.value = -1L
                        } else {
                            // lrc 为空（确无歌词）: 标记当前歌，UI 置灰歌词按钮。
                            lyricsNoContentSongId.value = songId
                        }
                    }
                    Log.d(
                        "PlayerViewModel",
                        "fetchLyrics id=$songId code=$code lrc=${lrcText.length} " +
                            "tlyric=${tlyricText.length} current=${currentSongId.value}"
                    )
                    return
                } catch (e: Exception) {
                    // 失败不清空已有歌词(网络抖动不该把 UI 变空白), 重试后仍失败才退出
                    if (attempt == 3) {
                        Log.e("PlayerViewModel", "fetchLyrics failed for songId=$songId", e)
                        return
                    }
                    delay(700L + attempt * 400L)
                }
            }
        } finally {
            // 只有本次请求仍是"当前在途"时才清加载态。旧歌请求的 finally 若在
            // 新歌请求在途时无条件清 lyricsLoading=false, 会让 UI 误判新歌"加载已结束
            // 且无歌词"→ 关歌词回封面, 表现为"听几首后歌词莫名不见"。
            if (lyricsFetchingSongId == songId) {
                lyricsLoading.value = false
                lyricsFetchingSongId = -1L
            }
        }
    }

    /**
     * 手动重试当前歌歌词。请求失败后用户点歌词按钮可再次触发加载；
     * 清掉去重与"确无歌词"标记，强制重新请求（失败结果本就不入缓存）。
     */
    fun retryLyrics() {
        val songId = currentSongId.value ?: return
        if (songId <= 0) return
        lyricsNoContentSongId.value = -1L
        lyricsLoading.value = true
        lyricsFetchingSongId = -1L
        viewModelScope.launch { fetchLyrics(songId) }
    }

    /**
     * 进程重建、Service 未存活时，用持久化会话的当前曲目对齐 ViewModel。
     * 会话（queue[index]）是唯一真源，避免持久化单曲字段与队列因分别写盘而发散。
     */
    fun syncCurrentSongFromSession(songId: Long, title: String, artist: String, artwork: String) {
        if (songId <= 0 || currentSongId.value == songId) return
        resetLyricsForNewSong()
        currentSongId.value = songId
        currentSongName.value = title
        currentSongArtist.value = artist
        currentSongArtwork.value = artwork
        viewModelScope.launch { fetchLyrics(songId) }
    }

    /**
     * 只载入歌曲元数据, 不取链不播放(剪贴板分享的单曲场景)。
     * 之后用户按下播放键 → togglePlayPause 检测到 duration==0 且 songId>0,
     * 自动走全量 playSong 路径开播。
     */
    fun prepareSongWithoutPlay(songId: Long, title: String, artist: String, artworkUrl: String) {
        latestPlaySongId = songId
        resetLyricsForNewSong()
        currentSongId.value = songId
        currentSongName.value = title
        currentSongArtist.value = artist
        currentSongArtwork.value = artworkUrl
        currentPosition.value = 0L
        duration.value = 0L
        progress.value = 0f
        isPlaying.value = false
        viewModelScope.launch { fetchLyrics(songId) }
        PlaybackStateManager.saveState(
            getApplication(), songId, title, artist, artworkUrl, false
        )
    }

    fun togglePlayPause() {
        val songId = currentSongId.value
        // 只有"已载入但从未开播"的场景才走全量 playSong(剪贴板单曲/冷启动恢复态)。
        // duration==0 且当前曲正在播(如无缝过渡后心跳还没把 duration 同步回来)时
        // 若走 playSong 会重取 URL + setMediaItem, 把正在播的歌从 0 重播一遍=拖带感。
        if (duration.value == 0L && songId != null && songId > 0 && !isPlaying.value) {
            playSong(
                songId,
                title = currentSongName.value ?: "",
                artist = currentSongArtist.value ?: "",
                artworkUrl = currentSongArtwork.value ?: ""
            )
            return
        }
        isPlaying.value = !isPlaying.value
        val intent = Intent(getApplication(), PlaybackService::class.java).apply {
            putExtra("action", if (isPlaying.value) "resume" else "pause")
        }
        getApplication<Application>().startService(intent)
    }

    /** 仅暂停播放,保留当前歌曲与队列(LINE 模式队尾停用)。 */
    fun pausePlayback() {
        isPlaying.value = false
        val intent = Intent(getApplication(), PlaybackService::class.java).apply {
            putExtra("action", "pause")
        }
        getApplication<Application>().startService(intent)
    }

    fun seekTo(position: Long) {
        val intent = Intent(getApplication(), PlaybackService::class.java).apply {
            putExtra("action", "seek")
            putExtra("position", position)
        }
        getApplication<Application>().startService(intent)
    }

    fun stopService() {
        val app = getApplication<Application>()
        PlaybackStateManager.clearState(app)
        PlaybackStateManager.clearSession(app)

        val intent = Intent(app, PlaybackService::class.java).apply {
            putExtra("action", "stop")
        }
        app.startService(intent)
        isPlaying.value = false
        resetLyricsForNewSong()
        currentSongId.value = null
        currentSongName.value = null
        currentSongArtist.value = null
        currentSongArtwork.value = null
    }

    override fun onCleared() {
        PlaybackService.onProgressUpdate = null
        PlaybackService.onPlaybackEnded = null
        PlaybackService.onPlaybackNext = null
        PlaybackService.onPlaybackPrevious = null
        PlaybackService.onIsPlayingChanged = null
        PlaybackService.onSongTransitioned = null
        PlaybackService.onBufferingChanged = null
        PlaybackService.onPlaybackError = null
        super.onCleared()
    }
}
