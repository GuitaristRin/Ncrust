// 播放权益判定：把网易「不报错、悄悄降级」的响应对用户解释清楚。
//
// 规则真源 `spec/api/entitlement.md`，夹具 `spec/fixtures/entitlement/playback.json`。
// 纯函数：输入是 `url/v1` 的响应项 + 请求档位 + 会话是否有效，不触网。

use crate::models::{Privilege, SongUrl};
use crate::quality;
use serde_json::Value;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Reason {
    Vip,
    Album,
    Login,
}

impl Reason {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Vip => "vip",
            Self::Album => "album",
            Self::Login => "login",
        }
    }

    pub fn text(self) -> &'static str {
        match self {
            Self::Vip => "需要黑胶 VIP",
            Self::Album => "需要购买数字专辑",
            Self::Login => "登录后可播放",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UnavailableReason {
    Copyright,
    Vip,
    Album,
    Login,
    Unknown,
}

impl UnavailableReason {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Copyright => "copyright",
            Self::Vip => "vip",
            Self::Album => "album",
            Self::Login => "login",
            Self::Unknown => "unknown",
        }
    }

    pub fn text(self) -> &'static str {
        match self {
            Self::Copyright => "无版权或已下架",
            Self::Vip => "需要黑胶 VIP",
            Self::Album => "需要购买数字专辑",
            Self::Login => "登录后可播放",
            Self::Unknown => "暂时无法播放",
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub enum Entitlement {
    /// 完整可播；`capped_to` 非空表示服务端把音质降到了该档。
    Full {
        capped: bool,
        capped_to: Option<String>,
        capped_reason: Option<Reason>,
    },
    /// 只拿到试听片段。
    Trial { trial_seconds: u64, reason: Reason },
    /// 一档 URL 都没拿到。
    Unavailable { reason: UnavailableReason },
}

impl Entitlement {
    pub fn is_playable(&self) -> bool {
        !matches!(self, Self::Unavailable { .. })
    }
}

/// 判定播放权益。`requested_level` 是 FLAC 门控后的实际起点（降级不算账号限制）。
pub fn classify(
    requested_level: &str,
    session_valid: bool,
    item: &SongUrl,
    privilege: Option<&Privilege>,
) -> Entitlement {
    if let Some(url) = &item.url
        && !url.is_empty()
    {
        if let Some((start, end)) = item.free_trial {
            let reason = if item.fee == 4 {
                Reason::Album
            } else if session_valid {
                Reason::Vip
            } else {
                Reason::Login
            };
            return Entitlement::Trial {
                trial_seconds: end.saturating_sub(start),
                reason,
            };
        }
        let actual = item.level.as_deref().unwrap_or(requested_level);
        let capped = match (quality::rank(actual), quality::rank(requested_level)) {
            (Some(a), Some(r)) => a < r,
            _ => false,
        };
        return Entitlement::Full {
            capped,
            capped_to: if capped {
                Some(actual.to_string())
            } else {
                None
            },
            capped_reason: if capped {
                Some(if session_valid {
                    Reason::Vip
                } else {
                    Reason::Login
                })
            } else {
                None
            },
        };
    }

    let reason = if privilege.is_some_and(|p| p.st < 0) {
        UnavailableReason::Copyright
    } else if item.fee == 4 {
        UnavailableReason::Album
    } else if item.fee == 1 {
        if session_valid {
            UnavailableReason::Vip
        } else {
            UnavailableReason::Login
        }
    } else {
        UnavailableReason::Unknown
    };
    Entitlement::Unavailable { reason }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VipKind {
    Svip,
    Vip,
    Package,
}

impl VipKind {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Svip => "svip",
            Self::Vip => "vip",
            Self::Package => "package",
        }
    }

    pub fn text(self) -> &'static str {
        match self {
            Self::Svip => "黑胶 SVIP",
            Self::Vip => "黑胶 VIP",
            Self::Package => "音乐包",
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub enum VipState {
    Active { kind: VipKind, expire_at: u64 },
    Lapsed { expire_at: u64 },
    None,
    Unknown,
}

fn expiry(v: &Value) -> u64 {
    v.get("expireTime").and_then(Value::as_u64).unwrap_or(0)
}

/// 解析 `music-vip-membership/client/vip/info` 响应。
pub fn vip_state(response: &Value) -> VipState {
    if response.get("code").and_then(Value::as_i64) != Some(200) {
        return VipState::Unknown;
    }
    let Some(data) = response.get("data") else {
        return VipState::Unknown;
    };
    let now = data.get("now").and_then(Value::as_u64).unwrap_or(0);
    let svip = data.get("redplus");
    let vip = data.get("associator");
    let package = data.get("musicPackage");

    let mut candidates: Vec<(VipKind, u64)> = Vec::new();
    for (kind, value) in [
        (VipKind::Svip, svip),
        (VipKind::Vip, vip),
        (VipKind::Package, package),
    ] {
        let Some(value) = value.filter(|v| !v.is_null()) else {
            continue;
        };
        let expire = expiry(value);
        if expire > now {
            candidates.push((kind, expire));
        }
    }
    if let Some((kind, expire_at)) = candidates.first() {
        return VipState::Active {
            kind: *kind,
            expire_at: *expire_at,
        };
    }

    let mut latest = 0;
    for value in [svip, vip, package].into_iter().flatten() {
        latest = latest.max(expiry(value));
    }
    if latest > 0 {
        VipState::Lapsed { expire_at: latest }
    } else {
        VipState::None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(url: Option<&str>, fee: i64, level: &str) -> SongUrl {
        SongUrl {
            url: url.map(str::to_string),
            code: if url.is_some() { 200 } else { 404 },
            level: Some(level.to_string()),
            fee,
            ..Default::default()
        }
    }

    #[test]
    fn trial_reason_prefers_album_then_login() {
        let mut it = item(Some("http://x"), 4, "standard");
        it.free_trial = Some((30, 60));
        assert_eq!(
            classify("exhigh", false, &it, None),
            Entitlement::Trial {
                trial_seconds: 30,
                reason: Reason::Album
            }
        );
        it.fee = 1;
        assert!(matches!(
            classify("exhigh", true, &it, None),
            Entitlement::Trial {
                reason: Reason::Vip,
                ..
            }
        ));
    }

    #[test]
    fn capped_uses_quality_rank() {
        let it = item(Some("http://x"), 8, "exhigh");
        assert_eq!(
            classify("lossless", true, &it, None),
            Entitlement::Full {
                capped: true,
                capped_to: Some("exhigh".into()),
                capped_reason: Some(Reason::Vip)
            }
        );
    }

    #[test]
    fn unavailable_copyright_wins() {
        let it = item(None, 0, "");
        let p = Privilege {
            st: -200,
            pl: 0,
            fee: 0,
        };
        assert_eq!(
            classify("exhigh", false, &it, Some(&p)),
            Entitlement::Unavailable {
                reason: UnavailableReason::Copyright
            }
        );
    }
}
