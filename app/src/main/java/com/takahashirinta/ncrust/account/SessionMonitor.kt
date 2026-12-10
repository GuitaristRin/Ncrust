package com.takahashirinta.ncrust.account

import android.content.Context
import android.util.Log
import com.takahashirinta.ncrust.auth.CookieManager
import com.takahashirinta.ncrust.network.PlaylistApi
import com.takahashirinta.ncrust.network.RetrofitClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 会话状态单例（界面订阅 [state]）。
 *
 * 规格：`spec/api/entitlement.md` §状态模型。存在的原因：登录失效时网易**不报错**——
 * `account/get` 照样 200（只是 `account: null`），只有收藏等写/私有接口返回 301。
 * 客户端若只看得见「请求成功」，用户看到的就是「每日推荐变了 / 收藏刷不出来」。
 *
 * 判定时机：
 *  - 启动时一次（[init]）；
 *  - 回前台且距上次判定 ≥ 30 分钟一次（[onResume]）；
 *  - 任一需登录接口返回 301 时立即转 `Expired`（[reportApiCode]），但不因此清 cookie。
 *
 * 清 cookie 的策略（2026-12，issue #45「每隔几天自动退出登录」，第二轮已改为「从不自动清」）：
 *  - 单次 301 **只翻状态**（`Expired` 横幅），持久化 cookie 保留 —— 网易轮换 `MUSIC_U` 后
 *    旧值会被部分接口先拒绝，风控偶发也会回 301，此时清 cookie 等于把用户永久踢回未登录；
 *  - 保留的 cookie 让后续复核有机会恢复：`account/get` 回到 `Valid` 时状态自动复原、横幅消失；
 *  - `account/get` 连续 [EXPIRY_CONFIRMATIONS] 次明确失效也**只翻状态**（[markConfirmedExpired]）：
 *    服务端真失效时横幅不会自己消失，用户看到的结果与以前一样，但客户端不再自毁凭据；
 *  - **只有用户主动退出**（[onLoggedOut]）才清 cookie。
 *
 * 这条线交给用户判断，客户端只负责如实呈现：会话失效不是用户数据失效，「曾登录」标记与
 * `LibraryManager` 的本地收藏缓存始终保留。
 */
object SessionMonitor {
    private const val TAG = "SessionMonitor"
    private const val PREFS_NAME = "ncrust_settings"
    // 「曾登录」标记：cookie 被清掉后，界面靠它区分「登录已失效」与「从未登录」。
    private const val KEY_WAS_LOGGED_IN = "session_was_logged_in"
    // 回前台复核的最小间隔，规格写死 30 分钟。
    private const val RECHECK_INTERVAL_MS = 30 * 60 * 1000L
    // `account/get` 连续多少次明确失效才算「确已失效」，才允许清掉持久化 cookie。
    private const val EXPIRY_CONFIRMATIONS = 2
    // 301 之后立刻复核的最小间隔：连续的 301（如一次请求风暴）只触发一次复核网络请求。
    private const val EXPIRY_RECHECK_MIN_INTERVAL_MS = 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<SessionState>(SessionState.Unknown)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var lastCheckAt = 0L
    @Volatile private var checking = false
    // 会话失效的代号：复核期间（account/get → vip/info 两跳）若中途被判失效，
    // 复核结果不得把 Expired 覆盖回 Valid。
    @Volatile private var expiryGeneration = 0
    // 「确已失效」需要 account/get 连续确认；单次 301 只翻状态，不动持久化 cookie。
    private val expiryConfirmation = ExpiryConfirmation(required = EXPIRY_CONFIRMATIONS)
    // 上一次因 301 触发的复核时刻，避免连续 301 各打一次 account/get。
    @Volatile private var lastExpiryRecheckAt = 0L
    // 复核进行中又来了 301：等这一轮剪完再补一次，否则「VIP 401/301 把 Valid 结论打掉」后
    // 横幅会一直挂到下一次 30 分钟节拍。
    @Volatile private var pendingExpiryRecheck = false

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun wasLoggedIn(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WAS_LOGGED_IN, false)

    /**
     * 启动时判定一次。调用方需在 [RetrofitClient.init] 之后调用（本对象会读 cookie）。
     */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        // 升级上来的老用户只有 cookie 没有标记：先补上标记，否则首次判失效后
        // 下次启动会退化成「从未登录」，横幅文案就错了。
        if (CookieManager.hasCookie(app) && !wasLoggedIn(app)) {
            prefs(app).edit().putBoolean(KEY_WAS_LOGGED_IN, true).apply()
        }
        if (!hasCredential(app)) {
            _state.value = SessionState.LoggedOut
            return
        }
        // 进程内只强制判一次：Activity 旋转重建也会走 onCreate，不该每次都打一次网络。
        refresh(app, force = lastCheckAt == 0L)
    }

    /** 回到前台：距上次判定 ≥ 30 分钟才复核，避免每次切前台都打一次网络。 */
    fun onResume(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (!hasCredential(app)) {
            lastCheckAt = System.currentTimeMillis()
            _state.value = SessionState.LoggedOut
            return
        }
        refresh(app, force = false)
    }

    /** 登录成功（WebView / 扫码）：置「曾登录」标记并立刻复核，别被 30 分钟窗口挡住。 */
    fun onLoginSucceeded(context: Context) {
        val app = context.applicationContext
        appContext = app
        prefs(app).edit().putBoolean(KEY_WAS_LOGGED_IN, true).apply()
        lastCheckAt = 0L
        lastExpiryRecheckAt = 0L
        expiryConfirmation.reset()
        refresh(app, force = true)
    }

    /**
     * 用户主动退出登录：清掉持久化 cookie 与「曾登录」标记，回到 `LoggedOut`。
     *
     * 必须与「失效」区分：退出是用户的选择，再显示「登录已失效 · 重新登录」就成了骚扰。
     * 这是**唯一**会立即清 cookie 的入口（失效判定一律只翻状态）；调用方即使已经
     * 自己清过 cookie，这里也必须保持幂等。
     */
    fun onLoggedOut(context: Context) {
        val app = context.applicationContext
        appContext = app
        prefs(app).edit().remove(KEY_WAS_LOGGED_IN).apply()
        expiryConfirmation.reset()
        expiryGeneration++
        CookieManager.clearCookie(app)
        RetrofitClient.updateCookie(null)
        _state.value = SessionState.LoggedOut
    }

    /**
     * 网络层上报业务码：301 = 未登录 → 转 `Expired`（只翻状态，不清 cookie）。
     *
     * 去抖靠 [refresh] 自身：同一时刻只允许一次 `account/get` 在途，所以并发返回的几个
     * 301 不会各打一次复核网络请求。
     */
    fun reportApiCode(code: Int?) {
        if (code != 301) return
        val app = appContext ?: return
        markExpired(app)
    }

    /**
     * 「疑似失效」：只把状态翻到 `Expired`（界面显示失效横幅）并触发一次 `account/get` 复核，
     * **不清持久化 cookie**。
     *
     * 为什么不清（issue #45）：301 只说明「这一次请求没带对这个登录态」——网易轮换 `MUSIC_U`
     * 之后旧值会被部分接口先拒绝，风控偶发也会回 301。立即清 cookie 会让一次瞬时失败变成
     * 永久登出。保留 cookie 还让复核能在会话其实仍有效时自动恢复（`Valid` → 横幅消失）。
     *
     * 调用方：网络层的 301 上报、资料页发现 `account` 为空。真正的清理由
     * [markConfirmedExpired] 负责（`account/get` 连续 [EXPIRY_CONFIRMATIONS] 次明确失效）。
     */
    fun markExpired(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (_state.value !is SessionState.Expired) {
            expiryGeneration++
            _state.value = SessionState.Expired
            Log.w(TAG, "会话疑似失效：保留 cookie，等待 account/get 复核")
        }
        // 没有 cookie 就没什么可确认/可恢复的：直接维持 Expired，不再打网络。
        if (!CookieManager.hasCookie(app)) return
        val now = System.currentTimeMillis()
        if (now - lastExpiryRecheckAt < EXPIRY_RECHECK_MIN_INTERVAL_MS) return
        lastExpiryRecheckAt = now
        // 复核可能正在跑（例如 301 正是这次复核里 vip/info 返回的）：排到它结束后再补一次。
        synchronized(this) {
            if (checking) {
                pendingExpiryRecheck = true
                return
            }
        }
        refresh(app, force = true)
    }

    /**
     * 已确认失效（`account/get` 连续 [EXPIRY_CONFIRMATIONS] 次 `account` 为空）：
     * 转 `Expired`（界面挂失效横幅 + 重新登录入口），**但不再删除持久化 cookie**。
     *
     * 为什么不清（issue #45 第二轮）：网易回 301 既可能是真失效，也可能是轮换 / 风控期间的
     * 瞬时拒绝。旧实现到这里就清 cookie，等于把一次抖动固化成「必须重新登录」；保留凭证时
     * 两种情况的用户可见结果都不变（真失效时横幅不会自己消失），但瞬时抖动还有机会被下一次
     * 复核复原成 `Valid`。只有用户主动退出才清（[onLoggedOut]）。
     */
    private fun markConfirmedExpired(context: Context) {
        val app = context.applicationContext
        appContext = app
        expiryGeneration++
        expiryConfirmation.reset()
        // 这里刻意**不**清 cookie：凭据留着才有「自己恢复」的可能。日志里只记有没有凭证，
        // 绝不记 cookie 内容。
        Log.w(
            TAG,
            "account/get 连续 $EXPIRY_CONFIRMATIONS 次确认失效：保留 cookie 等复核，" +
                "hasCredential=${CookieManager.hasCookie(app)}"
        )
        _state.value = SessionState.Expired
    }

    /**
     * `account/get` 复核（去抖：同时在途只发一次）。
     *
     * @param force true = 忽略 30 分钟窗口（启动、登录成功后必须立刻判一次）。
     */
    fun refresh(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        appContext = app
        val now = System.currentTimeMillis()
        if (!force && now - lastCheckAt < RECHECK_INTERVAL_MS) return
        synchronized(this) {
            if (checking) return
            checking = true
        }
        lastCheckAt = now
        scope.launch {
            try {
                checkBlocking(app)
            } catch (e: Throwable) {
                // 判定本身出错绝不改状态：维持上一个已知状态（可能是 Valid）。
                Log.w(TAG, "会话复核异常，维持原状态: ${e.message}")
            } finally {
                checking = false
                // 复核期间被 301 打断（结论不能覆盖 Expired）：立刻补一轮，别等 30 分钟节拍。
                if (pendingExpiryRecheck) {
                    pendingExpiryRecheck = false
                    refresh(app, force = true)
                }
            }
        }
    }

    private suspend fun checkBlocking(app: Context) {
        if (!hasCredential(app)) {
            _state.value = SessionState.LoggedOut
            return
        }
        val response: AccountGetResponse? =
            runCatching { PlaylistApi.getAccount() }.getOrNull()
        // account/get 自己回业务码 301（HTTP 仍 200）：服务端明确说「未登录」，是失效证据，
        // 不算网络抖动（deriveSession 只认 code == 200，会把 301 归到 Unknown）。
        if (response?.code == 301) {
            noteExpiredObservation(app)
            return
        }
        when (val derived = deriveSession(hasCookie = true, accountGet = response)) {
            is SessionState.Valid -> {
                // 会话已恢复（可能是 301 之后保留的 cookie 又有效了）：计数清零，横幅由状态恢复自动消失。
                expiryConfirmation.onAccountGetValid()
                val generation = expiryGeneration
                // VIP 只在 Valid 时拉；失败（含 301）显示为未知，绝不显示「未开通」。
                val vipResponse = runCatching { PlaylistApi.getVipInfo(derived.userId) }.getOrNull()
                if (expiryGeneration != generation) return
                val vip = deriveVip(vipResponse)
                _state.value = derived.copy(vip = vip)
                // 只记 userId 与 VIP 派生结果：昵称/头像属于用户资料，不进 logcat。
                Log.i(TAG, "会话有效 userId=${derived.userId} vip=$vip")
            }
            SessionState.Unknown -> {
                // 网络失败 / 非 200：维持上一个已知状态，绝不因抖动判失效；也不算失效证据。
                expiryConfirmation.onInconclusive()
                // 只记状态类型：Valid 里带昵称等用户资料，不进 logcat。
                Log.w(TAG, "account/get 不可用，维持会话状态: ${_state.value::class.simpleName}")
            }
            SessionState.Expired -> noteExpiredObservation(app)
            SessionState.LoggedOut -> _state.value = SessionState.LoggedOut
        }
    }

    /**
     * `account/get` 复核拿到一次「明确失效」：计入连续确认；达到阈值才清持久化 cookie，
     * 否则只维持 `Expired`（横幅）让 cookie 留给下次复核。重复代码收在这里，两条信号
     * （`account == null` 与业务码 301）走同一套计数。
     */
    private fun noteExpiredObservation(app: Context) {
        if (!CookieManager.hasCookie(app)) {
            // cookie 已清（「曾登录」标记还在）：没有可再确认/可清的凭据，只是维持横幅。
            _state.value = SessionState.Expired
            return
        }
        if (expiryConfirmation.onAccountGetInvalid()) {
            // 连续 N 次明确失效 → 此时才清持久化 cookie。
            markConfirmedExpired(app)
            return
        }
        // 第一次明确失效：只维持 Expired（301 大概率已先翻过状态），cookie 留给复核机会。
        _state.value = SessionState.Expired
        Log.w(
            TAG,
            "account/get 判失效 ${expiryConfirmation.consecutiveFailures()}/$EXPIRY_CONFIRMATIONS：暂不清 cookie"
        )
    }

    /** 本地是否有凭证：cookie（或已清 cookie 但曾登录过）。 */
    private fun hasCredential(context: Context): Boolean =
        CookieManager.hasCookie(context) || wasLoggedIn(context)
}
