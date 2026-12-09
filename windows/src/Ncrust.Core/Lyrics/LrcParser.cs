using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text.RegularExpressions;

namespace Ncrust.Core.Lyrics
{
    /// <summary>
    /// LRC 时间戳解析（对应 Android <c>LrcParser.kt</c>）。格式 <c>[MM:SS]</c>、
    /// <c>[MM:SS.mm]</c> 或 <c>[MM:SS.mmm]</c>；两位毫秒按十毫秒解释，省略毫秒按 0ms。
    /// 行首连续的每一个时间戳各生成一行歌词（<c>[00:01.00][00:02.00]word</c> 拆成
    /// 1000ms / 2000ms 两行），行中间或末尾出现的 <c>[..]</c> 属于正文。
    /// 输出按时间升序、稳定。
    /// </summary>
    public static class LrcParser
    {
        private static readonly Regex Timestamp =
            new Regex(@"\[([0-9]{2}):([0-9]{2})(?:\.([0-9]{2,3}))?\]", RegexOptions.CultureInvariant);

        public static IReadOnlyList<LrcLine> Parse(string? lrcText)
        {
            var lines = new List<LrcLine>();
            if (string.IsNullOrEmpty(lrcText))
            {
                return lines;
            }

            foreach (var raw in lrcText!.Split('\n'))
            {
                var line = raw.Trim();
                if (line.Length == 0)
                {
                    continue;
                }

                var times = new List<long>();
                var index = 0;
                while (true)
                {
                    var match = Timestamp.Match(line, index);
                    if (!match.Success || match.Index != index)
                    {
                        break;
                    }

                    times.Add(ToTimeMs(match));
                    index = match.Index + match.Length;
                }

                if (times.Count == 0)
                {
                    continue;
                }

                var text = line.Substring(index).Trim();
                if (text.Length == 0)
                {
                    continue;
                }

                foreach (var timeMs in times)
                {
                    lines.Add(new LrcLine { TimeMs = timeMs, Text = text });
                }
            }

            // OrderBy 是稳定排序，保持同一时间戳的原有顺序。
            return lines.OrderBy(line => line.TimeMs).ToList();
        }

        private static long ToTimeMs(Match match)
        {
            var millisecondsText = match.Groups[3].Value;
            long milliseconds = 0;
            if (millisecondsText.Length > 0)
            {
                milliseconds = long.Parse(millisecondsText, CultureInfo.InvariantCulture);
                if (millisecondsText.Length == 2)
                {
                    milliseconds *= 10;
                }
            }

            return long.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture) * 60000
                + long.Parse(match.Groups[2].Value, CultureInfo.InvariantCulture) * 1000
                + milliseconds;
        }
    }

    /// <summary>双语合并：译文按时间戳精确对齐原句。</summary>
    public static class LyricMerger
    {
        public static IReadOnlyList<LyricLine> Merge(
            IReadOnlyList<LrcLine> original,
            IReadOnlyList<LrcLine>? translation)
        {
            var translationByTime = new Dictionary<long, string>();
            if (translation != null)
            {
                foreach (var line in translation)
                {
                    translationByTime[line.TimeMs] = line.Text;
                }
            }

            var result = new List<LyricLine>(original.Count);
            foreach (var line in original)
            {
                result.Add(new LyricLine
                {
                    TimeMs = line.TimeMs,
                    Text = line.Text,
                    Translation = translationByTime.TryGetValue(line.TimeMs, out var text) ? text : string.Empty,
                });
            }

            return result;
        }
    }
}
