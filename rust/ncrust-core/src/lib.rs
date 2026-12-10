// Ncrust Linux · 协议与业务规则核心。
//
// 这一层不依赖 Kanesumi，也不依赖任何 GUI；它把 `spec/` 里的跨平台答案落成 Rust：
// 加密（eapi / weapi）、网易云端点、音质阶梯、LRC、队列、权益判定与会话状态。
// 测试直接读 `../../spec/fixtures`，不复制夹具（参 spec/README.md 规则 2）。

pub mod api;
pub mod crypto;
pub mod entitlement;
pub mod lrc;
pub mod models;
pub mod quality;
pub mod queue;
pub mod session;

pub use api::{Client, QrPoll, SearchKind};
pub use models::{Account, Album, AlbumRef, Artist, Lyric, Playlist, SearchResults, Song, SongUrl};
