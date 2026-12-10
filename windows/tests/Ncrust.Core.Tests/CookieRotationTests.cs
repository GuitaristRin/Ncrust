using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Ncrust.Core.Net;
using Xunit;

namespace Ncrust.Core.Tests
{
    /// <summary>
    /// 响应侧 cookie 轮换的落点（GitHub #45）。合并规则本身由 <see cref="CookieJarStoreTests"/> 覆盖，
    /// 这里钉的是 <see cref="NcmHttp"/> 这一层：什么时候接受轮换、什么时候必须丢弃。
    ///
    /// 两条判据都是「客户端自己造成掉登录」的现场：
    ///  - 跨会话的轮换（请求发出后用户重新登录了）如果被合并进来，就是把已经作废的 MUSIC_U 写回去，
    ///    下一次请求服务端回 301；
    ///  - 未登录时服务端下发的设备 cookie 如果落盘，界面会把「未登录」当成「已登录」。
    /// </summary>
    public class CookieRotationTests
    {
        private static HttpResponseMessage Ok() => new HttpResponseMessage(HttpStatusCode.OK)
        {
            Content = new StringContent("{\"code\":200}", Encoding.UTF8, "application/json"),
        };

        /// <summary>记录请求带的 Cookie，并允许在返回响应前改动 <see cref="NcmHttp.Cookie"/>（模拟并发登录）。</summary>
        private sealed class Handler : HttpMessageHandler
        {
            private readonly Func<HttpRequestMessage, HttpResponseMessage> _respond;

            public Handler(Func<HttpRequestMessage, HttpResponseMessage> respond) => _respond = respond;

            public string? LastCookie { get; private set; }

            protected override Task<HttpResponseMessage> SendAsync(
                HttpRequestMessage request, CancellationToken cancellationToken)
            {
                LastCookie = request.Headers.TryGetValues("Cookie", out var values)
                    ? values.FirstOrDefault()
                    : null;
                var response = _respond(request);
                // 让 CaptureCookieRotation 能取到 host（自定义 handler 不会自动补这一层）。
                response.RequestMessage = request;
                return Task.FromResult(response);
            }
        }

        private static HttpResponseMessage WithSetCookie(params string[] setCookies)
        {
            var response = Ok();
            foreach (var cookie in setCookies)
            {
                response.Headers.TryAddWithoutValidation("Set-Cookie", cookie);
            }

            return response;
        }

        [Fact]
        public async Task Rotation_IsMergedIntoCurrentCookieAndAnnounced()
        {
            var handler = new Handler(_ => WithSetCookie("MUSIC_U=u2; Path=/"));
            using var http = new NcmHttp(handler);
            http.Cookie = "MUSIC_U=u1; __csrf=c";
            var rotated = new List<string>();
            http.CookieRotated += value => rotated.Add(value);

            using var response = await http.EapiPostAsync("/eapi/test");

            Assert.Equal("MUSIC_U=u2; __csrf=c", http.Cookie);
            Assert.Single(rotated);
            Assert.Contains("MUSIC_U=u2", rotated[0]);
        }

        [Fact]
        public async Task Rotation_FromAnotherLoginSession_IsDropped()
        {
            NcmHttp? requestTime = null;
            var handler = new Handler(_ =>
            {
                // 请求发出后用户重新登录了：这份还在飞行中的响应属于上一个会话。
                requestTime!.Cookie = "MUSIC_U=new; __csrf=c";
                return WithSetCookie("MUSIC_U=old-rotated; Path=/");
            });
            using var http = new NcmHttp(handler);
            requestTime = http;
            http.Cookie = "MUSIC_U=old; __csrf=c";
            var rotated = 0;
            http.CookieRotated += _ => rotated++;

            using var response = await http.EapiPostAsync("/eapi/test");

            Assert.Equal("MUSIC_U=new; __csrf=c", http.Cookie);
            Assert.True(rotated == 0, "旧会话的轮换不能覆盖新会话");
        }

        [Fact]
        public async Task DeviceCookie_WhenNotLoggedIn_IsNotPersisted()
        {
            var handler = new Handler(_ => WithSetCookie("NMTID=1; Path=/", "_ntes_nuid=abc; Path=/"));
            using var http = new NcmHttp(handler);
            var rotated = 0;
            http.CookieRotated += _ => rotated++;

            using var response = await http.EapiPostAsync("/eapi/test");

            Assert.Null(http.Cookie);
            Assert.True(rotated == 0, "未登录时的设备 cookie 落盘会让界面误判成已登录");
        }

        [Fact]
        public async Task MusicUDeletion_IsPersistedSoItCannotResurrect()
        {
            var handler = new Handler(_ => WithSetCookie("MUSIC_U=; Path=/; Max-Age=0"));
            using var http = new NcmHttp(handler);
            http.Cookie = "MUSIC_U=u1; __csrf=c";
            var rotated = new List<string>();
            http.CookieRotated += value => rotated.Add(value);

            using var response = await http.EapiPostAsync("/eapi/test");

            // 已登录状态下服务端删除 MUSIC_U 必须生效，否则重启后旧值会复活。
            Assert.Equal("__csrf=c", http.Cookie);
            Assert.Single(rotated);
        }

        [Fact]
        public async Task NoSetCookie_LeavesCookieAndAnnouncesNothing()
        {
            var handler = new Handler(_ => Ok());
            using var http = new NcmHttp(handler);
            http.Cookie = "MUSIC_U=u1";
            var rotated = 0;
            http.CookieRotated += _ => rotated++;

            using var response = await http.EapiPostAsync("/eapi/test");

            Assert.Equal("MUSIC_U=u1", http.Cookie);
            Assert.Equal(0, rotated);
        }
    }
}
