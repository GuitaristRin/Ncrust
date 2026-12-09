package com.takahashirinta.ncrust.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 响应侧 `Set-Cookie` 合并规则（issue #45 的根因修复）。
 *
 * 规则来源：`CookieJarStore` 的 KDoc —— 只认登录域、同名后到者胜、三种删除写法、
 * 未涉及的键与顺序原样保留、无变化返回 null（幂等）。这些断言同时也是
 * [RetrofitClient] 落盘策略的输入约定，改规则时先改这里。
 */
class CookieJarStoreTest {

    private val nowMs = 1_700_000_000_000L // 2023-11-14T22:13:20Z，固定「现在」便于断言 Expires
    private val musicHost = "music.163.com"
    private val interfaceHost = "interface.music.163.com"

    private fun merge(
        current: String?,
        host: String?,
        vararg headers: String,
    ): String? = CookieJarStore.merge(current, host, headers.toList(), nowMs)

    @Test
    fun `rotates music u and keeps untouched keys in order`() {
        val current = "MUSIC_U=old-session; __csrf=csrf-1; deviceId=device-1"
        val merged = merge(
            current,
            interfaceHost,
            "MUSIC_U=new-session; Path=/; Domain=.music.163.com; HttpOnly",
            "NMTID=nm-1; Max-Age=3600; Path=/",
        )
        assertEquals(
            "MUSIC_U=new-session; __csrf=csrf-1; deviceId=device-1; NMTID=nm-1",
            merged
        )
    }

    @Test
    fun `later set-cookie header wins over earlier one`() {
        val merged = merge(
            "MUSIC_U=old; __csrf=c",
            musicHost,
            "MUSIC_U=middle",
            "MUSIC_U=latest",
        )
        assertEquals("MUSIC_U=latest; __csrf=c", merged)
    }

    @Test
    fun `empty value deletes that key and keeps the others`() {
        val merged = merge(
            "MUSIC_U=u; __csrf=c; NMTID=n",
            musicHost,
            "__csrf=; Max-Age=0; Path=/",
        )
        assertEquals("MUSIC_U=u; NMTID=n", merged)
    }

    @Test
    fun `max-age zero deletes the key`() {
        val merged = merge(
            "MUSIC_U=u; __csrf=c",
            musicHost,
            "__csrf=whatever; Max-Age=0",
        )
        assertEquals("MUSIC_U=u", merged)
    }

    @Test
    fun `negative max-age deletes the key`() {
        val merged = merge(
            "MUSIC_U=u; __csrf=c",
            musicHost,
            "__csrf=x; max-age=-1",
        )
        assertEquals("MUSIC_U=u", merged)
    }

    @Test
    fun `expired expires attribute deletes the key`() {
        val merged = merge(
            "MUSIC_U=u; __csrf=c",
            musicHost,
            "__csrf=x; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
        )
        assertEquals("MUSIC_U=u", merged)
    }

    @Test
    fun `future expires attribute keeps the key`() {
        val merged = merge(
            "MUSIC_U=u; __csrf=c",
            musicHost,
            "__csrf=x; Expires=Fri, 01 Jan 2100 00:00:00 GMT",
        )
        assertEquals("MUSIC_U=u; __csrf=x", merged)
    }

    @Test
    fun `malformed expires attribute never throws and keeps the key`() {
        // 轮换解析跑在 OkHttp 拦截器里：畸形头必须被跳过，不能把正常响应变成异常。
        val merged = merge(
            "MUSIC_U=u; __csrf=c",
            musicHost,
            "__csrf=x; Expires=not-a-date",
            "__csrf2=y; Expires=",
        )
        assertEquals("MUSIC_U=u; __csrf=x; __csrf2=y", merged)
    }

    @Test
    fun `partially parseable expires date is treated as absent`() {
        // 半解析（后面还有垃圾字符）不能当成「过期」而误删键。
        val merged = merge(
            "MUSIC_U=u; __csrf=c",
            musicHost,
            "__csrf=x; Expires=Thu, 01 Jan 1970 00:00:00 GMT trailing",
        )
        assertEquals("MUSIC_U=u; __csrf=x", merged)
    }

    @Test
    fun `deleting a missing key is not a change`() {
        assertNull(merge("MUSIC_U=u", musicHost, "__csrf=; Max-Age=0"))
    }

    @Test
    fun `unchanged value is idempotent and returns null`() {
        val current = "MUSIC_U=u; __csrf=c"
        assertNull(merge(current, musicHost, "MUSIC_U=u; Path=/; Domain=.music.163.com"))
    }

    @Test
    fun `deleting everything returns empty string`() {
        assertEquals("", merge("MUSIC_U=u", musicHost, "MUSIC_U=; Max-Age=0"))
    }

    @Test
    fun `ignores unrelated hosts`() {
        assertNull(merge("MUSIC_U=u", "ac.dun.163yun.com", "MUSIC_U=stolen"))
        assertNull(merge("MUSIC_U=u", "music.163.com.evil.example", "MUSIC_U=stolen"))
        assertNull(merge("MUSIC_U=u", "evilmusic.163.com", "MUSIC_U=stolen"))
        assertNull(merge("MUSIC_U=u", "163.com", "MUSIC_U=stolen"))
        assertNull(merge("MUSIC_U=u", null, "MUSIC_U=stolen"))
        assertNull(merge("MUSIC_U=u", "   ", "MUSIC_U=stolen"))
    }

    @Test
    fun `ignores cookie whose domain attribute points outside the login domain`() {
        assertNull(
            merge(
                "MUSIC_U=u",
                musicHost,
                "MUSIC_U=stolen; Domain=.evil.example; Path=/",
            )
        )
    }

    @Test
    fun `accepts every login subdomain host`() {
        for (host in listOf(
            "music.163.com",
            "interface.music.163.com",
            "interface3.music.163.com",
            "interfacepc.music.163.com",
            "clientlog.music.163.com",
            "MUSIC.163.COM",
        )) {
            assertEquals(
                "host=$host 应被接受",
                "MUSIC_U=new",
                merge("MUSIC_U=old", host, "MUSIC_U=new"),
            )
        }
    }

    @Test
    fun `handles value containing equals sign`() {
        val merged = merge(
            "MUSIC_U=old",
            musicHost,
            "MUSIC_U=abc=def; Path=/",
        )
        assertEquals("MUSIC_U=abc=def", merged)
    }

    @Test
    fun `drop malformed set-cookie lines without dropping valid ones`() {
        val merged = merge(
            "MUSIC_U=old",
            musicHost,
            "this-is-not-a-pair",
            "=no-name",
            "MUSIC_U=new; Path=/",
        )
        assertEquals("MUSIC_U=new", merged)
    }

    @Test
    fun `merge into null cookie creates the keys`() {
        assertEquals(
            "MUSIC_U=u; __csrf=c",
            merge(null, musicHost, "MUSIC_U=u", "__csrf=c"),
        )
    }

    @Test
    fun `has login credential only for non-empty music u`() {
        assertTrue(CookieJarStore.hasLoginCredential("MUSIC_U=u; __csrf=c"))
        assertTrue(CookieJarStore.hasLoginCredential("__csrf=c; MUSIC_U=u"))
        assertFalse(CookieJarStore.hasLoginCredential("MUSIC_U=; __csrf=c"))
        assertFalse(CookieJarStore.hasLoginCredential("__csrf=c"))
        assertFalse(CookieJarStore.hasLoginCredential(""))
        assertFalse(CookieJarStore.hasLoginCredential(null))
    }

    @Test
    fun `same login session compares music u`() {
        assertTrue(CookieJarStore.sameLoginSession("MUSIC_U=u; a=1", "MUSIC_U=u; b=2"))
        assertFalse(CookieJarStore.sameLoginSession("MUSIC_U=old", "MUSIC_U=new"))
        // 未登录两侧都没有 MUSIC_U：视为同一（未登录）状态。
        assertTrue(CookieJarStore.sameLoginSession(null, ""))
        // 一边有登录凭证、一边没有（如扫码登录的 PC 身份 mock cookie）：不是同一会话。
        assertFalse(CookieJarStore.sameLoginSession("os=pc; appver=3.1", "MUSIC_U=u"))
        assertFalse(CookieJarStore.sameLoginSession("MUSIC_U=", "MUSIC_U=u"))
    }

    @Test
    fun `device cookies are not persisted while logged out`() {
        // 未登录时服务端下发的设备 cookie 不能落盘，否则 hasCookie() 会把 App 判成已登录。
        assertFalse(CookieJarStore.shouldPersist(null, "NMTID=nmt; _ntes_nuid=nu"))
        assertFalse(CookieJarStore.shouldPersist("", "NMTID=nmt"))
        // 登录响应里带上 MUSIC_U 才允许写。
        assertTrue(CookieJarStore.shouldPersist(null, "MUSIC_U=u; NMTID=nmt"))
        // 已登录时的轮换 / 删除都值得落盘（删除不生效的话重启后旧值会复活）。
        assertTrue(CookieJarStore.shouldPersist("MUSIC_U=old", "MUSIC_U=new; NMTID=nmt"))
        assertTrue(CookieJarStore.shouldPersist("MUSIC_U=old; NMTID=1", "NMTID=1"))
    }

    @Test
    fun `key count ignores malformed entries`() {
        assertEquals(2, CookieJarStore.keyCount("MUSIC_U=u; __csrf=c"))
        assertEquals(1, CookieJarStore.keyCount("MUSIC_U=a=b"))
        assertEquals(0, CookieJarStore.keyCount(""))
        assertEquals(0, CookieJarStore.keyCount(null))
    }
}
