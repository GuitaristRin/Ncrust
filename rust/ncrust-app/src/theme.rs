// 主题：Ncrust 的 6 个强调色 × 3 种模式，映射到 Kanesumi `MetroTheme`。
//
// 强调色取值与 Android `themeColorPresets` 一致（spec/design/tokens.json 同源），
// 直角、纯色、无渐变；深浅两套底色由 Kanesumi 的 `ColorScheme` 派生。

use kanesumi_core::{Accent, ColorScheme, MetroTheme};

pub const THEME_COLORS: [(&str, &str); 6] = [
    ("云杉", "1DB954"),
    ("钴蓝", "3B82F6"),
    ("绯红", "EF4444"),
    ("琥珀", "F59E0B"),
    ("堇紫", "8B5CF6"),
    ("素白", "FFFFFF"),
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum ThemeMode {
    #[default]
    Dark,
    Light,
    System,
}

impl ThemeMode {
    pub fn from_name(name: &str) -> Self {
        match name {
            "light" => Self::Light,
            "system" => Self::System,
            _ => Self::Dark,
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            Self::Dark => "dark",
            Self::Light => "light",
            Self::System => "system",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Dark => "深色",
            Self::Light => "浅色",
            Self::System => "跟随系统",
        }
    }
}

/// 依据设置构造 Kanesumi 主题。`system_dark` 只在 System 模式下生效。
pub fn build(accent_index: usize, mode: ThemeMode, system_dark: bool) -> MetroTheme {
    let (_, hex) = THEME_COLORS
        .get(accent_index)
        .copied()
        .unwrap_or(THEME_COLORS[0]);
    let scheme = match mode {
        ThemeMode::Dark => ColorScheme::Dark,
        ThemeMode::Light => ColorScheme::Light,
        ThemeMode::System => {
            if system_dark {
                ColorScheme::Dark
            } else {
                ColorScheme::Light
            }
        }
    };
    MetroTheme::for_scheme(scheme, Accent::parse(hex))
}
