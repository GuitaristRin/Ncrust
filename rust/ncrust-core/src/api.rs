// 网易云 API 客户端：REST 表单 / GET、eapi（AES-128-ECB + MD5）、weapi（降级路径）、
// 扫码登录的 PC 客户端身份。
//
// 端点与参数真源是 `spec/api/endpoints.md`；行为边界（例如绝不回退 outer/url）见
// `spec/api/entitlement.md`。这里只做阻塞请求，由 UI 侧的网络工作线程调用。

use std::time::Duration;

use serde_json::{Map, Value, json};

use crate::crypto;
use crate::entitlement::{self, Entitlement};
use crate::models::{
    Account, Album, AlbumRef, Artist, Lyric, Playlist, Privilege, SearchResults, Song, SongUrl,
};
use crate::quality;

pub const BASE_URL: &str = "https://music.163.com";
pub const API_URL: &str = "https://interface.music.163.com";
pub const INTERFACE_URL: &str = "https://interface3.music.163.com";
pub const INTERFACE_PC_URL: &str = "https://interfacepc.music.163.com";

const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
const PC_UA: &str = "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/3.1.29.205117";

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("网络错误：{0}")]
    Http(String),
    #[error("接口返回 {code}：{msg}")]
    Business { code: i64, msg: String },
    #[error("登录状态已失效")]
    NotLoggedIn,
    #[error("响应解析失败：{0}")]
    Parse(String),
    #[error("加密失败：{0}")]
    Crypto(String),
}

pub type Result<T> = std::result::Result<T, Error>;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchKind {
    Song,
    Album,
    Artist,
    Playlist,
}

impl SearchKind {
    pub fn type_code(self) -> u32 {
        match self {
            Self::Song => 1,
            Self::Album => 10,
            Self::Artist => 100,
            Self::Playlist => 1000,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QrPoll {
    pub code: i64,
    pub cookie: Option<String>,
}

/// 一次取链结果（可播放 URL 或不可播原因）。
#[derive(Debug, Clone, PartialEq)]
pub struct ResolvedSongUrl {
    pub url: Option<String>,
    pub requested_level: String,
    pub actual_level: String,
    pub container: String,
    pub br: u64,
    pub entitlement: Entitlement,
}

pub struct Client {
    agent: ureq::Agent,
    cookie: Option<String>,
    /// 扫码登录用的设备 id；进程内稳定，不落盘。
    device_id: String,
}

impl Client {
    pub fn new(cookie: Option<String>) -> Self {
        let agent = ureq::AgentBuilder::new()
            .timeout(Duration::from_secs(25))
            .build();
        Self {
            agent,
            cookie: cookie.filter(|c| !c.trim().is_empty()),
            device_id: random_hex(16),
        }
    }

    pub fn cookie(&self) -> Option<&str> {
        self.cookie.as_deref()
    }

    pub fn set_cookie(&mut self, cookie: Option<String>) {
        self.cookie = cookie.filter(|c| !c.trim().is_empty());
    }

    pub fn has_cookie(&self) -> bool {
        self.cookie.is_some()
    }

    // ── HTTP 基座 ───────────────────────────────────────────────────────────

    fn common_headers(&self, req: ureq::Request) -> ureq::Request {
        let req = req
            .set("User-Agent", UA)
            .set("Referer", "https://music.163.com/");
        match &self.cookie {
            Some(cookie) => req.set("Cookie", cookie),
            None => req,
        }
    }

    fn read_body(response: ureq::Response) -> Result<String> {
        response
            .into_string()
            .map_err(|e| Error::Http(format!("读取响应失败：{e}")))
    }

    fn post_form(&self, url: &str, pairs: &[(&str, &str)]) -> Result<String> {
        let response = self
            .common_headers(self.agent.post(url))
            .send_form(pairs)
            .map_err(map_ureq_error)?;
        Self::read_body(response)
    }

    fn get(&self, url: &str) -> Result<String> {
        let response = self
            .common_headers(self.agent.get(url))
            .call()
            .map_err(map_ureq_error)?;
        Self::read_body(response)
    }

    fn eapi_raw(
        &self,
        path_or_url: &str,
        payload: &Map<String, Value>,
        use_interface: bool,
    ) -> Result<Value> {
        let host = if use_interface {
            INTERFACE_URL
        } else {
            API_URL
        };
        let full_url = if path_or_url.starts_with("http") {
            path_or_url.to_string()
        } else {
            format!("{host}{path_or_url}")
        };
        let payload_json = Value::Object(payload.clone()).to_string();
        let params = crypto::eapi_encrypt(&full_url, &payload_json);
        let body = self.post_form(&full_url, &[("params", params.as_str())])?;
        parse_json(&body)
    }

    fn eapi(&self, path: &str, payload: &[(&str, &str)]) -> Result<Value> {
        let map: Map<String, Value> = payload
            .iter()
            .map(|(k, v)| ((*k).to_string(), Value::String((*v).to_string())))
            .collect();
        self.eapi_raw(path, &map, false)
    }

    fn weapi(&self, path: &str, payload: &[(&str, &str)]) -> Result<Value> {
        let sec_key = random_ascii(16);
        let mut map: Map<String, Value> = payload
            .iter()
            .map(|(k, v)| ((*k).to_string(), Value::String((*v).to_string())))
            .collect();
        // weapi 需要 csrf_token（来自 cookie 的 __csrf）；匿名时为空串。
        map.entry("csrf_token".to_string())
            .or_insert_with(|| Value::String(self.csrf_token()));
        let json = Value::Object(map).to_string();
        let (params, enc_sec_key) = crypto::weapi_encrypt(&json, &sec_key);
        let url = format!("{}{}", BASE_URL, path.replace("/api/", "/weapi/"));
        let body = self.post_form(
            &url,
            &[
                ("params", params.as_str()),
                ("encSecKey", enc_sec_key.as_str()),
            ],
        )?;
        parse_json(&body)
    }

    fn csrf_token(&self) -> String {
        self.cookie
            .as_deref()
            .and_then(|c| {
                c.split(';').find_map(|part| {
                    let mut kv = part.trim().splitn(2, '=');
                    let key = kv.next()?.trim();
                    let value = kv.next().unwrap_or("").trim();
                    (key == "__csrf").then(|| value.to_string())
                })
            })
            .unwrap_or_default()
    }

    // ── 读取端点 ────────────────────────────────────────────────────────────

    pub fn search(&self, keyword: &str, kind: SearchKind, limit: u32) -> Result<SearchResults> {
        let body = self.post_form(
            &format!("{BASE_URL}/api/cloudsearch/pc"),
            &[
                ("s", keyword),
                ("type", kind.type_code().to_string().as_str()),
                ("limit", limit.to_string().as_str()),
                ("offset", "0"),
            ],
        )?;
        let json = parse_json(&body)?;
        ensure_ok(&json)?;
        let result = json.get("result").cloned().unwrap_or(Value::Null);
        let mut out = SearchResults::default();
        match kind {
            SearchKind::Song => {
                out.songs = song_list(&result, "songs");
            }
            SearchKind::Album => {
                out.albums = array(&result, "albums")
                    .iter()
                    .map(AlbumRef::from_value)
                    .collect();
            }
            SearchKind::Artist => {
                out.artists = array(&result, "artists")
                    .iter()
                    .map(Artist::from_value)
                    .collect();
            }
            SearchKind::Playlist => {
                out.playlists = array(&result, "playlists")
                    .iter()
                    .map(Playlist::from_value)
                    .collect();
            }
        }
        Ok(out)
    }

    pub fn song_detail(&self, ids: &[u64]) -> Result<Vec<Song>> {
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        let c: Vec<String> = ids.iter().map(|id| format!("{{\"id\":{id}}}")).collect();
        let body = self.post_form(
            &format!("{BASE_URL}/api/v3/song/detail"),
            &[("c", format!("[{}]", c.join(",")).as_str())],
        )?;
        let json = parse_json(&body)?;
        ensure_ok(&json)?;
        let mut songs = song_list(&json, "songs");
        attach_privileges(&mut songs, &json);
        Ok(songs)
    }

    pub fn lyric(&self, id: u64) -> Result<Lyric> {
        let id = id.to_string();
        let body = self.post_form(
            &format!("{BASE_URL}/api/song/lyric"),
            &[
                ("id", id.as_str()),
                ("cp", "false"),
                ("tv", "-1"),
                ("lv", "-1"),
                ("rv", "0"),
                ("kv", "0"),
                ("yv", "0"),
                ("ytv", "0"),
                ("yrv", "0"),
            ],
        )?;
        let json = parse_json(&body)?;
        Ok(Lyric {
            lrc: json
                .pointer("/lrc/lyric")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
            translation: json
                .pointer("/tlyric/lyric")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
        })
    }

    pub fn playlist_detail(&self, id: u64) -> Result<Playlist> {
        let id = id.to_string();
        let json = self.eapi(
            "/eapi/v6/playlist/detail",
            &[("id", id.as_str()), ("n", "1000"), ("s", "0")],
        )?;
        ensure_ok(&json)?;
        let playlist = json.get("playlist").cloned().unwrap_or(Value::Null);
        Ok(Playlist::from_value(&playlist))
    }

    pub fn album(&self, id: u64) -> Result<Album> {
        let body = self.get(&format!("{BASE_URL}/api/v1/album/{id}"))?;
        let json = parse_json(&body)?;
        ensure_ok(&json)?;
        let album = json.get("album").cloned().unwrap_or(Value::Null);
        Ok(Album::from_value(&album))
    }

    pub fn personalized(&self, limit: u32) -> Result<Vec<Playlist>> {
        let body = self.get(&format!(
            "{BASE_URL}/api/personalized/playlist?limit={limit}"
        ))?;
        let json = parse_json(&body)?;
        ensure_ok(&json)?;
        Ok(array(&json, "result")
            .iter()
            .map(Playlist::from_value)
            .collect())
    }

    pub fn new_songs(&self, limit: u32) -> Result<Vec<Song>> {
        let body = self.get(&format!(
            "{BASE_URL}/api/v1/discovery/new/songs?limit={limit}&offset=0"
        ))?;
        let json = parse_json(&body)?;
        ensure_ok(&json)?;
        let songs = song_list(&json, "data");
        Ok(songs)
    }

    pub fn daily_songs(&self) -> Result<Vec<Song>> {
        let json = self.eapi("/eapi/v2/discovery/recommend/songs", &[])?;
        ensure_ok(&json)?;
        let mut songs = song_list(&json, "recommend");
        if songs.is_empty() {
            songs = song_list(&json, "data");
        }
        attach_privileges(&mut songs, &json);
        Ok(songs)
    }

    pub fn recommend_playlists(&self) -> Result<Vec<Playlist>> {
        let json = self.eapi("/eapi/v1/discovery/recommend/resource", &[])?;
        ensure_ok(&json)?;
        Ok(array(&json, "recommend")
            .iter()
            .map(Playlist::from_value)
            .collect())
    }

    pub fn personal_fm(&self) -> Result<Vec<Song>> {
        let json = self.eapi("/eapi/v1/radio/get", &[])?;
        ensure_ok(&json)?;
        let mut songs = Vec::new();
        for item in array(&json, "data") {
            let song = item.get("song").filter(|s| !s.is_null()).unwrap_or(item);
            songs.push(Song::from_value(song));
        }
        attach_privileges(&mut songs, &json);
        Ok(songs)
    }

    pub fn similar(&self, song_id: u64, limit: u32) -> Result<Vec<Song>> {
        let id = song_id.to_string();
        let limit_text = limit.to_string();
        let primary = self.eapi(
            "/eapi/v1/discovery/similarSong",
            &[
                ("songid", id.as_str()),
                ("limit", limit_text.as_str()),
                ("offset", "0"),
            ],
        );
        if let Ok(json) = primary {
            let songs = song_list(&json, "songs");
            if !songs.is_empty() {
                return Ok(songs);
            }
        }
        let json = self.weapi(
            "/api/discovery/simiSong",
            &[
                ("songid", id.as_str()),
                ("limit", limit_text.as_str()),
                ("offset", "0"),
            ],
        )?;
        Ok(song_list(&json, "songs"))
    }

    /// 返回 None 表示服务端明确「未登录」（account 为 null）。
    pub fn account(&self) -> Result<Option<Account>> {
        let json = self.eapi("/eapi/w/nuser/account/get", &[])?;
        if json.get("code").and_then(Value::as_i64) == Some(301) {
            return Err(Error::NotLoggedIn);
        }
        ensure_ok(&json)?;
        let account = json.get("account").filter(|a| !a.is_null());
        let Some(account) = account else {
            return Ok(None);
        };
        let profile = json.get("profile").cloned().unwrap_or(Value::Null);
        Ok(Some(Account::from_value(account, &profile)))
    }

    pub fn user_playlists(&self, uid: u64) -> Result<Vec<Playlist>> {
        let uid = uid.to_string();
        let json = self.eapi(
            "/eapi/user/playlist",
            &[
                ("uid", uid.as_str()),
                ("limit", "1000"),
                ("offset", "0"),
                ("includeVideo", "false"),
            ],
        )?;
        ensure_ok(&json)?;
        Ok(array(&json, "playlist")
            .iter()
            .map(Playlist::from_value)
            .collect())
    }

    pub fn vip_info(&self, uid: u64) -> Result<Value> {
        let uid = uid.to_string();
        self.weapi(
            "/api/music-vip-membership/client/vip/info",
            &[("userId", uid.as_str())],
        )
    }

    // ── 取链 ────────────────────────────────────────────────────────────────

    /// 请求单档 URL。`code != 200` 或 url 为空都算这一档没有结果（继续降级）。
    fn song_url_at(&self, id: u64, level: &str) -> Result<SongUrl> {
        let ids = format!("[{id}]");
        let header = json!({
            "os": "pc",
            "appver": "",
            "osver": "",
            "deviceId": "pyncm!",
            "requestId": rand::random::<u32>().to_string(),
        })
        .to_string();
        let encode = if level == "dolby" { "mp4" } else { "flac" };
        let mut payload = Map::new();
        payload.insert("ids".into(), Value::String(ids));
        payload.insert("level".into(), Value::String(level.to_string()));
        payload.insert("header".into(), Value::String(header));
        payload.insert("encodeType".into(), Value::String(encode.to_string()));
        let json = self.eapi_raw("/eapi/song/enhance/player/url/v1", &payload, true)?;
        ensure_ok(&json)?;
        let item = array(&json, "data").first().cloned().unwrap_or(Value::Null);
        if item.is_null() {
            return Err(Error::Parse("取链响应没有 data[0]".into()));
        }
        Ok(SongUrl::from_value(&item))
    }

    /// 按音质阶梯逐档取链。所有档位失败时仍返回结果（url None + 原因），由调用方决定跳歌。
    /// **绝不**回退到 `song/media/outer/url`（302→404 HTML，会一直缓冲）。
    pub fn resolve_song_url(
        &self,
        song_id: u64,
        requested_level: &str,
        supports_flac: bool,
        session_valid: bool,
        privilege: Option<&Privilege>,
    ) -> Result<ResolvedSongUrl> {
        let levels = quality::fallback_levels(requested_level, supports_flac);
        let first = levels
            .first()
            .cloned()
            .unwrap_or_else(|| requested_level.to_string());
        let mut last: Option<SongUrl> = None;
        for level in &levels {
            let Ok(item) = self.song_url_at(song_id, level) else {
                continue;
            };
            last = Some(item.clone());
            if item.has_url() {
                let actual = item.level.clone().unwrap_or_else(|| level.clone());
                let entitlement = entitlement::classify(&first, session_valid, &item, privilege);
                return Ok(ResolvedSongUrl {
                    url: item.url,
                    requested_level: first,
                    actual_level: actual,
                    container: item.container,
                    br: item.br,
                    entitlement,
                });
            }
        }
        let item = last.unwrap_or_default();
        let entitlement = entitlement::classify(&first, session_valid, &item, privilege);
        Ok(ResolvedSongUrl {
            url: None,
            requested_level: first,
            actual_level: item.level.unwrap_or_default(),
            container: String::new(),
            br: 0,
            entitlement,
        })
    }

    // ── 扫码登录（eapi + PC 客户端身份） ───────────────────────────────────

    /// 申请二维码 key。返回二维码内容（`https://music.163.com/login?codekey=<unikey>`）。
    pub fn qr_unikey(&self) -> Result<String> {
        let json = self.eapi_pc("/api/login/qrcode/unikey", "\"type\":3")?;
        if json.get("code").and_then(Value::as_i64) != Some(200) {
            return Err(Error::Business {
                code: json.get("code").and_then(Value::as_i64).unwrap_or(-1),
                msg: json
                    .get("message")
                    .and_then(Value::as_str)
                    .unwrap_or("申请二维码失败")
                    .to_string(),
            });
        }
        json.get("unikey")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
            .map(|s| s.to_string())
            .ok_or_else(|| Error::Parse("响应缺少 unikey".into()))
    }

    /// 轮询扫码状态：800 过期 / 801 待扫 / 802 已扫待确认 / 803 成功。
    pub fn qr_check(&self, key: &str) -> Result<QrPoll> {
        let fields = format!("\"key\":{},\"type\":3", json!(key));
        let response = self.eapi_pc_response("/api/login/qrcode/client/login", &fields)?;
        // 头必须在读体之前取：`into_string` 会消费响应。
        let set_cookies: Vec<String> = response
            .all("set-cookie")
            .iter()
            .map(|v| (*v).to_string())
            .collect();
        let body = response
            .into_string()
            .map_err(|e| Error::Http(format!("读取扫码响应失败：{e}")))?;
        let json = parse_json(&body)?;
        let code = json.get("code").and_then(Value::as_i64).unwrap_or(-1);
        let cookie = if code == 803 {
            extract_session_cookie(&set_cookies)
        } else {
            None
        };
        Ok(QrPoll { code, cookie })
    }

    fn eapi_pc(&self, path: &str, fields_json: &str) -> Result<Value> {
        let response = self.eapi_pc_response(path, fields_json)?;
        let body = response
            .into_string()
            .map_err(|e| Error::Http(format!("读取响应失败：{e}")))?;
        parse_json(&body)
    }

    fn eapi_pc_response(&self, path: &str, fields_json: &str) -> Result<ureq::Response> {
        let header = self.pc_header();
        let header_json = Value::Object(
            header
                .iter()
                .map(|(k, v)| ((*k).to_string(), Value::String((*v).to_string())))
                .collect(),
        )
        .to_string();
        let payload = format!("{{{fields_json},\"e_r\":false,\"header\":{header_json}}}");
        // 签名用 /api/ 形态（eapi_encrypt 内部再重写）；实际 POST 打 /eapi/ 端点。
        let sign_url = format!("{INTERFACE_PC_URL}{path}");
        let params = crypto::eapi_encrypt(&sign_url, &payload);
        let unikey_path = path.strip_prefix("/api/").unwrap_or(path);
        let full_url = format!("{INTERFACE_PC_URL}/eapi/{unikey_path}");
        let cookie = header
            .iter()
            .map(|(k, v)| format!("{}={}", encode_component(k), encode_component(v)))
            .collect::<Vec<_>>()
            .join("; ");
        self.agent
            .post(&full_url)
            .set("User-Agent", PC_UA)
            .set("Cookie", &cookie)
            .send_form(&[("params", params.as_str())])
            .map_err(map_ureq_error)
    }

    fn pc_header(&self) -> Vec<(&'static str, String)> {
        let now_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0);
        vec![
            (
                "osver",
                "Microsoft-Windows-10-Professional-build-19045-64bit".into(),
            ),
            ("deviceId", self.device_id.clone()),
            ("os", "pc".into()),
            ("appver", "3.1.17.204416".into()),
            ("versioncode", "140".into()),
            ("mobilename", String::new()),
            ("buildver", (now_ms / 1000).to_string()),
            ("resolution", "1920x1080".into()),
            ("__csrf", String::new()),
            ("channel", "netease".into()),
            (
                "requestId",
                format!("{now_ms}_{:04}", rand::random::<u16>() % 1000),
            ),
        ]
    }
}

// 扫码响应取 Set-Cookie：只保留 `MUSIC_U` 非空的会话，同名项后者覆盖前者。
fn extract_session_cookie(headers: &[String]) -> Option<String> {
    let mut pairs: Vec<(String, String)> = Vec::new();
    for header in headers {
        let first = header.split(';').next().unwrap_or("").trim();
        let Some((key, value)) = first.split_once('=') else {
            continue;
        };
        let key = key.trim().to_string();
        let value = value.trim().to_string();
        // 同名 cookie 保留最后一个非空值（803 可能同时给删除写法的空 MUSIC_U）。
        if let Some(existing) = pairs.iter_mut().find(|(k, _)| *k == key) {
            if !value.is_empty() {
                existing.1 = value;
            }
        } else {
            pairs.push((key, value));
        }
    }
    let has_music_u = pairs.iter().any(|(k, v)| k == "MUSIC_U" && !v.is_empty());
    if !has_music_u {
        return None;
    }
    Some(
        pairs
            .into_iter()
            .filter(|(_, v)| !v.is_empty())
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; "),
    )
}

fn map_ureq_error(error: ureq::Error) -> Error {
    match error {
        ureq::Error::Status(code, response) => {
            let body = response.into_string().unwrap_or_default();
            let message = serde_json::from_str::<Value>(&body)
                .ok()
                .and_then(|v| v.get("message").and_then(Value::as_str).map(str::to_string))
                .unwrap_or_else(|| body.chars().take(120).collect());
            Error::Business {
                code: code as i64,
                msg: message,
            }
        }
        ureq::Error::Transport(t) => Error::Http(t.to_string()),
    }
}

fn parse_json(body: &str) -> Result<Value> {
    if let Ok(value) = serde_json::from_str::<Value>(body) {
        return Ok(value);
    }
    // 部分写接口回加密响应；读接口不该走这里，但兜底比直接失败有用。
    if let Ok(plain) = crypto::eapi_decrypt_response(body) {
        return serde_json::from_str(&plain)
            .map_err(|e| Error::Parse(format!("解密后仍不是 JSON：{e}")));
    }
    Err(Error::Parse(format!(
        "响应不是 JSON：{}",
        body.chars().take(120).collect::<String>()
    )))
}

fn ensure_ok(json: &Value) -> Result<()> {
    match json.get("code").and_then(Value::as_i64) {
        None | Some(200) | Some(502) => Ok(()),
        Some(301) => Err(Error::NotLoggedIn),
        Some(code) => Err(Error::Business {
            code,
            msg: json
                .get("message")
                .or_else(|| json.get("msg"))
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string(),
        }),
    }
}

fn array<'a>(json: &'a Value, key: &str) -> &'a [Value] {
    json.get(key)
        .and_then(Value::as_array)
        .map(Vec::as_slice)
        .unwrap_or(&[])
}

fn song_list(json: &Value, key: &str) -> Vec<Song> {
    array(json, key).iter().map(Song::from_value).collect()
}

fn attach_privileges(songs: &mut [Song], json: &Value) {
    let privileges = array(json, "privileges");
    if privileges.is_empty() {
        return;
    }
    for song in songs {
        if song.privilege.is_some() {
            continue;
        }
        song.privilege = privileges
            .iter()
            .find(|p| p.get("id").and_then(Value::as_u64) == Some(song.id))
            .map(Privilege::from_value);
    }
}

fn random_hex(bytes: usize) -> String {
    use rand::RngCore;
    let mut buf = vec![0u8; bytes];
    rand::thread_rng().fill_bytes(&mut buf);
    hex::encode(buf)
}

fn random_ascii(len: usize) -> String {
    use rand::Rng;
    const CHARS: &[u8] = b"abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    let mut rng = rand::thread_rng();
    (0..len)
        .map(|_| CHARS[rng.gen_range(0..CHARS.len())] as char)
        .collect()
}

fn encode_component(value: &str) -> String {
    use percent_encoding::{NON_ALPHANUMERIC, utf8_percent_encode};
    utf8_percent_encode(value, NON_ALPHANUMERIC).to_string()
}
