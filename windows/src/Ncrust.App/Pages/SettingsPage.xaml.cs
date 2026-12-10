using System;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using Ncrust.Core.Api;
using Ncrust.Core.Audio;
using Ncrust.Login;
using Ncrust.Playback;
using Ncrust.Shell;
using Microsoft.UI.Xaml.Controls;
using Windows.ApplicationModel;
using Windows.Storage;
using Windows.System;
using Windows.UI.Xaml;
using Windows.UI.Xaml.Controls;
using Windows.UI.Xaml.Media.Imaging;
using Windows.UI.Xaml.Navigation;

namespace Ncrust.Pages
{
    /// <summary>设置页（对应 Android UserScreen）。设置键与 Android 相同（wifi_quality / gapless_playback / theme_mode…）。</summary>
    public sealed partial class SettingsPage : Page
    {
        /// <summary>与 Android strings.qualityOptions 一致，下标即持久化值（0..6）。</summary>
        private static readonly string[] QualityOptions = Ncrust.Resources.DisplayFormat.QualityLabels;

        private bool _loading;

        public SettingsPage()
        {
            InitializeComponent();
            foreach (var option in QualityOptions)
            {
                WifiQualityBox.Items.Add(option);
                MeteredQualityBox.Items.Add(option);
            }

            AppServices.SessionChanged += UpdateAccount;
            VersionText.Text = "Ncrust " + FormatVersion(Package.Current.Id.Version);
        }

        protected override void OnNavigatedTo(NavigationEventArgs e)
        {
            base.OnNavigatedTo(e);

            // 从均衡器子页回来时刷新摘要；其余控件按当前设置回填（回填期间不触发写入）。
            _loading = true;
            var prefs = AppServices.PlayPrefs;
            WifiQualityBox.SelectedIndex = Clamp(prefs.WifiQualityIndex);
            MeteredQualityBox.SelectedIndex = Clamp(prefs.MobileQualityIndex);
            GaplessSwitch.IsOn = prefs.GaplessEnabled;
            TranslationSwitch.IsOn = prefs.LyricsTranslation;
            TrialPlayRadio.IsChecked = prefs.VipTrialPlayback;
            TrialSkipRadio.IsChecked = !prefs.VipTrialPlayback;
            ThemeSystemRadio.IsChecked = AppTheme.Mode == AppThemeMode.System;
            ThemeDarkRadio.IsChecked = AppTheme.Mode == AppThemeMode.Dark;
            ThemeLightRadio.IsChecked = AppTheme.Mode == AppThemeMode.Light;
            FillSleepTimerOptions();
            _loading = false;

            // 倒计时可能在别的页面跑着：进本页时重新订阅并立刻显示一次剩余时间。
            SleepTimer.Tick += UpdateSleepTimerStatus;
            SleepTimer.Finished += UpdateSleepTimerStatus;
            UpdateSleepTimerStatus();

            UpdateAccount();
            UpdateEqualizerSummary();
            _ = UpdateCacheSizeAsync();
        }

        protected override void OnNavigatedFrom(NavigationEventArgs e)
        {
            base.OnNavigatedFrom(e);

            // 只退订本页在 OnNavigatedTo 里挂的定时器回调。本页是 NavigationCacheMode=Required
            // （构造函数只跑一次），所以构造函数里挂的 SessionChanged 不能在这里退订。
            SleepTimer.Tick -= UpdateSleepTimerStatus;
            SleepTimer.Finished -= UpdateSleepTimerStatus;
        }

        // ── 账户 ──────────────────────────────────────────────────────────────

        private void UpdateAccount()
        {
            var loggedIn = AppServices.IsLoggedIn();
            AccountLoggedIn.Visibility = loggedIn ? Visibility.Visible : Visibility.Collapsed;
            AccountLoggedOut.Visibility = loggedIn ? Visibility.Collapsed : Visibility.Visible;

            var profile = AppServices.Cache.UserProfile;
            NicknameText.Text = profile?.Nickname ?? "我的";
            UidText.Text = profile != null && profile.UserId > 0
                ? "UID: " + profile.UserId.ToString(CultureInfo.InvariantCulture)
                : string.Empty;

            // 会员状态只在会话有效时有意义；接口失败显示「未知」，绝不显示成「未开通」。
            var vip = AppServices.AccountSession.State is Core.Account.SessionState.Valid valid ? valid.Vip : null;
            VipStatusText.Text = vip == null ? string.Empty : Ncrust.Resources.DisplayFormat.VipLabel(vip);

            var avatar = CoverUrls.WithSize(profile?.AvatarUrl, 128);
            AvatarImage.Source = avatar != null && Uri.TryCreate(avatar, UriKind.Absolute, out var uri)
                ? new BitmapImage(uri) { DecodePixelWidth = 128 }
                : null;
        }

        private void LoginClick(object sender, RoutedEventArgs e) => LoginLauncher.Request();

        private async void LogoutClick(object sender, RoutedEventArgs e)
        {
            var dialog = new ContentDialog
            {
                Title = "退出登录",
                Content = "退出后本机的每日推荐与云端同步将不可用，播放队列与已缓存的音乐库保留。",
                PrimaryButtonText = "退出登录",
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Close,
            };

            if (await dialog.ShowAsync() == ContentDialogResult.Primary)
            {
                AppServices.SignOut();
            }
        }

        // ── 音质 / 播放 ───────────────────────────────────────────────────────

        private void WifiQualityChanged(object sender, SelectionChangedEventArgs e)
        {
            if (!_loading && WifiQualityBox.SelectedIndex >= 0)
            {
                AppServices.PlayPrefs.WifiQualityIndex = WifiQualityBox.SelectedIndex;
            }
        }

        private void MeteredQualityChanged(object sender, SelectionChangedEventArgs e)
        {
            if (!_loading && MeteredQualityBox.SelectedIndex >= 0)
            {
                AppServices.PlayPrefs.MobileQualityIndex = MeteredQualityBox.SelectedIndex;
            }
        }

        private void GaplessToggled(object sender, RoutedEventArgs e)
        {
            if (!_loading)
            {
                AppServices.PlayPrefs.GaplessEnabled = GaplessSwitch.IsOn;
            }
        }

        private void TranslationToggled(object sender, RoutedEventArgs e)
        {
            if (!_loading)
            {
                AppServices.PlayPrefs.LyricsTranslation = TranslationSwitch.IsOn;
                Player.PlayerHost.NotifyLyricsSettingsChanged();
            }
        }

        /// <summary>「非会员遇到 VIP 歌曲」：播放试听片段（默认）/ 直接跳过。引擎每次取链现读，立即生效。</summary>
        private void TrialModeChecked(object sender, RoutedEventArgs e)
        {
            if (_loading || !(sender is RadioButton radio) || !(radio.Tag is string tag))
            {
                return;
            }

            AppServices.PlayPrefs.VipTrialPlayback = tag == "play";
        }

        // ── 睡眠定时器（issue #38 的「定时播放」）────────────────────────────

        /// <summary>「自定义…」的下标（第 0 项是「关闭」，其后是预设分钟数）。</summary>
        private int SleepCustomIndex => SleepTimer.MinuteOptions.Count() + 1;

        /// <summary>第 0 项「关闭」、其后预设分钟数、末尾「自定义…」。</summary>
        private void FillSleepTimerOptions()
        {
            _loading = true;
            SleepTimerBox.Items.Clear();
            SleepTimerBox.Items.Add("关闭");
            foreach (var minutes in SleepTimer.MinuteOptions)
            {
                SleepTimerBox.Items.Add(minutes + " 分钟");
            }

            SleepTimerBox.Items.Add("自定义…");
            SyncSleepTimerSelection();
            _loading = false;
        }

        /// <summary>把下拉对齐到定时器当前状态（自定义时长落在「自定义…」上）。</summary>
        private void SyncSleepTimerSelection()
        {
            var wasLoading = _loading;
            _loading = true;
            if (!SleepTimer.IsActive)
            {
                SleepTimerBox.SelectedIndex = 0;
            }
            else
            {
                var preset = Array.IndexOf(SleepTimer.MinuteOptions, SleepTimer.Minutes);
                SleepTimerBox.SelectedIndex = preset >= 0 ? preset + 1 : SleepCustomIndex;
            }

            _loading = wasLoading;
        }

        private void SleepTimerChanged(object sender, SelectionChangedEventArgs e)
        {
            if (_loading)
            {
                return;
            }

            var index = SleepTimerBox.SelectedIndex;
            if (index <= 0)
            {
                SleepTimer.Cancel();
                UpdateSleepTimerStatus();
                return;
            }

            if (index == SleepCustomIndex)
            {
                _ = PickCustomSleepMinutesAsync();
                return;
            }

            StartSleepTimer(SleepTimer.MinuteOptions[index - 1]);
        }

        /// <summary>
        /// 「自定义…」：用 NumberBox 收一个 1–600 的分钟数。
        ///
        /// 为什么要有它：预设只有 15/30/45/60，睡前想听 20 分钟的播客、或者只想验一下到点行为，
        /// 都得等满 15 分钟。自定义时长同时也是这一条的验收手段（设 1 分钟即可）。
        /// </summary>
        private async System.Threading.Tasks.Task PickCustomSleepMinutesAsync()
        {
            var box = new NumberBox
            {
                Minimum = 1,
                Maximum = 600,
                SmallChange = 5,
                LargeChange = 30,
                SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact,
                Value = SleepTimer.IsActive ? SleepTimer.Minutes : 20,
                Header = "分钟"
            };

            var dialog = new ContentDialog
            {
                Title = "睡眠定时器",
                Content = box,
                PrimaryButtonText = "开始",
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Primary,

                // 兜底：Kanesumi 把 OverlayCornerRadius 归零（含各主题字典），这里再显式钉一次，
                // 免得哪天主题作用域又抢回去 —— Kanesumi 的直角不该靠"资源正好命中"来保证。
                CornerRadius = new CornerRadius(0)
            };

            var result = await dialog.ShowAsync();
            if (result != ContentDialogResult.Primary)
            {
                // 取消：下拉必须回到实际状态，不能停在一个没生效的选项上。
                SyncSleepTimerSelection();
                return;
            }

            var minutes = (int)Math.Round(double.IsNaN(box.Value) ? 20 : box.Value);
            StartSleepTimer(Math.Max(1, Math.Min(600, minutes)));
        }

        private void StartSleepTimer(int minutes)
        {
            SleepTimer.Start(minutes);
            AppShell.Notice("睡眠定时器：" + minutes + " 分钟后暂停");
            SyncSleepTimerSelection();
            UpdateSleepTimerStatus();
        }

        private void UpdateSleepTimerStatus()
        {
            if (!SleepTimer.IsActive)
            {
                SleepTimerStatus.Visibility = Visibility.Collapsed;
                SyncSleepTimerSelection();
                return;
            }

            SleepTimerStatus.Text = "剩余 " + SleepTimer.FormatRemaining(SleepTimer.Remaining) + " 后自动暂停";
            SleepTimerStatus.Visibility = Visibility.Visible;
        }

        // ── 音效 ──────────────────────────────────────────────────────────────

        private void UpdateEqualizerSummary()
        {
            if (!PlaybackHost.Engine.EqualizerAvailable)
            {
                EqualizerSummary.Text = "当前系统不支持挂载音效，均衡器不可用";
                return;
            }

            var state = AppServices.Equalizer.LoadState();
            EqualizerSummary.Text = state.Enabled
                ? "已开启 · " + (EqualizerPage.DescribePreset(state) ?? "自定义")
                : "已关闭";
        }

        private void EqualizerClick(object sender, RoutedEventArgs e) => Frame.Navigate(typeof(EqualizerPage));

        // ── 外观 ──────────────────────────────────────────────────────────────

        private void ThemeChecked(object sender, RoutedEventArgs e)
        {
            if (_loading || !(sender is RadioButton radio) || !(radio.Tag is string tag))
            {
                return;
            }

            if (Enum.TryParse<AppThemeMode>(tag, out var mode) && mode != AppTheme.Mode)
            {
                AppTheme.Set(mode);
            }
        }

        private async void OpenColorSettingsClick(object sender, RoutedEventArgs e) =>
            await Launcher.LaunchUriAsync(new Uri("ms-settings:colors"));

        // ── 更新 ──────────────────────────────────────────────────────────────

        private async void CheckUpdateClick(object sender, RoutedEventArgs e)
        {
            CheckUpdateButton.IsEnabled = false;
            UpdateStatusText.Text = "正在检查更新…";
            try
            {
                var info = await Ncrust.Update.UpdateService.CheckAsync(force: true);
                if (info == null)
                {
                    UpdateStatusText.Text = "已是最新版本（" + Ncrust.Update.UpdateService.CurrentVersion + "）";
                    return;
                }

                UpdateStatusText.Text = "发现新版本 " + info.Version;
                var dialog = new ContentDialog
                {
                    Title = "发现新版本",
                    Content = "当前 " + Ncrust.Update.UpdateService.CurrentVersion + "，最新 " + info.Version +
                              "。是否下载并安装？（会交由系统的 App Installer 完成）",
                    PrimaryButtonText = "下载并安装",
                    CloseButtonText = "以后再说",
                    DefaultButton = ContentDialogButton.Primary,
                };

                if (await dialog.ShowAsync() != ContentDialogResult.Primary)
                {
                    return;
                }

                UpdateStatusText.Text = "正在下载更新…";
                var launched = await Ncrust.Update.UpdateService.DownloadAndLaunchAsync(info);
                UpdateStatusText.Text = launched
                    ? "已交给 App Installer，按提示完成即可"
                    : "下载失败，请到 GitHub Releases 手动下载";
            }
            catch (Exception ex)
            {
                App.WriteCrashLog(ex);
                UpdateStatusText.Text = "检查更新失败";
            }
            finally
            {
                CheckUpdateButton.IsEnabled = true;
            }
        }

        // ── 存储与缓存 ────────────────────────────────────────────────────────

        private async Task UpdateCacheSizeAsync()
        {
            var bytes = await Task.Run(() => CacheFolders().Sum(FolderSize) + FileSize(LyricsCacheFile()));
            CacheSizeText.Text = "缓存占用 " + FormatBytes(bytes);
        }

        private async void ClearCacheClick(object sender, RoutedEventArgs e)
        {
            var dialog = new ContentDialog
            {
                Title = "清除缓存",
                Content = "确定清除全部缓存？",
                PrimaryButtonText = "清除",
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Close,
            };

            if (await dialog.ShowAsync() != ContentDialogResult.Primary)
            {
                return;
            }

            ClearCacheButton.IsEnabled = false;
            AppServices.Cache.ClearAll();
            await AppServices.Lyrics.ClearAsync();
            await Task.Run(() =>
            {
                foreach (var folder in CacheFolders())
                {
                    ClearFolder(folder);
                }
            });

            await UpdateCacheSizeAsync();
            CacheSizeText.Text += " · 缓存已清除";
            ClearCacheButton.IsEnabled = true;
        }

        /// <summary>
        /// 可清理的缓存目录：LocalCache、Temp，以及应用自己的 WinINet 缓存（BitmapImage 下载的封面在这里）。
        /// 不含 LocalState（登录 WebView2 数据、音乐库、播放队列都在那里）。
        /// </summary>
        private static string[] CacheFolders()
        {
            var data = ApplicationData.Current;
            var package = Directory.GetParent(data.LocalFolder.Path)?.FullName;
            return new[]
            {
                data.LocalCacheFolder.Path,
                data.TemporaryFolder.Path,
                package == null ? null : Path.Combine(package, "AC", "INetCache"),
            }.Where(p => p != null).ToArray();
        }

        private static string LyricsCacheFile() => Path.Combine(ApplicationData.Current.LocalFolder.Path, "lyrics_cache.json");

        private static long FolderSize(string path)
        {
            try
            {
                return Directory.Exists(path)
                    ? new DirectoryInfo(path).EnumerateFiles("*", SearchOption.AllDirectories).Sum(f => SafeLength(f))
                    : 0;
            }
            catch
            {
                return 0; // 没有权限枚举的目录按 0 计。
            }
        }

        private static long SafeLength(FileInfo file)
        {
            try
            {
                return file.Length;
            }
            catch
            {
                return 0;
            }
        }

        private static long FileSize(string path)
        {
            try
            {
                return File.Exists(path) ? new FileInfo(path).Length : 0;
            }
            catch
            {
                return 0;
            }
        }

        private static void ClearFolder(string path)
        {
            try
            {
                if (!Directory.Exists(path))
                {
                    return;
                }

                foreach (var file in new DirectoryInfo(path).EnumerateFiles("*", SearchOption.AllDirectories))
                {
                    try
                    {
                        file.Delete();
                    }
                    catch
                    {
                        // 正被占用的文件跳过（例如正在显示的封面）。
                    }
                }
            }
            catch
            {
            }
        }

        // ── 格式化 ────────────────────────────────────────────────────────────

        private static int Clamp(int index) => Math.Max(0, Math.Min(QualityOptions.Length - 1, index));

        private static string FormatVersion(PackageVersion v) =>
            string.Format(CultureInfo.InvariantCulture, "{0}.{1}.{2}", v.Major, v.Minor, v.Build);

        /// <summary>与 Android formatCacheBytes 同样的分档：B / KB / MB / GB。</summary>
        private static string FormatBytes(long bytes)
        {
            if (bytes < 1024)
            {
                return bytes.ToString(CultureInfo.InvariantCulture) + " B";
            }

            double value = bytes;
            string[] units = { "KB", "MB", "GB" };
            var unit = -1;
            while (value >= 1024 && unit < units.Length - 1)
            {
                value /= 1024;
                unit++;
            }

            return value.ToString("0.#", CultureInfo.InvariantCulture) + " " + units[unit];
        }
    }
}
