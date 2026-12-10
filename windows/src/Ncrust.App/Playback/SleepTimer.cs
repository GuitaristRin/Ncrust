using System;
using System.Globalization;
using Ncrust.Shell;
using Windows.UI.Xaml;

namespace Ncrust.Playback
{
    /// <summary>
    /// 睡眠定时器 / 定时停止播放（issue #38 的「定时播放」部分，对齐 Android
    /// <c>player/SleepTimer.kt</c>）。
    ///
    /// 为什么是静态单例而不是设置页的字段：倒计时要在离开设置页、切歌、来回导航之后继续走，
    /// 到点直接暂停播放；页面卸载不能把它带走。进程退出即失效 —— 与 Android 同口径
    /// （进程都不在了，播放也停了）。
    ///
    /// 计时用墙钟差（<see cref="DateTimeOffset.Now"/>）：桌面端没有 Android 那种
    /// <c>elapsedRealtime</c>，也不做长时间休眠的补偿；系统休眠回来时若已过点，
    /// 下一次 Tick 会立刻按「到点」处理。
    /// </summary>
    internal static class SleepTimer
    {
        /// <summary>可选时长（分钟），与 Android <c>SleepTimer.minuteOptions</c> 一致。</summary>
        public static readonly int[] MinuteOptions = { 15, 30, 45, 60 };

        private static DispatcherTimer _timer;
        private static DateTimeOffset _deadline;

        /// <summary>剩余时间每秒刷新一次（设置页据此更新文案）。</summary>
        public static event Action Tick;

        /// <summary>到点且已暂停播放之后触发。</summary>
        public static event Action Finished;

        public static bool IsActive => _timer != null;

        /// <summary>当前设定的分钟数；未启用时为 0。</summary>
        public static int Minutes { get; private set; }

        /// <summary>剩余时间；未启用时为 <see cref="TimeSpan.Zero"/>。</summary>
        public static TimeSpan Remaining
        {
            get
            {
                if (_timer == null)
                {
                    return TimeSpan.Zero;
                }

                var left = _deadline - DateTimeOffset.Now;
                return left > TimeSpan.Zero ? left : TimeSpan.Zero;
            }
        }

        /// <summary>启动（或替换）定时器。<paramref name="minutes"/> &lt;= 0 视为取消。</summary>
        public static void Start(int minutes)
        {
            Cancel();
            if (minutes <= 0)
            {
                return;
            }

            Minutes = minutes;
            _deadline = DateTimeOffset.Now.AddMinutes(minutes);
            _timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
            _timer.Tick += OnTick;
            _timer.Start();
        }

        public static void Cancel()
        {
            if (_timer != null)
            {
                _timer.Stop();
                _timer.Tick -= OnTick;
                _timer = null;
            }

            Minutes = 0;
            _deadline = default(DateTimeOffset);
        }

        private static void OnTick(object sender, object e)
        {
            if (_timer == null)
            {
                return;
            }

            if (Remaining > TimeSpan.Zero)
            {
                Tick?.Invoke();
                return;
            }

            // 到点：先停表再暂停。先暂停的话，暂停过程中抛出的异常会让定时器继续每秒重试。
            Cancel();
            App.Trace($"sleep timer fired: pausing, playing={PlaybackHost.Engine.IsPlaying}");
            try
            {
                PlaybackHost.Engine.Pause();
            }
            catch (Exception ex)
            {
                // 定时器回调里的异常会带崩进程；暂停失败只记录，界面按「已结束」继续。
                App.WriteCrashLog(ex);
            }

            AppShell.Notice("睡眠定时器到点，已暂停播放");
            Finished?.Invoke();
            Tick?.Invoke();
        }

        /// <summary>剩余时间文案：<c>MM:SS</c>，超过一小时按总分钟数显示（如 <c>75:00</c>）。</summary>
        public static string FormatRemaining(TimeSpan left)
        {
            var totalSeconds = (long)Math.Ceiling(Math.Max(0, left.TotalSeconds));
            return string.Format(
                CultureInfo.InvariantCulture,
                "{0:00}:{1:00}",
                totalSeconds / 60,
                totalSeconds % 60);
        }
    }
}
