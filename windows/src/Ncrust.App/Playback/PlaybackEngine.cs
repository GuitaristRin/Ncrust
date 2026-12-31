using System;
using System.Collections.Generic;
using System.Linq;
using Ncrust.Core.Account;
using Ncrust.Core.Api;
using Ncrust.Core.Audio;
using Ncrust.Core.Net;
using Ncrust.Core.Platform;
using Ncrust.Core.Playback;
using Windows.ApplicationModel.Core;
using Windows.Foundation.Collections;
using Windows.Media;
using Windows.Media.Core;
using Windows.Media.Playback;
using Windows.Storage.Streams;
using Windows.UI.Core;
using Windows.UI.Xaml;

namespace Ncrust.Playback
{
    /// <summary>
    /// 把 <see cref="PlaybackSessionState"/> 的决定落到系统播放器上（对应 Android 的 PlaybackService）。
    ///
    /// - 线程：MediaPlayer / MediaPlaybackList 的事件在后台线程触发，这里统一封送到 UI 线程再处理，
    ///   所以本类的**所有公开事件都在 UI 线程上触发**，订阅方可以直接改界面；队列状态也只在 UI 线程上改。
    ///   唯一在后台线程运行的是 MediaBinder 的 Binding —— 它只读闭包里捕获的不可变参数，不碰共享状态。
    /// - 滑动窗口：<see cref="MediaPlaybackList"/> 只放「当前 + 下一首」，不用它自带的 Shuffle/AutoRepeat；
    ///   当前项变化时队列前进一步（<see cref="PlaybackQueue.MoveNext"/>）、补上新的下一首、裁掉已播项。
    /// - 延迟取链：每个条目用 <see cref="MediaBinder"/>，URL 在 Binding 事件里拿 deferral 异步解析；
    ///   元数据在创建时挂到 <see cref="MediaPlaybackItem"/> 上，换歌不会串元数据。
    /// - 质量降级：ItemFailed → <see cref="QualityLadder.NextRetryLevel"/> 在原位置重建条目
    ///   （同一 songId@level 3 秒内只重试一次）；失败的是当前曲则切回重建的条目继续播。
    /// - 进度：500ms ticker 读位置/时长（约 2Hz）；播放上报（听歌打卡）按 <see cref="PlayReportPolicy"/>
    ///   去重后发两条 eapi 上报：起播时 startplay、听完（或 ≥80%）时 play。
    /// - SMTC：由 MediaPlayer + DisplayProperties 自动接管（媒体键、系统浮窗）。
    /// </summary>
    internal sealed class PlaybackEngine
    {
        private static readonly TimeSpan RetryDedupeWindow = TimeSpan.FromSeconds(3);

        private readonly MediaPlayer _player = new MediaPlayer();
        private readonly MediaPlaybackList _list = new MediaPlaybackList();
        private readonly DispatcherTimer _ticker = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(500) };

        private readonly SongUrlResolver _resolver;
        private readonly PlaybackSessionState _session;
        private readonly PlaybackPreferences _preferences;
        private readonly INetworkInfo _network;
        private readonly NcmHttp _http;
        private readonly Func<bool> _sessionValid;
        private readonly PlayReportPolicy _reportPolicy = new PlayReportPolicy();

        /// <summary>试听 / 封顶 / 跳过的提示去重与合并（规则见 spec/api/entitlement.md §界面要求）。</summary>
        private readonly PlaybackNoticeTracker _notices = new PlaybackNoticeTracker();

        // 只在 UI 线程上读写。
        private readonly Dictionary<MediaPlaybackItem, ItemInfo> _infoByItem = new Dictionary<MediaPlaybackItem, ItemInfo>();
        private readonly Dictionary<string, DateTime> _lastRetryAt = new Dictionary<string, DateTime>();

        // 均衡器参数：与音效组件按引用共享，改值即生效（见 EqualizerEffectKeys）。
        private readonly PropertySet _equalizer = new PropertySet();

        private readonly InfinityFeeder _infinity;

        private CoreDispatcher _dispatcher;
        private long _currentSongId = -1;
        private int _consecutiveFailures;

        // INFINITY 续播：同一时刻只取一批；取回时若已经停在队尾（播完 / 用户按了下一首），接着播。
        private bool _infinityInFlight;

        // 上次会话恢复完（或已经开始播放）之前不落盘：启动时恢复播放模式会调 SetMode，
        // 那时队列还是空的，存下去就把上次保存的队列覆盖成空（实测：重启后队列丢失）。
        private bool _stateReady;
        private bool _advanceWhenFed;

        public PlaybackEngine(
            SongUrlResolver resolver,
            PlaybackSessionState session,
            PlaybackPreferences preferences,
            INetworkInfo network,
            NcmHttp http,
            InfinityFeeder infinity,
            Func<bool> sessionValid)
        {
            _infinity = infinity;
            _resolver = resolver;
            _session = session;
            _preferences = preferences;
            _network = network;
            _http = http;
            _sessionValid = sessionValid ?? (() => false);
        }

        public event Action<SongItem> CurrentSongChanged;

        public event Action<bool> IsPlayingChanged;

        public event Action<bool> BufferingChanged;

        public event Action PlaybackEnded;

        public event Action<long> PlaybackError;

        /// <summary>(positionMs, durationMs)，约 2Hz。</summary>
        public event Action<long, long> ProgressChanged;

        /// <summary>播放模式变化（按钮切换后）。</summary>
        public event Action<PlaybackMode> ModeChanged;

        /// <summary>队列内容或当前位置变化（队列视图据此刷新）。</summary>
        public event Action QueueChanged;

        /// <summary>
        /// 当前曲实际在播的音质档位变化（对应 Android 播放器的音质标签 currentQualityIndex）：
        /// 起播时是请求档位，取到 URL 后换成取链实际落到的档位，解码失败降档后再更新。参数为 null 表示没有在播。
        /// </summary>
        public event Action<string> QualityChanged;

        /// <summary>
        /// 需要提示一次的播放权益事件（试听 / 音质封顶 / 跳过）。UI 线程上触发，文案由界面渲染。
        /// </summary>
        public event Action<PlaybackNotice> NoticeRaised;

        /// <summary>当前曲实际在播的档位（API 名，如 lossless）；没有在播为 null。</summary>
        public string CurrentLevel => CurrentInfo()?.DisplayLevel;

        /// <summary>当前曲是否只能在播试听片段（界面据此把音质徽标换成「试听」）。</summary>
        public bool CurrentIsTrial => _currentSongId > 0 && _notices.IsTrial(_currentSongId);

        /// <summary>
        /// 私人 FM 入口进来的 INFINITY：队尾续播拉 FM 流而不是相似歌曲（对应 Android fmMode）。
        /// 手动切换播放模式或整队替换时清掉。
        /// </summary>
        public bool FmMode { get; set; }

        public long CurrentSongId => _currentSongId;

        public bool IsPlaying => _player.PlaybackSession.PlaybackState == MediaPlaybackState.Playing;

        public PlaybackMode Mode => _session.Queue.Mode;

        public long PositionMs => (long)_player.PlaybackSession.Position.TotalMilliseconds;

        public long DurationMs => (long)_player.PlaybackSession.NaturalDuration.TotalMilliseconds;

        /// <summary>0..1。</summary>
        public double Volume
        {
            get => _player.Volume;
            set => _player.Volume = Math.Max(0, Math.Min(1, value));
        }

        public bool IsMuted
        {
            get => _player.IsMuted;
            set => _player.IsMuted = value;
        }

        /// <summary>音效组件是否成功挂到播放器上（失败时设置页提示均衡器不可用）。</summary>
        public bool EqualizerAvailable { get; private set; }

        /// <summary>
        /// 把 10 段均衡器挂到播放器上（启动时调用一次）。作为「可选」音效添加：万一管线插不进去，
        /// 照常播放、只是没有均衡器，而不是整首歌放不出来。
        /// </summary>
        public void AttachEqualizer(EqualizerState state)
        {
            ApplyEqualizer(state);
            try
            {
                _player.AddAudioEffect(EqualizerEffectKeys.ActivatableClassId, true, _equalizer);
                EqualizerAvailable = true;
            }
            catch (Exception ex)
            {
                App.WriteCrashLog(ex);
            }
        }

        /// <summary>更新均衡器参数，下一帧生效。</summary>
        public void ApplyEqualizer(EqualizerState state)
        {
            _equalizer[EqualizerEffectKeys.GainsDb] = state.GainsDb.ToArray();
            _equalizer[EqualizerEffectKeys.PreampDb] = state.PreampDb;
            _equalizer[EqualizerEffectKeys.Enabled] = state.Enabled;
        }

        /// <summary>必须在 UI 线程上调用（DispatcherTimer 与 Dispatcher 都取自当前视图）。</summary>
        public void Initialize()
        {
            _dispatcher = CoreApplication.MainView.CoreWindow.Dispatcher;

            _player.AudioCategory = MediaPlayerAudioCategory.Media;
            RouteMediaCommands(_player.CommandManager);
            _list.ShuffleEnabled = false;
            _list.AutoRepeatEnabled = false;
            _list.CurrentItemChanged += (sender, args) =>
            {
                var newItem = args.NewItem;
                OnUi(() => OnCurrentItemChanged(newItem));
            };
            _list.ItemFailed += OnItemFailedBackground;
            _player.MediaEnded += (sender, args) => OnUi(OnMediaEnded);
            _player.MediaFailed += (sender, args) => OnUi(() =>
            {
                // 播放器级失败只在这里出现（条目级走 ItemFailed）。日志是 #40 这类报告唯一能定位的线索：
                // 起播就卡住时，要么这里有记录（数据源 / 解码），要么连这里都没有（条目压根没开）。
                App.Trace($"media failed songId={_currentSongId} error={args.Error} message={args.ErrorMessage}");
                PlaybackError?.Invoke(_currentSongId);
            });
            _player.PlaybackSession.PlaybackStateChanged += (sender, args) => OnUi(() =>
            {
                // #34 的 Windows 侧观测点：蓝牙输出 / 设备切换出问题时，先看这里有没有
                // 反复的 BUFFERING，以及它发生在哪首歌的哪个位置（`boot.log`）。
                App.Trace(
                    $"playback state={_player.PlaybackSession.PlaybackState} " +
                    $"songId={_currentSongId} pos={_player.PlaybackSession.Position.TotalSeconds:F1}");
                OnPlaybackStateChanged();
            });
            _player.PlaybackSession.BufferingStarted += (sender, args) => OnUi(() =>
            {
                App.Trace(
                    $"buffering start songId={_currentSongId} " +
                    $"pos={_player.PlaybackSession.Position.TotalSeconds:F1}");
                BufferingChanged?.Invoke(true);
            });
            _player.PlaybackSession.BufferingEnded += (sender, args) => OnUi(() =>
            {
                App.Trace(
                    $"buffering end songId={_currentSongId} " +
                    $"pos={_player.PlaybackSession.Position.TotalSeconds:F1}");
                BufferingChanged?.Invoke(false);
            });
            _player.Source = _list;
            _ticker.Tick += OnTick;
            _ticker.Start();
        }

        /// <summary>
        /// 系统媒体命令（键盘媒体键、触摸板手势、耳机按键、系统浮窗）的上一首 / 下一首交给队列决定（#41）。
        ///
        /// 默认规则（<see cref="MediaCommandEnablingRule.Auto"/>）按 <see cref="MediaPlaybackList"/>
        /// 里有没有前后条目来启用按键，而窗口里只有「当前 + 可能预载的下一首」：无缝播放默认关闭时
        /// 没有下一项，已播条目又会被裁掉，于是两个键在队列明明能前后移动时仍被系统判为不可用。
        /// </summary>
        private void RouteMediaCommands(MediaPlaybackCommandManager commands)
        {
            commands.IsEnabled = true;
            commands.NextBehavior.EnablingRule = MediaCommandEnablingRule.Always;
            commands.PreviousBehavior.EnablingRule = MediaCommandEnablingRule.Always;

            // Handled 必须在事件线程上同步置位，否则列表会按默认行为再跳一次。
            // deferral 撑到 UI 线程执行完：窗口最小化且暂停时，没有它应用可能先被挂起。
            commands.NextReceived += (sender, args) =>
            {
                args.Handled = true;
                var deferral = args.GetDeferral();
                OnUi(() => RunMediaCommand("next", Next, deferral));
            };
            commands.PreviousReceived += (sender, args) =>
            {
                args.Handled = true;
                var deferral = args.GetDeferral();
                OnUi(() => RunMediaCommand("previous", Previous, deferral));
            };
        }

        private static void RunMediaCommand(string name, Action command, Windows.Foundation.Deferral deferral)
        {
            try
            {
                App.Trace($"media command {name}");
                command();
            }
            finally
            {
                deferral.Complete();
            }
        }

        /// <summary>按当前队列与模式从当前曲开始播放（替换队列、跳转、后退后调用）。</summary>
        public void PlayCurrent()
        {
            _stateReady = true;
            ResetWindow();
            var current = _session.Queue.Current;
            if (current == null)
            {
                return;
            }

            var item = CreateItem(current, RequestedLevel());
            _list.Items.Add(item);
            _list.StartingItem = item;
            SetCurrentSong(current);
            AppendNextIfMissing();
            _player.Play();
            TryStartReport();
            QueueChanged?.Invoke();
            QualityChanged?.Invoke(CurrentLevel);
        }

        /// <summary>清空队列后调用：停止播放、清空窗口。</summary>
        public void Stop()
        {
            _player.Pause();
            ResetWindow();
            _advanceWhenFed = false;
            _currentSongId = -1;
            CurrentSongChanged?.Invoke(null);
            QualityChanged?.Invoke(null);
            QueueChanged?.Invoke();
        }

        public void PlayPause()
        {
            if (IsPlaying)
            {
                _player.Pause();
            }
            else if (_list.Items.Count == 0)
            {
                // 刚从上次会话恢复、窗口还是空的：从队列的当前曲开始播。
                PlayCurrent();
            }
            else
            {
                _player.Play();
            }
        }

        /// <summary>启动时恢复了上次的队列：只把当前曲显示出来，不自动播放。</summary>
        public void ShowRestored()
        {
            _stateReady = true;
            var current = _session.Queue.Current;
            if (current != null)
            {
                SetCurrentSong(current);
            }
        }

        public void Pause() => _player.Pause();

        /// <summary>下一首（对应 Android playNext）。窗口里已有下一项就交给列表无缝切换。</summary>
        public void Next()
        {
            if (HasItemAfterCurrent())
            {
                _list.MoveNext();
                return;
            }

            // 窗口里还没有下一项（例如队列刚被编辑）：由队列决定，然后重建窗口。
            if (_session.Queue.MoveNext() != null)
            {
                PlayCurrent();
                return;
            }

            // INFINITY 停在队尾：等续播取回后接着播。
            if (_session.Queue.Mode == PlaybackMode.Infinity)
            {
                _advanceWhenFed = true;
                LaunchInfinity();
            }
        }

        /// <summary>
        /// 上一首（对应 Android <c>playPrevious</c>）。语义按 Android 逐分支对齐，**不能**把
        /// "不可回退" 一律当成 "回到开头" —— 那是 #42 报的「点上一首变成回到歌曲开头」：
        ///
        /// - SINGLE：回到开头（Android 是 seekTo(0)）；
        /// - INFINITY（私人 FM / 相似无限）：什么都没发生（Android 直接 return，FM 没有"上一首"）；
        /// - SHUFFLE 打乱表还在首位：什么都没发生（Android 的 if (shuffledPosition &gt; 0) 不成立）；
        /// - 其余：队列后退一步，按新的当前曲重建窗口。
        ///
        /// 只有队列真的空着（CurrentIndex &lt; 0）时才回到开头，那是唯一没有别的选择的情况。
        /// </summary>
        public void Previous()
        {
            var queue = _session.Queue;
            var mode = queue.Mode;

            // 定位 #42 这类「按钮行为不对」的报告只能靠这行：模式、索引、窗口里的项数一次看全。
            App.Trace(
                $"previous mode={mode} index={queue.CurrentIndex} count={queue.Songs.Count} " +
                $"current={_currentSongId} listIndex={_list.CurrentItemIndex} items={_list.Items.Count}");

            if (mode == PlaybackMode.Infinity)
            {
                return;
            }

            if (mode == PlaybackMode.Single)
            {
                Seek(0);
                return;
            }

            var previous = queue.MovePrevious();
            if (previous == null)
            {
                if (queue.CurrentIndex < 0)
                {
                    Seek(0);
                }

                // SHUFFLE 首项：没有"上一首"可言，保持现状（不重置进度，与 Android 一致）。
                return;
            }

            // 已播条目会被裁掉，列表本身退不回去；按队列的新当前曲重建窗口。
            PlayCurrent();
        }

        public void Seek(long positionMs) =>
            _player.PlaybackSession.Position = TimeSpan.FromMilliseconds(Math.Max(0, positionMs));

        /// <summary>切换播放模式，并按新模式重排窗口里的「下一首」。</summary>
        public void SetMode(PlaybackMode mode)
        {
            FmMode = false;
            _session.Queue.SetMode(mode);
            RefreshNext();
            ModeChanged?.Invoke(mode);
            SaveState();
        }

        /// <summary>队列被编辑后调用：丢掉窗口里过时的下一项，按队列重新补上。</summary>
        public void RefreshNext()
        {
            var index = CurrentItemIndex();
            if (index < 0)
            {
                // 窗口是空的（恢复了队列但还没开播）：没有要补的，只通知队列视图。
                QueueChanged?.Invoke();
                return;
            }

            for (var i = _list.Items.Count - 1; i > index; i--)
            {
                _infoByItem.Remove(_list.Items[i]);
                _list.Items.RemoveAt(i);
            }

            AppendNextIfMissing();
            QueueChanged?.Invoke();
        }

        /// <summary>队列在外部被改动（排序 / 删除 / 插入）后由调用方触发保存。</summary>
        public void SaveState()
        {
            if (_stateReady)
            {
                _ = SaveStateAsync();
            }
        }

        private string RequestedLevel() => _preferences.QualityForNetwork(_network.IsMetered);

        private void OnUi(Action action)
        {
            if (_dispatcher == null || _dispatcher.HasThreadAccess)
            {
                Guard(action);
                return;
            }

            _ = _dispatcher.RunAsync(CoreDispatcherPriority.Normal, () => Guard(action));
        }

        private static void Guard(Action action)
        {
            try
            {
                action();
            }
            catch (Exception ex)
            {
                // 播放回调里的异常不能带崩整个进程；记日志，播放器保持现状。
                App.WriteCrashLog(ex);
            }
        }

        private void ResetWindow()
        {
            _list.Items.Clear();
            _infoByItem.Clear();
        }

        private MediaPlaybackItem CreateItem(SongItem song, string level)
        {
            var binder = new MediaBinder { Token = song.Id + "@" + level };
            var info = new ItemInfo(song, level);

            // Binding 在条目被播放器**打开时**才触发，那时下面这个槽位已经填好；
            // 「没有可播 URL」的分支要靠它把这一项主动判死（见 SkipUnopenable）。
            MediaPlaybackItem created = null;

            // Binding 在后台线程触发：只用闭包捕获的 song / level，不读共享字典。
            // 会话是否有效也在这一刻读（判定结果只影响原因文案）：设置项「非会员遇到 VIP 歌曲」
            // 需要它决定是播试听还是跳过。
            var sessionValid = _sessionValid();
            var playTrial = _preferences.VipTrialPlayback;
            binder.Binding += async (sender, args) =>
            {
                var deferral = args.GetDeferral();
                // 有值表示「这一项注定开不了」：deferral 完成后由引擎主动跳过。
                EntitlementReason? skipReason = null;
                try
                {
                    var result = await _resolver.ResolveAsync(song.Id, level, sessionValid, song.Privilege);
                    info.Entitlement = result.Entitlement;

                    if (result.HasUrl && !(result.Entitlement is PlaybackEntitlement.Trial && !playTrial))
                    {
                        args.SetUri(new Uri(result.Url!));

                        // 取链可能已沿阶梯降档（例如请求无损、只拿到极高）：记下实际档位，是当前曲就刷新音质标签。
                        info.ActualLevel = result.ActualLevel;
                        OnUi(() =>
                        {
                            // 试听 / 封顶先记账再刷新标签：徽标要显示「试听」而不是拿到的那一档。
                            // 提示只在**真正开播**时发（取链可能比实际起播早一分钟）；去重规则在
                            // PlaybackNoticeTracker 里（每首试听一次、封顶每进程一次）。
                            _notices.NotePlayableStarted();
                            if (result.Entitlement is PlaybackEntitlement.Trial trial)
                            {
                                _notices.RecordTrial(song.Id, trial.TrialSeconds, trial.Reason);
                            }
                            else if (result.Entitlement is PlaybackEntitlement.Full { Capped: true } full)
                            {
                                _notices.RecordCapped(
                                    song.Id,
                                    full.CappedTo ?? result.ActualLevel,
                                    full.CappedReason ?? EntitlementReason.Unknown);
                            }

                            if (ReferenceEquals(CurrentInfo(), info))
                            {
                                QualityChanged?.Invoke(CurrentLevel);
                                // 起播时取链若还没回来，startplay 推迟到这里：要先知道是不是试听片段。
                                TryStartReport();
                            }

                            Raise(_notices.TrialNoticeOnStart(song.Id));
                            Raise(_notices.CappedNoticeOnStart(song.Id));
                        });
                    }
                    else
                    {
                        // 不可播，或设置要求跳过试听：不 SetUri 的话这一项**永远不会开**，
                        // 而 MediaPlaybackList 没有「主动跳过这一项」的接口。实测（1.0.3，2026-11-13）
                        // 不 SetUri 的条目既不报 ItemFailed、播放器也不推进 —— 进度停在 0:00、
                        // 不跳歌、不提示，就是 #40 报的「直接卡住」。所以这里主动判死，别再指望失败事件。
                        skipReason = result.Entitlement is PlaybackEntitlement.Unavailable unavailable
                            ? unavailable.Reason
                            : result.Entitlement is PlaybackEntitlement.Trial trial
                                ? trial.Reason
                                : EntitlementReason.Unknown;
                    }
                }
                catch
                {
                    // 取链整个抛出去（网络 / 解析）：同样没有 URI 可设，按「这一项开不了」处理，
                    // 否则条目卡在打开中、队列永远不前进。原因无从判断，记 unknown。
                    skipReason = EntitlementReason.Unknown;
                }
                finally
                {
                    deferral.Complete();
                }

                // 必须等 deferral 完成之后再动播放列表：Binding 期间改 _list 会把打开中的条目拽掉。
                if (skipReason.HasValue)
                {
                    var reason = skipReason.Value;
                    OnUi(() => SkipUnopenable(created, info, reason));
                }
            };

            var item = new MediaPlaybackItem(MediaSource.CreateFromMediaBinder(binder));
            created = item;

            var props = item.GetDisplayProperties();
            props.Type = MediaPlaybackType.Music;
            props.MusicProperties.Title = song.Name;
            props.MusicProperties.Artist = song.ArtistText;
            props.MusicProperties.AlbumTitle = song.Album?.Name ?? string.Empty;
            if (!string.IsNullOrEmpty(song.Album?.PicUrl))
            {
                try
                {
                    props.Thumbnail = RandomAccessStreamReference.CreateFromUri(new Uri(song.Album.PicUrl));
                }
                catch
                {
                    // 封面 URL 非法时忽略缩略图。
                }
            }

            item.ApplyDisplayProperties(props);
            _infoByItem[item] = info;
            return item;
        }

        /// <summary>当前项（列表还没开始播时是第一项）的条目信息。</summary>
        private ItemInfo CurrentInfo()
        {
            var index = CurrentItemIndex();
            return index >= 0 && _infoByItem.TryGetValue(_list.Items[index], out var info) ? info : null;
        }

        private int CurrentItemIndex()
        {
            var current = _list.CurrentItem;
            return current == null ? (_list.Items.Count > 0 ? 0 : -1) : _list.Items.IndexOf(current);
        }

        private bool HasItemAfterCurrent()
        {
            var index = CurrentItemIndex();
            return index >= 0 && index < _list.Items.Count - 1;
        }

        /// <summary>
        /// 窗口里当前项之后没有条目时，按队列补上下一首。只看「当前项之后有没有」，
        /// 不按歌曲去重 —— 循环回绕、单曲循环都需要再次追加同一首歌。
        /// </summary>
        private void AppendNextIfMissing()
        {
            if (HasItemAfterCurrent())
            {
                return;
            }

            var next = _session.Queue.PeekNext();
            if (next != null)
            {
                // 关掉「无缝播放」时不预载下一首（同 Android：gapless_playback 为 false 时不进 ExoPlayer 队列），
                // 当前曲播完后由 OnMediaEnded 再起下一首。设置页的开关即时生效：下一次补窗口时按新值。
                if (_preferences.GaplessEnabled)
                {
                    _list.Items.Add(CreateItem(next, RequestedLevel()));
                }

                return;
            }

            // INFINITY 到了队尾：提前续播（对应 Android needsPreload 分支里的 launchInfinity），
            // 等到自然播完才请求的话，网络往返会让衔接出现空档。
            if (_session.Queue.Mode == PlaybackMode.Infinity && _session.Queue.Current != null)
            {
                LaunchInfinity();
            }
        }

        /// <summary>队尾续播：取一批 FM / 相似歌曲追加到队尾，并补进窗口。</summary>
        private async void LaunchInfinity()
        {
            var seed = _session.Queue.Current;
            if (_infinityInFlight || seed == null)
            {
                return;
            }

            _infinityInFlight = true;
            try
            {
                var existing = _session.Queue.Songs.Select(song => song.Id).ToList();
                var continuation = await _infinity.FetchAsync(FmMode, seed.Id, existing);

                // 取数期间用户可能切了模式或换了队列：只在仍是 INFINITY 时追加。
                if (continuation.Count == 0 || _session.Queue.Mode != PlaybackMode.Infinity)
                {
                    _advanceWhenFed = false;
                    return;
                }

                _session.Queue.AppendAll(continuation);
                SaveState();

                if (_advanceWhenFed)
                {
                    _advanceWhenFed = false;
                    if (_session.Queue.MoveNext() != null)
                    {
                        PlayCurrent();
                        return;
                    }
                }

                AppendNextIfMissing();
                QueueChanged?.Invoke();
            }
            catch (Exception ex)
            {
                App.WriteCrashLog(ex);
            }
            finally
            {
                _infinityInFlight = false;
            }
        }

        private void OnCurrentItemChanged(MediaPlaybackItem newItem)
        {
            if (newItem == null || !_infoByItem.TryGetValue(newItem, out var info))
            {
                return;
            }

            // 事件是封送过来的：处理时列表可能已经又切走了（例如失败重试的 MoveTo）。
            // 过时的事件直接丢弃，否则 TrimBefore 会把正在播的条目裁掉。
            if (!ReferenceEquals(_list.CurrentItem, newItem))
            {
                return;
            }

            var queue = _session.Queue;
            if (queue.Current?.Id != info.Song.Id)
            {
                if (queue.PeekNext()?.Id == info.Song.Id)
                {
                    queue.MoveNext();
                }
                else
                {
                    // 非顺延的切换（例如失败重试切回、队列在外部被改过）：按身份定位。
                    var index = IndexOfSong(info.Song.Id);
                    if (index >= 0)
                    {
                        queue.SetCurrentIndex(index);
                    }
                }
            }

            if (_currentSongId != info.Song.Id)
            {
                SetCurrentSong(info.Song);
            }

            TrimBefore(newItem);
            AppendNextIfMissing();
            SaveState();
            TryStartReport();
            QueueChanged?.Invoke();
            QualityChanged?.Invoke(CurrentLevel);
        }

        private void OnPlaybackStateChanged()
        {
            var playing = IsPlaying;
            if (playing)
            {
                _consecutiveFailures = 0;
            }

            IsPlayingChanged?.Invoke(playing);
        }

        /// <summary>
        /// 一首歌所有音质都失败（对应 Android 的 onUnplayable → playNext）：是当前曲就跳到下一首。
        /// 连续失败达到队列长度就停下，避免整队都放不了时无限空转。
        /// </summary>
        /// <param name="reason">不可播的原因（来自取链判定），用于「已跳过《歌名》：<原因>」。</param>
        /// <param name="songName">歌名；拿不到时传空串（提示会退化成合并计数）。</param>
        private void SkipUnplayable(MediaPlaybackItem failed, long songId, string songName, EntitlementReason reason)
        {
            PlaybackError?.Invoke(songId);
            if (!ReferenceEquals(_list.CurrentItem, failed))
            {
                return; // 列表已经自己跳走了，或者失败的只是预载的下一首。
            }

            // 只在实际跳过当前曲时提示：连续多首会合并成一条计数（见 PlaybackNoticeTracker）。
            Raise(_notices.SkipNotice(songId, songName, reason));

            if (++_consecutiveFailures >= Math.Max(1, _session.Queue.Songs.Count))
            {
                _player.Pause();
                return;
            }

            Next();
        }

        /// <summary>
        /// 条目没拿到可播 URL（无版权 / 需要会员 / 设置要求跳过试听 / 取链整个抛错）时由引擎主动推进。
        ///
        /// 与 <see cref="SkipUnplayable"/> 的区别：那条路是「播放器报了这一项失败」，而这里根本没有失败事件
        /// —— 不 SetUri 的 <see cref="MediaPlaybackItem"/> 会一直停在「打开中」，
        /// <see cref="MediaPlaybackList"/> 既不报 ItemFailed 也不前进（实测 1.0.3 / 2026-11-13：进度停在
        /// 0:00、不跳歌、不提示，即 #40 报的「未开通黑胶播 VIP 歌直接卡住」）。所以不能只等事件，
        /// 必须自己把队列推下去。
        /// </summary>
        private void SkipUnopenable(MediaPlaybackItem item, ItemInfo info, EntitlementReason reason)
        {
            if (info.SkipRequested)
            {
                return; // ItemFailed 也到了：同一项只处理一次。
            }

            info.SkipRequested = true;
            App.Trace($"skip(no url) songId={info.Song.Id} level={info.Level} reason={reason}");
            PlaybackError?.Invoke(info.Song.Id);

            if (item == null || !_infoByItem.ContainsKey(item))
            {
                return; // 窗口已经重建过，这一项不在播放列表里了。
            }

            if (!ReferenceEquals(CurrentInfo(), info))
            {
                // 只是预载的下一首开不了：从窗口里摘掉，队列前进时再按新的一首补。
                _infoByItem.Remove(item);
                var stale = _list.Items.IndexOf(item);
                if (stale >= 0)
                {
                    _list.Items.RemoveAt(stale);
                }

                return;
            }

            // 当前曲：提示一次原因，再按队列推进并重建窗口（不用 Next()：列表此刻是坏的，
            // MoveNext 指不到下一项）。
            Raise(_notices.SkipNotice(info.Song.Id, info.Song.Name, reason));

            if (++_consecutiveFailures >= Math.Max(1, _session.Queue.Songs.Count))
            {
                _player.Pause();
                return;
            }

            _player.Pause();
            if (_session.Queue.MoveNext() != null)
            {
                PlayCurrent();
                return;
            }

            if (_session.Queue.Mode == PlaybackMode.Infinity)
            {
                _advanceWhenFed = true;
                LaunchInfinity();
            }
        }

        private void SetCurrentSong(SongItem song)
        {
            _currentSongId = song.Id;
            CurrentSongChanged?.Invoke(song);

            // 试听 / 音质封顶的提示在**真正开播**这一刻发：预载取链可能比实际起播早一分钟。
            // 慢网络下取链晚于起播时，取链回调里还会再试一次（tracker 按歌去重，不会重复提示）。
            Raise(_notices.TrialNoticeOnStart(song.Id));
            Raise(_notices.CappedNoticeOnStart(song.Id));
        }

        private void OnItemFailedBackground(MediaPlaybackList sender, MediaPlaybackItemFailedEventArgs args)
        {
            // 「失败的是不是当前项」要在事件现场判断：封送到 UI 线程时列表可能已经跳到下一项。
            var failed = args.Item;
            var wasCurrent = ReferenceEquals(sender.CurrentItem, failed);
            OnUi(() => OnItemFailed(failed, wasCurrent));
        }

        private void OnItemFailed(MediaPlaybackItem failed, bool wasCurrent)
        {
            if (!_infoByItem.TryGetValue(failed, out var info))
            {
                SkipUnplayable(failed, _currentSongId, string.Empty, EntitlementReason.Unknown);
                return;
            }

            // 取链判定已经给过结论（无版权 / 需要会员，或设置要求跳过试听）：不必再沿阶梯重试，
            // 直接跳歌并说明原因 —— 否则每一档都要再打一次网络，最后还是跳。
            if (info.Entitlement is PlaybackEntitlement.Unavailable unavailable)
            {
                SkipUnplayable(failed, info.Song.Id, info.Song.Name, unavailable.Reason);
                return;
            }

            if (info.Entitlement is PlaybackEntitlement.Trial trial && !_preferences.VipTrialPlayback)
            {
                SkipUnplayable(failed, info.Song.Id, info.Song.Name, trial.Reason);
                return;
            }

            var nextLevel = QualityLadder.NextRetryLevel(info.Level);
            var key = info.Song.Id + "@" + info.Level;
            var now = DateTime.UtcNow;
            if (nextLevel == null ||
                (_lastRetryAt.TryGetValue(key, out var last) && now - last < RetryDedupeWindow))
            {
                SkipUnplayable(failed, info.Song.Id, info.Song.Name, EntitlementReason.Unknown);
                return;
            }

            _lastRetryAt[key] = now;

            var index = _list.Items.IndexOf(failed);
            if (index >= 0)
            {
                _list.Items.RemoveAt(index);
            }

            _infoByItem.Remove(failed);

            // 失败项已被列表跳过时，重建的条目插在当前项之前再切回去。
            if (index < 0)
            {
                index = Math.Max(0, CurrentItemIndex());
            }

            var replacement = CreateItem(info.Song, nextLevel);
            _list.Items.Insert(Math.Min(index, _list.Items.Count), replacement);
            if (wasCurrent)
            {
                _list.MoveTo((uint)_list.Items.IndexOf(replacement));
            }
        }

        private void OnMediaEnded()
        {
            ReportCurrent(ended: true);

            if (!HasItemAfterCurrent())
            {
                if (_session.Queue.Mode == PlaybackMode.Infinity && _session.Queue.PeekNext() == null)
                {
                    // 整个窗口播完且队列到了尾：INFINITY 等续播取回后接着播。
                    _advanceWhenFed = true;
                    LaunchInfinity();
                }
                else if (!_preferences.GaplessEnabled && _session.Queue.MoveNext() != null)
                {
                    // 非无缝模式：窗口里本来就没预载下一首，播完由队列决定下一首再起播。
                    PlayCurrent();
                }
            }

            PlaybackEnded?.Invoke();
        }

        private void OnTick(object sender, object e)
        {
            var position = PositionMs;
            var duration = DurationMs;
            _session.UpdateProgress(position, duration);
            ProgressChanged?.Invoke(position, duration);

            FirePlayReport(ended: false, position, duration, CurrentIsTrial);
        }

        private void ReportCurrent(bool ended)
        {
            var duration = DurationMs;
            FirePlayReport(ended, duration, duration, CurrentIsTrial);
        }

        /// <summary>
        /// 当前曲取链已完成时发 startplay；还没完成就等取链回调再来（试听片段不发，判定要等取链结果）。
        /// 起播与取链回调两处都会调，<see cref="PlayReportPolicy.TryAcquireStart"/> 按歌去重。
        /// </summary>
        private void TryStartReport()
        {
            if (CurrentInfo()?.Entitlement == null)
            {
                return;
            }

            FireStartReport(_currentSongId, CurrentIsTrial);
        }

        /// <summary>把一次权益提示交给界面（UI 线程上调用）；tracker 用 null 表示「这次不提示」。</summary>
        private void Raise(PlaybackNotice notice)
        {
            if (notice != null)
            {
                NoticeRaised?.Invoke(notice);
            }
        }

        /// <summary>
        /// 开始播一首就把 startplay 发出去（听歌打卡第一步，进「最近播放」）。挂点与
        /// <see cref="SetCurrentSong"/> 同源：<see cref="PlayCurrent"/>（起播 / 手动切歌）与
        /// <see cref="OnCurrentItemChanged"/>（无缝衔接）都算「真的开始播了」，重复调用由
        /// <see cref="PlayReportPolicy.TryAcquireStart"/> 去重；恢复上次会话不播，因此不发。
        ///
        /// <paramref name="isTrial"/>：试听片段（权益判定 trial）不发，调用处传 <see cref="CurrentIsTrial"/>。
        /// </summary>
        private void FireStartReport(long songId, bool isTrial = false)
        {
            if (!_reportPolicy.TryAcquireStart(songId, isTrial))
            {
                return;
            }

            SendReport(PlayReport.BuildStartplayLogs(songId), songId);
        }

        /// <summary>
        /// 「听完」上报的唯一出口：自然结束（<paramref name="ended"/> 为 true）或进度 ≥ 80% 时发
        /// play（涨「听歌排行」）。
        ///
        /// 试听片段（<paramref name="isTrial"/>）在**记去重之前**就挡掉，与 Android 端
        /// <c>currentIsTrial</c> 的位置一致：被抑制不算「已上报」，同一首之后按完整播放走时仍会发。
        /// </summary>
        private void FirePlayReport(bool ended, long positionMs, long durationMs, bool isTrial = false)
        {
            if (!_reportPolicy.TryAcquire(_currentSongId, positionMs, durationMs, ended, isTrial))
            {
                return;
            }

            SendReport(
                PlayReport.BuildPlayLogs(_currentSongId, positionMs, isWifi: !_network.IsMetered),
                _currentSongId);
        }

        /// <summary>
        /// 发给 clientlog 的 eapi 通道（os=osx 身份）。发出后不管结果、不阻塞播放；未登录不发。
        /// </summary>
        private void SendReport(string logsJson, long songId)
        {
            if (songId <= 0 || string.IsNullOrEmpty(_http.Cookie))
            {
                return;
            }

            _ = _http.EapiPostOsxAsync(PlayReport.WeblogPath, PlayReport.WeblogFields(logsJson));
        }

        private async System.Threading.Tasks.Task SaveStateAsync()
        {
            try
            {
                await _session.SaveAsync();
            }
            catch (Exception ex)
            {
                App.WriteCrashLog(ex);
            }
        }

        private int IndexOfSong(long songId)
        {
            var songs = _session.Queue.Songs;
            for (var i = 0; i < songs.Count; i++)
            {
                if (songs[i].Id == songId)
                {
                    return i;
                }
            }

            return -1;
        }

        private void TrimBefore(MediaPlaybackItem current)
        {
            var index = _list.Items.IndexOf(current);
            for (var i = index - 1; i >= 0; i--)
            {
                _infoByItem.Remove(_list.Items[i]);
                _list.Items.RemoveAt(i);
            }
        }

        private sealed class ItemInfo
        {
            public ItemInfo(SongItem song, string level)
            {
                Song = song;
                Level = level;
            }

            public SongItem Song { get; }

            /// <summary>请求的档位（降档重试会用更低的档位新建条目）。</summary>
            public string Level { get; }

            /// <summary>取链实际落到的档位；Binding 在后台线程写入，只是一个引用赋值。</summary>
            public string ActualLevel { get; set; }

            /// <summary>取链的权益判定（跳歌提示的原因取自它）；还没取链时为 null。</summary>
            public PlaybackEntitlement Entitlement { get; set; }

            /// <summary>已经按「开不了」处理过（主动跳过 / ItemFailed），避免同一项被处理两次。</summary>
            public bool SkipRequested { get; set; }

            public string DisplayLevel => ActualLevel ?? Level;
        }
    }
}
