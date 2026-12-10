using System;
using System.Collections.Generic;
using Ncrust.Core.Net;
using Xunit;

namespace Ncrust.Core.Tests;

/// <summary>
/// 响应侧 <c>Set-Cookie</c> 的合并（GitHub #45「每隔几天自动退出登录」的 Windows 端口）。
/// 规则与 Android <c>CookieJarStoreTest</c> 同口径：主域白名单、同名后到者胜、三种删除写法、
/// 无变化返回 null、未登录时不落盘设备 cookie。
/// </summary>
public class CookieJarStoreTests
{
    private const string LoginCookie = "MUSIC_U=old; __csrf=abc; NMTID=dev";

    [Fact]
    public void RotatesMusicU_AndKeepsOtherKeys()
    {
        var merged = CookieJarStore.Merge(
            LoginCookie,
            "interface.music.163.com",
            new[] { "MUSIC_U=new; Path=/; HttpOnly" });

        Assert.NotNull(merged);
        Assert.Contains("MUSIC_U=new", merged!);
        Assert.Contains("__csrf=abc", merged!);
        Assert.Contains("NMTID=dev", merged!);
        Assert.DoesNotContain("MUSIC_U=old", merged!);
    }

    [Fact]
    public void IgnoresUnknownHost()
    {
        var merged = CookieJarStore.Merge(
            LoginCookie,
            "ac.dun.163yun.com",
            new[] { "MUSIC_U=attacker" });

        Assert.Null(merged);
    }

    [Fact]
    public void IgnoresCookieWhoseDomainIsOutsideLoginDomain()
    {
        var merged = CookieJarStore.Merge(
            LoginCookie,
            "music.163.com",
            new[] { "MUSIC_U=evil; Domain=example.com" });

        Assert.Null(merged);
    }

    [Fact]
    public void AcceptsSubdomainAndParentDomain()
    {
        Assert.True(CookieJarStore.IsAllowedHost("music.163.com"));
        Assert.True(CookieJarStore.IsAllowedHost("interface3.music.163.com"));
        Assert.True(CookieJarStore.IsAllowedHost("clientlog.music.163.com."));
        Assert.False(CookieJarStore.IsAllowedHost("music.163.com.evil.test"));
        Assert.False(CookieJarStore.IsAllowedHost(null));
    }

    [Fact]
    public void SameValue_ReturnsNull()
    {
        var merged = CookieJarStore.Merge(
            LoginCookie,
            "music.163.com",
            new[] { "MUSIC_U=old" });

        Assert.Null(merged);
    }

    [Fact]
    public void EmptyValue_DeletesKey()
    {
        var merged = CookieJarStore.Merge(
            LoginCookie,
            "music.163.com",
            new[] { "MUSIC_U=" });

        Assert.NotNull(merged);
        Assert.False(CookieJarStore.HasLoginCredential(merged));
        Assert.DoesNotContain("MUSIC_U", merged!);
    }

    [Fact]
    public void MaxAgeZero_DeletesKey()
    {
        var merged = CookieJarStore.Merge(
            LoginCookie,
            "music.163.com",
            new[] { "MUSIC_U=whatever; Max-Age=0" });

        Assert.NotNull(merged);
        Assert.DoesNotContain("MUSIC_U", merged!);
    }

    [Fact]
    public void ExpiredExpires_DeletesKey()
    {
        var now = new DateTimeOffset(2026, 12, 10, 0, 0, 0, TimeSpan.Zero);

        var merged = CookieJarStore.Merge(
            LoginCookie,
            "music.163.com",
            new[] { "MUSIC_U=x; Expires=Thu, 01 Jan 1970 00:00:00 GMT" },
            now);

        Assert.NotNull(merged);
        Assert.DoesNotContain("MUSIC_U", merged!);
    }

    [Fact]
    public void FutureExpires_IsNotDeletion()
    {
        var now = new DateTimeOffset(2026, 12, 10, 0, 0, 0, TimeSpan.Zero);

        var merged = CookieJarStore.Merge(
            LoginCookie,
            "music.163.com",
            new[] { "MUSIC_U=fresh; Expires=Thu, 01 Jan 2037 00:00:00 GMT" },
            now);

        Assert.NotNull(merged);
        Assert.Contains("MUSIC_U=fresh", merged!);
    }

    [Fact]
    public void DeletionOfMissingKey_IsNotAChange()
    {
        var merged = CookieJarStore.Merge(
            LoginCookie,
            "music.163.com",
            new[] { "NOT_THERE=" });

        Assert.Null(merged);
    }

    [Fact]
    public void PersistsOnlyWhenLoginCredentialInvolved()
    {
        // 未登录时服务端下发的设备 cookie 不能写进登录态，否则界面会误判「已登录」。
        Assert.False(CookieJarStore.ShouldPersist(null, "NMTID=dev"));
        Assert.False(CookieJarStore.ShouldPersist(null, "NMTID=dev; _ntes_nuid=x"));
        Assert.True(CookieJarStore.ShouldPersist(null, "MUSIC_U=new"));
    }

    [Fact]
    public void AlreadyLoggedIn_PersistsRotationAndDeletion()
    {
        var rotated = CookieJarStore.Merge(LoginCookie, "music.163.com", new[] { "NMTID=dev2" });
        Assert.NotNull(rotated);
        Assert.True(CookieJarStore.ShouldPersist(LoginCookie, rotated!));

        // 已登录时服务端删除 MUSIC_U 必须落盘，否则重启后旧值复活。
        var deleted = CookieJarStore.Merge(LoginCookie, "music.163.com", new[] { "MUSIC_U=" });
        Assert.NotNull(deleted);
        Assert.False(CookieJarStore.HasLoginCredential(deleted));
        Assert.True(CookieJarStore.ShouldPersist(LoginCookie, deleted!));
    }

    [Fact]
    public void SameLoginSession_ComparesMusicUOnly()
    {
        Assert.True(CookieJarStore.SameLoginSession("MUSIC_U=a; x=1", "x=2; MUSIC_U=a"));
        Assert.False(CookieJarStore.SameLoginSession("MUSIC_U=a", "MUSIC_U=b"));
        Assert.True(CookieJarStore.SameLoginSession(null, null));
        Assert.False(CookieJarStore.SameLoginSession("MUSIC_U=a", null));
        // 扫码用的 PC 身份 mock cookie 没有 MUSIC_U：不能与已登录会话互相覆盖。
        Assert.False(CookieJarStore.SameLoginSession("MUSIC_U=a", "os=pc; appver=1"));
    }

    [Fact]
    public void KeepsKeysTheResponseDidNotMention()
    {
        var merged = CookieJarStore.Merge(
            "a=1; b=2; c=3",
            "music.163.com",
            new[] { "b=20" });

        Assert.NotNull(merged);
        Assert.Contains("a=1", merged!);
        Assert.Contains("b=20", merged!);
        Assert.Contains("c=3", merged!);
    }

    [Fact]
    public void MalformedHeaderIsSkipped_WithoutLosingValidOnes()
    {
        var merged = CookieJarStore.Merge(
            LoginCookie,
            "music.163.com",
            new List<string> { "not-a-cookie", "MUSIC_U=new" });

        Assert.NotNull(merged);
        Assert.Contains("MUSIC_U=new", merged!);
    }

    [Fact]
    public void NoSetCookieHeaders_ReturnsNull()
    {
        Assert.Null(CookieJarStore.Merge(LoginCookie, "music.163.com", Array.Empty<string>()));
    }

    [Fact]
    public void KeyCount_DoesNotLeakNamesOrValues()
    {
        Assert.Equal(3, CookieJarStore.KeyCount(LoginCookie));
        Assert.Equal(0, CookieJarStore.KeyCount(null));
    }
}
