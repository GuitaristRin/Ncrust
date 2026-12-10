// 共享夹具验收：直接读 `spec/fixtures`，不复制数据（参 spec/README.md 规则 2）。
//
// 这些测试是 Linux 端对「跨平台标准答案」的接入证明：加密出同样的 hex / base64，
// 队列操作后索引落在同一格，LRC 切出同样的行，权益判定给出同样的原因。

use std::path::PathBuf;

use ncrust_core::crypto;
use ncrust_core::entitlement::{self, Entitlement, Reason, VipKind, VipState};
use ncrust_core::lrc;
use ncrust_core::models::{Privilege, SongUrl};
use ncrust_core::quality;
use ncrust_core::queue::{Queue, QueueMode};
use ncrust_core::session::{self, SessionState};
use serde_json::Value;

fn fixtures() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../spec/fixtures")
}

fn load(name: &str) -> Vec<Value> {
    let path = fixtures().join(name);
    let text = std::fs::read_to_string(&path)
        .unwrap_or_else(|e| panic!("读不到夹具 {}：{e}", path.display()));
    serde_json::from_str(&text).unwrap_or_else(|e| panic!("夹具 {} 不是 JSON：{e}", path.display()))
}

fn s(v: &Value, key: &str) -> String {
    v.get(key)
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string()
}

fn list(v: &Value, key: &str) -> Vec<Value> {
    v.get(key)
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default()
}

fn ids(v: &Value) -> Vec<u64> {
    v.as_array()
        .map(|a| a.iter().filter_map(Value::as_u64).collect())
        .unwrap_or_default()
}

#[test]
fn crypto_fixtures_match() {
    for case in load("crypto/eapi.json") {
        let id = s(&case, "id");
        let input = &case["input"];
        let expect = &case["expect"];
        match s(&case, "kind").as_str() {
            "eapi-encrypt" => {
                let params = crypto::eapi_encrypt(&s(input, "url"), &s(input, "payloadJson"));
                assert_eq!(params, s(expect, "params"), "{id}");
            }
            "eapi-decrypt" => {
                let plain = crypto::eapi_decrypt_response(&s(input, "base64")).unwrap();
                assert_eq!(plain, s(expect, "plaintext"), "{id}");
            }
            other => panic!("未知 eapi 夹具类型 {other}（{id}）"),
        }
    }

    for case in load("crypto/weapi.json") {
        let id = s(&case, "id");
        let input = &case["input"];
        let expect = &case["expect"];
        let (params, enc_sec_key) =
            crypto::weapi_encrypt(&s(input, "payloadJson"), &s(input, "secKey"));
        assert_eq!(params, s(expect, "params"), "{id} params");
        assert_eq!(enc_sec_key, s(expect, "encSecKey"), "{id} encSecKey");
    }
}

#[test]
fn quality_fixtures_match() {
    for case in load("quality/quality.json") {
        let id = s(&case, "id");
        let input = &case["input"];
        match s(&case, "kind").as_str() {
            "ladder" => {
                let supports_flac = input["supportsFlac"].as_bool().unwrap_or(false);
                let actual = quality::fallback_levels(&s(input, "level"), supports_flac);
                let expected: Vec<String> = list(&case["expect"], "levels")
                    .iter()
                    .map(|v| v.as_str().unwrap_or_default().to_string())
                    .collect();
                assert_eq!(actual, expected, "{id}");
            }
            "retry" => {
                let actual = quality::retry_next(&s(input, "level")).map(str::to_string);
                let expected = case["expect"]["nextLevel"].as_str().map(str::to_string);
                assert_eq!(actual, expected, "{id}");
            }
            "preference" => {
                let index = input["index"].as_u64().unwrap_or(0) as usize;
                assert_eq!(
                    quality::preference_level(index),
                    s(&case["expect"], "level"),
                    "{id}"
                );
            }
            other => panic!("未知音质夹具类型 {other}（{id}）"),
        }
    }
}

#[test]
fn lrc_fixtures_match() {
    for case in load("lrc/lrc.json") {
        let id = s(&case, "id");
        let input = &case["input"];
        let lines = match s(&case, "kind").as_str() {
            "parse" => lrc::parse(&s(input, "lrc")),
            "merge" => lrc::merge(&s(input, "lrc"), &s(input, "tlyric")),
            other => panic!("未知 LRC 夹具类型 {other}（{id}）"),
        };
        let expected = list(&case["expect"], "lines");
        assert_eq!(lines.len(), expected.len(), "{id} 行数");
        for (actual, expect) in lines.iter().zip(expected.iter()) {
            assert_eq!(
                actual.time_ms,
                expect["timeMs"].as_u64().unwrap_or(0),
                "{id} 时间"
            );
            assert_eq!(actual.text, s(expect, "text"), "{id} 文本");
            if expect.get("translation").is_some() {
                assert_eq!(actual.translation, s(expect, "translation"), "{id} 译文");
            }
        }
    }
}

#[test]
fn queue_fixtures_match() {
    for case in load("queue/queue.json") {
        let id = s(&case, "id");
        let input = &case["input"];
        let mode = QueueMode::from_name(&s(input, "mode"));
        let current = input["current"].as_i64().unwrap_or(-1) as i32;
        let mut queue = Queue::new(ids(&input["queue"]), current, mode);
        let op = &input["op"];
        let mut returned = None;
        match s(op, "type").as_str() {
            "insertNext" => queue.insert_next(op["id"].as_u64().unwrap()),
            "append" => queue.append(op["id"].as_u64().unwrap()),
            "playSong" => queue.play_song(op["id"].as_u64().unwrap()),
            "insertAllNext" => queue.insert_all_next(&ids(&op["ids"])),
            "appendAll" => queue.append_all(&ids(&op["ids"])),
            "remove" => queue.remove_at(op["index"].as_u64().unwrap() as usize),
            "move" => queue.move_item(
                op["from"].as_u64().unwrap() as usize,
                op["to"].as_u64().unwrap() as usize,
            ),
            "playFrom" => queue.play_from(op["index"].as_u64().unwrap() as usize),
            "replace" => queue.replace(&ids(&op["ids"])),
            "previous" => returned = queue.previous(),
            "next" => returned = queue.next_track(),
            other => panic!("未知队列操作 {other}（{id}）"),
        }
        let expect = &case["expect"];
        assert_eq!(queue.items, ids(&expect["queue"]), "{id} 队列");
        assert_eq!(
            queue.current,
            expect["current"].as_i64().unwrap() as i32,
            "{id} 索引"
        );
        if expect.get("returned").is_some() {
            assert_eq!(
                returned.map(|id| id as i64),
                expect["returned"].as_i64(),
                "{id} 返回曲"
            );
        }
        if expect["shuffleValid"].as_bool() == Some(true) {
            assert!(queue.shuffle_is_valid(), "{id} 打乱表不合法");
        }
    }
}

#[test]
fn entitlement_playback_fixtures_match() {
    for case in load("entitlement/playback.json") {
        let id = s(&case, "id");
        let input = &case["input"];
        let requested = s(input, "requestedLevel");
        let session_valid = input["sessionValid"].as_bool().unwrap_or(false);
        let item = SongUrl::from_value(&input["item"]);
        let privilege = input
            .get("privilege")
            .filter(|v| !v.is_null())
            .map(Privilege::from_value);
        let actual = entitlement::classify(&requested, session_valid, &item, privilege.as_ref());
        let expect = &case["expect"];
        match s(expect, "kind").as_str() {
            "full" => {
                let Entitlement::Full {
                    capped,
                    capped_to,
                    capped_reason,
                } = actual
                else {
                    panic!("{id}: 期望 full，实际 {actual:?}");
                };
                assert_eq!(
                    capped,
                    expect["capped"].as_bool().unwrap_or(false),
                    "{id} capped"
                );
                if capped {
                    assert_eq!(
                        capped_to.as_deref(),
                        Some(s(expect, "cappedTo").as_str()),
                        "{id}"
                    );
                    assert_eq!(
                        capped_reason.map(Reason::as_str),
                        Some(s(expect, "cappedReason").as_str()),
                        "{id}"
                    );
                }
            }
            "trial" => {
                let Entitlement::Trial {
                    trial_seconds,
                    reason,
                } = actual
                else {
                    panic!("{id}: 期望 trial，实际 {actual:?}");
                };
                assert_eq!(
                    trial_seconds,
                    expect["trialSeconds"].as_u64().unwrap_or(0),
                    "{id}"
                );
                assert_eq!(reason.as_str(), s(expect, "reason"), "{id}");
            }
            "unavailable" => {
                let Entitlement::Unavailable { reason } = actual else {
                    panic!("{id}: 期望 unavailable，实际 {actual:?}");
                };
                assert_eq!(reason.as_str(), s(expect, "reason"), "{id}");
            }
            other => panic!("未知权益类型 {other}（{id}）"),
        }
    }
}

#[test]
fn entitlement_vip_fixtures_match() {
    for case in load("entitlement/vip.json") {
        let id = s(&case, "id");
        let response = &case["input"]["response"];
        let actual = entitlement::vip_state(response);
        let expect = &case["expect"];
        match s(expect, "state").as_str() {
            "active" => {
                let VipState::Active { kind, expire_at } = actual else {
                    panic!("{id}: 期望 active，实际 {actual:?}");
                };
                let expected_kind = match s(expect, "kind").as_str() {
                    "svip" => VipKind::Svip,
                    "vip" => VipKind::Vip,
                    "package" => VipKind::Package,
                    other => panic!("{id}: 未知 VIP 类型 {other}"),
                };
                assert_eq!(kind, expected_kind, "{id}");
                assert_eq!(expire_at, expect["expireAt"].as_u64().unwrap(), "{id}");
            }
            "lapsed" => {
                let VipState::Lapsed { expire_at } = actual else {
                    panic!("{id}: 期望 lapsed，实际 {actual:?}");
                };
                assert_eq!(expire_at, expect["expireAt"].as_u64().unwrap(), "{id}");
            }
            "none" => assert_eq!(actual, VipState::None, "{id}"),
            "unknown" => assert_eq!(actual, VipState::Unknown, "{id}"),
            other => panic!("未知 VIP 状态 {other}（{id}）"),
        }
    }
}

#[test]
fn entitlement_session_fixtures_match() {
    for case in load("entitlement/session.json") {
        let id = s(&case, "id");
        let input = &case["input"];
        let has_cookie = input["hasCookie"].as_bool().unwrap_or(false);
        let account_get = input.get("accountGet").filter(|v| !v.is_null());
        let other_code = input.get("otherApiCode").and_then(Value::as_i64);
        let actual = session::evaluate(has_cookie, account_get, other_code);
        let expected = match s(&case["expect"], "state").as_str() {
            "valid" => SessionState::Valid,
            "expired" => SessionState::Expired,
            "logged-out" => SessionState::LoggedOut,
            "unknown" => SessionState::Unknown,
            other => panic!("未知会话状态 {other}（{id}）"),
        };
        assert_eq!(actual, expected, "{id}");
    }
}
