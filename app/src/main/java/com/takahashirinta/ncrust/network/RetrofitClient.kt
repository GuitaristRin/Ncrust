package com.takahashirinta.ncrust.network

import android.content.Context
import android.util.Log
import com.takahashirinta.ncrust.BuildConfig
import com.takahashirinta.ncrust.auth.CookieManager
import com.takahashirinta.ncrust.auth.QrLoginProtocol
import com.takahashirinta.ncrust.network.crypto.EapiCrypto
import com.takahashirinta.ncrust.network.crypto.WeapiCrypto
import com.takahashirinta.ncrust.network.crypto.XeapiCrypto
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit

object RetrofitClient {
    private const val TAG = "RetrofitClient"
    private const val BASE_URL = "https://music.163.com"
    private const val INTERFACE_URL = "https://interface3.music.163.com"
    // eapi 客户端接口域：官方/参考实现全部 eapi 打到 interface.music.163.com（非 music.163.com）。
    // 读接口在 music 上宽松可通,但写操作(如 /eapi/radio/like)发错 host 会被判 -460 风险。
    private const val API_URL = "https://interface.music.163.com"
    // xeapi 业务域。官方 Android 9.x 的 /xeapi/... 固定打 interface3（spec/api/xeapi.md §3）。
    private const val XEAPI_URL = "https://interface3.music.163.com"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val IOS_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1"
    // 扫码登录的 eapi 只认 PC 客户端身份：host 用 interfacepc，UA 用桌面客户端（协议见
    // spec/api/endpoints.md「eapi · PC 客户端指纹」）。
    private const val INTERFACE_PC_URL = "https://interfacepc.music.163.com"
    private const val PC_UA = "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/3.1.29.205117"
    // 播放上报（听歌打卡）的日志域。旧通道 clientlogusf 回 200 但不入账，只有这里的
    // clientlog + eapi + os=osx 身份入账（依据 NeteaseCloudMusicApiEnhanced/api-enhanced#167，
    // 协议见 spec/api/endpoints.md 的「播放上报 / 听歌打卡」）。
    private const val CLIENT_LOG_URL = "https://clientlog.music.163.com"
    // os=osx 身份专用的 Mac Chrome UA：参考实现的 eapi 分支里 `cookie.os === 'osx'` 时才用它。
    private const val OSX_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    // xeapi 的 Android 身份：UA / x-appver / osver / 公钥请求 version 必须同源（XeapiIdentity）。
    // 历史上这里硬编码成「UA 9.5.61 + appver 9.1.65 + osver 16 + Android 12 机型」的自相矛盾组合，
    // 服务端会把收藏写入判成「当前环境异常，已取消喜欢」（524）。
    private val ANDROID_UA: String = XeapiIdentity.userAgent
    private const val XEAPI_OS = "android"
    private val XEAPI_OSVER: String = XeapiIdentity.osVersion
    private const val XEAPI_APPVER = XeapiIdentity.APP_VERSION
    private const val ANTI_CHEAT_URL = "https://ac.dun.163yun.com/v3/b?pn=YD00000558929251"
    private val FORM_CONTENT_TYPE = "application/x-www-form-urlencoded;charset=utf-8".toMediaType()

    /** 易盾响应形如 `null([200,<n>,"<token>"])`（xeapi.md §5）。 */
    private val ANTI_CHEAT_RE = Regex("""null\(\[(\d+),\d+,"([^"]+)"\]\)""")

    // 登录 cookie 的读写都要过这把锁：响应拦截器在 OkHttp 网络线程上合并轮换字段，
    // 登录 / 退出在 UI 线程上替换整个 cookie。读路径用 @Volatile 保证可见性。
    private val cookieLock = Any()
    @Volatile private var currentCookie: String? = null
    // 登录态代数，见 sessionEpoch()。轮换不改它，只有登录 / 退出才自增。
    @Volatile private var loginEpoch: Int = 0
    // 响应侧轮换要落盘：init 之后持有 applicationContext；未 init（预热 / 单测）时只改内存。
    @Volatile private var cookieContext: Context? = null

    fun init(context: Context) {
        val app = context.applicationContext
        cookieContext = app
        synchronized(cookieLock) { currentCookie = CookieManager.getCookie(app) }
        // deviceId / 公钥状态 / xeapi 会话；只读盘，不发网络（首次业务请求时才取公钥）。
        XeapiState.init(app)
    }

    fun updateCookie(cookie: String?) {
        synchronized(cookieLock) {
            currentCookie = cookie
            // 换登录态（登录 / 退出）才算「换账号」；响应侧轮换（applySetCookies）刻意不动这个计数。
            loginEpoch++
        }
        com.takahashirinta.ncrust.playlist.PlaylistManager.accountChanged()
        // 换登录态后旧的内存会话不再属于当前 cookie，清掉重取。
        XeapiState.clearSession()
    }

    fun getCookie(): String? = currentCookie

    /**
     * 登录态代数：只在**换账号**（登录 / 退出）时自增，`MUSIC_U` 轮换不增。
     *
     * 调用方在请求发出前记下它，回来后比对，就能分辨「旧账号的响应」与「同一个会话里的轮换」。
     * 以前这类判断用的是「整串 cookie 相等」——轮换会改串，于是把一次正常的凭证续期误判成
     * 换账号：歌单写入被中止并报 301，`SessionMonitor` 也漏掉真正该报的失效码（issue #45）。
     */
    fun sessionEpoch(): Int = loginEpoch

    private val plainClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // eapi / weapi / get / xeapi 都在这个客户端上手工拼 Cookie：这里只做响应侧
            // `Set-Cookie` 捕获（绝不动请求头，否则会覆盖扫码 PC 身份与设备字段）。
            .addInterceptor(SetCookieCaptureInterceptor())
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    // 收藏响应丢失属于待确认，底层连接重试也不能悄悄重放写入。
    private val xeapiWriteClient: OkHttpClient by lazy {
        plainClient.newBuilder().retryOnConnectionFailure(false)
            .followRedirects(false).followSslRedirects(false).build()
    }

    /**
     * 使用短超时获取写入必需的 token；取不到就保留待同步，不发送缺少 token 的收藏。
     */
    private val antiCheatClient: OkHttpClient by lazy {
        plainClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    val api: NcmApi by lazy {
        // BASIC 日志只在 debug 装：release 每次请求省一次 chain.proceed 拦截 + logcat 序列化。
        // 低端机上 CPU 敏感，能省则省。
        val client = OkHttpClient.Builder().apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.BASIC
                })
            }
            addInterceptor(ApiCookieInterceptor())
            connectTimeout(30, TimeUnit.SECONDS)
            readTimeout(30, TimeUnit.SECONDS)
        }.build()

        Retrofit.Builder()
            .baseUrl("$BASE_URL/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(NcmApi::class.java)
    }

    fun eapiPost(
        path: String,
        payload: Map<String, String>,
        useInterface: Boolean = false,
        // 显式指定本次请求的 cookie（扫码 803 后校验还没落盘的新会话）；null 表示用当前登录 cookie。
        cookieOverride: String? = null
    ): Response {
        val host = if (useInterface) INTERFACE_URL else API_URL
        val fullUrl = host + path
        val anyPayload = payload.mapValues { it.value as Any }
        val params = EapiCrypto.encryptParams(fullUrl, anyPayload)

        val requestBody = FormBody.Builder()
            .add("params", params)
            .build()

        val request = Request.Builder()
            .url(fullUrl)
            .post(requestBody)
            .header("User-Agent", UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", cookieOverride ?: currentCookie ?: "")
            .build()

        return plainClient.newCall(request).execute()
    }

    /**
     * eapi + **PC 客户端身份** POST（打 interfacepc）。扫码登录专用：host、PC UA、设备字段
     * （按 `encodeURIComponent` 同时作 Cookie）与业务里的 `type=3` 缺一都拿不到 unikey——
     * 老通道 weapi + `type=1` 现在直接回 `-462`（协议与依据见 `spec/api/endpoints.md`）。
     *
     * 请求头只有 UA 与 Cookie（参考实现没带 Referer）；设备字段与信封的构造在
     * [QrLoginProtocol] 里，是纯函数、有单测。
     *
     * @param path `/api/…` 形态，内部改写成 `/eapi/…`。
     * @param fields 业务字段，值必须给原生类型（`type` 是数值）。
     */
    fun eapiPostPc(path: String, fields: Map<String, Any>): Response {
        val header = QrLoginProtocol.pcHeader(
            deviceId = deviceId(),
            nowMs = System.currentTimeMillis(),
            requestSuffix = (0..999).random()
        )
        return eapiPostWithIdentity(INTERFACE_PC_URL, PC_UA, path, fields, header)
    }

    /**
     * eapi + **os=osx 身份** POST（打 clientlog 日志域）。播放上报专用：听歌打卡只有
     * 「clientlog + eapi + os=osx」这个组合入账，android / iphone / pc 身份的同名请求会被丢弃
     * （依据 NeteaseCloudMusicApiEnhanced/api-enhanced#167，协议见 `spec/api/endpoints.md`）。
     *
     * 请求头只有 UA 与 Cookie（参考实现这条路径不带 Referer）；字段与顺序由 [osxHeader] 负责，
     * 是纯函数、有单测。
     *
     * @param path `/api/…` 形态，内部改写成 `/eapi/…`。
     * @param fields 业务字段（播放上报只有一个 `logs`，值是 JSON 文本）。
     */
    fun eapiPostOsx(path: String, fields: Map<String, Any>): Response {
        val cookie = cookieValues(currentCookie)
        val header = osxHeader(
            deviceId = deviceId(),
            csrf = getCsrfToken().orEmpty(),
            musicU = cookie["MUSIC_U"],
            musicA = cookie["MUSIC_A"],
            nowMs = System.currentTimeMillis(),
            requestSuffix = (0..999).random()
        )
        return eapiPostWithIdentity(CLIENT_LOG_URL, OSX_UA, path, fields, header)
    }

    /**
     * os=osx 身份的设备字段，**顺序即协议**（逐项对齐参考实现 util/request.js 的 eapi 分支）。
     *
     * 同一份既按 [QrLoginProtocol.cookieHeader] 作请求 Cookie，也整体进加密 body 的 `header`；
     * 服务端就是靠这组字段认出「桌面客户端」的 —— 换成 android / iphone / pc 身份，请求照回 200
     * 但不会入账。纯函数（deviceId 与时间由调用方给），JVM 单测直接断言字段与顺序。
     *
     * @param nowMs 毫秒时间戳：`buildver` 取它的前 10 位（等价于秒级时间戳），
     *   `requestId` 是 `<毫秒>_<4 位随机>`。
     */
    fun osxHeader(
        deviceId: String,
        csrf: String,
        musicU: String?,
        musicA: String?,
        nowMs: Long,
        requestSuffix: Int,
    ): LinkedHashMap<String, String> {
        val header = linkedMapOf(
            "osver" to "15.5",
            "deviceId" to deviceId,
            "os" to "osx",
            "appver" to "3.1.10.5100",
            "versioncode" to "140",
            "mobilename" to "",
            "buildver" to (nowMs / 1000).toString(),
            "resolution" to "1920x1080",
            "__csrf" to csrf,
            "channel" to "netease",
            "requestId" to "${nowMs}_${requestSuffix.toString().padStart(4, '0')}",
        )
        if (!musicU.isNullOrEmpty()) header["MUSIC_U"] = musicU
        if (!musicA.isNullOrEmpty()) header["MUSIC_A"] = musicA
        return header
    }

    /**
     * eapi + 客户端身份 POST 的公共拼装（PC 扫码 / osx 播报共用）：这两条通道除了 host 与 UA
     * （身份差异，作参数传入）之外形态完全一致 —— 设备字段按 [QrLoginProtocol.cookieHeader] 拼成
     * Cookie，同一份再进加密 body 的 `header`，信封是「业务字段 → `e_r:false` → `header`」。
     *
     * （第三条身份通道 [eapiPostOfficial] 是 iPhone 身份、拼法另有历史，不并入这里。）
     */
    private fun eapiPostWithIdentity(
        host: String,
        ua: String,
        path: String,
        fields: Map<String, Any>,
        header: Map<String, String>
    ): Response {
        val fullUrl = host + "/eapi/" + path.removePrefix("/api/")
        val params = EapiCrypto.encryptParams(fullUrl, QrLoginProtocol.envelope(fields, header))

        val request = Request.Builder()
            .url(fullUrl)
            .post(FormBody.Builder().add("params", params).build())
            .header("User-Agent", ua)
            .header("Cookie", QrLoginProtocol.cookieHeader(header))
            .build()

        return plainClient.newCall(request).execute()
    }

    /**
     * 客户端身份共用的设备 id：复用 xeapi 的持久设备 id（一台设备一个 id）。
     * 没初始化 [XeapiState] 时兜底随机，但**进程内只生成一次**——逐请求换 deviceId 正是
     * 风控画像里「非真实设备」的特征（`spec/api/xeapi.md` §3.3）。
     */
    private val fallbackDeviceId: String by lazy {
        buildString(32) { repeat(32) { append("0123456789abcdef"[(0..15).random()]) } }
    }

    fun deviceId(): String =
        runCatching { XeapiState.deviceId() }.getOrNull() ?: fallbackDeviceId

    /** 登录 Cookie 串 → 键值对（同名后者覆盖前者）；eapi 身份构造要按字段取值。 */
    private fun cookieValues(cookie: String?): Map<String, String> =
        (cookie ?: "")
            .split(';')
            .asSequence()
            .map { it.trim() }
            .filter { it.contains('=') }
            .map { it.split('=', limit = 2) }
            .associate { it[0].trim() to it.getOrElse(1) { "" } }

    /**
     * 逐行对齐官方/参考实现的 eapi 请求：
     *  - 发到 interface.music.163.com/eapi/...
     *  - 设备字段(osver/deviceId/os/appver/.../__csrf/MUSIC_U)以 **Cookie** 形式发送
     *    (createHeaderCookie 同款),非独立 HTTP 头
     *  - iOS UA；data.header 同时写入加密 body
     * 用于写接口(如 /eapi/radio/like)以彻底对齐客户端指纹,排除 -460 风控的字段形态差异。
     */
    fun eapiPostOfficial(path: String, payload: Map<String, String>): Response {
        val fullUrl = API_URL + path
        val csrf = getCsrfToken().orEmpty()
        val mus: Map<String, String> = cookieValues(currentCookie)
        val header = LinkedHashMap<String, String>()
        header["os"] = "iphone"
        header["appver"] = "8.9.60"
        header["deviceId"] = mus["deviceId"] ?: run {
            (0 until 20).joinToString("") { "0123456789abcdef"[(Math.random() * 16).toInt()].toString() }
        }
        header["osver"] = mus["osver"] ?: "16.0"
        header["versioncode"] = "140"
        header["mobilename"] = ""
        header["buildver"] = (System.currentTimeMillis() / 1000).toString().take(10)
        header["resolution"] = "1920x1080"
        header["__csrf"] = csrf
        header["channel"] = "yykj"
        header["requestId"] = (20_000_000..30_000_000).random().toString()
        mus["MUSIC_U"]?.let { header["MUSIC_U"] = it }
        mus["MUSIC_A"]?.let { header["MUSIC_A"] = it }

        val cookieStr = header.entries.joinToString(";") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }

        val data = payload.toMutableMap()
        val headerJson = JSONObject()
        header.forEach { (k, v) -> headerJson.put(k, v) }
        data["header"] = headerJson.toString()
        val params = EapiCrypto.encryptParams(fullUrl, data)

        val requestBody = FormBody.Builder().add("params", params).build()

        val request = Request.Builder()
            .url(fullUrl)
            .post(requestBody)
            .header("User-Agent", IOS_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", cookieStr)
            .build()

        return plainClient.newCall(request).execute()
    }

    /**
     * xeapi 公钥请求（明文表单，不走加密层）；解析、验签、落盘由 [XeapiState] 负责。
     * Cookie 只带 deviceId —— 这一步不涉及登录态，也不该把登录 cookie 掺进来。
     */
    internal fun xeapiPublicKeyRequest(formBody: String, deviceId: String): Response {
        // 公钥接口在 interface（API_URL），业务请求才在 interface3（spec/api/xeapi.md §2）。
        val request = Request.Builder()
            .url("$API_URL/api/bsr/sk/get")
            .post(formBody.toRequestBody(FORM_CONTENT_TYPE))
            .header("User-Agent", ANDROID_UA)
            .header("Cookie", "deviceId=$deviceId")
            .build()
        return plainClient.newCall(request).execute()
    }

    /**
     * xeapi 加密 POST —— 官方 Android 9.x 的请求层（协议全文 `spec/api/xeapi.md`）。
     *
     * 收藏写入走这里：老通道（weapi/eapi 的 `/api/radio/like`）写入的收藏会被服务端事后回滚
     * （「收藏隔天消失」，见 xeapi.md 末节）。
     *
     * 阻塞，调用方自己在 IO 线程调用。成功返回**已解密**的响应 JSON 文本；网络失败、公钥取不到
     * 或解密失败抛异常，写入调用方保留待确认，不改用旧通道或重放。
     *
     * @param uri `/api/...` 形式的接口路径，实际打到 `interface3/xeapi/<去掉 /api/ 的路径>`。
     * @param pairs 业务字段；明文信封的 `content` 按给定顺序编码，字段顺序不参与客户端指纹。
     * @param antiCheat 是否现取易盾 token（写入类接口需要；取不到则不提交）。官方写入把同一份 token
     *   **同时**放进加密体的 `checkToken` 字段与 `X-antiCheatToken` 头（`xeapi.md` §6）——
     *   只放头、体里没有 `checkToken` 时，服务端把写入判为异常环境、事后回滚（「收藏隔天消失」）。
     */
    fun xeapiPost(
        uri: String,
        pairs: List<Pair<String, String>>,
        antiCheat: Boolean,
        cookieOverride: String = currentCookie.orEmpty()
    ): String {
        val url = XEAPI_URL + "/xeapi/" + uri.removePrefix("/api/")
        return xeapiPostOnce(pairs, antiCheat, ::fetchAntiCheatToken,
            execute = { bodyPairs, token ->
                executeXeapi(url, bodyPairs, XeapiState.ensureKeyState(), token, cookieOverride)
            }, invalidate = XeapiState::invalidateKeyState)
    }

    /** 生产请求共用的单次提交边界；测试替换传输，不替换 token 与解密策略。 */
    internal fun xeapiPostOnce(
        pairs: List<Pair<String, String>>,
        antiCheat: Boolean,
        fetchToken: () -> String,
        execute: (List<Pair<String, String>>, String?) -> ByteArray,
        invalidate: () -> Unit
    ): String {
        val token = if (antiCheat) fetchToken() else null
        if (antiCheat && token.isNullOrBlank()) {
            Log.w(TAG, "xeapi antiCheat unavailable; write not submitted")
            throw IOException("xeapi antiCheat unavailable")
        }
        val bodyPairs = if (token != null) pairs.filterNot { it.first == "checkToken" } + ("checkToken" to token) else pairs
        val raw = execute(bodyPairs, token)
        decryptXeapiBody(raw)?.let { return it }
        // 响应不可读并不能证明服务器未执行写入。
        invalidate()
        throw IOException("xeapi response decrypt failed; write not replayed")
    }

    private fun executeXeapi(
        url: String,
        pairs: List<Pair<String, String>>,
        keyState: XeapiCrypto.KeyState,
        antiCheatToken: String?,
        credential: String
    ): ByteArray {
        val deviceId = XeapiState.deviceId()
        val buildver = (System.currentTimeMillis() / 1000).toString().take(10)
        val body = XeapiCrypto.encryptRequest(
            pairs = pairs,
            keyState = keyState,
            os = XEAPI_OS,
            session = XeapiState.session(),
            rng = XeapiState.newRng()
        ).body

        // 设备字段要「同名以后者为准」地压过登录 cookie 里的旧值：先收成 map 再覆盖，
        // 同一个键只出现一次，免得服务端读到登录时留下的旧 os/appver/deviceId。
        val cookiePairs = LinkedHashMap<String, String>()
        credential.split(';').forEach { part ->
            val sep = part.indexOf('=')
            if (sep > 0) cookiePairs[part.substring(0, sep).trim()] = part.substring(sep + 1).trim()
        }
        val musicU = cookiePairs["MUSIC_U"]
        cookiePairs["os"] = XEAPI_OS
        cookiePairs["osver"] = XEAPI_OSVER
        cookiePairs["appver"] = XEAPI_APPVER
        cookiePairs["buildver"] = buildver
        cookiePairs["deviceId"] = deviceId
        cookiePairs["sDeviceId"] = deviceId
        // 官方 initDevicesCookie 还会带机型 / 品牌 / 分辨率 / versioncode；缺这些同样是可识别指纹。
        XeapiIdentity.deviceCookies().forEach { (key, value) -> cookiePairs[key] = value }

        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody(FORM_CONTENT_TYPE))
            .header("User-Agent", ANDROID_UA)
            .header("X-Client-Enc-State", "ENCRYPTED")
            .header("x-aeapi", "true")
            .header("x-deviceid", deviceId)
            .header("x-sdeviceid", deviceId)
            .header("x-os", XEAPI_OS)
            .header("x-osver", XEAPI_OSVER)
            .header("x-appver", XEAPI_APPVER)
            .header("x-buildver", buildver)
            .header("Cookie", cookiePairs.entries.joinToString("; ") { "${it.key}=${it.value}" })
        // 已登录时 x-music-u 与 Cookie 里的 MUSIC_U 同值（xeapi.md §3.3）。
        if (!musicU.isNullOrEmpty()) builder.header("x-music-u", musicU)
        // 官方 icustomconfig/j0 把 MUSIC_A / MUSIC_TU 也镜像成头；有 cookie 才发，没有就不发。
        cookiePairs["MUSIC_A"]?.takeIf { it.isNotEmpty() }?.let { builder.header("x-music-a", it) }
        cookiePairs["MUSIC_TU"]?.takeIf { it.isNotEmpty() }?.let { builder.header("x-music-tu", it) }
        if (antiCheatToken != null) builder.header("X-antiCheatToken", antiCheatToken)

        return xeapiWriteClient.newCall(builder.build()).execute().use { response ->
            // 响应头带 x-encr-ssid/x-encr-sskey 时记下，之后的请求走会话模式（只存内存）。
            XeapiState.updateSession(response.header("x-encr-ssid"), response.header("x-encr-sskey"))
            val raw = response.body?.bytes() ?: ByteArray(0)
            // 脱敏日志：只记路径、HTTP 码与长度，不记 cookie / 易盾 token / 加密体。
            Log.i(TAG, "xeapi $url http=${response.code} bytes=${raw.size}")
            if (!response.isSuccessful) throw IOException("xeapi http=${response.code}")
            raw
        }
    }

    /**
     * 解密 xeapi 响应体。解不开时若原文本身就是 JSON（服务端在参数错 / 风控时会直接回未加密
     * JSON），照原样返回让调用方拿得到业务码；否则返回 null，仅让下一次请求刷新公钥。
     */
    private fun decryptXeapiBody(raw: ByteArray): String? {
        if (raw.isEmpty()) return null
        runCatching { XeapiCrypto.decryptResponse(raw) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        val plain = String(raw, Charsets.UTF_8).trim()
        return plain.takeIf { it.startsWith("{") || it.startsWith("[") }
    }

    /**
     * 易盾反作弊 token：`GET .../v3/b?pn=...` → `null([200,<n>,"<token>"])`，取第三项。
     * 取不到返回空串，提交边界据此保留待同步，绝不记录 token 的值。
     */
    private fun fetchAntiCheatToken(): String {
        return try {
            val request = Request.Builder().url(ANTI_CHEAT_URL).header("User-Agent", ANDROID_UA).build()
            antiCheatClient.newCall(request).execute().use { response ->
                val match = ANTI_CHEAT_RE.find(response.body?.string().orEmpty())
                when {
                    match == null -> {
                        Log.w(TAG, "antiCheat token unparseable (http=${response.code})")
                        ""
                    }
                    match.groupValues[1] != "200" -> {
                        Log.w(TAG, "antiCheat code=${match.groupValues[1]}")
                        ""
                    }
                    else -> match.groupValues[2]
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "antiCheat token request failed: ${e.message}")
            ""
        }
    }

    /**
     * weapi 加密 POST。用于受保护但走 weapi 的接口。
     * 参考官方 weapi：POST 路径为 `/weapi/<去掉 /api/ 前缀>`（并非 /api/…），payload 需
     * 注入 `csrf_token`（来自 Cookie 的 __csrf）。session Cookie 由上层传入。
     */
    fun weapiPost(
        path: String,
        payloadJson: String,
        extraCookies: String? = null
    ): okhttp3.Response {
        val rawPayload = try { JSONObject(payloadJson) } catch (_: Exception) { JSONObject() }
        getCsrfToken()?.let {
            if (it.isNotEmpty() && !rawPayload.has("csrf_token")) rawPayload.put("csrf_token", it)
        }
        val (params, encSecKey) = WeapiCrypto.encryptParams(rawPayload.toString())
        val weapiPath = if (path.startsWith("/api/")) "/weapi/" + path.removePrefix("/api/") else path
        val fullUrl = "https://music.163.com" + weapiPath
        val requestBody = FormBody.Builder()
            .add("params", params)
            .add("encSecKey", encSecKey)
            .build()
        val builder = Request.Builder()
            .url(fullUrl)
            .post(requestBody)
            .header("User-Agent", UA)
            .header("Referer", "https://music.163.com/")
            .header("Origin", "https://music.163.com")
        // 未登录时不发空 Cookie 头, 与官方网页/参考实现一致；extraCookies 供需要额外
        // 会话 cookie 的接口追加字段（扫码登录已改走 eapiPostPc, 不再用这条通道）。
        val cookieHeader = listOfNotNull(
            currentCookie?.takeIf { it.isNotBlank() },
            extraCookies?.takeIf { it.isNotBlank() }
        ).joinToString("; ")
        if (cookieHeader.isNotEmpty()) builder.header("Cookie", cookieHeader)
        return plainClient.newCall(builder.build()).execute()
    }

    fun get(path: String, useInterface: Boolean = false): String {
        val host = if (useInterface) INTERFACE_URL else BASE_URL
        val request = Request.Builder()
            .url(host + path)
            .get()
            .header("User-Agent", UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", currentCookie ?: "")
            .build()

        return plainClient.newCall(request).execute().body?.string() ?: throw Exception("empty response")
    }

    /** 从当前 Cookie 串中提取 __csrf token,用于 weapi / eapi 身份头与播放上报。 */
    fun getCsrfToken(): String? {
        val cookie = currentCookie ?: return null
        return cookie.split(';')
            .asSequence()
            .map { it.trim() }
            .filter { it.startsWith("__csrf=") }
            .map { it.removePrefix("__csrf=") }
            .firstOrNull()
    }

    /**
     * 响应侧 `Set-Cookie` 捕获：把落在登录域上的会话字段合并进当前 cookie 并落盘（issue #45）。
     *
     * 为什么必须做：网易会轮换 `MUSIC_U`（及设备 cookie），只保存登录那一刻的 cookie，旧值最终
     * 失效 —— 用户看到的就是「每隔几天自动退出登录」。只认 `music.163.com` 子域，见
     * [CookieJarStore.isAllowedHost]；易盾等风控域的 cookie 不属于登录态。
     *
     * 与 [updateCookie] 的区别：这是**同一个账号**的凭证轮换，不能触发换账号的副作用
     * （`PlaylistManager.accountChanged()` 会清歌单面板状态，`XeapiState.clearSession()` 会丢掉
     * 已协商的 xeapi 加密会话）。
     *
     * @param requestCookie 发这次请求时实际发送的 Cookie 头（eapi 身份通道里是拼装串）。
     *   只有它与当前会话的 `MUSIC_U` 一致时才合并：换账号前拿到的旧绑定凭证、扫码登录的 PC
     *   身份 mock cookie 的响应不能覆盖当前会话。
     */
    private fun applySetCookies(host: String?, requestCookie: String?, setCookieHeaders: List<String>) {
        if (setCookieHeaders.isEmpty()) return
        try {
            val context = cookieContext
            // -1 = 未应用；>= 0 时只用于在锁外记一行「键数量」日志（绝不记键值）。
            var appliedKeyCount = -1
            synchronized(cookieLock) {
                val current = currentCookie
                if (!CookieJarStore.sameLoginSession(requestCookie, current)) return
                val merged = CookieJarStore.merge(current, host, setCookieHeaders) ?: return
                // 未登录时收到的设备 cookie 不能落盘：CookieManager.hasCookie 会因此把 App 判成
                // 「已登录」。只有会话凭证本来就有、或本次下发里带上了，才允许写盘。
                if (!CookieJarStore.shouldPersist(current, merged)) return
                currentCookie = merged.ifEmpty { null }
                if (context != null) {
                    if (merged.isEmpty()) CookieManager.clearCookie(context)
                    else CookieManager.saveCookie(context, merged)
                }
                appliedKeyCount = CookieJarStore.keyCount(merged)
            }
            if (appliedKeyCount >= 0) Log.i(TAG, "会话 cookie 轮换已应用 keys=$appliedKeyCount")
        } catch (e: Exception) {
            // 轮换是「让会话活得更久」的增强：解析 / 落盘异常绝不能把一次正常的网络响应变成失败。
            // 只记异常类型，不记任何 cookie 内容。
            Log.w(TAG, "Set-Cookie 轮换处理失败，已忽略: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Retrofit REST 客户端（`NcmApi`）：请求侧注入登录 cookie / UA / Referer，响应侧捕获轮换。
     */
    private class ApiCookieInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val originalRequest = chain.request()
            val cookie = currentCookie
            val newRequest = if (!cookie.isNullOrBlank()) {
                originalRequest.newBuilder()
                    .header("Cookie", cookie)
                    .header("User-Agent", UA)
                    .header("Referer", "https://music.163.com/")
                    .build()
            } else {
                originalRequest
            }
            val response = chain.proceed(newRequest)
            applySetCookies(
                host = response.request.url.host,
                requestCookie = newRequest.header("Cookie"),
                setCookieHeaders = response.headers("Set-Cookie")
            )
            return response
        }
    }

    /**
     * eapi / weapi / xeapi 的手工客户端：**只捕获轮换**，不碰请求头 —— 这些通道自己拼 Cookie
     * （含设备字段与扫码 PC 身份），统一注入会覆盖它们。
     */
    private class SetCookieCaptureInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            applySetCookies(
                host = response.request.url.host,
                requestCookie = response.request.header("Cookie"),
                setCookieHeaders = response.headers("Set-Cookie")
            )
            return response
        }
    }
}
