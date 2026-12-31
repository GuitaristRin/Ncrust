using System;
using System.Globalization;
using System.Numerics;
using Kanesumi.Xaml.Motion;
using Ncrust.Core.Api;
using Ncrust.Core.Playback;
using Ncrust.Pages;
using Ncrust.Playback;
using Windows.Foundation;
using Windows.UI.Composition;
using Windows.UI.ViewManagement;
using Windows.UI.Xaml;
using Windows.UI.Xaml.Controls;
using Windows.UI.Xaml.Controls.Primitives;
using Windows.UI.Xaml.Hosting;
using Windows.UI.Xaml.Input;
using Windows.UI.Xaml.Media;
using Windows.UI.Xaml.Media.Imaging;

namespace Ncrust.Player
{
    /// <summary>
    /// 播放器覆盖层（见 windows/AGENTS.md「播放器层」）。Progress / Fullscreen 两个标量驱动全部形变：
    /// 卡片整体上滑、迷你栏随动上移淡出、唯一封面从缩略图形变到卡片封面位再到全屏。
    /// 迷你栏（Groove 式传输栏）与卡片各有一套控件，状态由同一组引擎回调同步。
    /// </summary>
    public sealed partial class PlayerHost : UserControl
    {
        private const float MiniCover = 72f;
        private const float BarHeight = 72f;
        private const float NarrowCover = 64f;

        /// <summary>退出全屏后等淡出动画走完再隐藏底层（与 Fullscreen 标量的 260ms 收起时长对齐）。</summary>
        private const int BackdropHideDelayMs = 360;

        /// <summary>换歌时背景 / 封面的交叉淡入时长（封面略短，先落定）。</summary>
        private static readonly TimeSpan BackdropSwapDuration = TimeSpan.FromMilliseconds(700);
        private static readonly TimeSpan CoverSwapDuration = TimeSpan.FromMilliseconds(320);
        private const string VolumeKey = "volume";
        private const int LyricsTab = 0;
        private const int QueueTab = 1;

        /// <summary>模式按钮的切换顺序（与 Android onTogglePlayMode 相同：循环 → 单曲 → 随机 → 顺序 → 相似无限）。</summary>
        private static readonly PlaybackMode[] ModeCycle =
        {
            PlaybackMode.Cycle, PlaybackMode.Single, PlaybackMode.Shuffle, PlaybackMode.Line, PlaybackMode.Infinity,
        };

        private Compositor _compositor;
        private CompositionPropertySet _props;
        private Visual _coverVisual;

        private bool _initialized;
        private bool _fullscreen;
        private bool _expanded;
        private bool _driftStarted;
        private Rect _coverSlotRect;
        private bool _layoutMeasured;
        private bool _expressionsStarted;
        private int _backdropVersion;
        private DateTimeOffset _animatingUntil;

        // 卡片的设计字号（窗口态）。全屏按比例放大、退出时还原，不在两处写死同一组数字。
        private double _titleSize;
        private double _artistSize;
        private double _albumSize;
        private double _positionSize;
        private double _durationSize;
        private Brush _cardSurface;

        private LyricsController _lyrics;
        private QueuePresenter _queue;

        private Slider _dragSlider;
        private bool _seekProgrammatic;
        private bool _volumeProgrammatic;

        public PlayerHost()
        {
            InitializeComponent();
            // 歌词：微软雅黑粗体、大字号（负责人要求）。
            Lyrics.LineFontFamily = new Windows.UI.Xaml.Media.FontFamily("Microsoft YaHei UI");
            Lyrics.LineFontWeight = Windows.UI.Text.FontWeights.Bold;

            // 记下设计字号与卡片表面笔刷（全屏放大时按比例算，退出时原样还回去）。
            _titleSize = CardTitle.FontSize;
            _artistSize = CardArtist.FontSize;
            _albumSize = CardAlbum.FontSize;
            _positionSize = CardPositionText.FontSize;
            _durationSize = CardDurationText.FontSize;
            Loaded += OnLoaded;
            Root.SizeChanged += (_, __) => Guarded(() =>
            {
                ApplyCardLayout();
                RebuildExpressions();
            });

            // 卡片封面位的位置随布局变化（窗口缩放、歌名换行）：位置真的变了才重建表达式。
            // 右栏跟随左栏等高：左栏实际高度出来后再对齐（歌名一行 / 两行会让左栏高度变化）。
            Card.LayoutUpdated += (_, __) => Guarded(() =>
            {
                // 第一次布局后用实测的「信息 + 控件」高度再算一遍封面（之前是估计值）。
                if (!_layoutMeasured && InfoText.ActualHeight > 0 && ControlsPanel.ActualHeight > 0)
                {
                    _layoutMeasured = true;
                    ApplyCardLayout();
                }

                SyncSideHeight();
                var rect = CoverSlotRect();
                if (rect != _coverSlotRect)
                {
                    RebuildExpressions();
                }
            });

            // 真全屏走系统全屏（F11 进）；用户从系统层面退出全屏（任务栏、Win+Shift+Enter）时跟着回卡片。
            ApplicationView.GetForCurrentView().VisibleBoundsChanged += (view, __) =>
            {
                if (_fullscreen && !view.IsFullScreenMode)
                {
                    SetFullscreen(false);
                }
            };

            // 拖动进度条时只在松手后跳转，避免拖动过程中反复 seek 让流媒体卡顿。
            // Slider 自己会处理指针事件，所以要用 handledEventsToo 才收得到。
            foreach (var slider in new[] { SeekSlider, CardSeekSlider })
            {
                var target = slider;
                target.AddHandler(PointerPressedEvent, new PointerEventHandler((_, __) => _dragSlider = target), true);
                target.AddHandler(PointerReleasedEvent, new PointerEventHandler((_, __) => EndSeekDrag()), true);
                target.AddHandler(PointerCaptureLostEvent, new PointerEventHandler((_, __) => EndSeekDrag()), true);
            }
        }

        private static void Guarded(Action action)
        {
            try
            {
                action();
            }
            catch (Exception ex)
            {
                App.WriteCrashLog(ex);
            }
        }

        private void OnLoaded(object sender, RoutedEventArgs e)
        {
            // Loaded 在元素重新入树时会再次触发；合成与事件订阅只做一次。
            if (_initialized)
            {
                return;
            }

            _initialized = true;

            try
            {
                _compositor = ElementCompositionPreview.GetElementVisual(Root).Compositor;
                _props = _compositor.CreatePropertySet();
                _props.InsertScalar("Progress", 0f);
                _props.InsertScalar("Fullscreen", 0f);

                _coverVisual = ElementCompositionPreview.GetElementVisual(CoverImage);
                ElementCompositionPreview.SetIsTranslationEnabled(CoverImage, true);
                ElementCompositionPreview.SetIsTranslationEnabled(Card, true);
                ElementCompositionPreview.SetIsTranslationEnabled(MiniBar, true);
                // 所有由合成平移的元素都要先开这个开关，否则 StartAnimation("Translation") 会抛
                // 「The specified property was not found or cannot be animated」并把整个合成初始化打断（实测 2026-12-10）。
                foreach (var element in new FrameworkElement[] { BackdropNear, BackdropFar, BackdropSwap, BackdropSheen, CoverSwap })
                {
                    ElementCompositionPreview.SetIsTranslationEnabled(element, true);
                }
                _props.InsertScalar("Drift", 0f);
                _coverVisual.CenterPoint = new Vector3(0f, 0f, 0f);
                // 换歌过渡层平时是全透明的（初值给在合成层上，XAML 的 Opacity 保持 1，否则会被当成固定值）。
                ElementCompositionPreview.GetElementVisual(BackdropSwap).Opacity = 0f;
                ElementCompositionPreview.GetElementVisual(CoverSwap).Opacity = 0f;

                // 迷你栏在卡片上滑的前 40% 里淡出（Android 迷你栏在卡片顶部淡出）；全屏时卡片内容淡出、全屏操作层淡入。
                Bind(MiniBar, "Opacity", "Clamp(1 - props.Progress * 2.5, 0, 1)");
                Bind(FullscreenLayer, "Opacity", "props.Fullscreen");
                // 全屏底跟着同一个标量淡入淡出：进全屏时从卡片底色里浮出来，退全屏时沉回去。
                Bind(FullscreenBackdrop, "Opacity", "props.Fullscreen");

                ApplyCardLayout();
                RebuildExpressions();
                StartBackdropDrift();
            }
            catch (Exception ex)
            {
                // 合成初始化失败时降级：没有形变动画，卡片按展开 / 收起直接显示 / 隐藏。
                App.WriteCrashLog(ex);
                _compositor = null;
            }

            // 卡片在表达式接管之前保持隐藏，否则第一帧会整块盖住界面。
            Card.Visibility = _compositor == null ? Visibility.Collapsed : Visibility.Visible;

            _lyrics = new LyricsController(Lyrics, LyricsStatus);
            _queue = new QueuePresenter(QueueList, QueueEmpty);
            LyricsSettingsChanged += _lyrics.Reload;
            SongActions.LibraryChanged += UpdateLikeButton;

            var engine = PlaybackHost.Engine;
            engine.CurrentSongChanged += OnSongChanged;
            engine.IsPlayingChanged += OnIsPlayingChanged;
            engine.ProgressChanged += OnProgressChanged;
            engine.ModeChanged += UpdateModeButton;
            engine.ModeChanged += _ => _queue.MarkDirty();
            engine.QueueChanged += _queue.MarkDirty;
            engine.QualityChanged += OnQualityChanged;

            RestorePreferences(engine);
            OnSongChanged(AppServices.Queue.Current);
            OnIsPlayingChanged(engine.IsPlaying);
            OnQualityChanged(engine.CurrentLevel);
        }

        private void OnQualityChanged(string level)
        {
            var engine = PlaybackHost.Engine;
            var trial = engine.CurrentIsTrial;
            var label = trial
                ? Ncrust.Resources.DisplayFormat.TrialBadge
                : Ncrust.Resources.DisplayFormat.QualityLabel(level);
            QualityText.Text = label;
            QualityBadge.Visibility = label.Length == 0 ? Visibility.Collapsed : Visibility.Visible;

            // 迷你栏（传输栏）位置也带一个同样的标记：试听时不看卡片也知道这首只能听 45 秒。
            MiniBadgeText.Text = label;
            MiniBadgeText.Visibility = label.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        }

        private void QualityBadgeClick(object sender, RoutedEventArgs e)
        {
            Collapse();
            Shell.AppShell.Navigate(typeof(SettingsPage));
        }

        private void RestorePreferences(PlaybackEngine engine)
        {
            var volume = AppServices.Settings.GetInt(VolumeKey, 100);
            engine.Volume = volume / 100.0;
            SetVolumeSliders(volume);
            UpdateVolumeIcons();

            var mode = (PlaybackMode)AppServices.Settings.GetInt(PlaybackHost.PlayModeKey, (int)PlaybackMode.Cycle);
            if (Array.IndexOf(ModeCycle, mode) < 0)
            {
                mode = PlaybackMode.Cycle;
            }

            if (engine.Mode != mode)
            {
                engine.SetMode(mode);
            }

            UpdateModeButton(engine.Mode);
        }

        // ── 布局与形变 ────────────────────────────────────────────────────────

        private bool IsNarrow => Root.ActualWidth < 600;

        /// <summary>
        /// 卡片构图（参考 Apple Music / Groove 的「正在播放」）：
        /// 宽窗口左右两栏作为整体居中，左栏以封面宽度为竖轴（信息与控件都与封面同宽），右栏歌词 / 队列
        /// 与左栏等高。封面尽量大：受左右留白、栏间距与「信息 + 控件」所需高度约束。
        /// 窄窗口是上中下三段：顶部 64 小封面 + 信息，中间歌词 / 队列，底部控件。
        /// </summary>
        private void ApplyCardLayout()
        {
            var width = Root.ActualWidth;
            var height = Root.ActualHeight;
            if (width <= 0 || height <= 0)
            {
                return;
            }

            // 真全屏就是这一套构图按屏幕放大：尺寸与字号重算，布局结构不变（不是另起一套）。
            if (_fullscreen)
            {
                ApplyFullscreenScale(width, height);
                return;
            }

            ResetFullscreenTypography();
            Stage.Margin = new Thickness(0, 48, 0, 32);

            if (IsNarrow)
            {
                SetSize(CoverSlot, NarrowCover);
                LeftColumn.Width = new GridLength(1, GridUnitType.Star);
                RightColumn.Width = new GridLength(0);
                SideTabs.Height = double.NaN;
                Stage.Width = double.NaN;
                ControlsPanel.Width = double.NaN;
                InfoText.Width = double.NaN;
                Lyrics.SetTypography(26, 36, 16, 22);
                return;
            }

            const double sideMargin = 56;
            const double gap = 64;
            const double topBar = 48;
            const double bottomMargin = 32;

            // 「信息 + 控件」的高度：布局出来后用实测值，第一次用估计值。
            var below = InfoText.ActualHeight > 0 && ControlsPanel.ActualHeight > 0
                ? InfoText.ActualHeight + InfoText.Margin.Top + ControlsPanel.ActualHeight + ControlsPanel.Margin.Top
                : 300;
            var contentWidth = width - sideMargin * 2 - gap;
            var cover = Math.Min(contentWidth * 0.45, height - topBar - bottomMargin - below);
            cover = Math.Max(240, Math.Min(560, Math.Floor(cover)));
            var right = Math.Max(280, Math.Min(560, contentWidth - cover));

            SetSize(CoverSlot, cover);
            LeftColumn.Width = new GridLength(cover);
            RightColumn.Width = new GridLength(right);

            // 舞台宽度显式给定再居中：交给子元素的期望宽度去算时，Pivot 会把舞台撑宽、整体偏左（实测）。
            Stage.Width = cover + gap + right;
            ControlsPanel.Width = cover;
            InfoText.Width = cover;
            Lyrics.SetTypography(34, 46, 18, 26);
        }

        /// <summary>
        /// 真全屏：同一套卡片构图等比例放大 —— 封面、两栏宽度、栏间距、标题 / 时间 / 歌词字号都按封面尺寸放大，
        /// 传输行、进度条、音量、右栏歌词与队列一个都不少（同一个 XAML，不是另一套布局）。
        /// 背景是独立的一层（FullscreenBackdrop），卡片背景在全屏时置空，露出那层氛围底。
        /// </summary>
        private void ApplyFullscreenScale(double width, double height)
        {
            // 上下留白 + 「信息 + 控件」的实测高度：封面必须让出这些，否则整个舞台比窗口高，
            // 底部的时间 / 音量行会被窗口边缘切掉（负责人 2026-12-10 反馈「有部分文字切进去了」）。
            var topMargin = Math.Floor(height * 0.07);
            var bottomMargin = Math.Floor(height * 0.05);
            var below = InfoText.ActualHeight > 0 && ControlsPanel.ActualHeight > 0
                ? InfoText.ActualHeight + InfoText.Margin.Top + ControlsPanel.ActualHeight + ControlsPanel.Margin.Top
                : height * 0.32;

            // 封面：受屏幕宽、可用高度与上限约束；1920x1080 上约 560~620。
            var cover = Math.Floor(Math.Min(width * 0.34, Math.Min(height * 0.62, height - topMargin - bottomMargin - below)));
            cover = Math.Max(240, Math.Min(720, cover));
            var gap = Math.Floor(cover * 0.16);
            var right = Math.Floor(Math.Min(width * 0.34, cover * 1.05));

            SetSize(CoverSlot, cover);
            LeftColumn.Width = new GridLength(cover);
            RightColumn.Width = new GridLength(right);
            Stage.Width = cover + gap + right;
            Stage.ColumnSpacing = gap;
            // 歌词 Pivot 的宽度钉死：不给显式宽度时，Pivot 的内容会按「不换行的最长一行」撑开，
            // 大字歌词直接冲出右栏、被窗口边缘切掉（实测放大后必现）。
            SideTabs.Width = right + 12;
            ControlsPanel.Width = cover;
            InfoText.Width = cover;
            Stage.Margin = new Thickness(0, topMargin, 0, bottomMargin);

            // 字号跟着封面走（卡片的设计封面是 320：320 → 1 倍，640 → 2 倍），封顶 1.6 倍：
            // 再大歌词一屏只剩两行、歌名也顶到封面边上，反而不像「放大版」。
            var k = Math.Min(1.6, cover / 320.0);
            CardTitle.FontSize = _titleSize * k;
            CardArtist.FontSize = _artistSize * k;
            CardAlbum.FontSize = _albumSize * k;
            CardPositionText.FontSize = _positionSize * k;
            CardDurationText.FontSize = _durationSize * k;
            Lyrics.SetTypography(34 * k, 46 * k, 18 * k, 26 * k);
        }

        /// <summary>退出全屏时把放大过的字号与固定宽度还原（设计值在加载时抓一次，不从样式里猜）。</summary>
        private void ResetFullscreenTypography()
        {
            CardTitle.FontSize = _titleSize;
            CardArtist.FontSize = _artistSize;
            CardAlbum.FontSize = _albumSize;
            CardPositionText.FontSize = _positionSize;
            CardDurationText.FontSize = _durationSize;
            SideTabs.ClearValue(FrameworkElement.WidthProperty);
            Stage.ColumnSpacing = 64;
        }

        /// <summary>宽窗口：右栏与左栏（封面 + 信息 + 控件）等高，上沿与封面上沿对齐。</summary>
        private void SyncSideHeight()
        {
            if (IsNarrow)
            {
                return;
            }

            // 左栏两块都是顶端对齐，高度只取决于自身内容、不受行高影响；右栏的总占高（高度 + 上移的 -8）
            // 取整后不超过左栏，不会把行撑高 —— 否则行变高 → 左栏变高 → 右栏再变高，形成布局循环
            // （实测：LayoutCycleException，启动即崩）。
            var left = Math.Floor(InfoPanel.ActualHeight + ControlsPanel.ActualHeight + ControlsPanel.Margin.Top);
            var target = left + 8;
            if (left > 0 && (double.IsNaN(SideTabs.Height) || Math.Abs(SideTabs.Height - target) >= 1))
            {
                // Pivot 上移了 8（Margin -8），让页签文字的上沿对齐封面上沿；高度补回这 8。
                SideTabs.Height = target;
            }
        }

        private static void SetSize(FrameworkElement element, double size)
        {
            if (Math.Abs(element.Width - size) > 0.5)
            {
                element.Width = size;
                element.Height = size;
            }
        }

        /// <summary>封面位在 Root 里的位置（XAML 布局位置 = 卡片展开后的位置，合成平移不计入）。</summary>
        private Rect CoverSlotRect()
        {
            if (CoverSlot.ActualWidth <= 0 || Card.Visibility != Visibility.Visible)
            {
                return Rect.Empty;
            }

            // 相对卡片取位置，不相对 Root：TransformToVisual 会把卡片的合成 Translation（上滑动画）算进去
            // （实测：收起时量到的 Y 是 576 而不是 48，展开途中逐步变小）。相对 Root 取的话，形变终点就是
            // 「半路上的卡片里的封面位」，封面先落到右下、布局再量一次才跳回正确位置（负责人反馈的偶发跳变）。
            // 卡片铺满播放器层（左上角即 Root 原点），所以卡片内坐标就是展开后的 Root 坐标。
            var origin = CoverSlot.TransformToVisual(Card).TransformPoint(new Point(0, 0));
            return new Rect(origin.X, origin.Y, CoverSlot.ActualWidth, CoverSlot.ActualHeight);
        }

        private void RebuildExpressions()
        {
            if (_compositor == null)
            {
                return;
            }

            var width = (float)Root.ActualWidth;
            var height = (float)Root.ActualHeight;
            if (width <= 0 || height <= 0)
            {
                return;
            }

            // 卡片与迷你栏同步上滑：卡片顶边 = 迷你栏顶边 = Travel × (1 - Progress)，Travel = H - 72。
            _props.InsertScalar("Travel", height - BarHeight);

            // 卡片封面位（布局还没出来时先用左栏中央的估计值，LayoutUpdated 会再校正）。
            var previousSlot = _coverSlotRect;
            _coverSlotRect = CoverSlotRect();
            // 诊断：动画进行中封面位还在变，说明形变终点又不稳了（正常只在窗口缩放、布局变化时变）。
            if (previousSlot != _coverSlotRect && DateTimeOffset.Now < _animatingUntil)
            {
                App.Trace(string.Format(
                    CultureInfo.InvariantCulture,
                    "cover-slot {0} -> {1} expanded={2} animating={3} size={4}x{5}",
                    Describe(previousSlot),
                    Describe(_coverSlotRect),
                    _expanded,
                    DateTimeOffset.Now < _animatingUntil,
                    width,
                    height));
            }
            var slot = _coverSlotRect;
            if (slot.IsEmpty)
            {
                var guess = (float)Math.Max(MiniCover, CoverSlot.Width);
                slot = new Rect((width / 2 - guess) / 2, 48, guess, guess);
            }

            // 封面元素按卡片封面位的尺寸布局，贴 Root 左下：top-left = (0, height - base)。
            // 迷你栏 / 卡片都是「缩小 + 平移」：按最大尺寸渲染再缩小，任何状态下都清晰。
            // 真全屏不改封面位 —— 卡片封面位本身按屏幕放大了（ApplyFullscreenScale）。
            var baseSize = (float)Math.Max(MiniCover, slot.Width);
            if (Math.Abs(CoverImage.Width - baseSize) > 0.5)
            {
                CoverImage.Width = baseSize;
                CoverImage.Height = baseSize;
                // 过渡副本与唯一封面同尺寸、同形变，交叉淡入时位置不会错开。
                CoverSwap.Width = baseSize;
                CoverSwap.Height = baseSize;
            }

            var baseTop = height - baseSize;
            _props.InsertScalar("MiniScale", MiniCover / baseSize);
            _props.InsertScalar("MiniY", (height - MiniCover) - baseTop);
            _props.InsertScalar("CardScale", (float)slot.Width / baseSize);
            _props.InsertScalar("CardX", (float)slot.X);
            _props.InsertScalar("CardY", (float)slot.Y - baseTop);

            // 背景漂移的位移按窗口尺寸算（表达式里读 props.Width / props.Height）；
            // 放大绕窗口中心，否则默认的中心（左上角）会让画面往右下跑。
            _props.InsertScalar("Width", width);
            _props.InsertScalar("Height", height);
            var center = new Vector3(width / 2f, height / 2f, 0f);
            foreach (var element in new FrameworkElement[] { BackdropNear, BackdropFar, BackdropSwap, BackdropSheen })
            {
                ElementCompositionPreview.GetElementVisual(element).CenterPoint = center;
            }

            StartExpressionsOnce();
        }

        /// <summary>
        /// 形变表达式只启动一次，随布局变化的数值（各状态的位置 / 缩放、上滑距离）都放在 PropertySet 里，
        /// 重新测量时只改参数。原先每次重新测量都重新 StartAnimation：替换正在运行的表达式那一帧，
        /// 属性会露出静态值（封面按原始大尺寸、布局原点显示），展开途中偶发一次闪变（负责人实测）。
        /// </summary>
        private void StartExpressionsOnce()
        {
            if (_expressionsStarted)
            {
                return;
            }

            _expressionsStarted = true;
            Bind(Card, "Translation", "Vector3(0, props.Travel * (1 - props.Progress), 0)");
            Bind(MiniBar, "Translation", "Vector3(0, -props.Travel * props.Progress, 0)");

            // 值 = 迷你 + (卡片 - 迷你) * Progress。
            // 迷你端随迷你栏上移、卡片端随卡片上滑，两端都是 Progress 的线性函数，线性插值与两者同步。
            // 真全屏不参与这条插值：全屏就是卡片封面位按屏幕放大，卡片端的数值本身变了（ApplyFullscreenScale）。
            // Scale 是 Vector3：表达式必须返回 Vector3，标量会抛
            // 「expression output does not match animating property type」。
            const string scale =
                "props.MiniScale + (props.CardScale - props.MiniScale) * props.Progress";
            Bind(CoverImage, "Scale", "Vector3(" + scale + ", " + scale + ", 1)");
            Bind(
                CoverImage,
                "Translation",
                "Vector3(props.CardX * props.Progress, " +
                "props.MiniY + (props.CardY - props.MiniY) * props.Progress, 0)");

            // 换歌过渡副本与唯一封面共用同一组表达式：淡入期间它必须停在同一个位置、同一个缩放上。
            Bind(CoverSwap, "Scale", "Vector3(" + scale + ", " + scale + ", 1)");
            Bind(
                CoverSwap,
                "Translation",
                "Vector3(props.CardX * props.Progress, " +
                "props.MiniY + (props.CardY - props.MiniY) * props.Progress, 0)");

            // 全屏背景的缓慢漂移（Apple Music 那种「颜色在慢慢流」）：两层同一张抽象图，
            // 近层放大并往左上飘，远层反向飘；两层的**不透明度也在动**，让颜色本身跟着变。
            // 幅度按「看得见」定：纯色块光靠几像素位移是看不出来的（负责人 2026-12-10 反馈「没看出在呼吸」），
            // 所以位移给到窗口的 6%，再叠一层缓慢扫过的柔光带。
            const string nearScale = "(1.10 + 0.38 * props.Drift)";
            Bind(BackdropNear, "Scale", "Vector3(" + nearScale + ", " + nearScale + ", 1)");
            Bind(
                BackdropNear,
                "Translation",
                "Vector3(props.Width * -0.060 * props.Drift, props.Height * 0.040 * props.Drift, 0)");

            const string farScale = "(1.90 + 0.60 * (1 - props.Drift))";
            Bind(BackdropFar, "Scale", "Vector3(" + farScale + ", " + farScale + ", 1)");
            Bind(
                BackdropFar,
                "Translation",
                "Vector3(props.Width * 0.050 * (1 - props.Drift), props.Height * -0.035 * (1 - props.Drift), 0)");
            Bind(BackdropFar, "Opacity", "0.20 + 0.65 * props.Drift");

            // 换歌过渡层：与近层同一条漂移曲线，淡入结束后直接换底，位置不会跳。
            Bind(BackdropSwap, "Scale", "Vector3(" + nearScale + ", " + nearScale + ", 1)");
            Bind(
                BackdropSwap,
                "Translation",
                "Vector3(props.Width * -0.060 * props.Drift, props.Height * 0.040 * props.Drift, 0)");

            // 柔光带：比窗口更宽，横向缓慢扫过，明暗有一点点起伏（呼吸感主要靠它）。
            const string sheenScale = "(1.60 + 0.35 * (1 - props.Drift))";
            Bind(BackdropSheen, "Scale", "Vector3(" + sheenScale + ", " + sheenScale + ", 1)");
            Bind(
                BackdropSheen,
                "Translation",
                "Vector3(props.Width * 0.14 * (props.Drift - 0.5), props.Height * 0.08 * (props.Drift - 0.5), 0)");
            Bind(BackdropSheen, "Opacity", "0.10 + 0.14 * props.Drift");
        }

        /// <summary>
        /// Drift 0→1→0 的循环，18 秒一轮。用 16 段折线逼近正弦（每段约 1.1 秒，
        /// 折线相对正弦的斜率误差约 1%），比给关键帧加缓动更像「呼吸」—— 缓动会在折返点留下速度突变。
        /// 不用表达式的 sin()：那要赌表达式函数集的可用性，而这里多几个关键帧就够了。
        /// </summary>
        private void StartBackdropDrift()
        {
            if (_compositor == null || _driftStarted)
            {
                return;
            }

            _driftStarted = true;
            const int steps = 16;
            var drift = _compositor.CreateScalarKeyFrameAnimation();
            for (var i = 0; i <= steps; i++)
            {
                var t = (float)i / steps;
                var value = (float)(0.5 - 0.5 * Math.Cos(2 * Math.PI * t));
                drift.InsertKeyFrame(t, value);
            }

            drift.Duration = TimeSpan.FromSeconds(18);
            drift.IterationBehavior = AnimationIterationBehavior.Forever;
            _props.StartAnimation("Drift", drift);
        }

        private static string Describe(Rect rect) => rect.IsEmpty
            ? "empty"
            : string.Format(CultureInfo.InvariantCulture, "({0:0.#},{1:0.#} {2:0.#})", rect.X, rect.Y, rect.Width);

        private void Bind(UIElement element, string property, string expression)
        {
            var animation = _compositor.CreateExpressionAnimation(expression);
            animation.SetReferenceParameter("props", _props);
            ElementCompositionPreview.GetElementVisual(element).StartAnimation(property, animation);
        }

        // ── 引擎回调（均在 UI 线程） ────────────────────────────────────────────

        private void OnSongChanged(SongItem song)
        {
            _lyrics?.OnSongChanged(song);
            UpdateLikeButton();

            if (song == null)
            {
                MiniTitle.Text = "未在播放";
                MiniArtist.Text = string.Empty;
                CardTitle.Text = string.Empty;
                CardArtist.Text = string.Empty;
                CardAlbum.Text = string.Empty;
                CardArtistLink.IsEnabled = false;
                CardAlbumLink.IsEnabled = false;
                return;
            }

            MiniTitle.Text = song.Name;
            MiniArtist.Text = song.ArtistText;
            CardTitle.Text = song.Name;
            CardArtist.Text = song.ArtistText;
            CardAlbum.Text = song.Album?.Name ?? string.Empty;
            // 歌手 / 专辑两行始终占位（空的时候禁用、不折叠）：左栏高度不随歌曲变化，封面位只取决于窗口尺寸。
            // 原先无专辑名时折叠、歌名一行 / 两行，左栏高度一变整体重新居中，封面的形变终点跟着挪，
            // 展开途中偶发先往右下落、布局完成后再跳回正确位置（负责人实测）。
            CardArtistLink.IsEnabled = !string.IsNullOrEmpty(song.ArtistText);
            CardAlbumLink.IsEnabled = !string.IsNullOrEmpty(CardAlbum.Text);
            SetCover(song.CoverUrl);
            OnProgressChanged(0, song.Duration);
        }

        private void SetCover(string url)
        {
            // 大封面（全屏时铺满窗口）；空串或非法 URL 时保留旧封面，不抛异常。
            var sized = CoverUrls.Large(url);
            if (sized == null || !Uri.TryCreate(sized, UriKind.Absolute, out var uri))
            {
                return;
            }

            // 新封面解码完成后再替换，换歌期间旧封面保留（对应 COVER_HOLD_MS 的观感）。
            // 必须挂到树里的预加载器上才会开始下载；只 new 出来等 ImageOpened 永远等不到。
            var bitmap = new BitmapImage(uri);
            bitmap.ImageOpened += async (_, __) =>
            {
                // 连续换歌时只采用最后一次请求的封面。
                if (!ReferenceEquals(CoverPreloader.Source, bitmap))
                {
                    return;
                }

                try
                {
                    if (CoverImage.Source == null || _compositor == null)
                    {
                        CoverImage.Source = bitmap;
                        return;
                    }

                    // 换歌过渡：新封面在副本上淡入，落定后写回唯一封面、把副本归零 ——
                    // 于是切歌是交叉淡入，不是「啪」一下（负责人 2026-12-10 反馈）。
                    CoverSwap.Source = bitmap;
                    var visual = ElementCompositionPreview.GetElementVisual(CoverSwap);
                    visual.Opacity = 0f;
                    var fade = _compositor.CreateScalarKeyFrameAnimation();
                    fade.InsertKeyFrame(1f, 1f, KanesumiEasing.Standard(_compositor));
                    fade.Duration = CoverSwapDuration;
                    visual.StartAnimation("Opacity", fade);

                    await System.Threading.Tasks.Task.Delay(CoverSwapDuration);
                    if (!ReferenceEquals(CoverPreloader.Source, bitmap))
                    {
                        return; // 期间又换歌了，交给后一次处理。
                    }

                    CoverImage.Source = bitmap;
                    visual.StopAnimation("Opacity");
                    visual.Opacity = 0f;
                }
                catch (Exception ex)
                {
                    App.WriteCrashLog(ex);
                }
            };
            CoverPreloader.Source = bitmap;

            // 全屏底：同一张封面在代码里糊成一张抽象色场（见 CoverBlur），与封面一样等解码完成再替换，
            // 换歌时旧底保留，不闪空。
            _ = SetBackdropAsync(uri);
        }

        /// <summary>
        /// 重算全屏背景。连续换歌时只采用最后一次的结果 —— 模糊是有成本的，
        /// 追不上就丢掉，不要拿着旧歌的图覆盖新歌的。
        /// </summary>
        private async System.Threading.Tasks.Task SetBackdropAsync(Uri uri)
        {
            var version = ++_backdropVersion;
            try
            {
                var bitmap = await CoverBlur.CreateAsync(uri);
                if (version != _backdropVersion)
                {
                    return;
                }

                if (BackdropNear.Source == null || _compositor == null)
                {
                    // 第一首（或合成不可用）：直接换底，没有旧图可以淡出。
                    BackdropNear.Source = bitmap;
                    BackdropFar.Source = bitmap;
                    return;
                }

                // 换歌过渡：新图先铺到过渡层，从 0 淡入盖住旧的两层，落定后再换底、把过渡层归零。
                // 用合成动画而不是 XAML Storyboard：与背景漂移一样在合成线程执行，不占 UI 线程。
                BackdropSwap.Source = bitmap;
                var visual = ElementCompositionPreview.GetElementVisual(BackdropSwap);
                visual.Opacity = 0f;
                var fade = _compositor.CreateScalarKeyFrameAnimation();
                fade.InsertKeyFrame(1f, 1f, KanesumiEasing.Standard(_compositor));
                fade.Duration = BackdropSwapDuration;
                visual.StartAnimation("Opacity", fade);

                await System.Threading.Tasks.Task.Delay(BackdropSwapDuration);
                if (version != _backdropVersion)
                {
                    return;
                }

                BackdropNear.Source = bitmap;
                BackdropFar.Source = bitmap;
                visual.StopAnimation("Opacity");
                visual.Opacity = 0f;
            }
            catch (Exception ex)
            {
                // 封面取不到 / 解码失败：底保持上一首的，不影响播放。
                App.WriteCrashLog(ex);
            }
        }

        private void OnIsPlayingChanged(bool playing)
        {
            var glyph = playing ? Glyphs.Pause : Glyphs.Play;
            MiniPlayIcon.Glyph = glyph;
            CardPlayIcon.Glyph = glyph;
            _lyrics?.OnPlayingChanged(playing);
        }

        private void OnProgressChanged(long positionMs, long durationMs)
        {
            _lyrics?.OnProgress(positionMs);

            var fraction = durationMs > 0 ? (double)positionMs / durationMs : 0;
            SlimProgress.Value = fraction;
            DurationText.Text = FormatTime(durationMs);
            CardDurationText.Text = DurationText.Text;

            if (_dragSlider != null)
            {
                return; // 拖动中：进度条跟手，不被 2Hz 的播放进度拉回去。
            }

            PositionText.Text = FormatTime(positionMs);
            CardPositionText.Text = PositionText.Text;
            _seekProgrammatic = true;
            foreach (var slider in new[] { SeekSlider, CardSeekSlider })
            {
                slider.Maximum = Math.Max(1, durationMs / 1000.0);
                slider.Value = Math.Min(slider.Maximum, positionMs / 1000.0);
            }

            _seekProgrammatic = false;
        }

        private static string FormatTime(long ms)
        {
            if (ms <= 0)
            {
                return "0:00";
            }

            var total = ms / 1000;
            return (total / 60).ToString(CultureInfo.InvariantCulture) + ":" +
                   (total % 60).ToString("00", CultureInfo.InvariantCulture);
        }

        // ── 进度条（迷你栏与卡片各一条，行为相同） ────────────────────────────

        private void SeekValueChanged(object sender, RangeBaseValueChangedEventArgs e)
        {
            if (_seekProgrammatic)
            {
                return;
            }

            var text = FormatTime((long)(e.NewValue * 1000));
            PositionText.Text = text;
            CardPositionText.Text = text;

            // 键盘方向键 / 无拖动的点击：立即跳转；拖动中等松手。
            if (_dragSlider == null)
            {
                PlaybackHost.Engine.Seek((long)(e.NewValue * 1000));
            }
        }

        private void EndSeekDrag()
        {
            var slider = _dragSlider;
            if (slider == null)
            {
                return;
            }

            _dragSlider = null;
            PlaybackHost.Engine.Seek((long)(slider.Value * 1000));
        }

        // ── 模式 ──────────────────────────────────────────────────────────────

        private void ModeClick(object sender, RoutedEventArgs e)
        {
            var engine = PlaybackHost.Engine;
            var index = Array.IndexOf(ModeCycle, engine.Mode);
            var next = ModeCycle[(index + 1) % ModeCycle.Length];
            engine.SetMode(next);
            AppServices.Settings.SetInt(PlaybackHost.PlayModeKey, (int)next);
        }

        private void UpdateModeButton(PlaybackMode mode)
        {
            string glyph;
            string tip;
            switch (mode)
            {
                case PlaybackMode.Single:
                    glyph = "\uE8ED";
                    tip = "单曲循环";
                    break;
                case PlaybackMode.Shuffle:
                    glyph = "\uE8B1";
                    tip = "随机播放";
                    break;
                case PlaybackMode.Line:
                    glyph = "\uE72A";
                    tip = "顺序播放（播完停止）";
                    break;
                case PlaybackMode.Infinity:
                    glyph = "\uE895";
                    tip = "相似无限（队尾自动续播相似歌曲）";
                    break;
                default:
                    glyph = "\uE8EE";
                    tip = "列表循环";
                    break;
            }

            ModeIcon.Glyph = glyph;
            CardModeIcon.Glyph = glyph;
            ToolTipService.SetToolTip(ModeButton, tip);
            ToolTipService.SetToolTip(CardModeButton, tip);
        }

        // ── 音量（迷你栏浮层与卡片内联各一条滑块） ────────────────────────────

        private void VolumeValueChanged(object sender, RangeBaseValueChangedEventArgs e)
        {
            if (_volumeProgrammatic)
            {
                return;
            }

            var engine = PlaybackHost.Engine;
            engine.Volume = e.NewValue / 100.0;
            if (engine.IsMuted && e.NewValue > 0)
            {
                engine.IsMuted = false;
            }

            var volume = (int)Math.Round(e.NewValue);
            AppServices.Settings.SetInt(VolumeKey, volume);
            SetVolumeSliders(volume);
            UpdateVolumeIcons();
        }

        private void MuteClick(object sender, RoutedEventArgs e)
        {
            var engine = PlaybackHost.Engine;
            engine.IsMuted = !engine.IsMuted;
            UpdateVolumeIcons();
        }

        private void SetVolumeSliders(int volume)
        {
            _volumeProgrammatic = true;
            VolumeSlider.Value = volume;
            CardVolumeSlider.Value = volume;
            _volumeProgrammatic = false;
        }

        private void UpdateVolumeIcons()
        {
            var engine = PlaybackHost.Engine;
            var percent = (int)Math.Round(engine.Volume * 100);
            string glyph;
            if (engine.IsMuted || percent == 0)
            {
                glyph = "\uE74F";
            }
            else if (percent < 34)
            {
                glyph = "\uE993";
            }
            else if (percent < 67)
            {
                glyph = "\uE994";
            }
            else
            {
                glyph = "\uE995";
            }

            VolumeIcon.Glyph = glyph;
            MuteIcon.Glyph = glyph;
            CardVolumeIcon.Glyph = glyph;
            VolumeText.Text = engine.IsMuted ? "—" : percent.ToString(CultureInfo.InvariantCulture);
        }

        // ── 展开 / 全屏 ───────────────────────────────────────────────────────

        private void Expand()
        {
            _expanded = true;
            ApplyHitTesting();

            // 焦点移进卡片：否则焦点留在下面的页面（如汉堡按钮），键盘焦点框画在最上层，会透过卡片显示出来（实测）。
            CardPlayButton.Focus(FocusState.Programmatic);
            AnimateScalar("Progress", 1f, expanding: true);
            UpdateSideActivity();
        }

        private void Collapse()
        {
            _expanded = false;
            SetFullscreen(false);
            ApplyHitTesting();
            ExpandButton.Focus(FocusState.Programmatic);
            AnimateScalar("Progress", 0f, expanding: false);
            UpdateSideActivity();
        }

        private void SetFullscreen(bool fullscreen)
        {
            if (_fullscreen == fullscreen)
            {
                return;
            }

            _fullscreen = fullscreen;

            // 真全屏走系统全屏（隐藏任务栏与标题栏），退出时还原。
            var view = ApplicationView.GetForCurrentView();
            if (fullscreen && !view.IsFullScreenMode)
            {
                view.TryEnterFullScreenMode();
            }
            else if (!fullscreen && view.IsFullScreenMode)
            {
                view.ExitFullScreenMode();
            }

            if (fullscreen)
            {
                // 先入树再动画：底层的透明度由 Fullscreen 表达式驱动，此刻还是 0，不会闪。
                FullscreenBackdrop.Visibility = Visibility.Visible;
                // 卡片表面让开，露出下面那层氛围底 —— 全屏不是另一套布局，就是卡片本身放大。
                // 笔刷在这里抓（不能在构造函数里抓：那时主题还没套上，拿到的是系统主题的浅色值）。
                _cardSurface = Card.Background;
                Card.Background = null;
            }

            // 系统全屏会改窗口尺寸，构图（封面 / 两栏 / 字号）跟着重算：同一套卡片布局的放大版。
            ApplyCardLayout();
            RebuildExpressions();
            ApplyHitTesting();
            AnimateScalar("Fullscreen", fullscreen ? 1f : 0f, expanding: fullscreen);
            UpdateSideActivity();

            if (!fullscreen)
            {
                Card.Background = _cardSurface;
                if (_compositor == null)
                {
                    FullscreenBackdrop.Visibility = Visibility.Collapsed;
                }
                else
                {
                    ScheduleBackdropHide();
                }
            }
        }

        /// <summary>
        /// 退出全屏后等淡出走完再从可视树里拿掉底层：留在树里会继续参与绘制，
        /// 全屏之外它本来就是 0 透明度的全窗口图像，没必要让它常驻。
        /// </summary>
        private async void ScheduleBackdropHide()
        {
            await System.Threading.Tasks.Task.Delay(BackdropHideDelayMs);
            if (!_fullscreen)
            {
                FullscreenBackdrop.Visibility = Visibility.Collapsed;
            }
        }

        /// <summary>
        /// 透明 / 平移出去的元素照样接收点击（命中测试按布局位置、不认合成变换），
        /// 所以每个状态只让看得见的那一层接收点击：收起 → 迷你栏；展开 → 卡片；全屏 → 全屏操作层。
        /// </summary>
        private void ApplyHitTesting()
        {
            MiniBar.IsHitTestVisible = !_expanded;
            Card.IsHitTestVisible = _expanded;
            FullscreenLayer.IsHitTestVisible = _fullscreen;

            if (_compositor == null)
            {
                // 降级：没有形变，直接显示 / 隐藏。
                Card.Visibility = _expanded ? Visibility.Visible : Visibility.Collapsed;
            }
        }

        /// <summary>Esc 逐层退出：全屏 → 回卡片；卡片 → 收起。返回是否处理了。</summary>
        public bool HandleEscape()
        {
            if (_fullscreen)
            {
                SetFullscreen(false);
                return true;
            }

            if (_expanded)
            {
                Collapse();
                return true;
            }

            return false;
        }

        /// <summary>展开卡片 ↔ 收起（Ctrl+L 与播放栏按钮都走这里）。</summary>
        public void ToggleExpanded()
        {
            if (_expanded)
            {
                Collapse();
            }
            else
            {
                Expand();
            }
        }

        /// <summary>卡片 ↔ 真全屏切换（只有 F11 与全屏操作层的退出按钮走这里；卡片里不再放全屏按钮）。</summary>
        public void ToggleFullscreen()
        {
            if (!_expanded)
            {
                Expand();
            }

            SetFullscreen(!_fullscreen);
        }

        /// <summary>展开方向 400ms standard，收起方向 260ms fastOutSlowIn（与 Android 播放卡一致）。</summary>
        private void AnimateScalar(string property, float to, bool expanding)
        {
            if (_compositor == null)
            {
                return; // 合成初始化失败时降级为无动画（缓动也要在判空之后才创建）。
            }

            _animatingUntil = DateTimeOffset.Now + KanesumiMotion.PlayerDuration(expanding);
            var easing = expanding ? KanesumiEasing.Standard(_compositor) : KanesumiEasing.FastOutSlowIn(_compositor);
            _props.StartAnimation(property, KanesumiMotion.TweenScalar(_compositor, to, KanesumiMotion.PlayerDuration(expanding), easing));
        }

        // ── 歌词 / 队列 / 收藏 ─────────────────────────────────────────────────

        /// <summary>设置页切换「歌词翻译」后触发：重新合并当前歌的歌词。</summary>
        internal static event Action LyricsSettingsChanged;

        internal static void NotifyLyricsSettingsChanged() => LyricsSettingsChanged?.Invoke();

        /// <summary>
        /// 只有看得见的那一页才干活（对应 Android progress &lt; 0.05 时卸载重子树的思路）：
        /// 歌词外推定时器、队列重建都只在卡片展开、非全屏、对应页选中时进行。
        /// </summary>
        private void UpdateSideActivity()
        {
            if (_lyrics == null)
            {
                return;
            }

            var sideVisible = _expanded;
            _lyrics.Active = sideVisible && SideTabs.SelectedIndex == LyricsTab;
            // 全屏是歌词的主场：卡片里的那块停摆，全屏这块接着跑（同一份数据、同一个外推时钟）。
            _queue.Visible = sideVisible && SideTabs.SelectedIndex == QueueTab;
        }

        private void SideTabsChanged(object sender, SelectionChangedEventArgs e) => UpdateSideActivity();

        /// <summary>播放栏的「词」/ 队列按钮：展开卡片并切到对应页。</summary>
        private void ShowSide(int tab)
        {
            SideTabs.SelectedIndex = tab;
            if (!_expanded)
            {
                Expand();
            }
            else
            {
                SetFullscreen(false);
                UpdateSideActivity();
            }
        }

        private void LyricsClick(object sender, RoutedEventArgs e) => ShowSide(LyricsTab);

        private void QueueClick(object sender, RoutedEventArgs e) => ShowSide(QueueTab);

        private async void ClearQueueClick(object sender, RoutedEventArgs e)
        {
            if (AppServices.Queue.Songs.Count == 0)
            {
                return;
            }

            var dialog = new ContentDialog
            {
                Title = "清空播放内容",
                Content = "停止播放并清空播放队列？",
                PrimaryButtonText = "清空",
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Close,
            };
            if (await dialog.ShowAsync() == ContentDialogResult.Primary)
            {
                _queue.Clear();
            }
        }

        private void UpdateLikeButton()
        {
            var song = AppServices.Queue.Current;
            var saved = song != null && AppServices.Library.IsSongSaved(song.Id);
            LikeButton.IsEnabled = song != null;
            LikeIcon.Glyph = saved ? Glyphs.HeartFill : Glyphs.Heart;
            ToolTipService.SetToolTip(LikeButton, saved ? "移除收藏" : "加入库");
        }

        private void LikeClick(object sender, RoutedEventArgs e)
        {
            var song = AppServices.Queue.Current;
            if (song != null)
            {
                _ = SongActions.SetSavedAsync(song, !AppServices.Library.IsSongSaved(song.Id));
            }
        }

        /// <summary>卡片里点歌手 / 专辑：收起卡片并转到对应页面（对应 Android 全屏播放器点歌名的转到入口）。</summary>
        private void CardArtistClick(object sender, RoutedEventArgs e)
        {
            var song = AppServices.Queue.Current;
            if (song != null)
            {
                Collapse();
                _ = SongActions.GoToArtistAsync(song);
            }
        }

        private void CardAlbumClick(object sender, RoutedEventArgs e)
        {
            var song = AppServices.Queue.Current;
            if (song != null)
            {
                Collapse();
                _ = SongActions.GoToAlbumAsync(song);
            }
        }

        // ── 其余点击 ──────────────────────────────────────────────────────────

        private void ExpandClick(object sender, RoutedEventArgs e) => Expand();

        private void VolumeClick(object sender, RoutedEventArgs e) => FlyoutBase.ShowAttachedFlyout(VolumeButton);

        private void CollapseClick(object sender, RoutedEventArgs e) => Collapse();

        private void InfoTapped(object sender, TappedRoutedEventArgs e) => Expand();

        private void CoverTapped(object sender, TappedRoutedEventArgs e) => Expand();

        private void FullscreenClick(object sender, RoutedEventArgs e) => ToggleFullscreen();

        private void PlayPauseClick(object sender, RoutedEventArgs e) => PlaybackHost.Engine.PlayPause();

        private void NextClick(object sender, RoutedEventArgs e) => PlaybackHost.Engine.Next();

        private void PreviousClick(object sender, RoutedEventArgs e) => PlaybackHost.Engine.Previous();
    }
}
