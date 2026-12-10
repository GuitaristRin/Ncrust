// 会话状态判定（`spec/fixtures/entitlement/session.json`）。
//
// 关键区分：网络失败 / 非 200 是 Unknown（维持上一个已知状态），
// 只有「有 cookie 但 account 为 null」或业务码 301 才是 Expired。

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum SessionState {
    Valid,
    Expired,
    #[default]
    LoggedOut,
    Unknown,
}

impl SessionState {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Valid => "valid",
            Self::Expired => "expired",
            Self::LoggedOut => "logged-out",
            Self::Unknown => "unknown",
        }
    }

    pub fn is_valid(self) -> bool {
        self == Self::Valid
    }
}

/// `account_get` 为 None 表示请求本身失败（网络 / 解析）。
pub fn evaluate(
    has_cookie: bool,
    account_get: Option<&serde_json::Value>,
    other_code: Option<i64>,
) -> SessionState {
    if other_code == Some(301) {
        return if has_cookie {
            SessionState::Expired
        } else {
            SessionState::LoggedOut
        };
    }
    let Some(body) = account_get else {
        return if has_cookie {
            SessionState::Unknown
        } else {
            SessionState::LoggedOut
        };
    };
    if body.get("code").and_then(serde_json::Value::as_i64) != Some(200) {
        return SessionState::Unknown;
    }
    let account = body.get("account");
    let logged_in = account.map(|a| !a.is_null()).unwrap_or(false);
    if logged_in && has_cookie {
        SessionState::Valid
    } else if has_cookie {
        SessionState::Expired
    } else {
        SessionState::LoggedOut
    }
}
