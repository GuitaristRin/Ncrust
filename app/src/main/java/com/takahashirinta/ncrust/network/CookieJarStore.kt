package com.takahashirinta.ncrust.network

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 响应侧 `Set-Cookie` 的解析与合并（纯逻辑，无 Android 依赖，JVM 单测直接跑）。
 *
 * 背景（GitHub #45「每隔几天自动退出登录」）：客户端登录时只保存一次 cookie，之后从不处理
 * 服务端响应里下发的 `Set-Cookie`。网易会轮换 `MUSIC_U`（以及设备 cookie），旧值最终失效，
 * 表现就是「过几天被踢下线，需要重新登录」。这里只负责「把一批 `Set-Cookie` 合并进当前
 * cookie 串」这一纯计算；落盘、更新内存与线程安全由 [RetrofitClient] 负责。
 *
 * 规则：
 *  - 只接受 `music.163.com` 及其子域（`interface.music.163.com`、`interface3`、`interfacepc`、
 *    `clientlog` …）的响应；`Set-Cookie` 里的 `Domain` 属性若指向登录域之外也整条忽略。
 *    易盾等风控域（`ac.dun.163yun.com`）的 cookie 不属于登录态，收进来只会污染请求头。
 *  - 同名键后到者胜；`Max-Age<=0`、已过期的 `Expires`、空值都表示**删除该键**。
 *  - 本次响应没提到的键原样保留，且保持原有顺序 —— 顺序稳定则合并结果稳定，不会每次响应都
 *    「看起来换了 cookie」（调用方是按 cookie 串判断「是否换了账号」的）。
 *  - [merge] 返回 null 表示没有变化（幂等）；返回空串表示所有键都被删掉了。
 */
object CookieJarStore {
    /** 登录会话主键：只有带非空 `MUSIC_U` 的 cookie 才算持有登录凭证。 */
    const val LOGIN_KEY = "MUSIC_U"

    private const val COOKIE_DOMAIN = "music.163.com"

    /** `Expires` 的三种历史格式（RFC 1123 / RFC 850 / asctime），浏览器都要认。 */
    private val HTTP_DATE_PATTERNS = listOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEEE, dd-MMM-yy HH:mm:ss zzz",
        "EEE MMM d HH:mm:ss yyyy",
    )

    /**
     * 响应 host 是否属于网易云登录域：`music.163.com` 本身或它的任意子域。
     * 子域白名单实质上覆盖了 `interface*.music.163.com`、`interfacepc.music.163.com`、
     * `clientlog.music.163.com` 等全部客户端通道。
     */
    fun isAllowedHost(host: String?): Boolean {
        val normalized = host?.trim()?.trimEnd('.')?.lowercase(Locale.US) ?: return false
        if (normalized.isEmpty()) return false
        return normalized == COOKIE_DOMAIN || normalized.endsWith(".$COOKIE_DOMAIN")
    }

    /**
     * 把一批 `Set-Cookie` 合并进 [currentCookie]。
     *
     * @param currentCookie 当前 cookie 串（可能为 null：未登录）。
     * @param host 响应 URL 的 host（拦截器里取 `response.request.url.host`）。
     * @param setCookieHeaders `Response.headers("Set-Cookie")`，保持响应里的先后顺序。
     * @param nowMs 判定 `Expires` 是否已过期的「现在」；参数化是为了单测能断言。
     * @return 合并后的 cookie 串；**null = 没有变化**（无关域 / 没有有效字段 / 同名同值）。
     */
    fun merge(
        currentCookie: String?,
        host: String?,
        setCookieHeaders: List<String>,
        nowMs: Long = System.currentTimeMillis(),
    ): String? {
        if (!isAllowedHost(host)) return null
        if (setCookieHeaders.isEmpty()) return null
        // 逐条防御：某条服务端头的格式超出预期时跳过它，绝不让整次响应的解析失败。
        val updates = setCookieHeaders.mapNotNull { header -> runCatching { parseOne(header, nowMs) }.getOrNull() }
        if (updates.isEmpty()) return null

        val merged = parseCookieMap(currentCookie)
        var changed = false
        for (update in updates) {
            if (update.deleted) {
                // 删除不存在的键不算变化，避免把「空值删除」当成本地改动反复落盘。
                if (merged.remove(update.name) != null) changed = true
            } else {
                val previous = merged.put(update.name, update.value)
                if (previous != update.value) changed = true
            }
        }
        if (!changed) return null
        return merged.entries.joinToString("; ") { (name, value) -> "$name=$value" }
    }

    /** cookie 串里是否带非空 [LOGIN_KEY]：只有它为真才算「已登录」，设备 cookie 不算。 */
    fun hasLoginCredential(cookie: String?): Boolean =
        parseCookieMap(cookie)[LOGIN_KEY]?.isNotEmpty() == true

    /**
     * 合并结果是否值得落盘 / 更新内存。
     *
     * 未登录时服务端也会下发设备 cookie（`NMTID`、`_ntes_nuid` …）。若把它们写进持久化的
     * 登录 cookie，`CookieManager.hasCookie` 就会把 App 判成「已登录」，界面与请求层全都错位。
     * 所以只有「本来就有会话凭证」或「本次下发里带上了 `MUSIC_U`」才落盘；已登录状态下
     * 服务端删除 `MUSIC_U` 也算值得落盘（删除必须生效，否则重启后旧值会复活）。
     */
    fun shouldPersist(currentCookie: String?, mergedCookie: String): Boolean =
        hasLoginCredential(currentCookie) || hasLoginCredential(mergedCookie)

    /**
     * 两个 cookie 串是否属于同一个登录会话（[LOGIN_KEY] 相同）。
     *
     * 用于判断「这份响应里的轮换字段能不能合并进当前 cookie」：请求用的是换账号前的旧绑定
     * 凭证、或扫码登录的 PC 身份 mock cookie（根本没有 `MUSIC_U`）时不能合并，否则旧值会覆盖
     * 新会话。两边都没有登录凭证（都未登录）视为同一状态。
     */
    fun sameLoginSession(left: String?, right: String?): Boolean {
        val leftMusicU = parseCookieMap(left)[LOGIN_KEY]?.takeIf { it.isNotEmpty() }
        val rightMusicU = parseCookieMap(right)[LOGIN_KEY]?.takeIf { it.isNotEmpty() }
        return leftMusicU == rightMusicU
    }

    /** 键数量。日志里只记这个，绝不记 cookie 的名字或值。 */
    fun keyCount(cookie: String?): Int = parseCookieMap(cookie).size

    /** 单条 `Set-Cookie` 的合并意图：[deleted] 为 true 时删除同名键。 */
    private data class Update(val name: String, val value: String, val deleted: Boolean)

    /** 解析一条 `Set-Cookie`：`name=value; Attr=...; …`。 */
    private fun parseOne(header: String, nowMs: Long): Update? {
        val segments = header.split(';')
        val pair = splitPair(segments.firstOrNull().orEmpty()) ?: return null
        val attributes = LinkedHashMap<String, String>()
        for (index in 1 until segments.size) {
            val segment = segments[index].trim()
            if (segment.isEmpty()) continue
            val separator = segment.indexOf('=')
            if (separator <= 0) {
                // `Secure` / `HttpOnly` 这类无值属性：记下名字即可（当前只用 Domain）。
                attributes[segment.lowercase(Locale.US)] = ""
            } else {
                attributes[segment.substring(0, separator).trim().lowercase(Locale.US)] =
                    segment.substring(separator + 1).trim()
            }
        }
        // Domain 指向登录域之外 → 整条忽略（host 已经先过了一遍允许域名）。
        attributes["domain"]?.takeIf { it.isNotEmpty() }?.let { domain ->
            if (!isAllowedHost(domain)) return null
        }
        return Update(pair.first, pair.second, isDeletion(pair.second, attributes, nowMs))
    }

    /** `Set-Cookie` 的三种删除写法：空值、`Max-Age<=0`、过期的 `Expires`。 */
    private fun isDeletion(value: String, attributes: Map<String, String>, nowMs: Long): Boolean {
        if (value.isEmpty()) return true
        val maxAge = attributes["max-age"]?.trim()?.toLongOrNull()
        if (maxAge != null) return maxAge <= 0
        val expiresAt = attributes["expires"]?.let { parseHttpDate(it) }
        return expiresAt != null && expiresAt <= nowMs
    }

    private fun parseHttpDate(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        for (pattern in HTTP_DATE_PATTERNS) {
            // SimpleDateFormat 非线程安全：每次新建（轮换路径只带 Expires 时才走到，开销可忽略）。
            val format = SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
                isLenient = false
            }
            val parsed = runCatching {
                val position = ParsePosition(0)
                format.parse(text, position)?.takeIf { position.index == text.length }
            }.getOrNull() ?: continue
            return parsed.time
        }
        return null
    }

    /** `name=value`（值里允许出现 '='，只按第一个 '=' 切）。 */
    private fun splitPair(raw: String): Pair<String, String>? {
        val separator = raw.indexOf('=')
        if (separator <= 0) return null
        val name = raw.substring(0, separator).trim()
        if (name.isEmpty()) return null
        return name to raw.substring(separator + 1).trim()
    }

    /** cookie 串 → 有序键值表（同名后者覆盖前者，顺序按首次出现）。 */
    private fun parseCookieMap(cookie: String?): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        cookie?.split(';')?.forEach { part ->
            splitPair(part.trim())?.let { (name, value) -> map[name] = value }
        }
        return map
    }
}
