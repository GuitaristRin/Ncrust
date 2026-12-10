// 云端数据模型：只保留客户端真正消费的字段。
//
// 网易响应在 REST / eapi 两条路径上字段名不同（`ar`/`artists`、`al`/`album`、
// `dt`/`duration`），解析一律经过本文件的 `from_value`，调用方不直接摸 JSON。
// 结构缺字段时取空值而不是报错：首页少一张封面不应该让整页失败。

use serde_json::Value;

fn text(v: &Value, key: &str) -> String {
    v.get(key)
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string()
}

fn number(v: &Value, key: &str) -> u64 {
    match v.get(key) {
        Some(Value::Number(n)) => n.as_u64().unwrap_or(0),
        Some(Value::String(s)) => s.parse().unwrap_or(0),
        _ => 0,
    }
}

fn signed(v: &Value, key: &str) -> i64 {
    match v.get(key) {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0),
        Some(Value::String(s)) => s.parse().unwrap_or(0),
        _ => 0,
    }
}

fn array<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    v.get(key)
        .and_then(Value::as_array)
        .map(Vec::as_slice)
        .unwrap_or(&[])
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Artist {
    pub id: u64,
    pub name: String,
}

impl Artist {
    pub fn from_value(v: &Value) -> Self {
        Self {
            id: number(v, "id"),
            name: text(v, "name"),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct AlbumRef {
    pub id: u64,
    pub name: String,
    pub cover_url: String,
}

impl AlbumRef {
    pub fn from_value(v: &Value) -> Self {
        Self {
            id: number(v, "id"),
            name: text(v, "name"),
            // 歌曲里的专辑对象用 picUrl；歌单/搜索的专辑卡用 picUrl 或 coverImgUrl。
            cover_url: {
                let pic = text(v, "picUrl");
                if pic.is_empty() {
                    text(v, "coverImgUrl")
                } else {
                    pic
                }
            },
        }
    }
}

/// 歌曲详情里的权益（只用于取链失败时解释原因）。
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Privilege {
    pub st: i64,
    pub pl: i64,
    pub fee: i64,
}

impl Privilege {
    pub fn from_value(v: &Value) -> Self {
        Self {
            st: signed(v, "st"),
            pl: signed(v, "pl"),
            fee: signed(v, "fee"),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Song {
    pub id: u64,
    pub name: String,
    pub artists: Vec<Artist>,
    pub album: AlbumRef,
    pub duration_ms: u64,
    pub fee: i64,
    pub privilege: Option<Privilege>,
}

impl Song {
    pub fn from_value(v: &Value) -> Self {
        let artists_raw = {
            let ar = array(v, "ar");
            if ar.is_empty() {
                array(v, "artists")
            } else {
                ar
            }
        };
        let album_raw = v.get("al").or_else(|| v.get("album"));
        let mut song = Self {
            id: number(v, "id"),
            name: text(v, "name"),
            artists: artists_raw.iter().map(Artist::from_value).collect(),
            album: album_raw.map(AlbumRef::from_value).unwrap_or_default(),
            duration_ms: {
                let dt = number(v, "dt");
                if dt == 0 { number(v, "duration") } else { dt }
            },
            fee: signed(v, "fee"),
            privilege: v.get("privilege").map(Privilege::from_value),
        };
        // eapi 的 v3/song/detail 会把权益放在并列的 privileges[]，由 api 层按 id 回填。
        if song.duration_ms == 0 {
            song.duration_ms = number(v, "duration");
        }
        song
    }

    /// 形如「周杰伦 / 方文山」的展示串。
    pub fn artist_names(&self) -> String {
        self.artists
            .iter()
            .map(|a| a.name.as_str())
            .filter(|n| !n.is_empty())
            .collect::<Vec<_>>()
            .join(" / ")
    }

    /// 所有艺术家 ID（歌手页跳转用）。
    pub fn artist_ids(&self) -> Vec<u64> {
        self.artists
            .iter()
            .map(|a| a.id)
            .filter(|id| *id != 0)
            .collect()
    }
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Playlist {
    pub id: u64,
    pub name: String,
    pub cover_url: String,
    pub track_count: u64,
    pub creator_name: String,
    pub creator_id: u64,
    pub description: String,
    pub tracks: Vec<Song>,
    pub track_ids: Vec<u64>,
    pub special_type: i64,
    pub subscribed: bool,
}

impl Playlist {
    pub fn from_value(v: &Value) -> Self {
        let creator = v.get("creator").cloned().unwrap_or(Value::Null);
        Self {
            id: number(v, "id"),
            name: text(v, "name"),
            cover_url: {
                let c = text(v, "coverImgUrl");
                if c.is_empty() { text(v, "picUrl") } else { c }
            },
            track_count: {
                let n = number(v, "trackCount");
                if n == 0 { number(v, "songCount") } else { n }
            },
            creator_name: text(&creator, "nickname"),
            creator_id: number(&creator, "userId"),
            description: text(v, "description"),
            tracks: array(v, "tracks").iter().map(Song::from_value).collect(),
            track_ids: array(v, "trackIds")
                .iter()
                .map(|t| number(t, "id"))
                .filter(|id| *id != 0)
                .collect(),
            special_type: signed(v, "specialType"),
            subscribed: v
                .get("subscribed")
                .and_then(Value::as_bool)
                .unwrap_or(false),
        }
    }

    /// 「我喜欢的音乐」：名称优先（不可改名），其次 specialType == 5。
    pub fn is_liked_playlist(&self) -> bool {
        self.name.contains("我喜欢的音乐")
            || self.name.contains("喜欢的音乐")
            || self.special_type == 5
    }
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Album {
    pub id: u64,
    pub name: String,
    pub cover_url: String,
    pub artists: Vec<Artist>,
    pub description: String,
    pub publish_time: u64,
    pub songs: Vec<Song>,
}

impl Album {
    pub fn from_value(v: &Value) -> Self {
        Self {
            id: number(v, "id"),
            name: text(v, "name"),
            cover_url: {
                let c = text(v, "picUrl");
                if c.is_empty() {
                    text(v, "coverImgUrl")
                } else {
                    c
                }
            },
            artists: array(v, "artists").iter().map(Artist::from_value).collect(),
            description: text(v, "description"),
            publish_time: number(v, "publishTime"),
            songs: array(v, "songs").iter().map(Song::from_value).collect(),
        }
    }
}

/// 搜索四类的合并结果。
#[derive(Debug, Clone, Default, PartialEq)]
pub struct SearchResults {
    pub songs: Vec<Song>,
    pub albums: Vec<AlbumRef>,
    pub artists: Vec<Artist>,
    pub playlists: Vec<Playlist>,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Lyric {
    pub lrc: String,
    pub translation: String,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Account {
    pub uid: u64,
    pub nickname: String,
    pub avatar_url: String,
    pub vip_type: i64,
}

impl Account {
    pub fn from_value(account: &Value, profile: &Value) -> Self {
        let uid = {
            let a = number(account, "id");
            if a == 0 { number(profile, "userId") } else { a }
        };
        Self {
            uid,
            nickname: text(profile, "nickname"),
            avatar_url: text(profile, "avatarUrl"),
            vip_type: signed(profile, "vipType"),
        }
    }
}

/// 单档 `song/enhance/player/url/v1` 的响应项。
#[derive(Debug, Clone, Default, PartialEq)]
pub struct SongUrl {
    pub id: u64,
    pub url: Option<String>,
    pub code: i64,
    pub level: Option<String>,
    pub fee: i64,
    pub br: u64,
    pub container: String,
    pub free_trial: Option<(u64, u64)>,
}

impl SongUrl {
    pub fn from_value(v: &Value) -> Self {
        let trial = v.get("freeTrialInfo").filter(|x| !x.is_null());
        Self {
            id: number(v, "id"),
            url: v
                .get("url")
                .and_then(Value::as_str)
                .filter(|s| !s.is_empty())
                .map(str::to_string),
            code: {
                let c = signed(v, "code");
                if c == 0 { 200 } else { c }
            },
            level: v
                .get("level")
                .and_then(Value::as_str)
                .filter(|s| !s.is_empty())
                .map(str::to_string),
            fee: signed(v, "fee"),
            br: number(v, "br"),
            container: text(v, "type"),
            free_trial: trial.map(|t| (number(t, "start"), number(t, "end"))),
        }
    }

    pub fn has_url(&self) -> bool {
        self.code == 200 && self.url.is_some()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn song_parses_rest_shape() {
        let v = json!({
            "id": 1, "name": "晴天", "dt": 269000, "fee": 8,
            "ar": [{"id": 6452, "name": "周杰伦"}],
            "al": {"id": 2, "name": "叶惠美", "picUrl": "http://p1/x.jpg"}
        });
        let s = Song::from_value(&v);
        assert_eq!(s.id, 1);
        assert_eq!(s.artist_names(), "周杰伦");
        assert_eq!(s.album.name, "叶惠美");
        assert_eq!(s.duration_ms, 269000);
    }

    #[test]
    fn liked_playlist_detection() {
        let v = json!({"id": 9, "name": "我喜欢的音乐", "specialType": 5});
        assert!(Playlist::from_value(&v).is_liked_playlist());
        let other = json!({"id": 10, "name": "通勤", "specialType": 0});
        assert!(!Playlist::from_value(&other).is_liked_playlist());
    }
}
