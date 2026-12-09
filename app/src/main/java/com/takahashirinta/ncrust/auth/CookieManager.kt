package com.takahashirinta.ncrust.auth

import android.content.Context
import android.content.SharedPreferences

/**
 * 登录 cookie 的持久化（`ncrust_prefs` → `user_cookie`，原串保存）。
 *
 * 写入方有两处：
 *  - 登录 / 退出（WebView、扫码）：整体替换或清空；
 *  - 网络层响应侧 `Set-Cookie` 轮换（[com.takahashirinta.ncrust.network.RetrofitClient] 的拦截器）：
 *    同一个账号的凭证续期，只改有变化的键（合并规则在 `CookieJarStore`）。
 *
 * SharedPreferences 自身线程安全；「读当前串 → 合并 → 写回」这一整段由 RetrofitClient 的
 * cookie 锁串行化，这里不需要再加锁。
 */
object CookieManager {
    private const val PREFS_NAME = "ncrust_prefs"
    private const val KEY_COOKIE = "user_cookie"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun saveCookie(context: Context, cookie: String) {
        getPrefs(context).edit().putString(KEY_COOKIE, cookie).apply()
    }

    fun getCookie(context: Context): String? {
        return getPrefs(context).getString(KEY_COOKIE, null)
    }

    fun hasCookie(context: Context): Boolean {
        return !getCookie(context).isNullOrBlank()
    }

    fun clearCookie(context: Context) {
        getPrefs(context).edit().remove(KEY_COOKIE).apply()
    }
}
