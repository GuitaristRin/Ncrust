// 手动联网探针：验证各端点在本机网络下真的返回数据（不参与 cargo test）。
//
// 用法：`cargo run -p ncrust-core --example probe`
// 只读取公开数据；未登录时不会调用任何写接口。

use ncrust_core::{Client, SearchKind};

fn main() {
    let client = Client::new(None);
    match client.new_songs(5) {
        Ok(songs) => {
            println!("new_songs: {}", songs.len());
            for song in songs.iter().take(3) {
                println!(
                    "  {} - {} ({})",
                    song.name,
                    song.artist_names(),
                    song.duration_ms
                );
            }
        }
        Err(e) => println!("new_songs ERR: {e}"),
    }
    match client.personalized(12) {
        Ok(playlists) => {
            println!("personalized: {}", playlists.len());
            for p in playlists.iter().take(3) {
                println!(
                    "  {} ({} tracks) cover={}",
                    p.name,
                    p.track_count,
                    !p.cover_url.is_empty()
                );
            }
        }
        Err(e) => println!("personalized ERR: {e}"),
    }
    match client.search("周杰伦", SearchKind::Song, 5) {
        Ok(result) => {
            println!("search songs: {}", result.songs.len());
            for song in &result.songs {
                println!("  {} - {} id={}", song.name, song.artist_names(), song.id);
            }
            if let Some(song) = result.songs.first() {
                match client.resolve_song_url(
                    song.id,
                    "lossless",
                    true,
                    false,
                    song.privilege.as_ref(),
                ) {
                    Ok(resolved) => println!(
                        "resolve: url={} level={} entitlement={:?}",
                        resolved.url.is_some(),
                        resolved.actual_level,
                        resolved.entitlement
                    ),
                    Err(e) => println!("resolve ERR: {e}"),
                }
            }
        }
        Err(e) => println!("search ERR: {e}"),
    }
    match client.search("周杰伦", SearchKind::Playlist, 5) {
        Ok(result) => {
            println!("search playlists: {}", result.playlists.len());
            if let Some(p) = result.playlists.first() {
                println!("  {} id={} cover={}", p.name, p.id, !p.cover_url.is_empty());
                match client.playlist_detail(p.id) {
                    Ok(detail) => println!(
                        "playlist detail: name={} tracks={} trackIds={}",
                        detail.name,
                        detail.tracks.len(),
                        detail.track_ids.len()
                    ),
                    Err(e) => println!("playlist detail ERR: {e}"),
                }
            }
        }
        Err(e) => println!("search playlists ERR: {e}"),
    }
    match client.qr_unikey() {
        Ok(key) => println!("qr unikey: {} chars", key.len()),
        Err(e) => println!("qr unikey ERR: {e}"),
    }
}
