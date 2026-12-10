// Ncrust Linux · TreeApp —— 与 WinUI 同构的用法：只建树、写属性、收动作。
//
// 本文件不出现矩形计算、命中测试或绘制命令：布局 / 焦点 / 滚动 / 虚拟化 / IME 都由
// kanesumi-element + kanesumi-controls 0.2.1 负责。页面是 `visible` 切换的容器，
// 列表是 `ListView` / `GridView`，播放条与全屏播放器是根栈里的两段。

use std::cell::{Cell, RefCell};
use std::collections::HashMap;
use std::rc::Rc;
use std::sync::mpsc::{Receiver, Sender};
use std::time::{Duration, Instant};

use kanesumi_canvas::icon::Icon;
use kanesumi_controls::{
    ButtonClicked, ButtonKind, GridView, IconButtonClicked, ListItemInvoked, ListView, MetroButton,
    MetroIconButton, MetroNavigationView, MetroProgressBar, MetroRadioButtons, MetroScrollView,
    MetroSlider, MetroTab, MetroTabRow, MetroTextBox, NavigationBackRequested,
    NavigationItemInvoked, NavigationPaneMode, NavigationViewItem, RadioSelectionChanged,
    SelectionMode, SliderValueChanged, TabSelectionChanged, TextChanged,
};
use kanesumi_core::{ColorScheme, FontWeight, MetroTheme, Size, TextStyle, ThemeColor};
use kanesumi_harness::element::widgets::{Border, Image, Label, Stack};
use kanesumi_harness::element::{
    Action, Align, Insets, LayoutProps, Transition, TransitionParams, Tree, WidgetId,
};
use kanesumi_harness::{AppConfig, EtherRole, TreeApp};

use ncrust_core::SearchKind;
use ncrust_core::entitlement::{Entitlement, VipState};
use ncrust_core::lrc::{self, LrcLine};
use ncrust_core::models::{Account, Album, AlbumRef, Artist, Playlist, SearchResults, Song};
use ncrust_core::quality;
use ncrust_core::queue::{Queue, QueueMode};
use ncrust_core::session::SessionState;

use crate::audio::{AudioEngine, AudioEvent};
use crate::config::{self, Settings};
use crate::net::{self, CoverRequests, LibraryData, PlayReady, Req, Resp};
use crate::strings::{Lang, Strings};
use crate::theme::{self, THEME_COLORS, ThemeMode};

const APP_ID: &str = "org.ncrust.linux";
const PAGE_PAD: f32 = 24.0;
const ROW_H: f32 = 60.0;
const CARD_W: f32 = 168.0;
const CARD_H: f32 = 214.0;

type Songs = Rc<RefCell<Vec<Song>>>;
type Playlists = Rc<RefCell<Vec<Playlist>>>;
type Albums = Rc<RefCell<Vec<AlbumRef>>>;
type Artists = Rc<RefCell<Vec<Artist>>>;
type Covers = Rc<RefCell<HashMap<String, Icon>>>;
type Lines = Rc<RefCell<Vec<LrcLine>>>;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Page {
    Home,
    Search,
    Library,
    Settings,
    Detail,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum LoginMethod {
    Web,
    Qr,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Panel {
    Lyrics,
    Queue,
}

#[derive(Default)]
struct Ids {
    nav: Option<WidgetId>,
    pages: [Option<WidgetId>; 5],
    // 首页
    home_login: Option<WidgetId>,
    home_login_btn: Option<WidgetId>,
    home_daily_section: Option<WidgetId>,
    home_playlist_section: Option<WidgetId>,
    home_new_section: Option<WidgetId>,
    home_play_all: Option<WidgetId>,
    home_daily: Option<WidgetId>,
    home_new: Option<WidgetId>,
    home_cards: Option<WidgetId>,
    home_status: Option<WidgetId>,
    // 搜索
    search_box: Option<WidgetId>,
    search_tabs: Option<WidgetId>,
    search_songs: Option<WidgetId>,
    search_albums: Option<WidgetId>,
    search_artists: Option<WidgetId>,
    search_playlists: Option<WidgetId>,
    search_status: Option<WidgetId>,
    search_submit: Option<WidgetId>,
    search_clear: Option<WidgetId>,
    // 音乐库
    library_status: Option<WidgetId>,
    library_card: Option<WidgetId>,
    library_list: Option<WidgetId>,
    library_login: Option<WidgetId>,
    library_logout: Option<WidgetId>,
    // 详情
    detail_cover: Option<WidgetId>,
    detail_title: Option<WidgetId>,
    detail_meta: Option<WidgetId>,
    detail_play: Option<WidgetId>,
    detail_list: Option<WidgetId>,
    detail_status: Option<WidgetId>,
    // 设置
    settings_status: Option<WidgetId>,
    settings_mode: Option<WidgetId>,
    settings_quality: Option<WidgetId>,
    settings_volume: Option<WidgetId>,
    settings_lang: Option<WidgetId>,
    settings_account: Option<WidgetId>,
    settings_login: Option<WidgetId>,
    settings_logout: Option<WidgetId>,
    settings_about: Option<WidgetId>,
    // 迷你条
    mini_bar: Option<WidgetId>,
    mini_cover: Option<WidgetId>,
    mini_title: Option<WidgetId>,
    mini_artist: Option<WidgetId>,
    mini_progress: Option<WidgetId>,
    mini_play: Option<WidgetId>,
    mini_open: Option<WidgetId>,
    mini_lyrics: Option<WidgetId>,
    mini_queue: Option<WidgetId>,
    mini_prev: Option<WidgetId>,
    mini_next: Option<WidgetId>,
    // 全屏播放器
    player_page: Option<WidgetId>,
    player_cover: Option<WidgetId>,
    player_title: Option<WidgetId>,
    player_artist: Option<WidgetId>,
    player_album: Option<WidgetId>,
    player_note: Option<WidgetId>,
    player_pos: Option<WidgetId>,
    player_dur: Option<WidgetId>,
    player_seek: Option<WidgetId>,
    player_play: Option<WidgetId>,
    player_mode: Option<WidgetId>,
    player_tabs: Option<WidgetId>,
    player_lyrics: Option<WidgetId>,
    player_queue: Option<WidgetId>,
    player_volume: Option<WidgetId>,
    player_prev: Option<WidgetId>,
    player_next: Option<WidgetId>,
    player_back: Option<WidgetId>,
    // 登录
    login_page: Option<WidgetId>,
    login_qr: Option<WidgetId>,
    login_web_tab: Option<WidgetId>,
    login_qr_tab: Option<WidgetId>,
    login_web_panel: Option<WidgetId>,
    login_qr_panel: Option<WidgetId>,
    login_web_open: Option<WidgetId>,
    login_web_status: Option<WidgetId>,
    login_status: Option<WidgetId>,
    login_refresh: Option<WidgetId>,
    login_back: Option<WidgetId>,
    accent_buttons: [Option<WidgetId>; 6],
}

pub struct NcrustApp {
    config: AppConfig,
    theme: MetroTheme,
    settings: Settings,
    page: Page,
    detail_return: Page,
    panel: Panel,
    player_open: bool,
    login_open: bool,
    ids: Ids,

    home_daily_data: Songs,
    home_new_data: Songs,
    home_playlist_data: Playlists,
    library_playlist_data: Playlists,
    search_song_data: Songs,
    search_album_data: Albums,
    search_artist_data: Artists,
    search_playlist_data: Playlists,
    detail_data: Songs,
    queue_data: Songs,
    lyrics_data: Lines,
    covers: Covers,
    now_id: Rc<Cell<u64>>,
    lyric_index: Rc<Cell<usize>>,

    home: net::HomeData,
    home_loading: bool,
    home_error: Option<String>,
    home_seq: u64,

    search_query: String,
    search_kind: SearchKind,
    search_submitted: String,
    search_loading: bool,
    search_error: Option<String>,
    search_seq: u64,
    search_edited: Option<Instant>,

    session: SessionState,
    account: Option<Account>,
    vip: Option<VipState>,
    library: LibraryData,
    library_loading: bool,
    library_error: Option<String>,
    library_seq: u64,
    library_loaded: bool,

    detail_playlist: Option<Playlist>,
    detail_album: Option<Album>,
    detail_loading: bool,
    detail_error: Option<String>,
    detail_seq: u64,
    detail_cover_url: String,

    queue: Queue,
    songs: HashMap<u64, Song>,
    current: Option<Song>,
    playing: bool,
    buffering: bool,
    position: f64,
    duration_ms: u64,
    active_level: String,
    active_path: Option<std::path::PathBuf>,
    quality_index: usize,
    entitlement_note: Option<String>,
    lyrics_song: u64,
    last_tick: u64,
    last_user_seek: Option<Instant>,
    skip_budget: u32,

    login_unikey: Option<String>,
    login_status: String,
    login_modules: Vec<Vec<bool>>,
    login_polls: u32,
    login_method: LoginMethod,
    login_check_seq: u64,
    web_child: Option<std::process::Child>,
    web_cookie_path: std::path::PathBuf,
    login_next_poll: Option<Instant>,

    audio: Option<AudioEngine>,
    net_tx: Sender<Req>,
    net_rx: Receiver<Resp>,
    cover_requests: CoverRequests,
    resolve_seq: u64,
    similar_seq: u64,
    lyric_seq: u64,
    system_dark: bool,
    persist: bool,
    last_shown_page: Option<WidgetId>,
    covers_dirty: bool,
    last_cover_refresh: Option<Instant>,
}

impl Default for NcrustApp {
    fn default() -> Self {
        Self::new()
    }
}

impl NcrustApp {
    pub fn new() -> Self {
        Self::build_app(true, config::load())
    }

    /// 无网络 / 无音频的构造（元素树测试用；不读用户配置）。
    #[cfg(test)]
    pub fn headless() -> Self {
        Self::build_app(false, Settings::default())
    }

    fn build_app(with_io: bool, settings: Settings) -> Self {
        let quality_index = settings.quality_index();
        let has_cookie = settings.cookie().is_some();
        let theme = theme::build(settings.accent_index, settings.theme_mode(), true);
        let audio = if with_io {
            match AudioEngine::spawn() {
                Ok(engine) => Some(engine),
                Err(e) => {
                    log::error!("音频输出初始化失败：{e}");
                    None
                }
            }
        } else {
            None
        };
        let (net_tx, net_rx) = if with_io {
            net::spawn(settings.cookie())
        } else {
            let (tx, _rx) = std::sync::mpsc::channel::<Req>();
            let (_resp_tx, resp_rx) = std::sync::mpsc::channel::<Resp>();
            (tx, resp_rx)
        };
        let config = AppConfig::new(APP_ID, "Ncrust", EtherRole::Browser, 1200.0, 820.0)
            .with_min_size(960.0, 600.0);
        let settings_volume = settings.volume();
        let mut app = Self {
            config,
            theme,
            settings,
            page: Page::Home,
            detail_return: Page::Home,
            panel: Panel::Lyrics,
            player_open: false,
            login_open: false,
            ids: Ids::default(),
            home_daily_data: Rc::new(RefCell::new(Vec::new())),
            home_new_data: Rc::new(RefCell::new(Vec::new())),
            home_playlist_data: Rc::new(RefCell::new(Vec::new())),
            library_playlist_data: Rc::new(RefCell::new(Vec::new())),
            search_song_data: Rc::new(RefCell::new(Vec::new())),
            search_album_data: Rc::new(RefCell::new(Vec::new())),
            search_artist_data: Rc::new(RefCell::new(Vec::new())),
            search_playlist_data: Rc::new(RefCell::new(Vec::new())),
            detail_data: Rc::new(RefCell::new(Vec::new())),
            queue_data: Rc::new(RefCell::new(Vec::new())),
            lyrics_data: Rc::new(RefCell::new(Vec::new())),
            covers: Rc::new(RefCell::new(HashMap::new())),
            now_id: Rc::new(Cell::new(0)),
            lyric_index: Rc::new(Cell::new(0)),
            home: net::HomeData::default(),
            home_loading: true,
            home_error: None,
            home_seq: 0,
            search_query: String::new(),
            search_kind: SearchKind::Song,
            search_submitted: String::new(),
            search_loading: false,
            search_error: None,
            search_seq: 0,
            search_edited: None,
            session: if has_cookie {
                SessionState::Unknown
            } else {
                SessionState::LoggedOut
            },
            account: None,
            vip: None,
            library: LibraryData::default(),
            library_loading: false,
            library_error: None,
            library_seq: 0,
            library_loaded: false,
            detail_playlist: None,
            detail_album: None,
            detail_loading: false,
            detail_error: None,
            detail_seq: 0,
            detail_cover_url: String::new(),
            queue: Queue::new(Vec::new(), -1, QueueMode::Cycle),
            songs: HashMap::new(),
            current: None,
            playing: false,
            buffering: false,
            position: 0.0,
            duration_ms: 0,
            active_level: quality::preference_level(quality_index).to_string(),
            active_path: None,
            quality_index,
            entitlement_note: None,
            lyrics_song: 0,
            last_tick: u64::MAX,
            last_user_seek: None,
            skip_budget: 0,
            login_unikey: None,
            login_status: String::new(),
            login_modules: Vec::new(),
            login_polls: 0,
            login_method: LoginMethod::Web,
            login_check_seq: 0,
            web_child: None,
            web_cookie_path: std::env::temp_dir()
                .join(format!("ncrust-web-login-{}.cookie", std::process::id())),
            login_next_poll: None,
            audio,
            net_tx,
            net_rx,
            cover_requests: CoverRequests::default(),
            resolve_seq: 0,
            similar_seq: 0,
            lyric_seq: 0,
            system_dark: true,
            persist: with_io,
            last_shown_page: None,
            covers_dirty: false,
            last_cover_refresh: None,
        };
        app.set_volume(settings_volume);
        if with_io {
            app.request_home();
            app.request_account();
        }
        app
    }

    fn s(&self) -> &'static Strings {
        self.settings.lang().strings()
    }

    // ── 网络请求 ────────────────────────────────────────────────────────────

    fn request_home(&mut self) {
        self.home_seq += 1;
        self.home_loading = true;
        self.home_error = None;
        let _ = self.net_tx.send(Req::Home {
            seq: self.home_seq,
            has_cookie: self.settings.cookie().is_some(),
            session_valid: self.session.is_valid(),
        });
    }

    fn request_account(&mut self) {
        let _ = self.net_tx.send(Req::Account);
    }

    fn request_library(&mut self) {
        if !self.session.is_valid() {
            return;
        }
        let Some(uid) = self.account.as_ref().map(|a| a.uid) else {
            return;
        };
        self.library_seq += 1;
        self.library_loading = true;
        self.library_error = None;
        let _ = self.net_tx.send(Req::Library {
            seq: self.library_seq,
            uid,
        });
    }

    fn save_settings(&self) {
        if self.persist {
            config::save(&self.settings);
        }
    }

    fn submit_search(&mut self) {
        let query = self.search_query.trim().to_string();
        if query.is_empty() {
            return;
        }
        self.settings.remember_search(&query);
        self.save_settings();
        self.search_submitted = query.clone();
        self.search_seq += 1;
        self.search_loading = true;
        self.search_error = None;
        let _ = self.net_tx.send(Req::Search {
            seq: self.search_seq,
            keyword: query,
            kind: self.search_kind,
        });
    }

    fn open_playlist(&mut self, tree: &mut Tree, id: u64) {
        self.detail_return = self.page;
        self.detail_playlist = None;
        self.detail_album = None;
        self.detail_data.borrow_mut().clear();
        self.detail_loading = true;
        self.detail_error = None;
        self.detail_cover_url.clear();
        self.detail_seq += 1;
        let _ = self.net_tx.send(Req::Playlist {
            seq: self.detail_seq,
            id,
        });
        self.page = Page::Detail;
        self.sync_pages(tree);
        self.refresh_detail(tree);
    }

    fn open_album(&mut self, tree: &mut Tree, id: u64) {
        self.detail_return = self.page;
        self.detail_playlist = None;
        self.detail_album = None;
        self.detail_data.borrow_mut().clear();
        self.detail_loading = true;
        self.detail_error = None;
        self.detail_cover_url.clear();
        self.detail_seq += 1;
        let _ = self.net_tx.send(Req::Album {
            seq: self.detail_seq,
            id,
        });
        self.page = Page::Detail;
        self.sync_pages(tree);
        self.refresh_detail(tree);
    }

    fn go_back(&mut self, tree: &mut Tree) {
        if self.login_open {
            self.close_login(tree);
            return;
        }
        if self.player_open {
            self.set_player(tree, false);
            return;
        }
        if self.page == Page::Detail {
            self.page = self.detail_return;
            self.sync_pages(tree);
        }
    }

    fn navigate(&mut self, tree: &mut Tree, page: Page) {
        if self.player_open {
            self.set_player(tree, false);
        }
        self.page = page;
        self.sync_pages(tree);
        match page {
            Page::Home => self.refresh_home(tree),
            Page::Search => self.refresh_search(tree),
            Page::Library => {
                self.sync_library_account(tree);
                if self.session.is_valid() && !self.library_loaded {
                    self.request_library();
                }
            }
            Page::Detail => self.refresh_detail(tree),
            Page::Settings => {}
        }
    }

    // ── 播放 ────────────────────────────────────────────────────────────────

    fn request_covers(&mut self, urls: impl IntoIterator<Item = String>) {
        // 串行下载：一次 144 首全排进去会把封面拖到几十秒后；只排前 32 张。
        for url in urls.into_iter().filter(|u| !u.is_empty()).take(32) {
            self.cover_requests.request(&self.net_tx, &url);
        }
    }

    fn remember(&mut self, songs: &[Song]) {
        for song in songs {
            self.songs.entry(song.id).or_insert_with(|| song.clone());
        }
    }

    fn play_context(&mut self, tree: &mut Tree, list: Vec<u64>) {
        if list.is_empty() {
            return;
        }
        self.queue.replace(&list);
        self.queue.mode = QueueMode::Cycle;
        self.start_current(tree);
    }

    fn play_song(&mut self, tree: &mut Tree, id: u64, list: Vec<u64>) {
        self.queue.replace(&list);
        self.queue.play_song(id);
        self.start_current(tree);
    }

    fn start_current(&mut self, tree: &mut Tree) {
        let Some(song) = self
            .queue
            .current_id()
            .and_then(|id| self.songs.get(&id))
            .cloned()
        else {
            return;
        };
        self.current = Some(song.clone());
        self.now_id.set(song.id);
        self.entitlement_note = None;
        self.position = 0.0;
        self.duration_ms = song.duration_ms;
        self.buffering = true;
        self.playing = false;
        self.lyrics_song = song.id;
        self.lyrics_data.borrow_mut().clear();
        self.lyric_index.set(0);
        self.resolve_seq += 1;
        let level = quality::preference_level(self.quality_index).to_string();
        let _ = self.net_tx.send(Req::Resolve {
            seq: self.resolve_seq,
            song_id: song.id,
            level,
            supports_flac: true,
            session_valid: self.session.is_valid(),
            privilege: song.privilege.clone(),
        });
        self.lyric_seq += 1;
        let _ = self.net_tx.send(Req::Lyric {
            seq: self.lyric_seq,
            song_id: song.id,
        });
        self.refresh_song_lists(tree);
        self.refresh_queue(tree);
        self.refresh_player(tree);
        self.refresh_lyrics(tree);
    }

    fn refresh_song_lists(&mut self, tree: &mut Tree) {
        if self.player_open {
            self.touch_list(tree, self.ids.player_queue);
        } else {
            match self.page {
                Page::Home => {
                    self.touch_list(tree, self.ids.home_new);
                    self.touch_list(tree, self.ids.home_daily);
                }
                Page::Search => self.touch_list(tree, self.ids.search_songs),
                Page::Detail => self.touch_list(tree, self.ids.detail_list),
                Page::Library | Page::Settings => {}
            }
        }
    }

    fn touch_list(&self, tree: &mut Tree, id: Option<WidgetId>) {
        if let Some(id) = id {
            tree.edit::<ListView, _>(id, |l, _| l.items_changed());
            tree.invalidate_realize(id);
        }
    }

    fn touch_grid(&self, tree: &mut Tree, id: Option<WidgetId>) {
        if let Some(id) = id {
            tree.edit::<GridView, _>(id, |g, _| g.items_changed());
            tree.invalidate_realize(id);
        }
    }

    fn play_ready(&mut self, tree: &mut Tree, ready: PlayReady) {
        self.active_level = if ready.resolved.actual_level.is_empty() {
            ready.resolved.requested_level.clone()
        } else {
            ready.resolved.actual_level.clone()
        };
        if let Entitlement::Trial { trial_seconds, .. } = &ready.resolved.entitlement {
            self.duration_ms = trial_seconds * 1000;
        }
        self.entitlement_note = note_for(&ready.resolved.entitlement);
        let Some(path) = ready.path else {
            self.buffering = false;
            self.playing = false;
            tree.set_status(
                self.ids.home_status,
                self.entitlement_note
                    .clone()
                    .unwrap_or_else(|| "无法播放这首歌".into()),
            );
            self.refresh_player(tree);
            return;
        };
        self.active_path = Some(path.clone());
        if let Some(audio) = &self.audio
            && let Err(e) = audio.play_file(path)
        {
            tree.set_status(self.ids.home_status, e);
        }
        self.playing = true;
        self.buffering = false;
        self.skip_budget = 0;
        self.refresh_player(tree);
    }

    fn toggle_play(&mut self, tree: &mut Tree) {
        let Some(audio) = &self.audio else {
            return;
        };
        if self.current.is_none() {
            return;
        }
        if self.playing {
            let _ = audio.pause();
            self.playing = false;
        } else if self.position > 0.0 {
            let _ = audio.resume();
            self.playing = true;
        } else {
            self.start_current(tree);
        }
        self.refresh_player(tree);
    }

    fn next_track(&mut self, tree: &mut Tree, manual: bool) {
        if self.queue.items.is_empty() {
            return;
        }
        let next = match self.queue.mode {
            QueueMode::Single if !manual => Some(self.queue.current.max(0) as usize),
            QueueMode::Shuffle => self.queue.shuffle_next_index(),
            _ => {
                let current = self.queue.current.max(0) as usize;
                let next = current + 1;
                if next < self.queue.items.len() {
                    Some(next)
                } else {
                    match self.queue.mode {
                        QueueMode::Line => None,
                        QueueMode::Infinity => {
                            self.request_more_infinity();
                            None
                        }
                        _ => Some(0),
                    }
                }
            }
        };
        match next {
            Some(index) => {
                self.queue.play_from(index);
                self.start_current(tree);
            }
            None => {
                self.playing = false;
                if let Some(audio) = &self.audio {
                    let _ = audio.stop();
                }
                self.refresh_player(tree);
            }
        }
    }

    fn prev_track(&mut self, tree: &mut Tree) {
        // SINGLE 返回当前曲（重新从头播）；INFINITY 返回 None；其余按队列规则回绕。
        if self.queue.previous().is_some() {
            self.start_current(tree);
        }
    }

    fn request_more_infinity(&mut self) {
        let Some(seed) = self.queue.current_id() else {
            return;
        };
        self.similar_seq += 1;
        let _ = self.net_tx.send(Req::Similar {
            seq: self.similar_seq,
            song_id: seed,
        });
    }

    fn set_volume(&mut self, volume: f32) {
        self.settings.volume = volume.clamp(0.0, 1.0);
        if let Some(audio) = &self.audio {
            let _ = audio.set_volume(self.settings.volume);
        }
    }

    fn seek_to(&mut self, tree: &mut Tree, seconds: f64) {
        if let Some(audio) = &self.audio
            && audio.seek(seconds.max(0.0)).is_ok()
        {
            self.position = seconds.max(0.0);
            self.last_user_seek = Some(Instant::now());
            self.refresh_player(tree);
        }
    }

    fn cycle_mode(&mut self, tree: &mut Tree) {
        self.queue.mode = match self.queue.mode {
            QueueMode::Cycle => QueueMode::Single,
            QueueMode::Single => QueueMode::Shuffle,
            QueueMode::Shuffle => QueueMode::Line,
            QueueMode::Line => QueueMode::Infinity,
            QueueMode::Infinity => QueueMode::Cycle,
        };
        self.queue.regenerate_shuffle();
        self.refresh_player(tree);
    }

    // ── 登录 ────────────────────────────────────────────────────────────────

    fn open_login(&mut self, tree: &mut Tree) {
        self.login_open = true;
        self.login_unikey = None;
        self.login_modules.clear();
        self.login_polls = 0;
        self.login_next_poll = None;
        self.sync_pages(tree);
        self.show_login_method(tree, LoginMethod::Web);
        self.set_login_status(tree, "");
        self.refresh_login(tree);
    }

    fn close_login(&mut self, tree: &mut Tree) {
        self.login_open = false;
        self.login_next_poll = None;
        if let Some(mut child) = self.web_child.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
        let _ = std::fs::remove_file(&self.web_cookie_path);
        self.sync_pages(tree);
    }

    fn set_login_status(&self, tree: &mut Tree, text: impl Into<String>) {
        let text = text.into();
        let id = match self.login_method {
            LoginMethod::Web => self.ids.login_web_status,
            LoginMethod::Qr => self.ids.login_status,
        };
        tree.set_status(id, text);
    }

    fn open_web_login(&mut self, tree: &mut Tree) {
        if self.web_child.is_some() {
            self.set_login_status(tree, self.s().login_web_opened);
            return;
        }
        let _ = std::fs::remove_file(&self.web_cookie_path);
        let exe = std::env::current_exe().unwrap_or_else(|_| "ncrust".into());
        match std::process::Command::new(exe)
            .arg("--web-login")
            .arg(&self.web_cookie_path)
            .spawn()
        {
            Ok(child) => {
                self.web_child = Some(child);
                self.set_login_status(tree, self.s().login_web_opened);
            }
            Err(e) => {
                self.set_login_status(tree, format!("无法打开登录窗口：{e}"));
            }
        }
    }

    fn begin_login_check(&mut self, tree: &mut Tree, cookie: String) {
        self.login_check_seq += 1;
        self.set_login_status(tree, self.s().login_checking);
        let _ = self.net_tx.send(Req::CheckLogin {
            seq: self.login_check_seq,
            cookie,
        });
    }

    fn poll_web_login(&mut self, tree: &mut Tree) {
        if !self.login_open || self.web_child.is_none() {
            return;
        }
        if self.web_cookie_path.exists() {
            let cookie = std::fs::read_to_string(&self.web_cookie_path).unwrap_or_default();
            let _ = std::fs::remove_file(&self.web_cookie_path);
            if let Some(mut child) = self.web_child.take() {
                let _ = child.kill();
                let _ = child.wait();
            }
            if !cookie.trim().is_empty() {
                self.begin_login_check(tree, cookie);
            } else {
                self.set_login_status(tree, self.s().login_web_closed);
            }
            return;
        }
        let exited = self
            .web_child
            .as_mut()
            .and_then(|child| child.try_wait().ok())
            .flatten()
            .is_some();
        if exited {
            self.web_child = None;
            let _ = std::fs::remove_file(&self.web_cookie_path);
            self.set_login_status(tree, self.s().login_web_closed);
        }
    }

    fn refresh_qr(&mut self, tree: &mut Tree) {
        self.login_unikey = None;
        self.login_modules.clear();
        self.login_status = self.s().qr_waiting.to_string();
        self.login_polls = 0;
        self.login_next_poll = None;
        let _ = self.net_tx.send(Req::QrKey);
        self.refresh_login(tree);
    }

    fn complete_login(&mut self, tree: &mut Tree, cookie: String) {
        self.settings.cookie = Some(cookie.clone());
        self.save_settings();
        self.session = SessionState::Unknown;
        self.login_open = false;
        self.login_next_poll = None;
        let _ = self.net_tx.send(Req::SetCookie(Some(cookie)));
        self.request_account();
        self.request_home();
        self.sync_pages(tree);
    }

    fn logout(&mut self, tree: &mut Tree) {
        self.settings.cookie = None;
        self.save_settings();
        self.account = None;
        self.vip = None;
        self.session = SessionState::LoggedOut;
        self.library = LibraryData::default();
        self.library_loaded = false;
        self.home.daily.clear();
        self.home_daily_data.borrow_mut().clear();
        let _ = self.net_tx.send(Req::SetCookie(None));
        self.request_home();
        self.sync_pages(tree);
    }

    // ── 数据泵 ──────────────────────────────────────────────────────────────

    fn drain_net(&mut self, tree: &mut Tree) {
        while let Ok(resp) = self.net_rx.try_recv() {
            match resp {
                Resp::Home { seq, result } if seq == self.home_seq => {
                    self.home_loading = false;
                    match result {
                        Ok(data) => {
                            self.remember(&data.daily);
                            self.remember(&data.new_songs);
                            *self.home_daily_data.borrow_mut() = data.daily.clone();
                            *self.home_new_data.borrow_mut() = data.new_songs.clone();
                            *self.home_playlist_data.borrow_mut() = data.playlists.clone();
                            let urls = data
                                .playlists
                                .iter()
                                .map(|p| p.cover_url.clone())
                                .chain(data.new_songs.iter().map(|s| s.album.cover_url.clone()))
                                .chain(data.daily.iter().map(|s| s.album.cover_url.clone()));
                            self.request_covers(urls);
                            self.home = data;
                            self.home_error = None;
                            // 100 行全部摊进 ScrollView 会让首屏量测 / 绘制过重，只留 30 行。
                            self.home_new_data.borrow_mut().truncate(30);
                            self.refresh_home(tree);
                            #[cfg(debug_assertions)]
                            if let Ok(mode) = std::env::var("NCRUST_DEBUG_PLAY") {
                                let ids: Vec<u64> =
                                    self.home_new_data.borrow().iter().map(|s| s.id).collect();
                                if let Some(id) = ids.first().copied() {
                                    self.play_song(tree, id, ids);
                                    if mode != "mini" {
                                        self.set_player(tree, true);
                                        if std::env::var("NCRUST_DEBUG_PANEL").as_deref()
                                            == Ok("queue")
                                        {
                                            self.show_panel(tree, Panel::Queue);
                                        }
                                    }
                                }
                            }
                        }
                        Err(e) => {
                            self.home_error = Some(e);
                            self.refresh_home(tree);
                        }
                    }
                }
                Resp::Search { seq, result } if seq == self.search_seq => {
                    self.search_loading = false;
                    match result {
                        Ok(results) => {
                            self.apply_search(tree, results);
                            self.search_error = None;
                        }
                        Err(e) => {
                            self.search_error = Some(e);
                            self.refresh_search(tree);
                        }
                    }
                }
                Resp::Playlist { seq, id, result } => {
                    if seq == self.detail_seq {
                        self.detail_loading = false;
                        match result {
                            Ok(playlist) => {
                                self.remember(&playlist.tracks);
                                self.request_covers(
                                    std::iter::once(playlist.cover_url.clone()).chain(
                                        playlist.tracks.iter().map(|s| s.album.cover_url.clone()),
                                    ),
                                );
                                *self.detail_data.borrow_mut() = playlist.tracks.clone();
                                self.detail_cover_url = playlist.cover_url.clone();
                                self.detail_playlist = Some(playlist);
                                self.detail_error = None;
                            }
                            Err(e) => self.detail_error = Some(e),
                        }
                        self.refresh_detail(tree);
                    }
                    let _ = id;
                }
                Resp::Album { seq, id, result } => {
                    if seq == self.detail_seq {
                        self.detail_loading = false;
                        match result {
                            Ok(album) => {
                                self.remember(&album.songs);
                                self.request_covers(
                                    std::iter::once(album.cover_url.clone()).chain(
                                        album.songs.iter().map(|s| s.album.cover_url.clone()),
                                    ),
                                );
                                *self.detail_data.borrow_mut() = album.songs.clone();
                                self.detail_cover_url = album.cover_url.clone();
                                self.detail_album = Some(album);
                                self.detail_error = None;
                            }
                            Err(e) => self.detail_error = Some(e),
                        }
                        self.refresh_detail(tree);
                    }
                    let _ = id;
                }
                Resp::Library { seq, result } if seq == self.library_seq => {
                    self.library_loading = false;
                    self.library_loaded = true;
                    match result {
                        Ok(data) => {
                            self.request_covers(data.playlists.iter().map(|p| p.cover_url.clone()));
                            self.account = data.account.clone();
                            self.session = data.session;
                            self.vip = data.vip.clone();
                            self.library = data;
                            self.library_error = None;
                        }
                        Err(e) => self.library_error = Some(e),
                    }
                    self.refresh_library(tree);
                }
                Resp::Resolve { seq, result } if seq == self.resolve_seq => match result {
                    Ok(ready) => self.play_ready(tree, ready),
                    Err(e) => {
                        self.buffering = false;
                        self.playing = false;
                        tree.set_status(self.ids.home_status, e);
                        self.refresh_player(tree);
                    }
                },
                Resp::Similar { seq, result } if seq == self.similar_seq => {
                    let Ok(songs) = result else {
                        continue;
                    };
                    self.remember(&songs);
                    let ids: Vec<u64> = songs.iter().map(|s| s.id).collect();
                    let was_empty = self.queue.items.is_empty();
                    let old_len = self.queue.items.len();
                    self.queue.append_all(&ids);
                    self.refresh_queue(tree);
                    if was_empty {
                        self.queue.play_from(0);
                        self.start_current(tree);
                    } else if self.queue.mode == QueueMode::Infinity
                        && old_len < self.queue.items.len()
                    {
                        // 无限模式在队尾取到新歌：接上第一首新歌。
                        self.queue.play_from(old_len);
                        self.start_current(tree);
                    }
                }
                Resp::Lyric {
                    seq,
                    song_id,
                    result,
                } if seq == self.lyric_seq && song_id == self.lyrics_song => {
                    let lines = match result {
                        Ok(lyric) => lrc::merge(&lyric.lrc, &lyric.translation),
                        Err(_) => Vec::new(),
                    };
                    *self.lyrics_data.borrow_mut() = lines;
                    self.lyric_index.set(0);
                    self.refresh_lyrics(tree);
                }
                Resp::Cover { url, icon } => {
                    self.cover_requests.finish(&url);
                    if let Some(icon) = icon {
                        self.covers.borrow_mut().insert(url, icon);
                        self.covers_dirty = true;
                    }
                }
                Resp::QrKey { result } if self.login_open => match result {
                    Ok(unikey) => {
                        let url = format!("https://music.163.com/login?codekey={unikey}");
                        self.login_modules = qr_modules(&url, 240);
                        self.login_unikey = Some(unikey);
                        self.login_status = self.s().qr_waiting.to_string();
                        self.login_next_poll = Some(Instant::now());
                        self.refresh_login(tree);
                    }
                    Err(e) => {
                        self.login_status = format!("{}：{e}", self.s().qr_failed);
                        self.refresh_login(tree);
                    }
                },
                Resp::QrPoll { result } if self.login_open => match result {
                    Ok((803, Some(cookie))) => self.complete_login(tree, cookie),
                    Ok((800, _)) => {
                        self.login_status = self.s().qr_expired.to_string();
                        self.login_next_poll = None;
                        self.refresh_login(tree);
                    }
                    Ok((802, _)) => {
                        self.login_status = self.s().qr_scanned.to_string();
                        self.schedule_qr();
                        self.refresh_login(tree);
                    }
                    Ok((801, _)) => {
                        self.login_status = self.s().qr_waiting.to_string();
                        self.schedule_qr();
                        self.refresh_login(tree);
                    }
                    Ok((code, _)) => {
                        self.login_status = format!("未知扫码状态 {code}");
                        self.schedule_qr();
                        self.refresh_login(tree);
                    }
                    Err(e) => {
                        self.login_status = e;
                        self.schedule_qr();
                        self.refresh_login(tree);
                    }
                },
                Resp::LoginChecked {
                    seq,
                    cookie,
                    result,
                } => {
                    if seq != self.login_check_seq {
                        continue;
                    }
                    match result {
                        Ok(Some(_)) => self.complete_login(tree, cookie),
                        Ok(None) => {
                            self.set_login_status(tree, self.s().login_invalid);
                        }
                        Err(e) => {
                            log::warn!("登录校验失败：{e}");
                            self.set_login_status(tree, self.s().login_network);
                        }
                    }
                }
                Resp::Account { account, session } => {
                    self.session = session;
                    if let Some(account) = account {
                        self.account = Some(account);
                    }
                    self.sync_library_account(tree);
                    if session.is_valid() {
                        if self.page == Page::Library {
                            self.request_library();
                        }
                        if self.home.daily.is_empty() {
                            self.request_home();
                        }
                    }
                }
                _ => {}
            }
        }
    }

    fn schedule_qr(&mut self) {
        self.login_next_poll = Some(Instant::now() + Duration::from_secs(2));
    }

    fn drain_audio(&mut self, tree: &mut Tree) {
        let mut events = Vec::new();
        if let Some(audio) = &self.audio {
            while let Some(event) = audio.try_recv() {
                events.push(event);
            }
        }
        for event in events {
            match event {
                AudioEvent::Started => {
                    self.playing = true;
                    self.buffering = false;
                    self.refresh_player(tree);
                }
                AudioEvent::Ended => {
                    self.playing = false;
                    self.next_track(tree, false);
                }
                AudioEvent::Error(e) => {
                    self.playing = false;
                    self.buffering = false;
                    let next = quality::retry_next(&self.active_level);
                    match next {
                        Some(level) => {
                            self.start_current_at(tree, Some(level.to_string()));
                        }
                        None => {
                            tree.set_status(self.ids.home_status, format!("无法解码：{e}"));
                            self.next_track(tree, true);
                        }
                    }
                }
            }
        }
    }

    fn start_current_at(&mut self, tree: &mut Tree, requested: Option<String>) {
        let Some(song) = self
            .queue
            .current_id()
            .and_then(|id| self.songs.get(&id))
            .cloned()
        else {
            return;
        };
        self.current = Some(song.clone());
        self.now_id.set(song.id);
        self.buffering = true;
        self.playing = false;
        self.position = 0.0;
        self.resolve_seq += 1;
        let level =
            requested.unwrap_or_else(|| quality::preference_level(self.quality_index).to_string());
        let _ = self.net_tx.send(Req::Resolve {
            seq: self.resolve_seq,
            song_id: song.id,
            level,
            supports_flac: true,
            session_valid: self.session.is_valid(),
            privilege: song.privilege.clone(),
        });
        self.refresh_player(tree);
    }

    fn poll_qr(&mut self) {
        if !self.login_open {
            return;
        }
        let due = self
            .login_next_poll
            .map(|t| Instant::now() >= t)
            .unwrap_or(false);
        if !due {
            return;
        }
        if self.login_polls >= 150 {
            self.login_status = self.s().qr_expired.to_string();
            self.login_next_poll = None;
            return;
        }
        if let Some(key) = self.login_unikey.clone() {
            self.login_polls += 1;
            self.login_next_poll = Some(Instant::now() + Duration::from_secs(2));
            let _ = self.net_tx.send(Req::QrPoll { key });
        }
    }
}

fn note_for(entitlement: &Entitlement) -> Option<String> {
    match entitlement {
        Entitlement::Full {
            capped: true,
            capped_to,
            capped_reason,
        } => Some(format!(
            "音质受限：{}（{}）",
            capped_to
                .as_deref()
                .map(quality::display_name)
                .unwrap_or("较低档"),
            capped_reason.map(|r| r.text()).unwrap_or("账号权限")
        )),
        Entitlement::Trial {
            trial_seconds,
            reason,
        } => Some(format!("试听 {} 秒（{}）", trial_seconds, reason.text())),
        Entitlement::Unavailable { reason } => Some(reason.text().to_string()),
        _ => None,
    }
}

trait StatusHost {
    fn set_status(&mut self, id: Option<WidgetId>, text: impl Into<String>);
}

impl StatusHost for Tree {
    fn set_status(&mut self, id: Option<WidgetId>, text: impl Into<String>) {
        if let Some(id) = id {
            let text = text.into();
            self.edit::<Label, _>(id, |label, _| label.text = text);
        }
    }
}

fn qr_modules(url: &str, px: u32) -> Vec<Vec<bool>> {
    let Ok(code) = qrcode::QrCode::new(url.as_bytes()) else {
        return Vec::new();
    };
    let n = code.width();
    let quiet = 4usize;
    let total = n + quiet * 2;
    let cell = (px as usize / total).max(1);
    let colors = code.to_colors();
    let mut out = vec![vec![false; total * cell]; total * cell];
    for y in 0..n {
        for x in 0..n {
            if colors[y * n + x] == qrcode::Color::Dark {
                for dy in 0..cell {
                    for dx in 0..cell {
                        out[(y + quiet) * cell + dy][(x + quiet) * cell + dx] = true;
                    }
                }
            }
        }
    }
    out
}

fn qr_icon(modules: &[Vec<bool>]) -> Icon {
    let h = modules.len().max(1);
    let w = modules.first().map(Vec::len).unwrap_or(1).max(1);
    let mut rgba = vec![0u8; w * h * 4];
    for (y, row) in modules.iter().enumerate() {
        for (x, dark) in row.iter().enumerate() {
            let i = (y * w + x) * 4;
            let v = if *dark { 0x11 } else { 0xff };
            rgba[i] = v;
            rgba[i + 1] = v;
            rgba[i + 2] = v;
            rgba[i + 3] = 255;
        }
    }
    Icon {
        rgba: std::sync::Arc::from(rgba.into_boxed_slice()),
        width: w as u32,
        height: h as u32,
    }
}

fn fmt_time(ms: u64) -> String {
    let total = ms / 1000;
    format!("{:02}:{:02}", total / 60, total % 60)
}

fn mode_label(mode: QueueMode) -> &'static str {
    match mode {
        QueueMode::Cycle => "循环",
        QueueMode::Single => "单曲",
        QueueMode::Shuffle => "随机",
        QueueMode::Line => "顺序",
        QueueMode::Infinity => "无限",
    }
}

fn page_index(page: Page) -> usize {
    match page {
        Page::Home => 0,
        Page::Search => 1,
        Page::Library => 2,
        Page::Settings => 3,
        Page::Detail => 2,
    }
}
// ── 元素树构建与刷新 ────────────────────────────────────────────────────────

fn stretch() -> LayoutProps {
    LayoutProps::default()
        .with_h_align(Align::Stretch)
        .with_v_align(Align::Stretch)
}

fn grow_stretch() -> LayoutProps {
    LayoutProps::default()
        .with_h_align(Align::Stretch)
        .with_v_align(Align::Stretch)
        .with_grow(1.0)
}

fn invalidate_subtree(tree: &mut Tree, id: WidgetId) {
    for child in tree.children(id).to_vec() {
        invalidate_subtree(tree, child);
        tree.invalidate_measure(child);
        tree.invalidate_arrange(child);
    }
    tree.invalidate_measure(id);
    tree.invalidate_arrange(id);
}

fn page_column(tree: &mut Tree, nav: WidgetId) -> (WidgetId, WidgetId) {
    let page = tree.insert_with(
        nav,
        Border::new()
            .background(ThemeColor::Background)
            .padding(Insets::all(PAGE_PAD)),
        LayoutProps::default()
            .with_visible(false)
            .with_h_align(Align::Stretch)
            .with_v_align(Align::Stretch),
    );
    let column = tree.insert(page, Stack::column().with_spacing(12.0));
    (page, column)
}

fn song_view(rows: Songs, covers: Covers, now: Rc<Cell<u64>>) -> ListView {
    ListView::new(0, move |b, i| {
        let Some(song) = rows.borrow().get(i).cloned() else {
            return;
        };
        let body = b.theme().typography.body;
        let small = b.theme().typography.body_small;
        if let Some(icon) = covers.borrow().get(&song.album.cover_url).cloned() {
            b.push(Image::raster(icon).size(44.0, 44.0));
        } else {
            b.push_with(
                Border::new().background(ThemeColor::SurfaceVariant),
                LayoutProps::default()
                    .with_width(Some(44.0))
                    .with_height(Some(44.0)),
            );
        }
        let col = b.push_with(
            Stack::column().with_spacing(1.0),
            LayoutProps::default().with_grow(1.0),
        );
        let main = if song.id == now.get() {
            ThemeColor::Primary
        } else {
            ThemeColor::OnBackground
        };
        b.push_into(col, Label::new(song.name.clone()).style(body).color(main));
        b.push_into(
            col,
            Label::new(song.artist_names())
                .style(small)
                .color(ThemeColor::OnSurfaceVariant),
        );
        b.push(
            Label::new(fmt_time(song.duration_ms))
                .style(small)
                .color(ThemeColor::OnSurfaceVariant),
        );
    })
    .with_item_height(ROW_H)
    .with_selection_mode(SelectionMode::None)
}

fn playlist_grid(rows: Playlists, covers: Covers) -> GridView {
    GridView::new(0, Size::new(CARD_W, CARD_H), move |b, i| {
        let Some(playlist) = rows.borrow().get(i).cloned() else {
            return;
        };
        let cell = b.cell();
        let w = (cell.width - 8.0).max(80.0);
        let body = b.theme().typography.body;
        let small = b.theme().typography.body_small;
        if let Some(icon) = covers.borrow().get(&playlist.cover_url).cloned() {
            b.push(Image::raster(icon).size(w, w));
        } else {
            b.push_with(
                Border::new().background(ThemeColor::SurfaceVariant),
                LayoutProps::default()
                    .with_width(Some(w))
                    .with_height(Some(w)),
            );
        }
        b.push_with(
            Label::new(playlist.name.clone()).style(body),
            LayoutProps::default().with_width(Some(w)),
        );
        b.push_with(
            Label::new(format!("{} 首", playlist.track_count))
                .style(small)
                .color(ThemeColor::OnSurfaceVariant),
            LayoutProps::default().with_width(Some(w)),
        );
    })
}

fn playlist_list(rows: Playlists, covers: Covers) -> ListView {
    ListView::new(0, move |b, i| {
        let Some(playlist) = rows.borrow().get(i).cloned() else {
            return;
        };
        let body = b.theme().typography.body;
        let small = b.theme().typography.body_small;
        if let Some(icon) = covers.borrow().get(&playlist.cover_url).cloned() {
            b.push(Image::raster(icon).size(56.0, 56.0));
        } else {
            b.push_with(
                Border::new().background(ThemeColor::SurfaceVariant),
                LayoutProps::default()
                    .with_width(Some(56.0))
                    .with_height(Some(56.0)),
            );
        }
        let col = b.push_with(
            Stack::column().with_spacing(2.0),
            LayoutProps::default().with_grow(1.0),
        );
        b.push_into(col, Label::new(playlist.name.clone()).style(body));
        b.push_into(
            col,
            Label::new(format!(
                "{} · {} 首",
                playlist.creator_name, playlist.track_count
            ))
            .style(small)
            .color(ThemeColor::OnSurfaceVariant),
        );
    })
    .with_item_height(72.0)
    .with_selection_mode(SelectionMode::None)
}

fn album_list(rows: Albums, covers: Covers) -> ListView {
    ListView::new(0, move |b, i| {
        let Some(album) = rows.borrow().get(i).cloned() else {
            return;
        };
        let body = b.theme().typography.body;
        let small = b.theme().typography.body_small;
        if let Some(icon) = covers.borrow().get(&album.cover_url).cloned() {
            b.push(Image::raster(icon).size(52.0, 52.0));
        } else {
            b.push_with(
                Border::new().background(ThemeColor::SurfaceVariant),
                LayoutProps::default()
                    .with_width(Some(52.0))
                    .with_height(Some(52.0)),
            );
        }
        let col = b.push_with(
            Stack::column().with_spacing(2.0),
            LayoutProps::default().with_grow(1.0),
        );
        b.push_into(col, Label::new(album.name.clone()).style(body));
        b.push_into(
            col,
            Label::new("专辑")
                .style(small)
                .color(ThemeColor::OnSurfaceVariant),
        );
    })
    .with_item_height(64.0)
    .with_entrance(false)
    .with_selection_mode(SelectionMode::None)
}

fn artist_list(rows: Artists) -> ListView {
    ListView::new(0, move |b, i| {
        let Some(artist) = rows.borrow().get(i).cloned() else {
            return;
        };
        let body = b.theme().typography.body;
        b.push(Label::new(artist.name).style(body));
    })
    .with_item_height(52.0)
    .with_selection_mode(SelectionMode::None)
}

/// 把一行歌词按显示宽度切成最多两段，超出的用省略号收尾。
/// 元素树 0.2.1 的 `Label` 在列表项里拿不到可靠换行宽度（wrap 后仍按内容宽裁切），
/// 这里按字号预先断行；current 32px 每行 14 个汉字，其余 24px 每行 19 个。
fn lyrics_list(lines: Lines, index: Rc<Cell<usize>>) -> ListView {
    // 参照 Windows MetroLyricsPanel：当前行 30 粗体、其余 22；译文 18；
    // 当前行 primary、已唱行 OnSurface、未唱行 OnSurfaceVariant。
    ListView::new(0, move |b, i| {
        let Some(line) = lines.borrow().get(i).cloned() else {
            return;
        };
        let current = i == index.get();
        let color = if current {
            ThemeColor::Primary
        } else if i < index.get() {
            ThemeColor::OnSurface
        } else {
            ThemeColor::OnSurfaceVariant
        };
        let style = if current {
            TextStyle::new(30.0, 40.0, FontWeight::Bold)
        } else {
            TextStyle::new(22.0, 30.0, FontWeight::Normal)
        };
        let col = b.push_with(
            Stack::column().with_spacing(2.0),
            LayoutProps::default().with_width(560.0),
        );
        b.push_into_with(
            col,
            Label::new(line.text).style(style).color(color),
            LayoutProps::default().with_width(560.0),
        );
        if !line.translation.is_empty() {
            b.push_into_with(
                col,
                Label::new(line.translation)
                    .style(TextStyle::new(18.0, 24.0, FontWeight::Normal))
                    .color(ThemeColor::OnSurfaceVariant),
                LayoutProps::default().with_width(560.0),
            );
        }
    })
    .with_item_height(64.0)
    .with_selection_mode(SelectionMode::None)
}

fn queue_list(rows: Songs, now: Rc<Cell<u64>>) -> ListView {
    ListView::new(0, move |b, i| {
        let Some(song) = rows.borrow().get(i).cloned() else {
            return;
        };
        let body = b.theme().typography.body;
        let small = b.theme().typography.body_small;
        let col = b.push_with(
            Stack::column().with_spacing(1.0),
            LayoutProps::default().with_grow(1.0),
        );
        b.push_into(
            col,
            Label::new(song.name.clone())
                .style(body)
                .color(if song.id == now.get() {
                    ThemeColor::Primary
                } else {
                    ThemeColor::OnSurface
                }),
        );
        b.push_into(
            col,
            Label::new(song.artist_names())
                .style(small)
                .color(ThemeColor::OnSurfaceVariant),
        );
        b.push(
            Label::new(fmt_time(song.duration_ms))
                .style(small)
                .color(ThemeColor::OnSurfaceVariant),
        );
    })
    .with_item_height(56.0)
    .with_entrance(false)
    .with_selection_mode(SelectionMode::None)
}

impl NcrustApp {
    fn refresh_home(&mut self, tree: &mut Tree) {
        let daily = self.home_daily_data.borrow().len();
        let new = self.home_new_data.borrow().len();
        let cards = self.home_playlist_data.borrow().len();
        if let Some(id) = self.ids.home_daily {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(daily);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
        if let Some(id) = self.ids.home_new {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(new);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
        if let Some(id) = self.ids.home_cards {
            tree.edit::<GridView, _>(id, |g, _| {
                g.set_count(cards);
                g.items_changed();
            });
            tree.invalidate_realize(id);
        }
        if let Some(id) = self.ids.home_daily_section {
            tree.update_props(id, |p| p.visible = daily > 0);
        }
        if let Some(id) = self.ids.home_playlist_section {
            tree.update_props(id, |p| p.visible = cards > 0);
        }
        if let Some(id) = self.ids.home_new_section {
            tree.update_props(id, |p| p.visible = new > 0);
        }
        if let Some(id) = self.ids.home_login {
            tree.update_props(id, |p| p.visible = !self.session.is_valid());
        }
        let status = if let Some(error) = &self.home_error {
            format!("{}{}", self.s().error_prefix, error)
        } else if self.home_loading {
            self.s().loading.to_string()
        } else {
            String::new()
        };
        tree.set_status(self.ids.home_status, status);
    }

    fn apply_search_tab(&mut self, tree: &mut Tree) {
        let index = match self.search_kind {
            SearchKind::Song => 0,
            SearchKind::Album => 1,
            SearchKind::Artist => 2,
            SearchKind::Playlist => 3,
        };
        for (i, id) in [
            self.ids.search_songs,
            self.ids.search_albums,
            self.ids.search_artists,
            self.ids.search_playlists,
        ]
        .into_iter()
        .enumerate()
        {
            if let Some(id) = id {
                let visible = i == index;
                tree.update_props(id, |p| p.visible = visible);
            }
        }
    }

    fn apply_search(&mut self, tree: &mut Tree, results: SearchResults) {
        self.remember(&results.songs);
        // 四类结果各自留一屏封面；串成一条 30+ 的长队会让后三类永远是占位。
        let mut song_urls: Vec<String> = results
            .songs
            .iter()
            .take(12)
            .map(|s| s.album.cover_url.clone())
            .collect();
        let album_urls: Vec<String> = results
            .albums
            .iter()
            .take(8)
            .map(|a| a.cover_url.clone())
            .collect();
        let playlist_urls: Vec<String> = results
            .playlists
            .iter()
            .take(8)
            .map(|p| p.cover_url.clone())
            .collect();
        song_urls.extend(album_urls);
        song_urls.extend(playlist_urls);
        self.request_covers(song_urls);
        *self.search_song_data.borrow_mut() = results.songs;
        *self.search_album_data.borrow_mut() = results.albums;
        *self.search_artist_data.borrow_mut() = results.artists;
        *self.search_playlist_data.borrow_mut() = results.playlists;
        self.refresh_search(tree);
    }

    fn refresh_search(&mut self, tree: &mut Tree) {
        let counts = [
            self.search_song_data.borrow().len(),
            self.search_album_data.borrow().len(),
            self.search_artist_data.borrow().len(),
            self.search_playlist_data.borrow().len(),
        ];
        if let Some(id) = self.ids.search_songs {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(counts[0]);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
        if let Some(id) = self.ids.search_albums {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(counts[1]);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
        if let Some(id) = self.ids.search_artists {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(counts[2]);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
        if let Some(id) = self.ids.search_playlists {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(counts[3]);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
        self.apply_search_tab(tree);
        let status = if let Some(error) = &self.search_error {
            format!("{}{}", self.s().error_prefix, error)
        } else if self.search_loading {
            self.s().loading.to_string()
        } else if self.search_submitted.is_empty() {
            self.s().search_hint.to_string()
        } else {
            let index = match self.search_kind {
                SearchKind::Song => 0,
                SearchKind::Album => 1,
                SearchKind::Artist => 2,
                SearchKind::Playlist => 3,
            };
            if counts[index] == 0 {
                self.s().search_no_results.to_string()
            } else {
                String::new()
            }
        };
        tree.set_status(self.ids.search_status, status);
    }

    fn refresh_library(&mut self, tree: &mut Tree) {
        *self.library_playlist_data.borrow_mut() = self.library.playlists.clone();
        let count = self.library.playlists.len();
        if let Some(id) = self.ids.library_list {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(count);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
        let status = if !self.session.is_valid() {
            self.s().library_login_prompt.to_string()
        } else if let Some(error) = &self.library_error {
            format!("{}{}", self.s().error_prefix, error)
        } else if self.library_loading {
            self.s().loading.to_string()
        } else {
            String::new()
        };
        tree.set_status(self.ids.library_status, status);
        self.sync_library_account(tree);
    }

    fn sync_library_account(&mut self, tree: &mut Tree) {
        let name = self
            .account
            .as_ref()
            .map(|a| a.nickname.clone())
            .unwrap_or_else(|| self.s().logged_out.to_string());
        if let Some(id) = self.ids.library_card {
            tree.edit::<Label, _>(id, |l, _| l.text = name);
        }
        if let Some(id) = self.ids.library_login {
            tree.update_props(id, |p| p.visible = !self.session.is_valid());
        }
        if let Some(id) = self.ids.library_logout {
            tree.update_props(id, |p| p.visible = self.session.is_valid());
        }
        if let Some(id) = self.ids.settings_account {
            let text = match (&self.account, &self.vip) {
                (Some(account), Some(VipState::Active { kind, .. })) => {
                    format!("{} · {}", account.nickname, kind.text())
                }
                (Some(account), _) => account.nickname.clone(),
                (None, _) => self.s().logged_out.to_string(),
            };
            tree.edit::<Label, _>(id, |l, _| l.text = text);
        }
        if let Some(id) = self.ids.settings_login {
            tree.update_props(id, |p| p.visible = !self.session.is_valid());
        }
        if let Some(id) = self.ids.settings_logout {
            tree.update_props(id, |p| p.visible = self.session.is_valid());
        }
    }

    fn refresh_detail(&mut self, tree: &mut Tree) {
        let (title, meta) = if let Some(playlist) = &self.detail_playlist {
            (
                playlist.name.clone(),
                format!("{} · {} 首", playlist.creator_name, playlist.track_count),
            )
        } else if let Some(album) = &self.detail_album {
            (
                album.name.clone(),
                format!(
                    "{} · {}",
                    album
                        .artists
                        .iter()
                        .map(|a| a.name.clone())
                        .collect::<Vec<_>>()
                        .join(" / "),
                    self.s().track_count
                ),
            )
        } else {
            (String::new(), String::new())
        };
        if let Some(id) = self.ids.detail_title {
            tree.edit::<Label, _>(id, |l, _| l.text = title);
        }
        if let Some(id) = self.ids.detail_meta {
            tree.edit::<Label, _>(id, |l, _| l.text = meta);
        }
        let count = self.detail_data.borrow().len();
        if let Some(id) = self.ids.detail_list {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(count);
                l.items_changed();
            });
            tree.invalidate_realize(id);
            tree.invalidate_realize(id);
        }
        if let Some(id) = self.ids.detail_cover {
            let url = self.detail_cover_url.clone();
            self.set_cover(tree, id, &url);
        }
        let status = if let Some(error) = &self.detail_error {
            format!("{}{}", self.s().error_prefix, error)
        } else if self.detail_loading {
            self.s().loading.to_string()
        } else {
            String::new()
        };
        tree.set_status(self.ids.detail_status, status);
    }

    fn refresh_queue(&mut self, tree: &mut Tree) {
        let rows: Vec<Song> = self
            .queue
            .items
            .iter()
            .filter_map(|id| self.songs.get(id).cloned())
            .collect();
        let count = rows.len();
        *self.queue_data.borrow_mut() = rows;
        if let Some(id) = self.ids.player_queue {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(count);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
        if let Some(id) = self.ids.player_mode {
            let text = mode_label(self.queue.mode).to_string();
            tree.edit::<MetroButton, _>(id, |b, _| b.label = text);
        }
    }

    fn refresh_lyrics(&mut self, tree: &mut Tree) {
        let count = self.lyrics_data.borrow().len();
        if let Some(id) = self.ids.player_lyrics {
            tree.edit::<ListView, _>(id, |l, _| {
                l.set_count(count);
                l.items_changed();
            });
            tree.invalidate_realize(id);
        }
    }

    fn refresh_covers(&mut self, tree: &mut Tree) {
        // 只重排当前可见列表；隐藏页切回来时会重新 realize（covers 表还在）。
        if self.player_open {
            if self.panel == Panel::Queue {
                self.touch_list(tree, self.ids.player_queue);
            }
        } else {
            match self.page {
                Page::Home => {
                    self.touch_list(tree, self.ids.home_new);
                    self.touch_list(tree, self.ids.home_daily);
                    self.touch_grid(tree, self.ids.home_cards);
                }
                Page::Search => {
                    self.touch_list(tree, self.ids.search_songs);
                    self.touch_list(tree, self.ids.search_albums);
                    self.touch_list(tree, self.ids.search_artists);
                    self.touch_list(tree, self.ids.search_playlists);
                }
                Page::Detail => self.touch_list(tree, self.ids.detail_list),
                Page::Library => self.touch_list(tree, self.ids.library_list),
                Page::Settings => {}
            }
        }
        self.refresh_detail_cover(tree);
        let cover_url = self.current.as_ref().map(|s| s.album.cover_url.clone());
        if let Some(url) = cover_url {
            if let Some(id) = self.ids.mini_cover {
                self.set_cover(tree, id, &url);
            }
            if let Some(id) = self.ids.player_cover {
                self.set_cover(tree, id, &url);
            }
        }
    }

    fn refresh_detail_cover(&mut self, tree: &mut Tree) {
        if let Some(id) = self.ids.detail_cover {
            let url = self.detail_cover_url.clone();
            self.set_cover(tree, id, &url);
        }
    }

    fn set_cover(&mut self, tree: &mut Tree, id: WidgetId, url: &str) {
        if url.is_empty() {
            return;
        }
        if let Some(icon) = self.covers.borrow().get(url).cloned() {
            tree.edit::<Image, _>(id, |img, _| {
                img.source = kanesumi_harness::element::widgets::ImageSource::Raster(icon);
            });
            tree.invalidate_paint(id);
        } else {
            self.cover_requests.request(&self.net_tx, url);
        }
    }

    fn refresh_player(&mut self, tree: &mut Tree) {
        let (title, artist, album) = self
            .current
            .as_ref()
            .map(|s| (s.name.clone(), s.artist_names(), s.album.name.clone()))
            .unwrap_or_else(|| (String::new(), String::new(), String::new()));
        if let Some(id) = self.ids.mini_title {
            tree.edit::<Label, _>(id, |l, _| l.text = title.clone());
        }
        if let Some(id) = self.ids.mini_artist {
            tree.edit::<Label, _>(id, |l, _| l.text = artist.clone());
        }
        if let Some(id) = self.ids.player_title {
            tree.edit::<Label, _>(id, |l, _| l.text = title.clone());
        }
        if let Some(id) = self.ids.player_artist {
            tree.edit::<Label, _>(id, |l, _| l.text = artist.clone());
        }
        if let Some(id) = self.ids.player_album {
            tree.edit::<Label, _>(id, |l, _| l.text = album);
        }
        if let Some(id) = self.ids.player_note {
            let text = self.entitlement_note.clone().unwrap_or_default();
            tree.edit::<Label, _>(id, |l, _| l.text = text);
        }
        if let Some(id) = self.ids.mini_play {
            let symbol = if self.playing {
                kanesumi_controls::Symbol::Pause
            } else {
                kanesumi_controls::Symbol::Play
            };
            tree.edit::<MetroIconButton, _>(id, |b, _| {
                b.symbol = Some(symbol);
                b.icon = symbol.mdl2().to_string();
            });
        }
        if let Some(id) = self.ids.player_play {
            let symbol = if self.playing {
                kanesumi_controls::Symbol::Pause
            } else {
                kanesumi_controls::Symbol::Play
            };
            tree.edit::<MetroIconButton, _>(id, |b, _| {
                b.symbol = Some(symbol);
                b.icon = symbol.mdl2().to_string();
            });
        }
        let pct = if self.duration_ms == 0 {
            0.0
        } else {
            (self.position * 1000.0 / self.duration_ms as f64).clamp(0.0, 1.0) as f32
        };
        if let Some(id) = self.ids.mini_progress {
            tree.edit::<MetroProgressBar, _>(id, |b, _| b.set_value(pct));
        }
        if let Some(id) = self.ids.player_pos {
            let text = fmt_time((self.position * 1000.0) as u64);
            tree.edit::<Label, _>(id, |l, _| l.text = text);
        }
        if let Some(id) = self.ids.player_dur {
            let text = fmt_time(self.duration_ms);
            tree.edit::<Label, _>(id, |l, _| l.text = text);
        }
        let recently_seeked = self
            .last_user_seek
            .map(|t| t.elapsed() < Duration::from_secs(2))
            .unwrap_or(false);
        if let Some(id) = self.ids.player_seek
            && !recently_seeked
        {
            tree.edit::<MetroSlider, _>(id, |s, _| s.value = pct as f64);
        }
        let cover_url = self.current.as_ref().map(|s| s.album.cover_url.clone());
        if let Some(url) = cover_url {
            if let Some(id) = self.ids.mini_cover {
                self.set_cover(tree, id, &url);
            }
            if let Some(id) = self.ids.player_cover {
                self.set_cover(tree, id, &url);
            }
        }
    }

    fn sync_pages(&mut self, tree: &mut Tree) {
        let pages = [
            Page::Home,
            Page::Search,
            Page::Library,
            Page::Settings,
            Page::Detail,
        ];
        let mut shown = None;
        for (i, page) in pages.into_iter().enumerate() {
            if let Some(id) = self.ids.pages[i] {
                let visible = !self.player_open && !self.login_open && self.page == page;
                tree.update_props(id, |p| p.visible = visible);
                if visible {
                    shown = Some(id);
                }
            }
        }
        if let Some(id) = shown {
            invalidate_subtree(tree, id);
            if let Some(nav) = self.ids.nav {
                tree.invalidate_measure(nav);
                tree.invalidate_arrange(nav);
            }
            if self.last_shown_page != Some(id) {
                self.last_shown_page = Some(id);
                // 隐藏期间按 0 视口量过的页，第一次显示只排 0 尺寸；显式做一次隐 → 显，
                // 让框架走完「第二次才按内容区重排」的状态，用户不必切两次菜单。
                tree.update_props(id, |p| p.visible = false);
                invalidate_subtree(tree, id);
                tree.update_props(id, |p| p.visible = true);
                invalidate_subtree(tree, id);
            }
        }
        if let Some(id) = self.ids.nav {
            let hidden = self.player_open || self.login_open;
            tree.update_props(id, |p| p.visible = !hidden);
            let selected = page_index(self.page);
            let back = self.page == Page::Detail;
            tree.edit::<MetroNavigationView, _>(id, |nav, _| {
                nav.selected = Some(vec![selected]);
                nav.back_visible = back;
                nav.set_back_enabled(back);
            });
        }
        if let Some(id) = self.ids.mini_bar {
            tree.update_props(id, |p| {
                p.visible = !self.player_open && !self.login_open && self.current.is_some();
            });
        }
        if let Some(id) = self.ids.player_page {
            tree.update_props(id, |p| p.visible = self.player_open);
        }
        if let Some(id) = self.ids.login_page {
            tree.update_props(id, |p| p.visible = self.login_open);
        }
    }

    fn show_panel(&mut self, tree: &mut Tree, panel: Panel) {
        self.panel = panel;
        if let Some(id) = self.ids.player_lyrics {
            tree.update_props(id, |p| p.visible = panel == Panel::Lyrics);
        }
        if let Some(id) = self.ids.player_queue {
            tree.update_props(id, |p| p.visible = panel == Panel::Queue);
        }
        if let Some(id) = self.ids.player_tabs {
            tree.edit::<MetroTabRow, _>(id, |tabs, _| {
                tabs.selected = if panel == Panel::Lyrics { 0 } else { 1 };
            });
        }
        if panel == Panel::Queue {
            self.refresh_queue(tree);
        }
    }

    fn set_player(&mut self, tree: &mut Tree, open: bool) {
        let was_open = self.player_open;
        self.player_open = open;
        self.sync_pages(tree);
        if open {
            self.show_panel(tree, self.panel);
            if !was_open && let Some(page) = self.ids.player_page {
                // 拉起：整页从下方 96px 滑入 + 淡入（Windows 播放器卡片的 Progress 0→1）。
                // 只在此处播；歌词行切换不再重放入场（列表已关 entrance）。
                let mut params = TransitionParams::ENTRANCE;
                params.duration_ms = 380;
                params.offset = 96.0;
                tree.play_transition(page, Transition::Entrance { stagger: false }, params);
            }
        }
        self.refresh_player(tree);
    }

    fn refresh_login(&mut self, tree: &mut Tree) {
        if !self.login_modules.is_empty() {
            let icon = qr_icon(&self.login_modules);
            if let Some(id) = self.ids.login_qr {
                tree.edit::<Image, _>(id, |img, _| {
                    img.source =
                        kanesumi_harness::element::widgets::ImageSource::Raster(icon.clone());
                });
            }
        }
        tree.set_status(self.ids.login_status, self.login_status.clone());
    }
}

// ── TreeApp 契约 ────────────────────────────────────────────────────────────

impl TreeApp for NcrustApp {
    fn config(&self) -> &AppConfig {
        &self.config
    }

    fn theme(&self) -> MetroTheme {
        self.theme
    }

    fn resolve_theme(&mut self, system: MetroTheme) -> MetroTheme {
        if self.settings.theme_mode() == ThemeMode::System {
            self.system_dark = system.scheme == ColorScheme::Dark;
            let theme = theme::build(
                self.settings.accent_index,
                ThemeMode::System,
                self.system_dark,
            );
            self.theme = theme;
            theme
        } else {
            self.theme
        }
    }

    fn on_theme(&mut self, theme: MetroTheme) {
        self.theme = theme;
    }

    fn idle_poll(&self) -> Option<Duration> {
        // 静止时 10 Hz 足够收网络 / 音频结果；50 ms 空转在 release 下也多占约 5% CPU。
        Some(Duration::from_millis(100))
    }

    fn build(&mut self, tree: &mut Tree) {
        let root = tree.insert(
            tree.root(),
            Border::new().background(ThemeColor::Background),
        );
        let column = tree.insert(root, Stack::column().with_spacing(0.0));

        let items = vec![
            NavigationViewItem::with_symbol("发现", kanesumi_controls::Symbol::Home),
            NavigationViewItem::with_symbol("搜索", kanesumi_controls::Symbol::Find),
            NavigationViewItem::with_symbol("音乐库", kanesumi_controls::Symbol::Library),
            NavigationViewItem::with_symbol("设置", kanesumi_controls::Symbol::Setting),
        ];
        let nav = tree.insert_with(
            column,
            MetroNavigationView::new(items)
                .with_mode(NavigationPaneMode::Auto)
                .with_settings_visible(false)
                .with_back_button(false)
                .with_content_origin((0.0, 0.0)),
            grow_stretch(),
        );
        self.ids.nav = Some(nav);
        tree.edit::<MetroNavigationView, _>(nav, |v, _| v.selected = Some(vec![0]));
        // 五页
        let (home_page, home) = page_column(tree, nav);
        let (search_page, search) = page_column(tree, nav);
        let (library_page, library) = page_column(tree, nav);
        let (settings_page, settings) = page_column(tree, nav);
        let (detail_page, detail) = page_column(tree, nav);
        self.ids.pages = [
            Some(home_page),
            Some(search_page),
            Some(library_page),
            Some(settings_page),
            Some(detail_page),
        ];
        self.build_home(tree, home);
        self.build_search(tree, search);
        self.build_library(tree, library);
        self.build_settings(tree, settings);
        self.build_detail(tree, detail);
        self.build_mini_bar(tree, column);
        self.build_player(tree, column);
        self.build_login(tree, column);

        self.page = Page::Home;
        #[cfg(debug_assertions)]
        {
            // 仅调试构建：给截图 / 冒烟用，生产构建不存在这个入口。
            match std::env::var("NCRUST_DEBUG_PAGE").as_deref() {
                Ok("search") => self.page = Page::Search,
                Ok("library") => self.page = Page::Library,
                Ok("settings") => self.page = Page::Settings,
                Ok("player") => self.player_open = true,
                Ok("login") => {
                    self.login_open = true;
                    match std::env::var("NCRUST_DEBUG_LOGIN").as_deref() {
                        Ok("qr") => self.show_login_method(tree, LoginMethod::Qr),
                        Ok("open") => self.open_web_login(tree),
                        _ => {}
                    }
                }
                _ => {}
            }
        }
        #[cfg(debug_assertions)]
        {
            if let Ok(query) = std::env::var("NCRUST_DEBUG_SEARCH") {
                self.search_query = query.clone();
                self.search_submitted = query;
                self.submit_search();
                self.refresh_search(tree);
            }
            if let Ok(id) = std::env::var("NCRUST_DEBUG_PLAYLIST")
                && let Ok(id) = id.parse::<u64>()
            {
                self.open_playlist(tree, id);
            }
        }
        self.sync_pages(tree);
        self.refresh_home(tree);
        self.refresh_search(tree);
        self.refresh_library(tree);
        self.refresh_player(tree);
        self.refresh_login(tree);
        let _ = self.s();
    }

    fn on_action(&mut self, tree: &mut Tree, from: WidgetId, action: Action) {
        if let Some(TextChanged(text)) = action.downcast_ref::<TextChanged>()
            && Some(from) == self.ids.search_box
        {
            self.search_query = text.clone();
            self.search_edited = Some(Instant::now());
            return;
        }
        if let Some(TabSelectionChanged(index)) = action.downcast_ref::<TabSelectionChanged>() {
            if Some(from) == self.ids.player_tabs {
                self.show_panel(
                    tree,
                    if *index == 0 {
                        Panel::Lyrics
                    } else {
                        Panel::Queue
                    },
                );
            } else if Some(from) == self.ids.search_tabs {
                self.search_kind = match index {
                    1 => SearchKind::Album,
                    2 => SearchKind::Artist,
                    3 => SearchKind::Playlist,
                    _ => SearchKind::Song,
                };
                if !self.search_submitted.is_empty() {
                    self.submit_search();
                }
                self.refresh_search(tree);
            }
            return;
        }
        if let Some(RadioSelectionChanged(index)) = action.downcast_ref::<RadioSelectionChanged>() {
            if Some(from) == self.ids.settings_mode {
                let mode = match index {
                    1 => ThemeMode::Light,
                    2 => ThemeMode::System,
                    _ => ThemeMode::Dark,
                };
                self.settings.theme_mode = mode.name().to_string();
                self.save_settings();
                let theme = theme::build(self.settings.accent_index, mode, self.system_dark);
                self.theme = theme;
                tree.set_theme(theme);
            } else if Some(from) == self.ids.settings_quality {
                self.quality_index = (*index).min(6);
                self.settings.quality_index = self.quality_index;
                self.save_settings();
                if let Some(id) = self.ids.settings_status {
                    let text = format!(
                        "音质：{}",
                        quality::display_name(quality::LEVELS[self.quality_index])
                    );
                    tree.set_status(Some(id), text);
                }
            }
            return;
        }
        if let Some(SliderValueChanged(value)) = action.downcast_ref::<SliderValueChanged>() {
            if Some(from) == self.ids.settings_volume {
                self.set_volume(*value as f32);
                self.save_settings();
            } else if Some(from) == self.ids.player_seek {
                let seconds = self.duration_ms as f64 / 1000.0 * *value;
                self.seek_to(tree, seconds);
            } else if Some(from) == self.ids.player_volume {
                self.set_volume(*value as f32);
                self.save_settings();
            }
            return;
        }
        if let Some(ListItemInvoked(index)) = action.downcast_ref::<ListItemInvoked>() {
            let index = *index;
            if Some(from) == self.ids.home_cards {
                let id = self.home_playlist_data.borrow().get(index).map(|p| p.id);
                if let Some(id) = id {
                    self.open_playlist(tree, id);
                }
            } else if Some(from) == self.ids.home_new {
                let ids: Vec<u64> = self.home_new_data.borrow().iter().map(|s| s.id).collect();
                if let Some(id) = ids.get(index).copied() {
                    self.play_song(tree, id, ids);
                }
            } else if Some(from) == self.ids.home_daily {
                let ids: Vec<u64> = self.home_daily_data.borrow().iter().map(|s| s.id).collect();
                if let Some(id) = ids.get(index).copied() {
                    self.play_song(tree, id, ids);
                }
            } else if Some(from) == self.ids.search_songs {
                let ids: Vec<u64> = self
                    .search_song_data
                    .borrow()
                    .iter()
                    .map(|s| s.id)
                    .collect();
                if let Some(id) = ids.get(index).copied() {
                    self.play_song(tree, id, ids);
                }
            } else if Some(from) == self.ids.search_albums {
                let id = self.search_album_data.borrow().get(index).map(|a| a.id);
                if let Some(id) = id {
                    self.open_album(tree, id);
                }
            } else if Some(from) == self.ids.search_playlists {
                let id = self.search_playlist_data.borrow().get(index).map(|p| p.id);
                if let Some(id) = id {
                    self.open_playlist(tree, id);
                }
            } else if Some(from) == self.ids.library_list {
                let id = self.library_playlist_data.borrow().get(index).map(|p| p.id);
                if let Some(id) = id {
                    self.open_playlist(tree, id);
                }
            } else if Some(from) == self.ids.detail_list {
                let ids: Vec<u64> = self.detail_data.borrow().iter().map(|s| s.id).collect();
                if let Some(id) = ids.get(index).copied() {
                    self.play_song(tree, id, ids);
                }
            } else if Some(from) == self.ids.player_queue {
                if index < self.queue.items.len() {
                    self.queue.play_from(index);
                    self.start_current(tree);
                }
            } else if Some(from) == self.ids.player_lyrics {
                let time = self
                    .lyrics_data
                    .borrow()
                    .get(index)
                    .map(|line| line.time_ms)
                    .unwrap_or(0);
                self.seek_to(tree, time as f64 / 1000.0);
            }
            return;
        }
        if action.is::<NavigationItemInvoked>() {
            let Some(NavigationItemInvoked(index)) = action.downcast_ref::<NavigationItemInvoked>()
            else {
                return;
            };
            let page = match index {
                0 => Page::Home,
                1 => Page::Search,
                2 => Page::Library,
                _ => Page::Settings,
            };
            self.navigate(tree, page);
            return;
        }
        if action.is::<NavigationBackRequested>() {
            self.go_back(tree);
            return;
        }
        if action.is::<IconButtonClicked>() {
            if Some(from) == self.ids.mini_play || Some(from) == self.ids.player_play {
                self.toggle_play(tree);
            } else if Some(from) == self.ids.mini_prev || Some(from) == self.ids.player_prev {
                self.prev_track(tree);
            } else if Some(from) == self.ids.mini_next || Some(from) == self.ids.player_next {
                self.next_track(tree, true);
            } else if Some(from) == self.ids.player_back {
                self.set_player(tree, false);
            }
            return;
        }
        if !action.is::<ButtonClicked>() {
            return;
        }
        if Some(from) == self.ids.search_submit {
            self.submit_search();
            self.refresh_search(tree);
        } else if Some(from) == self.ids.search_clear {
            self.search_query.clear();
            self.search_submitted.clear();
            self.search_edited = None;
            if let Some(id) = self.ids.search_box {
                tree.edit::<MetroTextBox, _>(id, |b, _| b.field.set_text(""));
            }
            self.search_song_data.borrow_mut().clear();
            self.search_album_data.borrow_mut().clear();
            self.search_artist_data.borrow_mut().clear();
            self.search_playlist_data.borrow_mut().clear();
            self.refresh_search(tree);
        } else if Some(from) == self.ids.player_mode {
            self.cycle_mode(tree);
        } else if Some(from) == self.ids.mini_open {
            self.set_player(tree, true);
        } else if Some(from) == self.ids.mini_lyrics {
            self.panel = Panel::Lyrics;
            self.set_player(tree, true);
            self.show_panel(tree, Panel::Lyrics);
        } else if Some(from) == self.ids.mini_queue {
            self.panel = Panel::Queue;
            self.set_player(tree, true);
            self.show_panel(tree, Panel::Queue);
        } else if Some(from) == self.ids.login_web_tab {
            self.show_login_method(tree, LoginMethod::Web);
        } else if Some(from) == self.ids.login_qr_tab {
            self.show_login_method(tree, LoginMethod::Qr);
        } else if Some(from) == self.ids.login_web_open {
            self.open_web_login(tree);
        } else if Some(from) == self.ids.login_refresh {
            self.refresh_qr(tree);
        } else if Some(from) == self.ids.login_back {
            self.close_login(tree);
        } else if Some(from) == self.ids.library_login || Some(from) == self.ids.settings_login {
            self.open_login(tree);
        } else if Some(from) == self.ids.library_logout || Some(from) == self.ids.settings_logout {
            self.logout(tree);
        } else if let Some(index) = self
            .ids
            .accent_buttons
            .iter()
            .position(|id| *id == Some(from))
        {
            self.settings.accent_index = index;
            self.save_settings();
            let theme = theme::build(
                self.settings.accent_index,
                self.settings.theme_mode(),
                self.system_dark,
            );
            self.theme = theme;
            tree.set_theme(theme);
            let text = format!("外观：{}", THEME_COLORS[index].0);
            tree.set_status(self.ids.settings_status, text);
        } else if Some(from) == self.ids.detail_play {
            let ids: Vec<u64> = self.detail_data.borrow().iter().map(|s| s.id).collect();
            self.play_context(tree, ids);
        }
    }

    fn tick(&mut self, tree: &mut Tree, _dt: f64) {
        self.drain_net(tree);
        self.drain_audio(tree);
        self.poll_qr();
        self.poll_web_login(tree);

        if let Some(edited) = self.search_edited
            && edited.elapsed() >= Duration::from_millis(500)
        {
            self.search_edited = None;
            if !self.search_query.trim().is_empty()
                && self.search_query.trim() != self.search_submitted
            {
                self.submit_search();
                self.refresh_search(tree);
            }
        }

        if self.covers_dirty
            && self
                .last_cover_refresh
                .map(|t| t.elapsed() >= Duration::from_millis(250))
                .unwrap_or(true)
        {
            self.covers_dirty = false;
            self.last_cover_refresh = Some(Instant::now());
            self.refresh_covers(tree);
        }

        if let Some(audio) = &self.audio
            && self.playing
        {
            let position = audio.position();
            if (position - self.position).abs() > 0.01 {
                self.position = position;
            }
            let tick = (position * 4.0) as u64;
            if tick != self.last_tick {
                self.last_tick = tick;
                self.refresh_player(tree);
            }
        }

        let now_ms = (self.position * 1000.0) as u64;
        let index = self
            .lyrics_data
            .borrow()
            .iter()
            .rposition(|line| line.time_ms <= now_ms)
            .unwrap_or(0);
        if index != self.lyric_index.get() {
            self.lyric_index.set(index);
            self.refresh_lyrics(tree);
            if let Some(id) = self.ids.player_lyrics {
                tree.edit::<ListView, _>(id, |l, _| {
                    l.scroll_to((index as f32 * 64.0 - 180.0).max(0.0));
                });
            }
        }
    }

    fn on_key(
        &mut self,
        tree: &mut Tree,
        key: kanesumi_harness::element::Key,
        modifiers: kanesumi_harness::element::Modifiers,
    ) -> bool {
        use kanesumi_harness::element::Key as K;
        if modifiers.ctrl && matches!(key, K::Char('f') | K::Char('F')) {
            self.navigate(tree, Page::Search);
            if let Some(id) = self.ids.search_box {
                tree.focus(id, true);
            }
            return true;
        }
        match key {
            K::Escape => {
                if self.login_open {
                    self.close_login(tree);
                } else if self.player_open {
                    self.set_player(tree, false);
                } else if self.page == Page::Detail {
                    self.go_back(tree);
                }
                true
            }
            K::Space => {
                self.toggle_play(tree);
                true
            }
            K::Char('m') | K::Char('M') => {
                self.cycle_mode(tree);
                true
            }
            K::Left => {
                self.seek_to(tree, (self.position - 5.0).max(0.0));
                true
            }
            K::Right => {
                let dur = self.duration_ms as f64 / 1000.0;
                self.seek_to(tree, (self.position + 5.0).min(dur));
                true
            }
            _ => false,
        }
    }
}

// ── 各页构建 ────────────────────────────────────────────────────────────────

impl NcrustApp {
    fn build_home(&mut self, tree: &mut Tree, parent: WidgetId) {
        // 参照 Windows HomePage：一个页级 ScrollView + 纵向分区（登录提示 / 每日推荐 /
        // 推荐歌单 / 新歌速递），每区标题 20，卡片与行列表随内容自然撑高（列表在无限高
        // 约束下量出全高、不内滚），由页滚动统一滚动。
        let scroll = tree.insert_with(
            parent,
            MetroScrollView::new(Size::ZERO, Size::ZERO),
            grow_stretch(),
        );
        let bg = tree.insert(
            scroll,
            Border::new()
                .background(ThemeColor::Background)
                .padding(Insets::new(24.0, 16.0, 24.0, 24.0)),
        );
        let col = tree.insert(bg, Stack::column().with_spacing(16.0));
        tree.insert(
            col,
            Label::new("发现").style(tree.theme().typography.subheader),
        );

        // 未登录提示（Windows LoginPrompt）：文案 + 登录按钮，登录成功后整块隐藏。
        let login = tree.insert(
            col,
            Border::new()
                .background(ThemeColor::Surface)
                .padding(Insets::all(20.0)),
        );
        self.ids.home_login = Some(login);
        let login_row = tree.insert(login, Stack::row().with_spacing(16.0));
        let login_text = tree.insert(login_row, Stack::column().with_spacing(4.0));
        tree.insert(
            login_text,
            Label::new("登录网易云音乐").style(tree.theme().typography.title),
        );
        tree.insert(
            login_text,
            Label::new("登录后可以看到每日推荐，并同步你喜欢的音乐与收藏。")
                .style(tree.theme().typography.caption)
                .color(ThemeColor::OnSurfaceVariant)
                .wrap(Some(2)),
        );
        let spacer = tree.insert_with(
            login_row,
            Border::new(),
            LayoutProps::default().with_grow(1.0),
        );
        let _ = spacer;
        let login_btn = tree.insert(login_row, MetroButton::accent(self.s().login));
        self.ids.home_login_btn = Some(login_btn);

        let status = tree.insert(
            col,
            Label::new("")
                .color(ThemeColor::OnSurfaceVariant)
                .style(tree.theme().typography.body_small),
        );
        self.ids.home_status = Some(status);

        // 每日推荐
        let daily_section = tree.insert(col, Stack::column().with_spacing(8.0));
        self.ids.home_daily_section = Some(daily_section);
        let daily_head = tree.insert(daily_section, Stack::row().with_spacing(8.0));
        tree.insert(
            daily_head,
            Label::new(self.s().daily_title).style(tree.theme().typography.title),
        );
        let gap = tree.insert_with(
            daily_head,
            Border::new(),
            LayoutProps::default().with_grow(1.0),
        );
        let _ = gap;
        let play_all = tree.insert(daily_head, MetroButton::new(self.s().play_all));
        self.ids.home_play_all = Some(play_all);
        let daily = song_view(
            self.home_daily_data.clone(),
            self.covers.clone(),
            self.now_id.clone(),
        );
        let daily_id = tree.insert(daily_section, daily);
        self.ids.home_daily = Some(daily_id);

        // 推荐歌单
        let playlist_section = tree.insert(col, Stack::column().with_spacing(8.0));
        self.ids.home_playlist_section = Some(playlist_section);
        tree.insert(
            playlist_section,
            Label::new(self.s().recommend_playlists).style(tree.theme().typography.title),
        );
        let cards = playlist_grid(self.home_playlist_data.clone(), self.covers.clone());
        let cards_id = tree.insert(playlist_section, cards);
        self.ids.home_cards = Some(cards_id);

        // 新歌速递
        let new_section = tree.insert(col, Stack::column().with_spacing(8.0));
        self.ids.home_new_section = Some(new_section);
        tree.insert(
            new_section,
            Label::new(self.s().new_songs).style(tree.theme().typography.title),
        );
        let new_list = song_view(
            self.home_new_data.clone(),
            self.covers.clone(),
            self.now_id.clone(),
        );
        let new_id = tree.insert(new_section, new_list);
        self.ids.home_new = Some(new_id);
    }

    fn build_search(&mut self, tree: &mut Tree, parent: WidgetId) {
        tree.insert(
            parent,
            Label::new(self.s().nav_search).style(tree.theme().typography.subheader),
        );
        let row = tree.insert(parent, Stack::row().with_spacing(8.0));
        let box_id = tree.insert_with(
            row,
            MetroTextBox::with_placeholder(self.s().search_placeholder),
            LayoutProps::default().with_width(420.0).with_height(36.0),
        );
        self.ids.search_box = Some(box_id);
        let submit = tree.insert(row, MetroButton::accent(self.s().nav_search));
        self.ids.search_submit = Some(submit);
        let clear = tree.insert(row, MetroButton::new("清空"));
        self.ids.search_clear = Some(clear);

        let tabs = MetroTabRow::new(vec![
            MetroTab::new(self.s().search_songs),
            MetroTab::new(self.s().search_albums),
            MetroTab::new(self.s().search_artists),
            MetroTab::new(self.s().search_playlists),
        ]);
        let tabs_id = tree.insert_with(parent, tabs, LayoutProps::default().with_width(480.0));
        self.ids.search_tabs = Some(tabs_id);

        let status = tree.insert(
            parent,
            Label::new("")
                .color(ThemeColor::OnSurfaceVariant)
                .style(tree.theme().typography.body_small),
        );
        self.ids.search_status = Some(status);

        let songs = song_view(
            self.search_song_data.clone(),
            self.covers.clone(),
            self.now_id.clone(),
        );
        let songs_id = tree.insert_with(parent, songs, grow_stretch());
        self.ids.search_songs = Some(songs_id);

        let albums = album_list(self.search_album_data.clone(), self.covers.clone());
        let albums_id = tree.insert_with(parent, albums, grow_stretch());
        tree.update_props(albums_id, |p| p.visible = false);
        self.ids.search_albums = Some(albums_id);

        let artists = artist_list(self.search_artist_data.clone());
        let artists_id = tree.insert_with(parent, artists, grow_stretch());
        tree.update_props(artists_id, |p| p.visible = false);
        self.ids.search_artists = Some(artists_id);

        let playlists = playlist_list(self.search_playlist_data.clone(), self.covers.clone());
        let playlists_id = tree.insert_with(parent, playlists, grow_stretch());
        tree.update_props(playlists_id, |p| p.visible = false);
        self.ids.search_playlists = Some(playlists_id);
    }

    fn build_library(&mut self, tree: &mut Tree, parent: WidgetId) {
        tree.insert(
            parent,
            Label::new(self.s().library_title).style(tree.theme().typography.subheader),
        );
        let row = tree.insert(parent, Stack::row().with_spacing(8.0));
        let account = tree.insert(
            row,
            Label::new(self.s().logged_out).style(tree.theme().typography.title),
        );
        self.ids.library_card = Some(account);
        let spacer = tree.insert_with(row, Border::new(), LayoutProps::default().with_grow(1.0));
        let _ = spacer;
        let login = tree.insert(row, MetroButton::accent(self.s().login));
        self.ids.library_login = Some(login);
        let logout = tree.insert(row, MetroButton::new(self.s().logout));
        tree.update_props(logout, |p| p.visible = false);
        self.ids.library_logout = Some(logout);

        let status = tree.insert(
            parent,
            Label::new("")
                .color(ThemeColor::OnSurfaceVariant)
                .style(tree.theme().typography.body_small),
        );
        self.ids.library_status = Some(status);

        let list = playlist_list(self.library_playlist_data.clone(), self.covers.clone());
        let list_id = tree.insert_with(parent, list, grow_stretch());
        self.ids.library_list = Some(list_id);
    }

    fn build_detail(&mut self, tree: &mut Tree, parent: WidgetId) {
        let header = tree.insert(parent, Stack::row().with_spacing(16.0));
        let cover = tree.insert_with(
            header,
            Image::raster(Icon::default()),
            LayoutProps::default().with_width(160.0).with_height(160.0),
        );
        self.ids.detail_cover = Some(cover);
        let col = tree.insert(header, Stack::column().with_spacing(6.0));
        let title = tree.insert(
            col,
            Label::new("").style(tree.theme().typography.title_large),
        );
        self.ids.detail_title = Some(title);
        let meta = tree.insert(
            col,
            Label::new("")
                .color(ThemeColor::OnSurfaceVariant)
                .style(tree.theme().typography.body),
        );
        self.ids.detail_meta = Some(meta);
        let play = tree.insert(
            col,
            MetroButton::with_symbol(kanesumi_controls::Symbol::Play, self.s().play_all),
        );
        self.ids.detail_play = Some(play);
        let status = tree.insert(
            parent,
            Label::new("")
                .color(ThemeColor::OnSurfaceVariant)
                .style(tree.theme().typography.body_small),
        );
        self.ids.detail_status = Some(status);
        let list = song_view(
            self.detail_data.clone(),
            self.covers.clone(),
            self.now_id.clone(),
        );
        let list_id = tree.insert_with(parent, list, grow_stretch());
        self.ids.detail_list = Some(list_id);
    }

    fn build_settings(&mut self, tree: &mut Tree, parent: WidgetId) {
        let scroll = tree.insert_with(
            parent,
            MetroScrollView::new(Size::ZERO, Size::ZERO),
            grow_stretch(),
        );
        let bg = tree.insert(
            scroll,
            Border::new()
                .background(ThemeColor::Background)
                .padding(Insets::all(PAGE_PAD)),
        );
        let col = tree.insert_with(
            bg,
            Stack::column().with_spacing(10.0),
            LayoutProps::default()
                .with_width(640.0)
                .with_h_align(Align::Start),
        );
        tree.insert(
            col,
            Label::new(self.s().settings_title).style(tree.theme().typography.subheader),
        );
        let status = tree.insert(
            col,
            Label::new("")
                .color(ThemeColor::OnSurfaceVariant)
                .style(tree.theme().typography.body_small),
        );
        self.ids.settings_status = Some(status);

        tree.insert(
            col,
            Label::new(self.s().setting_appearance).style(tree.theme().typography.title),
        );
        let mode_index = match self.settings.theme_mode() {
            ThemeMode::Dark => 0,
            ThemeMode::Light => 1,
            ThemeMode::System => 2,
        };
        let mut modes = MetroRadioButtons::new(vec![
            ThemeMode::Dark.label().to_string(),
            ThemeMode::Light.label().to_string(),
            ThemeMode::System.label().to_string(),
        ]);
        modes.max_columns = 3;
        modes.selected_index = Some(mode_index);
        let mode_id = tree.insert(col, modes);
        self.ids.settings_mode = Some(mode_id);

        let accents = tree.insert(col, Stack::row().with_spacing(8.0));
        for (index, (name, _)) in THEME_COLORS.iter().enumerate() {
            let button = MetroButton::new(*name);
            let id = tree.insert(accents, button);
            self.ids.accent_buttons[index] = Some(id);
        }

        tree.insert(
            col,
            Label::new(self.s().setting_quality).style(tree.theme().typography.title),
        );
        let mut quality_radio = MetroRadioButtons::new(
            quality::LEVELS
                .iter()
                .map(|level| quality::display_name(level).to_string())
                .collect(),
        );
        quality_radio.max_columns = 4;
        quality_radio.selected_index = Some(self.quality_index);
        let quality_id = tree.insert(col, quality_radio);
        self.ids.settings_quality = Some(quality_id);

        tree.insert(
            col,
            Label::new(self.s().setting_volume).style(tree.theme().typography.title),
        );
        let volume = tree.insert_with(
            col,
            MetroSlider::new().with_range(0.0, 1.0),
            LayoutProps::default().with_width(320.0),
        );
        tree.edit::<MetroSlider, _>(volume, |s, _| s.value = self.settings.volume() as f64);
        self.ids.settings_volume = Some(volume);

        tree.insert(
            col,
            Label::new(self.s().setting_language).style(tree.theme().typography.title),
        );
        let lang = tree.insert(
            col,
            Label::new(match self.settings.lang() {
                Lang::Zh => "简体中文",
                Lang::En => "English",
            })
            .style(tree.theme().typography.body),
        );
        self.ids.settings_lang = Some(lang);

        tree.insert(
            col,
            Label::new(self.s().setting_account).style(tree.theme().typography.title),
        );
        let account = tree.insert(
            col,
            Label::new(self.s().logged_out).style(tree.theme().typography.body),
        );
        self.ids.settings_account = Some(account);
        let account_row = tree.insert(col, Stack::row().with_spacing(8.0));
        let login = tree.insert(account_row, MetroButton::accent(self.s().login));
        self.ids.settings_login = Some(login);
        let logout = tree.insert(account_row, MetroButton::new(self.s().logout));
        tree.update_props(logout, |p| p.visible = false);
        self.ids.settings_logout = Some(logout);

        tree.insert(
            col,
            Label::new(self.s().setting_about).style(tree.theme().typography.title),
        );
        let about = tree.insert(
            col,
            Label::new(format!(
                "Ncrust Linux {} · Kanesumi 0.2.1\n{}\n{}",
                env!("CARGO_PKG_VERSION"),
                self.s().about_paths,
                self.s().tray_note
            ))
            .style(tree.theme().typography.body_small)
            .color(ThemeColor::OnSurfaceVariant)
            .wrap(Some(6)),
        );
        self.ids.settings_about = Some(about);
    }

    fn build_mini_bar(&mut self, tree: &mut Tree, parent: WidgetId) {
        // Groove 式传输栏：封面 + 标题 / 歌手 + 居中传输键 + 歌词 / 队列 / 展开。
        let bar = tree.insert_with(
            parent,
            Border::new().background(ThemeColor::Surface),
            LayoutProps::default().with_height(72.0),
        );
        self.ids.mini_bar = Some(bar);
        let col = tree.insert(bar, Stack::column().with_spacing(0.0));
        let progress = tree.insert_with(
            col,
            MetroProgressBar::new(),
            LayoutProps::default().with_height(3.0),
        );
        self.ids.mini_progress = Some(progress);
        let row = tree.insert_with(
            col,
            Border::new().padding(Insets::symmetric(16.0, 8.0)),
            grow_stretch(),
        );
        let inner = tree.insert(row, Stack::row().with_spacing(12.0));
        let cover = tree.insert_with(
            inner,
            Image::raster(Icon::default()),
            LayoutProps::default().with_width(56.0).with_height(56.0),
        );
        self.ids.mini_cover = Some(cover);
        let text = tree.insert(inner, Stack::column().with_spacing(2.0));
        let title = tree.insert(
            text,
            Label::new(self.s().lyric_no_song).style(tree.theme().typography.body),
        );
        self.ids.mini_title = Some(title);
        let artist = tree.insert(
            text,
            Label::new("")
                .style(tree.theme().typography.body_small)
                .color(ThemeColor::OnSurfaceVariant),
        );
        self.ids.mini_artist = Some(artist);
        let spacer = tree.insert_with(inner, Border::new(), LayoutProps::default().with_grow(1.0));
        let _ = spacer;
        let prev = tree.insert(
            inner,
            MetroIconButton::with_symbol(kanesumi_controls::Symbol::Previous, ""),
        );
        self.ids.mini_prev = Some(prev);
        let play = tree.insert(
            inner,
            MetroIconButton::with_symbol(kanesumi_controls::Symbol::Play, ""),
        );
        self.ids.mini_play = Some(play);
        let next = tree.insert(
            inner,
            MetroIconButton::with_symbol(kanesumi_controls::Symbol::Next, ""),
        );
        self.ids.mini_next = Some(next);
        let spacer = tree.insert_with(inner, Border::new(), LayoutProps::default().with_grow(1.0));
        let _ = spacer;
        let lyrics = tree.insert(inner, MetroButton::new(self.s().player_lyrics));
        self.ids.mini_lyrics = Some(lyrics);
        let queue = tree.insert(inner, MetroButton::new(self.s().player_queue));
        self.ids.mini_queue = Some(queue);
        let open = tree.insert(inner, MetroButton::new("展开播放器"));
        self.ids.mini_open = Some(open);
    }

    fn build_player(&mut self, tree: &mut Tree, parent: WidgetId) {
        // 构图参照 Windows PlayerHost 的宽窗口卡片：左右两栏整体居中，左栏 320、右栏 480、间距 64。
        // 左栏以封面为竖轴（封面 / 标题 / 歌手 / 专辑 / 进度 / 传输 / 音量），右栏固定与左栏同高。
        let page = tree.insert_with(
            parent,
            Border::new().background(ThemeColor::Background),
            LayoutProps::default()
                .with_h_align(Align::Stretch)
                .with_v_align(Align::Stretch)
                .with_grow(1.0)
                .with_visible(false),
        );
        self.ids.player_page = Some(page);
        let outer = tree.insert_with(
            page,
            Border::new().padding(Insets::all(PAGE_PAD)),
            stretch(),
        );
        let col = tree.insert(outer, Stack::column().with_spacing(8.0));
        let top = tree.insert(col, Stack::row().with_spacing(8.0));
        let collapse = tree.insert(
            top,
            MetroIconButton::with_symbol(kanesumi_controls::Symbol::Back, ""),
        );
        self.ids.player_back = Some(collapse);
        let stage_wrap = tree.insert_with(col, Border::new(), grow_stretch());
        let stage = tree.insert_with(
            stage_wrap,
            Stack::row().with_spacing(64.0),
            LayoutProps::default()
                .with_h_align(Align::Center)
                .with_v_align(Align::Center),
        );

        // 左栏：封面宽度即竖轴。
        let left = tree.insert_with(
            stage,
            Stack::column().with_spacing(4.0),
            LayoutProps::default()
                .with_width(320.0)
                .with_h_align(Align::Start),
        );
        let cover = tree.insert_with(
            left,
            Image::raster(Icon::default()),
            LayoutProps::default().with_width(320.0).with_height(320.0),
        );
        self.ids.player_cover = Some(cover);
        let info = tree.insert_with(
            left,
            Stack::column().with_spacing(2.0),
            LayoutProps::default()
                .with_margin(Insets::new(0.0, 20.0, 0.0, 0.0))
                .with_width(320.0),
        );
        let title = tree.insert(
            info,
            Label::new("").style(TextStyle::new(20.0, 26.0, FontWeight::Semibold)),
        );
        self.ids.player_title = Some(title);
        let artist = tree.insert(
            info,
            Label::new("")
                .style(TextStyle::new(15.0, 22.0, FontWeight::Normal))
                .color(ThemeColor::Primary),
        );
        self.ids.player_artist = Some(artist);
        let album = tree.insert(
            info,
            Label::new("")
                .style(TextStyle::new(13.0, 18.0, FontWeight::Normal))
                .color(ThemeColor::OnSurfaceVariant),
        );
        self.ids.player_album = Some(album);
        let note = tree.insert(
            info,
            Label::new("")
                .style(TextStyle::new(12.0, 16.0, FontWeight::Normal))
                .color(ThemeColor::Primary)
                .wrap(Some(2)),
        );
        self.ids.player_note = Some(note);

        let seek = tree.insert_with(
            left,
            MetroSlider::new().with_range(0.0, 1.0),
            LayoutProps::default()
                .with_width(320.0)
                .with_margin(Insets::new(0.0, 12.0, 0.0, 0.0)),
        );
        self.ids.player_seek = Some(seek);
        let times = tree.insert_with(
            left,
            Stack::row().with_spacing(8.0),
            LayoutProps::default().with_width(320.0),
        );
        let pos = tree.insert(
            times,
            Label::new("00:00")
                .style(TextStyle::new(12.0, 16.0, FontWeight::Normal))
                .color(ThemeColor::OnSurfaceVariant),
        );
        self.ids.player_pos = Some(pos);
        let gap = tree.insert_with(times, Border::new(), LayoutProps::default().with_grow(1.0));
        let _ = gap;
        let dur = tree.insert(
            times,
            Label::new("00:00")
                .style(TextStyle::new(12.0, 16.0, FontWeight::Normal))
                .color(ThemeColor::OnSurfaceVariant),
        );
        self.ids.player_dur = Some(dur);

        let controls = tree.insert_with(
            left,
            Stack::row().with_spacing(8.0),
            LayoutProps::default()
                .with_width(320.0)
                .with_margin(Insets::new(0.0, 8.0, 0.0, 0.0)),
        );
        let mode = tree.insert(controls, MetroButton::new(mode_label(self.queue.mode)));
        self.ids.player_mode = Some(mode);
        let gap = tree.insert_with(
            controls,
            Border::new(),
            LayoutProps::default().with_grow(1.0),
        );
        let _ = gap;
        let prev = tree.insert(
            controls,
            MetroIconButton::with_symbol(kanesumi_controls::Symbol::Previous, ""),
        );
        self.ids.player_prev = Some(prev);
        let play = tree.insert(
            controls,
            MetroIconButton::with_symbol(kanesumi_controls::Symbol::Play, ""),
        );
        self.ids.player_play = Some(play);
        let next = tree.insert(
            controls,
            MetroIconButton::with_symbol(kanesumi_controls::Symbol::Next, ""),
        );
        self.ids.player_next = Some(next);

        let volume_row = tree.insert_with(
            left,
            Stack::row().with_spacing(8.0),
            LayoutProps::default()
                .with_width(320.0)
                .with_margin(Insets::new(0.0, 8.0, 0.0, 0.0)),
        );
        let volume_label = tree.insert(
            volume_row,
            Label::new(self.s().volume)
                .style(TextStyle::new(12.0, 16.0, FontWeight::Normal))
                .color(ThemeColor::OnSurfaceVariant),
        );
        let _ = volume_label;
        let volume = tree.insert_with(
            volume_row,
            MetroSlider::new().with_range(0.0, 1.0),
            LayoutProps::default().with_width(200.0).with_grow(1.0),
        );
        tree.edit::<MetroSlider, _>(volume, |s, _| s.value = self.settings.volume() as f64);
        self.ids.player_volume = Some(volume);

        // 右栏：歌词 / 队列，与左栏等高。
        let right = tree.insert_with(
            stage,
            Stack::column().with_spacing(4.0),
            LayoutProps::default().with_width(480.0).with_height(556.0),
        );
        let mut tabs = MetroTabRow::new(vec![
            MetroTab::new(self.s().player_lyrics),
            MetroTab::new(self.s().player_queue),
        ]);
        tabs.compact = true;
        tabs.header_height = 44.0;
        let tabs_id = tree.insert_with(right, tabs, LayoutProps::default().with_width(600.0));
        self.ids.player_tabs = Some(tabs_id);
        let lyrics = lyrics_list(self.lyrics_data.clone(), self.lyric_index.clone());
        let lyrics_id = tree.insert_with(right, lyrics, grow_stretch());
        self.ids.player_lyrics = Some(lyrics_id);
        let queue = queue_list(self.queue_data.clone(), self.now_id.clone());
        let queue_id = tree.insert_with(right, queue, grow_stretch());
        tree.update_props(queue_id, |p| p.visible = false);
        self.ids.player_queue = Some(queue_id);
        self.panel = Panel::Lyrics;
    }

    fn build_login(&mut self, tree: &mut Tree, parent: WidgetId) {
        // 对齐 Windows LoginPage：独立登录层，网页登录（独立窗口）为主、扫码为辅。
        let page = tree.insert_with(
            parent,
            Border::new().background(ThemeColor::Background),
            LayoutProps::default()
                .with_h_align(Align::Stretch)
                .with_v_align(Align::Stretch)
                .with_grow(1.0)
                .with_visible(false),
        );
        self.ids.login_page = Some(page);
        let outer = tree.insert_with(
            page,
            Border::new().padding(Insets::all(PAGE_PAD)),
            stretch(),
        );
        let col = tree.insert_with(
            outer,
            Stack::column().with_spacing(16.0),
            LayoutProps::default()
                .with_width(560.0)
                .with_h_align(Align::Center),
        );
        let head = tree.insert(col, Stack::row().with_spacing(8.0));
        tree.insert(
            head,
            Label::new(self.s().login_title).style(tree.theme().typography.subheader),
        );
        let gap = tree.insert_with(head, Border::new(), LayoutProps::default().with_grow(1.0));
        let _ = gap;
        let web_tab = tree.insert(head, MetroButton::accent(self.s().login_web));
        self.ids.login_web_tab = Some(web_tab);
        let qr_tab = tree.insert(head, MetroButton::new(self.s().login_qr));
        self.ids.login_qr_tab = Some(qr_tab);
        let close = tree.insert(head, MetroButton::new(self.s().login_close));
        self.ids.login_back = Some(close);

        let web_panel = tree.insert_with(
            col,
            Stack::column().with_spacing(12.0),
            LayoutProps::default().with_width(560.0),
        );
        self.ids.login_web_panel = Some(web_panel);
        tree.insert(
            web_panel,
            Label::new(self.s().login_web_how)
                .style(tree.theme().typography.body)
                .color(ThemeColor::OnSurfaceVariant)
                .wrap(Some(3)),
        );
        let open = tree.insert(web_panel, MetroButton::accent(self.s().login_web_open));
        self.ids.login_web_open = Some(open);
        let web_status = tree.insert(
            web_panel,
            Label::new("")
                .style(tree.theme().typography.body_small)
                .color(ThemeColor::OnSurfaceVariant),
        );
        self.ids.login_web_status = Some(web_status);

        let qr_panel = tree.insert_with(
            col,
            Stack::column().with_spacing(12.0),
            LayoutProps::default().with_width(560.0).with_visible(false),
        );
        self.ids.login_qr_panel = Some(qr_panel);
        let qr = tree.insert_with(
            qr_panel,
            Image::raster(Icon::default()),
            LayoutProps::default().with_width(256.0).with_height(256.0),
        );
        self.ids.login_qr = Some(qr);
        let status = tree.insert(
            qr_panel,
            Label::new(self.s().qr_waiting)
                .style(tree.theme().typography.body)
                .color(ThemeColor::OnSurfaceVariant),
        );
        self.ids.login_status = Some(status);
        let row = tree.insert(qr_panel, Stack::row().with_spacing(8.0));
        let refresh = tree.insert(row, MetroButton::accent(self.s().qr_refresh));
        self.ids.login_refresh = Some(refresh);
        tree.insert(
            qr_panel,
            Label::new(self.s().login_how)
                .style(tree.theme().typography.body_small)
                .color(ThemeColor::OnSurfaceVariant),
        );
    }

    fn show_login_method(&mut self, tree: &mut Tree, method: LoginMethod) {
        self.login_method = method;
        if let Some(id) = self.ids.login_web_panel {
            tree.update_props(id, |p| p.visible = method == LoginMethod::Web);
        }
        if let Some(id) = self.ids.login_qr_panel {
            tree.update_props(id, |p| p.visible = method == LoginMethod::Qr);
        }
        if let Some(id) = self.ids.login_web_tab {
            tree.edit::<MetroButton, _>(id, |b, _| {
                b.kind = if method == LoginMethod::Web {
                    ButtonKind::Accent
                } else {
                    ButtonKind::Standard
                };
            });
        }
        if let Some(id) = self.ids.login_qr_tab {
            tree.edit::<MetroButton, _>(id, |b, _| {
                b.kind = if method == LoginMethod::Qr {
                    ButtonKind::Accent
                } else {
                    ButtonKind::Standard
                };
            });
        }
        if method == LoginMethod::Qr && self.login_unikey.is_none() && self.login_modules.is_empty()
        {
            self.login_status = self.s().qr_waiting.to_string();
            self.refresh_qr(tree);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use kanesumi_controls::{ButtonClicked, NavigationItemInvoked};
    use kanesumi_harness::element::testing::TestHarness;
    use ncrust_core::models::AlbumRef;

    fn harness() -> (NcrustApp, TestHarness) {
        let mut app = NcrustApp::headless();
        let mut h = TestHarness::new(1200.0, 820.0);
        app.build(&mut h.tree);
        h.settle();
        (app, h)
    }

    fn pump(app: &mut NcrustApp, h: &mut TestHarness) {
        for (from, action) in h.tree.take_actions() {
            app.on_action(&mut h.tree, from, action);
        }
        h.settle();
    }

    fn fake_song(id: u64, name: &str) -> Song {
        Song {
            id,
            name: name.into(),
            album: AlbumRef {
                id: 1,
                name: "专辑".into(),
                cover_url: String::new(),
            },
            duration_ms: 200_000,
            ..Default::default()
        }
    }

    fn fake_playlist(id: u64, name: &str) -> Playlist {
        Playlist {
            id,
            name: name.into(),
            track_count: 12,
            creator_name: "测试".into(),
            ..Default::default()
        }
    }

    #[test]
    fn build_creates_pages_and_shell() {
        let (_app, mut h) = harness();
        let texts = h
            .frame()
            .scene
            .commands
            .iter()
            .filter(|c| matches!(c, kanesumi_canvas::SceneCommand::Text { .. }))
            .count();
        assert!(texts > 8, "首屏文本过少：{texts}");
    }

    #[test]
    fn navigation_item_switches_page() {
        let (mut app, mut h) = harness();
        let nav = app.ids.nav.expect("导航");
        app.on_action(
            &mut h.tree,
            nav,
            Box::new(NavigationItemInvoked(3)) as Action,
        );
        pump(&mut app, &mut h);
        assert_eq!(app.page, Page::Settings);
        let page = app.ids.pages[3].expect("设置页");
        assert!(h.tree.props(page).unwrap().visible);
        let home = app.ids.pages[0].expect("首页");
        assert!(!h.tree.props(home).unwrap().visible);
    }

    #[test]
    fn search_box_receives_text_and_submit() {
        let (mut app, mut h) = harness();
        let nav = app.ids.nav.expect("导航");
        app.on_action(
            &mut h.tree,
            nav,
            Box::new(NavigationItemInvoked(1)) as Action,
        );
        pump(&mut app, &mut h);
        let box_id = app.ids.search_box.expect("搜索框");
        h.click(box_id);
        pump(&mut app, &mut h);
        h.type_text("周杰伦");
        pump(&mut app, &mut h);
        assert_eq!(app.search_query, "周杰伦");
        let submit = app.ids.search_submit.expect("搜索按钮");
        h.click(submit);
        pump(&mut app, &mut h);
        assert_eq!(app.search_submitted, "周杰伦");
    }

    #[test]
    fn song_row_starts_queue_and_player() {
        let (mut app, mut h) = harness();
        let songs = vec![fake_song(11, "东风破"), fake_song(12, "青花瓷")];
        app.remember(&songs);
        *app.home_new_data.borrow_mut() = songs;
        app.refresh_home(&mut h.tree);
        h.settle();
        let list = app.ids.home_new.expect("新歌列表");
        app.on_action(&mut h.tree, list, Box::new(ListItemInvoked(1)) as Action);
        pump(&mut app, &mut h);
        assert_eq!(app.current.as_ref().map(|s| s.id), Some(12));
        assert_eq!(app.queue.current_id(), Some(12));
        assert!(app.buffering, "点击后应进入取链/缓冲");
        let open = app.ids.mini_open.expect("播放器按钮");
        app.on_action(&mut h.tree, open, Box::new(ButtonClicked) as Action);
        pump(&mut app, &mut h);
        assert!(app.player_open);
        let page = app.ids.player_page.expect("播放器页");
        assert!(h.tree.props(page).unwrap().visible);
    }

    #[test]
    fn playlist_card_opens_detail() {
        let (mut app, mut h) = harness();
        *app.home_playlist_data.borrow_mut() = vec![fake_playlist(42, "周杰伦精选")];
        app.refresh_home(&mut h.tree);
        h.settle();
        let grid = app.ids.home_cards.expect("歌单网格");
        app.on_action(&mut h.tree, grid, Box::new(ListItemInvoked(0)) as Action);
        pump(&mut app, &mut h);
        assert_eq!(app.page, Page::Detail);
        assert!(app.detail_loading);
        let detail = app.ids.pages[4].expect("详情页");
        assert!(h.tree.props(detail).unwrap().visible);
        let nav = app.ids.nav.expect("导航");
        assert!(h.tree.get::<MetroNavigationView>(nav).unwrap().back_visible);
    }

    #[test]
    fn opening_player_plays_pull_up_only_when_closed() {
        let (mut app, mut h) = harness();
        let open = app.ids.mini_open.expect("播放器按钮");
        app.on_action(&mut h.tree, open, Box::new(ButtonClicked) as Action);
        let page = app.ids.player_page.expect("播放器页");
        // 转场以目标内容首帧就绪为门；跑一帧让它真正起跑。
        h.frame();
        assert!(h.tree.has_active_transition(page), "首次展开应播拉起转场");
        let (offset, opacity) = h.tree.current_layer_visual(page, std::time::Instant::now());
        assert!(offset.y > 0.0, "拉起应从下方进入，实际 y={}", offset.y);
        assert!(opacity < 1.0, "拉起应同时淡入，实际 opacity={opacity}");
        // 合成器直接到终值（测试环境没有 layer 事件）。
        h.tree.on_layer_unsupported();
        assert!(!h.tree.has_active_transition(page));
        app.set_player(&mut h.tree, true);
        h.frame();
        assert!(
            !h.tree.has_active_transition(page),
            "已经展开时再次 set_player(true) 不应重播拉起"
        );
        app.set_player(&mut h.tree, false);
        app.set_player(&mut h.tree, true);
        h.frame();
        assert!(
            h.tree.has_active_transition(page),
            "收起后再展开应重新播拉起"
        );
    }

    #[test]
    fn lyric_line_change_does_not_replay_entrance() {
        let (mut app, mut h) = harness();
        let open = app.ids.mini_open.expect("播放器按钮");
        app.on_action(&mut h.tree, open, Box::new(ButtonClicked) as Action);
        h.settle();
        *app.lyrics_data.borrow_mut() = vec![
            LrcLine {
                time_ms: 0,
                text: "第一行".into(),
                translation: String::new(),
            },
            LrcLine {
                time_ms: 1000,
                text: "第二行".into(),
                translation: String::new(),
            },
        ];
        app.refresh_lyrics(&mut h.tree);
        h.settle();
        let list = app.ids.player_lyrics.expect("歌词列表");
        app.lyric_index.set(1);
        app.refresh_lyrics(&mut h.tree);
        assert!(
            !h.tree.has_active_transition(list),
            "切歌词行不应重放入场动画"
        );
    }

    #[test]
    fn switching_pages_renders_content_on_first_visit() {
        let (mut app, mut h) = harness();
        let nav = app.ids.nav.expect("导航");
        for index in [1usize, 2, 3, 0] {
            app.on_action(
                &mut h.tree,
                nav,
                Box::new(NavigationItemInvoked(index)) as Action,
            );
            pump(&mut app, &mut h);
            let page = app.ids.pages[index].expect("页");
            let children = h.tree.children(page).to_vec();
            assert!(!children.is_empty(), "导航项 {index} 页面没有内容");
            let first = children[0];
            assert!(
                h.rect(first).size.height > 10.0,
                "导航项 {index} 首个子节点高度 {}，页面没有真正排版",
                h.rect(first).size.height
            );
        }
    }

    #[test]
    fn login_defaults_to_web_and_switches_to_qr() {
        let (mut app, mut h) = harness();
        app.open_login(&mut h.tree);
        pump(&mut app, &mut h);
        assert_eq!(app.login_method, LoginMethod::Web);
        let web = app.ids.login_web_panel.expect("网页登录面板");
        let qr = app.ids.login_qr_panel.expect("扫码面板");
        assert!(h.tree.props(web).unwrap().visible);
        assert!(!h.tree.props(qr).unwrap().visible);
        let qr_tab = app.ids.login_qr_tab.expect("扫码页签");
        h.click(qr_tab);
        pump(&mut app, &mut h);
        assert_eq!(app.login_method, LoginMethod::Qr);
        assert!(!h.tree.props(web).unwrap().visible);
        assert!(h.tree.props(qr).unwrap().visible);
    }

    #[test]
    fn settings_theme_radio_applies_tree_theme() {
        let (mut app, mut h) = harness();
        let before = app.theme.scheme;
        let radio = app.ids.settings_mode.expect("外观单选");
        match before {
            kanesumi_core::ColorScheme::Dark => app.on_action(
                &mut h.tree,
                radio,
                Box::new(RadioSelectionChanged(1)) as Action,
            ),
            kanesumi_core::ColorScheme::Light => app.on_action(
                &mut h.tree,
                radio,
                Box::new(RadioSelectionChanged(0)) as Action,
            ),
        }
        pump(&mut app, &mut h);
        assert_ne!(app.theme.scheme, before);
        assert_eq!(h.tree.theme().scheme, app.theme.scheme);
    }
}
