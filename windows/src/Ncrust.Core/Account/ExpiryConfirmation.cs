using System;

namespace Ncrust.Core.Account
{
    /// <summary>
    /// 「会话确已失效」的连续确认计数（纯逻辑，与 Android <c>account/ExpiryConfirmation.kt</c> 同口径）。
    ///
    /// 背景（GitHub #45「每隔几天自动退出登录」）：单次业务码 301 不能当作清掉持久化 cookie 的
    /// 依据。网易轮换 <c>MUSIC_U</c> 之后旧值会被部分需登录接口先拒绝，风控偶发也会回 301；
    /// 「一次 301 就清 cookie」把这类瞬时状态变成永久登出，用户被迫重新登录。
    ///
    /// 现在的规则：只有 <c>account/get</c> 复核里**连续** <c>required</c> 次拿到「account 为空」
    /// 才算确已失效；中途任何一次 <c>Valid</c> 都把计数清零。网络失败 / 非 200（<c>Unknown</c>）
    /// 既不计入也不清零 —— 它不是失效证据，也不该抹掉已有的失效证据。
    ///
    /// 线程安全：复核在后台线程跑，登录 / 退出在 UI 线程，计数可能并发访问，全部走锁。
    /// </summary>
    public sealed class ExpiryConfirmation
    {
        private readonly object _lock = new object();
        private readonly int _required;
        private int _consecutive;

        public ExpiryConfirmation(int required = 2)
        {
            if (required < 1)
            {
                throw new ArgumentOutOfRangeException(nameof(required), "确认次数至少为 1");
            }

            _required = required;
        }

        /// <summary>已连续失效的次数（供日志使用，不含 cookie 内容）。</summary>
        public int ConsecutiveFailures
        {
            get
            {
                lock (_lock)
                {
                    return _consecutive;
                }
            }
        }

        /// <summary>
        /// <c>account/get</c> 明确失效一次。
        /// </summary>
        /// <returns>true 表示达到确认阈值，调用方据此清掉持久化 cookie。</returns>
        public bool OnAccountGetInvalid()
        {
            lock (_lock)
            {
                if (_consecutive < _required)
                {
                    _consecutive++;
                }

                return _consecutive >= _required;
            }
        }

        /// <summary><c>account/get</c> 判为有效：会话已恢复，重新开始计数。</summary>
        public void OnAccountGetValid()
        {
            lock (_lock)
            {
                _consecutive = 0;
            }
        }

        /// <summary>用户主动退出 / 重新登录成功：旧凭据的计数作废。</summary>
        public void Reset()
        {
            lock (_lock)
            {
                _consecutive = 0;
            }
        }
    }
}
