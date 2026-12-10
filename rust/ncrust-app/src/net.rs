// 网络工作线程：UI 只发请求、收结果，绝不在渲染线程做阻塞 IO。
//
// 每个请求都带 `seq`；UI 只接受自己最后一次发出的序号，慢响应不会覆盖新页面。
// 线程持有一个 `Client`，Cookie 变更经 `Req::SetCookie` 推给它。

use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::mpsc::{Receiver, Sender, channel};

use kanesumi_canvas::icon::Icon;

use ncrust_core::api::ResolvedSongUrl;
use ncrust_core::entitlement::VipState;
use ncrust_core::models::{Account, Album, Playlist, Privilege, SearchResults, Song};
use ncrust_core::session::SessionState;
use ncrust_core::{Client, SearchKind};

use crate::config;

#[derive(Debug, Clone)]
pub enum Req {
    SetCookie(Option<String>),
    Home {
        seq: u64,
        has_cookie: bool,
        session_valid: bool,
    },
    Search {
        seq: u64,
        keyword: String,
        kind: SearchKind,
    },
    Playlist {
        seq: u64,
        id: u64,
    },
    Album {
        seq: u64,
        id: u64,
    },
    Library {
        seq: u64,
        uid: u64,
    },
    Resolve {
        seq: u64,
        song_id: u64,
        level: String,
        supports_flac: bool,
        session_valid: bool,
        privilege: Option<Privilege>,
    },
    Similar {
        seq: u64,
        song_id: u64,
    },
    Lyric {
        seq: u64,
        song_id: u64,
    },
    Cover {
        url: String,
    },
    QrKey,
    QrPoll {
        key: String,
    },
    Account,
    CheckLogin {
        seq: u64,
        cookie: String,
    },
    Shutdown,
}

#[derive(Debug, Clone, Default)]
pub struct HomeData {
    pub daily: Vec<Song>,
    pub playlists: Vec<Playlist>,
    pub new_songs: Vec<Song>,
    pub logged_in: bool,
}

#[derive(Debug, Clone)]
pub struct PlayReady {
    pub song_id: u64,
    pub path: Option<PathBuf>,
    pub resolved: ResolvedSongUrl,
}

pub enum Resp {
    Home {
        seq: u64,
        result: Result<HomeData, String>,
    },
    Search {
        seq: u64,
        result: Result<SearchResults, String>,
    },
    Playlist {
        seq: u64,
        id: u64,
        result: Result<Playlist, String>,
    },
    Album {
        seq: u64,
        id: u64,
        result: Result<Album, String>,
    },
    Library {
        seq: u64,
        result: Result<LibraryData, String>,
    },
    Resolve {
        seq: u64,
        result: Result<PlayReady, String>,
    },
    Similar {
        seq: u64,
        result: Result<Vec<Song>, String>,
    },
    Lyric {
        seq: u64,
        song_id: u64,
        result: Result<ncrust_core::models::Lyric, String>,
    },
    Cover {
        url: String,
        icon: Option<Icon>,
    },
    QrKey {
        result: Result<String, String>,
    },
    QrPoll {
        result: Result<(i64, Option<String>), String>,
    },
    Account {
        account: Option<Account>,
        session: SessionState,
    },
    LoginChecked {
        seq: u64,
        cookie: String,
        result: Result<Option<Account>, String>,
    },
}

#[derive(Debug, Clone, Default)]
pub struct LibraryData {
    pub account: Option<Account>,
    pub playlists: Vec<Playlist>,
    pub vip: Option<VipState>,
    pub session: SessionState,
}

const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

pub fn spawn(cookie: Option<String>) -> (Sender<Req>, Receiver<Resp>) {
    let (req_tx, req_rx) = channel::<Req>();
    let (resp_tx, resp_rx) = channel::<Resp>();
    std::thread::Builder::new()
        .name("ncrust-net".into())
        .spawn(move || {
            let mut client = Client::new(cookie);
            while let Ok(req) = req_rx.recv() {
                if matches!(req, Req::Shutdown) {
                    break;
                }
                if let Some(resp) = handle(&mut client, req)
                    && resp_tx.send(resp).is_err()
                {
                    break;
                }
            }
        })
        .expect("启动网络线程失败");
    (req_tx, resp_rx)
}

fn handle(client: &mut Client, req: Req) -> Option<Resp> {
    match req {
        Req::SetCookie(cookie) => {
            client.set_cookie(cookie);
            None
        }
        Req::Shutdown => None,
        Req::Home {
            seq,
            has_cookie,
            session_valid,
        } => {
            let result = (|| -> Result<HomeData, String> {
                let mut data = HomeData {
                    logged_in: session_valid,
                    ..Default::default()
                };
                if session_valid && let Ok(daily) = client.daily_songs() {
                    data.daily = daily;
                }
                data.playlists = client
                    .recommend_playlists()
                    .or_else(|_| client.personalized(12))
                    .unwrap_or_default();
                data.new_songs = client.new_songs(30).unwrap_or_default();
                let _ = has_cookie;
                if data.playlists.is_empty() && data.new_songs.is_empty() && data.daily.is_empty() {
                    return Err("首页数据为空（网络或接口异常）".into());
                }
                Ok(data)
            })();
            Some(Resp::Home { seq, result })
        }
        Req::Search { seq, keyword, kind } => Some(Resp::Search {
            seq,
            result: client.search(&keyword, kind, 30).map_err(|e| e.to_string()),
        }),
        Req::Playlist { seq, id } => Some(Resp::Playlist {
            seq,
            id,
            result: complete_playlist(client, id),
        }),
        Req::Album { seq, id } => Some(Resp::Album {
            seq,
            id,
            result: client.album(id).map_err(|e| e.to_string()),
        }),
        Req::Library { seq, uid } => {
            let result = (|| -> Result<LibraryData, String> {
                let account = client.account().map_err(|e| e.to_string())?;
                let Some(account) = account else {
                    return Ok(LibraryData {
                        session: if client.has_cookie() {
                            SessionState::Expired
                        } else {
                            SessionState::LoggedOut
                        },
                        ..Default::default()
                    });
                };
                let playlists = client.user_playlists(uid).unwrap_or_default();
                let vip = client
                    .vip_info(uid)
                    .ok()
                    .map(|v| ncrust_core::entitlement::vip_state(&v));
                Ok(LibraryData {
                    account: Some(account),
                    playlists,
                    vip,
                    session: SessionState::Valid,
                })
            })();
            Some(Resp::Library { seq, result })
        }
        Req::Resolve {
            seq,
            song_id,
            level,
            supports_flac,
            session_valid,
            privilege,
        } => {
            let result = (|| -> Result<PlayReady, String> {
                let resolved = client
                    .resolve_song_url(
                        song_id,
                        &level,
                        supports_flac,
                        session_valid,
                        privilege.as_ref(),
                    )
                    .map_err(|e| e.to_string())?;
                let path = match &resolved.url {
                    Some(url) => {
                        let path = config::audio_cache_path(
                            song_id,
                            &resolved.actual_level,
                            &resolved.container,
                        );
                        if !cache_usable(&path) {
                            download_audio(url, &path)?;
                        }
                        Some(path)
                    }
                    None => None,
                };
                Ok(PlayReady {
                    song_id,
                    path,
                    resolved,
                })
            })();
            Some(Resp::Resolve { seq, result })
        }
        Req::Similar { seq, song_id } => Some(Resp::Similar {
            seq,
            result: client.similar(song_id, 20).map_err(|e| e.to_string()),
        }),
        Req::Lyric { seq, song_id } => Some(Resp::Lyric {
            seq,
            song_id,
            result: client.lyric(song_id).map_err(|e| e.to_string()),
        }),
        Req::Cover { url } => Some(Resp::Cover {
            url: url.clone(),
            icon: fetch_cover(&url),
        }),
        Req::QrKey => Some(Resp::QrKey {
            result: client.qr_unikey().map_err(|e| e.to_string()),
        }),
        Req::QrPoll { key } => Some(Resp::QrPoll {
            result: client
                .qr_check(&key)
                .map(|poll| (poll.code, poll.cookie))
                .map_err(|e| e.to_string()),
        }),
        Req::CheckLogin { seq, cookie } => {
            let probe = Client::new(Some(cookie.clone()));
            Some(Resp::LoginChecked {
                seq,
                cookie,
                result: probe.account().map_err(|e| e.to_string()),
            })
        }
        Req::Account => {
            let result = client.account();
            let session = match &result {
                Ok(Some(_)) => SessionState::Valid,
                Ok(None) => {
                    if client.has_cookie() {
                        SessionState::Expired
                    } else {
                        SessionState::LoggedOut
                    }
                }
                Err(ncrust_core::api::Error::NotLoggedIn) => SessionState::Expired,
                Err(_) => SessionState::Unknown,
            };
            Some(Resp::Account {
                account: result.ok().flatten(),
                session,
            })
        }
    }
}

/// 歌单详情只回部分 `tracks`，但 `trackIds` 是全量。缺的按 300 一批补详情，
/// 再按 `trackIds` 顺序重排；拿不到的 id 直接跳过（下架/无版权）。
fn complete_playlist(client: &Client, id: u64) -> Result<Playlist, String> {
    let mut playlist = client.playlist_detail(id).map_err(|e| e.to_string())?;
    if playlist.track_ids.is_empty() || playlist.tracks.len() >= playlist.track_ids.len() {
        return Ok(playlist);
    }
    let mut by_id: HashMap<u64, Song> = playlist
        .tracks
        .into_iter()
        .map(|song| (song.id, song))
        .collect();
    let missing: Vec<u64> = playlist
        .track_ids
        .iter()
        .copied()
        .filter(|id| !by_id.contains_key(id))
        .collect();
    for chunk in missing.chunks(300) {
        if let Ok(songs) = client.song_detail(chunk) {
            for song in songs {
                by_id.insert(song.id, song);
            }
        }
    }
    playlist.tracks = playlist
        .track_ids
        .iter()
        .filter_map(|id| by_id.remove(id))
        .collect();
    log::debug!(
        "playlist {} 补全：trackIds={} tracks={}",
        id,
        playlist.track_ids.len(),
        playlist.tracks.len()
    );
    Ok(playlist)
}

fn cache_usable(path: &std::path::Path) -> bool {
    std::fs::metadata(path)
        .map(|m| m.is_file() && m.len() > 64 * 1024)
        .unwrap_or(false)
}

fn download_audio(url: &str, path: &std::path::Path) -> Result<(), String> {
    if let Some(parent) = path.parent()
        && let Err(e) = std::fs::create_dir_all(parent)
    {
        return Err(format!("创建缓存目录失败：{e}"));
    }
    let response = ureq::get(url)
        .set("User-Agent", UA)
        .call()
        .map_err(|e| format!("下载音频失败：{e}"))?;
    let tmp = path.with_extension(format!(
        "{}.part",
        path.extension().and_then(|e| e.to_str()).unwrap_or("bin")
    ));
    let mut reader = response.into_reader();
    let mut file = std::fs::File::create(&tmp).map_err(|e| format!("写入缓存失败：{e}"))?;
    std::io::copy(&mut reader, &mut file).map_err(|e| format!("下载中断：{e}"))?;
    drop(file);
    std::fs::rename(&tmp, path).map_err(|e| format!("缓存落盘失败：{e}"))?;
    config::trim_audio_cache(2 * 1024 * 1024 * 1024);
    Ok(())
}

fn fetch_cover(url: &str) -> Option<Icon> {
    // 封面按 200×200 取，省带宽也省纹理。
    let url = if url.contains('?') {
        format!("{url}&param=200y200")
    } else {
        format!("{url}?param=200y200")
    };
    let response = ureq::get(&url)
        .set("User-Agent", UA)
        .set("Referer", "https://music.163.com/")
        .call()
        .ok()?;
    let mut bytes = Vec::new();
    std::io::Read::read_to_end(&mut response.into_reader(), &mut bytes).ok()?;
    let image = image::load_from_memory(&bytes).ok()?.to_rgba8();
    let resized = image::imageops::resize(&image, 200, 200, image::imageops::FilterType::Triangle);
    let raw: Arc<[u8]> = Arc::from(resized.into_raw().into_boxed_slice());
    Some(Icon {
        rgba: raw,
        width: 200,
        height: 200,
    })
}

/// UI 侧封面请求去重（渲染时每帧都可能遇到同一 URL）。
#[derive(Default)]
pub struct CoverRequests {
    pending: HashSet<String>,
}

impl CoverRequests {
    pub fn request(&mut self, tx: &Sender<Req>, url: &str) {
        if url.is_empty() || self.pending.contains(url) {
            return;
        }
        self.pending.insert(url.to_string());
        let _ = tx.send(Req::Cover {
            url: url.to_string(),
        });
    }

    pub fn finish(&mut self, url: &str) {
        self.pending.remove(url);
    }
}
