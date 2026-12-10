// 本地设置与路径。
//
// 首发的持久化边界：设置与登录 Cookie 都写在 `~/.config/ncrust/settings.json`
// （0600，原子替换）；音频缓存写 `~/.cache/ncrust/audio`。没有数据库，没有后台服务。
// 环境变量 `NCRUST_COOKIE` 可覆盖文件里的 Cookie（方便本机验证，不写进日志）。

use std::fs;
use std::io::Write;
use std::path::PathBuf;

use serde::{Deserialize, Serialize};

use crate::strings::Lang;
use crate::theme::ThemeMode;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    pub accent_index: usize,
    pub theme_mode: String,
    pub lang: String,
    /// 偏好索引 0..6（参 spec/fixtures/quality）。
    pub quality_index: usize,
    pub volume: f32,
    pub cookie: Option<String>,
    pub search_history: Vec<String>,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            accent_index: 0,
            theme_mode: "dark".into(),
            lang: "zh".into(),
            quality_index: 3,
            volume: 0.9,
            cookie: None,
            search_history: Vec::new(),
        }
    }
}

impl Settings {
    pub fn theme_mode(&self) -> ThemeMode {
        ThemeMode::from_name(&self.theme_mode)
    }

    pub fn lang(&self) -> Lang {
        Lang::from_name(&self.lang)
    }

    pub fn quality_index(&self) -> usize {
        self.quality_index.min(6)
    }

    pub fn volume(&self) -> f32 {
        self.volume.clamp(0.0, 1.0)
    }

    pub fn cookie(&self) -> Option<String> {
        std::env::var("NCRUST_COOKIE")
            .ok()
            .filter(|c| !c.trim().is_empty())
            .or_else(|| self.cookie.clone().filter(|c| !c.trim().is_empty()))
    }

    pub fn remember_search(&mut self, query: &str) {
        let query = query.trim();
        if query.is_empty() {
            return;
        }
        self.search_history.retain(|q| q != query);
        self.search_history.insert(0, query.to_string());
        self.search_history.truncate(10);
    }
}

pub fn config_dir() -> PathBuf {
    if let Ok(dir) = std::env::var("XDG_CONFIG_HOME") {
        PathBuf::from(dir).join("ncrust")
    } else {
        home().join(".config/ncrust")
    }
}

pub fn cache_dir() -> PathBuf {
    if let Ok(dir) = std::env::var("XDG_CACHE_HOME") {
        PathBuf::from(dir).join("ncrust")
    } else {
        home().join(".cache/ncrust")
    }
}

fn home() -> PathBuf {
    std::env::var("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("."))
}

pub fn settings_path() -> PathBuf {
    config_dir().join("settings.json")
}

pub fn audio_cache_dir() -> PathBuf {
    cache_dir().join("audio")
}

pub fn load() -> Settings {
    let path = settings_path();
    let Ok(text) = fs::read_to_string(&path) else {
        return Settings::default();
    };
    serde_json::from_str(&text).unwrap_or_else(|e| {
        log::warn!("设置文件解析失败（使用默认值）：{}：{e}", path.display());
        Settings::default()
    })
}

pub fn save(settings: &Settings) {
    let dir = config_dir();
    if let Err(e) = fs::create_dir_all(&dir) {
        log::error!("创建配置目录失败：{}：{e}", dir.display());
        return;
    }
    let path = settings_path();
    let tmp = dir.join("settings.json.tmp");
    let Ok(text) = serde_json::to_string_pretty(settings) else {
        log::error!("设置序列化失败");
        return;
    };
    let result = (|| -> std::io::Result<()> {
        let mut file = fs::File::create(&tmp)?;
        file.write_all(text.as_bytes())?;
        file.sync_all()?;
        drop(file);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&tmp, fs::Permissions::from_mode(0o600))?;
        }
        fs::rename(&tmp, &path)?;
        Ok(())
    })();
    if let Err(e) = result {
        log::error!("写入设置失败：{}：{e}", path.display());
    }
}

/// 音频缓存文件路径：`<cache>/audio/<id>-<level>.<ext>`。
pub fn audio_cache_path(song_id: u64, level: &str, container: &str) -> PathBuf {
    let ext = match container {
        "mp4" => "m4a",
        "flac" => "flac",
        "wav" => "wav",
        _ => "mp3",
    };
    audio_cache_dir().join(format!("{song_id}-{level}.{ext}"))
}

/// 清理缓存到约 2 GiB 以内（按修改时间从旧到新删）。
pub fn trim_audio_cache(max_bytes: u64) {
    let dir = audio_cache_dir();
    let Ok(entries) = fs::read_dir(&dir) else {
        return;
    };
    let mut files: Vec<(std::time::SystemTime, u64, PathBuf)> = entries
        .filter_map(Result::ok)
        .filter_map(|entry| {
            let meta = entry.metadata().ok()?;
            meta.is_file().then(|| {
                (
                    meta.modified().unwrap_or(std::time::UNIX_EPOCH),
                    meta.len(),
                    entry.path(),
                )
            })
        })
        .collect();
    let total: u64 = files.iter().map(|(_, len, _)| *len).sum();
    if total <= max_bytes {
        return;
    }
    files.sort_by_key(|(time, _, _)| *time);
    let mut remaining = total;
    for (_, len, path) in files {
        if remaining <= max_bytes {
            break;
        }
        if fs::remove_file(&path).is_ok() {
            remaining = remaining.saturating_sub(len);
        }
    }
}
