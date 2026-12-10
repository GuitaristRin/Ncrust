// 音质阶梯：7 级偏好顺序、降级序列、FLAC 门控与出错降一档。
//
// 规则真源 `spec/fixtures/quality/README.md`，测试读同目录夹具。
// 这里刻意保留两条**不同**的顺序：取链降级（dolby→hires→lossless…）与
// 播放失败降一档（dolby→jyeffect→hires→lossless…）。二者不可合并。

/// 偏好索引顺序（与设置页的 0..6 一一对应）。
pub const LEVELS: [&str; 7] = [
    "standard", "higher", "exhigh", "lossless", "hires", "jyeffect", "dolby",
];

/// 设备解不了 FLAC 时剔除的档位（dolby 是 mp4/EAC3，不剔除）。
pub const FLAC_TIERS: [&str; 3] = ["lossless", "hires", "jyeffect"];

/// 播放失败后「降一档」的固定顺序。
pub const RETRY_ORDER: [&str; 7] = [
    "dolby", "jyeffect", "hires", "lossless", "exhigh", "higher", "standard",
];

/// 偏好索引 → 档位；越界按默认无损（与 Android 默认 Wi-Fi 档一致）。
pub fn preference_level(index: usize) -> &'static str {
    LEVELS.get(index).copied().unwrap_or("lossless")
}

/// 档位在 7 级阶梯中的排名（越大越高）；未知档位返回 None。
pub fn rank(level: &str) -> Option<usize> {
    LEVELS.iter().position(|l| *l == level)
}

/// 取链时依次尝试的档位序列。未知档位保留自身并按其名称降级（sky → lossless …）。
pub fn fallback_levels(requested: &str, supports_flac: bool) -> Vec<String> {
    let base: Vec<&str> = match requested {
        "dolby" => vec!["dolby", "hires", "lossless", "exhigh", "higher", "standard"],
        "jyeffect" => vec!["jyeffect", "lossless", "exhigh", "higher", "standard"],
        "hires" => vec!["hires", "lossless", "exhigh", "higher", "standard"],
        "lossless" => vec!["lossless", "exhigh", "higher", "standard"],
        "exhigh" => vec!["exhigh", "higher", "standard"],
        "higher" => vec!["higher", "standard"],
        "standard" => vec!["standard"],
        other => {
            // 未知档位：自身打头，再走无损以下的常规阶梯。
            let mut v = vec![other];
            v.extend_from_slice(&["lossless", "exhigh", "higher", "standard"]);
            v
        }
    };
    base.into_iter()
        .filter(|level| supports_flac || !FLAC_TIERS.contains(level))
        .map(str::to_string)
        .collect()
}

/// 播放失败后降一档；standard 返回 None（上层跳歌）。
pub fn retry_next(level: &str) -> Option<&'static str> {
    match RETRY_ORDER.iter().position(|l| *l == level) {
        // 未知档位从 lossless 起降（与夹具 quality.retry.unknown-level 一致）。
        None => Some("lossless"),
        Some(i) if i + 1 < RETRY_ORDER.len() => Some(RETRY_ORDER[i + 1]),
        Some(_) => None,
    }
}

/// 界面上显示的中文档位名。
pub fn display_name(level: &str) -> &'static str {
    match level {
        "standard" => "压缩",
        "higher" => "较好",
        "exhigh" => "更好",
        "lossless" => "无损",
        "hires" => "高解析",
        "jyeffect" => "高清环绕声",
        "dolby" => "杜比全景声",
        _ => "未知音质",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn flac_gate_keeps_dolby() {
        assert_eq!(
            fallback_levels("dolby", false),
            vec!["dolby", "exhigh", "higher", "standard"]
        );
    }

    #[test]
    fn retry_ladder_is_not_fetch_ladder() {
        assert_eq!(retry_next("dolby"), Some("jyeffect"));
        assert_eq!(retry_next("standard"), None);
        assert_eq!(retry_next("sky"), Some("lossless"));
    }
}
