using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;

namespace Ncrust.Core.Net
{
    /// <summary>
    /// 响应侧 <c>Set-Cookie</c> 的解析与合并（纯逻辑，无平台依赖，dotnet test 直接跑）。
    ///
    /// 背景（GitHub #45「每隔几天自动退出登录」）：客户端登录时只保存一次 cookie，之后从不处理
    /// 服务端响应里下发的 <c>Set-Cookie</c>。网易会轮换 <c>MUSIC_U</c>（以及设备 cookie），旧值最终失效，
    /// 表现就是「过几天被踢下线，需要重新登录」。这里只负责「把一批 <c>Set-Cookie</c> 合并进当前
    /// cookie 串」这一纯计算；落盘、更新内存与线程安全由 <see cref="NcmHttp"/> 负责。
    ///
    /// 规则（与 Android <c>app/…/network/CookieJarStore.kt</c> 同口径，改动请两端一起改）：
    ///  - 只接受 <c>music.163.com</c> 及其子域（<c>interface.music.163.com</c>、<c>interface3</c>、
    ///    <c>interfacepc</c>、<c>clientlog</c> …）的响应；<c>Set-Cookie</c> 里的 <c>Domain</c>
    ///    属性若指向登录域之外也整条忽略。易盾等风控域（<c>ac.dun.163yun.com</c>）的 cookie
    ///    不属于登录态，收进来只会污染请求头。
    ///  - 同名键后到者胜；<c>Max-Age&lt;=0</c>、已过期的 <c>Expires</c>、空值都表示**删除该键**。
    ///  - 本次响应没提到的键原样保留，且保持原有顺序 —— 顺序稳定则合并结果稳定，不会每次响应都
    ///    「看起来换了 cookie」（调用方是按 cookie 串判断「是否换了账号」的）。
    ///  - <see cref="Merge"/> 返回 null 表示没有变化（幂等）；返回空串表示所有键都被删掉了。
    /// </summary>
    public static class CookieJarStore
    {
        /// <summary>登录会话主键：只有带非空 <c>MUSIC_U</c> 的 cookie 才算持有登录凭证。</summary>
        public const string LoginKey = "MUSIC_U";

        private const string CookieDomain = "music.163.com";

        /// <summary><c>Expires</c> 的三种历史格式（RFC 1123 / RFC 850 / asctime），浏览器都要认。</summary>
        private static readonly string[] HttpDatePatterns =
        {
            "ddd, dd MMM yyyy HH:mm:ss 'GMT'",
            "ddd, dd MMM yyyy HH:mm:ss zzz",
            "dddd, dd-MMM-yy HH:mm:ss 'GMT'",
            "ddd MMM d HH:mm:ss yyyy",
        };

        /// <summary>
        /// 响应 host 是否属于网易云登录域：<c>music.163.com</c> 本身或它的任意子域。
        /// 子域白名单实质上覆盖了 <c>interface*.music.163.com</c>、<c>interfacepc.music.163.com</c>、
        /// <c>clientlog.music.163.com</c> 等全部客户端通道。
        /// </summary>
        public static bool IsAllowedHost(string? host)
        {
            if (string.IsNullOrWhiteSpace(host))
            {
                return false;
            }

            var normalized = host!.Trim().TrimEnd('.').ToLowerInvariant();
            return normalized == CookieDomain || normalized.EndsWith("." + CookieDomain, StringComparison.Ordinal);
        }

        /// <summary>
        /// 把一批 <c>Set-Cookie</c> 合并进 <paramref name="currentCookie"/>。
        /// </summary>
        /// <param name="currentCookie">当前 cookie 串（可能为 null：未登录）。</param>
        /// <param name="host">响应 URL 的 host。</param>
        /// <param name="setCookieHeaders">响应里的 <c>Set-Cookie</c> 值，保持响应先后顺序。</param>
        /// <param name="now">判定 <c>Expires</c> 是否已过期的「现在」；参数化是为了单测能断言。</param>
        /// <returns>合并后的 cookie 串；<b>null = 没有变化</b>（无关域 / 没有有效字段 / 同名同值）。</returns>
        public static string? Merge(
            string? currentCookie,
            string? host,
            IEnumerable<string> setCookieHeaders,
            DateTimeOffset? now = null)
        {
            if (!IsAllowedHost(host))
            {
                return null;
            }

            var headers = setCookieHeaders?.ToList() ?? new List<string>();
            if (headers.Count == 0)
            {
                return null;
            }

            var reference = now ?? DateTimeOffset.UtcNow;

            // 逐条防御：某条服务端头的格式超出预期时跳过它，绝不让整次响应的解析失败。
            var updates = new List<Update>(headers.Count);
            foreach (var header in headers)
            {
                Update? parsed;
                try
                {
                    parsed = ParseOne(header, reference);
                }
                catch
                {
                    parsed = null;
                }

                if (parsed != null)
                {
                    updates.Add(parsed);
                }
            }

            if (updates.Count == 0)
            {
                return null;
            }

            var merged = ParseCookieMap(currentCookie);
            var changed = false;
            foreach (var update in updates)
            {
                if (update.Deleted)
                {
                    // 删除不存在的键不算变化，避免把「空值删除」当成本地改动反复落盘。
                    if (merged.Remove(update.Name))
                    {
                        changed = true;
                    }
                }
                else
                {
                    if (!merged.TryGetValue(update.Name, out var previous) || previous != update.Value)
                    {
                        changed = true;
                    }

                    merged[update.Name] = update.Value;
                }
            }

            if (!changed)
            {
                return null;
            }

            return string.Join("; ", merged.Select(pair => pair.Key + "=" + pair.Value));
        }

        /// <summary>cookie 串里是否带非空 <see cref="LoginKey"/>：只有它为真才算「已登录」，设备 cookie 不算。</summary>
        public static bool HasLoginCredential(string? cookie)
        {
            var map = ParseCookieMap(cookie);
            return map.TryGetValue(LoginKey, out var value) && !string.IsNullOrEmpty(value);
        }

        /// <summary>
        /// 合并结果是否值得落盘 / 更新内存。
        ///
        /// 未登录时服务端也会下发设备 cookie（<c>NMTID</c>、<c>_ntes_nuid</c> …）。若把它们写进持久化的
        /// 登录 cookie，界面与请求层就会把「未登录」当成「已登录」。所以只有「本来就有会话凭证」或
        /// 「本次下发里带上了 <c>MUSIC_U</c>」才落盘；已登录状态下服务端删除 <c>MUSIC_U</c> 也算值得落盘
        /// （删除必须生效，否则重启后旧值会复活）。
        /// </summary>
        public static bool ShouldPersist(string? currentCookie, string mergedCookie) =>
            HasLoginCredential(currentCookie) || HasLoginCredential(mergedCookie);

        /// <summary>
        /// 两个 cookie 串是否属于同一个登录会话（<see cref="LoginKey"/> 相同）。
        ///
        /// 用于判断「这份响应里的轮换字段能不能合并进当前 cookie」：请求用的是换账号前的旧绑定凭证、
        /// 或扫码登录的 PC 身份 mock cookie（根本没有 <c>MUSIC_U</c>）时不能合并，否则旧值会覆盖新会话。
        /// 两边都没有登录凭证（都未登录）视为同一状态。
        /// </summary>
        public static bool SameLoginSession(string? left, string? right)
        {
            var leftMusicU = ParseCookieMap(left).TryGetValue(LoginKey, out var l) && !string.IsNullOrEmpty(l) ? l : null;
            var rightMusicU = ParseCookieMap(right).TryGetValue(LoginKey, out var r) && !string.IsNullOrEmpty(r) ? r : null;
            return leftMusicU == rightMusicU;
        }

        /// <summary>键数量。日志里只记这个，绝不记 cookie 的名字或值。</summary>
        public static int KeyCount(string? cookie) => ParseCookieMap(cookie).Count;

        /// <summary>单条 <c>Set-Cookie</c> 的合并意图：<see cref="Deleted"/> 为 true 时删除同名键。</summary>
        private sealed class Update
        {
            public Update(string name, string value, bool deleted)
            {
                Name = name;
                Value = value;
                Deleted = deleted;
            }

            public string Name { get; }

            public string Value { get; }

            public bool Deleted { get; }
        }

        /// <summary>解析一条 <c>Set-Cookie</c>：<c>name=value; Attr=...; …</c>。</summary>
        private static Update? ParseOne(string header, DateTimeOffset now)
        {
            if (string.IsNullOrWhiteSpace(header))
            {
                return null;
            }

            var segments = header.Split(';');
            var pair = SplitPair(segments[0]);
            if (pair == null)
            {
                return null;
            }

            var attributes = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            for (var i = 1; i < segments.Length; i++)
            {
                var segment = segments[i].Trim();
                if (segment.Length == 0)
                {
                    continue;
                }

                var separator = segment.IndexOf('=');
                if (separator <= 0)
                {
                    // Secure / HttpOnly 这类无值属性：记下名字即可（当前只用 Domain）。
                    attributes[segment] = string.Empty;
                }
                else
                {
                    attributes[segment.Substring(0, separator).Trim()] = segment.Substring(separator + 1).Trim();
                }
            }

            // Domain 指向登录域之外 → 整条忽略（host 已经先过了一遍允许域名）。
            if (attributes.TryGetValue("domain", out var domain) && !string.IsNullOrEmpty(domain) && !IsAllowedHost(domain))
            {
                return null;
            }

            return new Update(pair.Value.Key, pair.Value.Value, IsDeletion(pair.Value.Value, attributes, now));
        }

        /// <summary><c>Set-Cookie</c> 的三种删除写法：空值、<c>Max-Age&lt;=0</c>、过期的 <c>Expires</c>。</summary>
        private static bool IsDeletion(string value, Dictionary<string, string> attributes, DateTimeOffset now)
        {
            if (value.Length == 0)
            {
                return true;
            }

            if (attributes.TryGetValue("max-age", out var rawMaxAge) &&
                long.TryParse(rawMaxAge.Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out var maxAge))
            {
                return maxAge <= 0;
            }

            if (attributes.TryGetValue("expires", out var rawExpires))
            {
                var expiresAt = ParseHttpDate(rawExpires);
                return expiresAt != null && expiresAt.Value <= now;
            }

            return false;
        }

        private static DateTimeOffset? ParseHttpDate(string raw)
        {
            var text = raw?.Trim();
            if (string.IsNullOrEmpty(text))
            {
                return null;
            }

            foreach (var pattern in HttpDatePatterns)
            {
                if (DateTimeOffset.TryParseExact(
                        text,
                        pattern,
                        CultureInfo.InvariantCulture,
                        DateTimeStyles.AssumeUniversal | DateTimeStyles.AdjustToUniversal,
                        out var parsed))
                {
                    return parsed;
                }
            }

            return null;
        }

        /// <summary><c>name=value</c>（值里允许出现 '='，只按第一个 '=' 切）。</summary>
        private static KeyValuePair<string, string>? SplitPair(string raw)
        {
            var separator = raw.IndexOf('=');
            if (separator <= 0)
            {
                return null;
            }

            var name = raw.Substring(0, separator).Trim();
            if (name.Length == 0)
            {
                return null;
            }

            return new KeyValuePair<string, string>(name, raw.Substring(separator + 1).Trim());
        }

        /// <summary>cookie 串 → 有序键值表（同名后者覆盖前者，顺序按首次出现）。</summary>
        private static Dictionary<string, string> ParseCookieMap(string? cookie)
        {
            var map = new Dictionary<string, string>(StringComparer.Ordinal);
            if (string.IsNullOrEmpty(cookie))
            {
                return map;
            }

            foreach (var part in cookie!.Split(';'))
            {
                var pair = SplitPair(part.Trim());
                if (pair != null)
                {
                    map[pair.Value.Key] = pair.Value.Value;
                }
            }

            return map;
        }
    }
}
