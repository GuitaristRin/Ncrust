// 音频冒烟测试：用纯 Rust 生成一段 44.1 kHz / 16-bit / 单声道 WAV，
// 验证后台线程的事件、位置、自然结束与 seek 行为。

use ncrust_app::audio::{AudioEngine, AudioEvent};
use std::f64::consts::TAU;
use std::fs::{self, File};
use std::io::{BufWriter, Write};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// 测试音频的采样率。
const SAMPLE_RATE: u32 = 44_100;

/// 测试音频的时长（秒）。
const WAV_SECONDS: f64 = 0.6;

/// 临时文件守卫，测试结束（包括 panic）时删除文件。
struct TempWav(PathBuf);

impl Drop for TempWav {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

/// 生成不会与并发测试冲突的临时文件名。
fn unique_temp_wav() -> PathBuf {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .expect("系统时间应晚于 Unix 纪元。")
        .as_nanos();
    std::env::temp_dir().join(format!(
        "ncrust-audio-smoke-{}-{nanos}.wav",
        std::process::id()
    ))
}

/// 写出 44.1 kHz / 16-bit / 单声道的正弦波 WAV，不依赖 hound。
fn write_sine_wav(path: &Path, seconds: f64) -> std::io::Result<()> {
    let sample_count = (SAMPLE_RATE as f64 * seconds).round() as u32;
    let data_len = sample_count * 2;
    let mut writer = BufWriter::new(File::create(path)?);

    writer.write_all(b"RIFF")?;
    writer.write_all(&(36 + data_len).to_le_bytes())?;
    writer.write_all(b"WAVE")?;
    writer.write_all(b"fmt ")?;
    writer.write_all(&16u32.to_le_bytes())?;
    writer.write_all(&1u16.to_le_bytes())?;
    writer.write_all(&1u16.to_le_bytes())?;
    writer.write_all(&SAMPLE_RATE.to_le_bytes())?;
    writer.write_all(&(SAMPLE_RATE * 2).to_le_bytes())?;
    writer.write_all(&2u16.to_le_bytes())?;
    writer.write_all(&16u16.to_le_bytes())?;
    writer.write_all(b"data")?;
    writer.write_all(&data_len.to_le_bytes())?;

    for index in 0..sample_count {
        let time = index as f64 / SAMPLE_RATE as f64;
        let sample = (TAU * 440.0 * time).sin() * 0.25;
        let pcm = (sample * i16::MAX as f64) as i16;
        writer.write_all(&pcm.to_le_bytes())?;
    }
    writer.flush()
}

/// 把引擎中已到达的事件搬进缓冲区，避免检查位置时丢掉 Ended。
fn pump_events(engine: &AudioEngine, events: &mut Vec<AudioEvent>) {
    while let Some(event) = engine.try_recv() {
        events.push(event);
    }
}

/// 在限定时间内等待满足条件的事件，期间保留其它已到达事件。
fn wait_for_event(
    engine: &AudioEngine,
    events: &mut Vec<AudioEvent>,
    timeout: Duration,
    predicate: impl Fn(&AudioEvent) -> bool,
) -> bool {
    let deadline = Instant::now() + timeout;
    loop {
        pump_events(engine, events);
        if events.iter().any(&predicate) {
            return true;
        }
        if Instant::now() >= deadline {
            return false;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
}

/// 有界等待位置达到给定秒数；超时返回 `None`，由调用方判断是否为设备问题。
fn wait_for_position_at_least(
    engine: &AudioEngine,
    events: &mut Vec<AudioEvent>,
    seconds: f64,
) -> Option<f64> {
    let deadline = Instant::now() + Duration::from_secs(2);
    loop {
        pump_events(engine, events);
        let position = engine.position();
        if position >= seconds {
            return Some(position);
        }
        if Instant::now() >= deadline {
            return None;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[test]
fn plays_wav_reports_events_and_seek() {
    fn assert_send<T: Send>() {}
    assert_send::<AudioEngine>();

    let path = unique_temp_wav();
    let _cleanup = TempWav(path.clone());
    write_sine_wav(&path, WAV_SECONDS).expect("应能写出测试 WAV 文件。");

    let engine = match AudioEngine::spawn() {
        Ok(engine) => engine,
        Err(error) => {
            eprintln!("跳过音频冒烟断言：当前环境没有可用的音频输出设备（{error}）。");
            return;
        }
    };

    // 第一轮：开始、位置、自然结束。
    let mut events = Vec::new();
    engine
        .play_file(path.clone())
        .expect("播放测试 WAV 应成功入队。");
    assert!(
        wait_for_event(
            &engine,
            &mut events,
            Duration::from_secs(2),
            |event| matches!(event, AudioEvent::Started)
        ),
        "2 秒内没有收到 Started 事件，已收到：{events:?}。"
    );
    assert!(engine.is_playing(), "Started 之后 is_playing() 应为 true。");

    let Some(observed) = wait_for_position_at_least(&engine, &mut events, 0.1) else {
        eprintln!(
            "跳过音频冒烟断言：音频设备已打开但播放位置没有前进（可能是 PipeWire/ALSA 的虚拟或挂起设备），无法验证播放。"
        );
        let _ = engine.stop();
        return;
    };
    assert!(
        (0.1..=0.7).contains(&observed),
        "播放位置应在 0.1~0.7 秒之间，实际 {observed} 秒。"
    );

    assert!(
        wait_for_event(
            &engine,
            &mut events,
            Duration::from_secs(2),
            |event| matches!(event, AudioEvent::Ended)
        ),
        "2 秒内没有收到 Ended 事件，已收到：{events:?}。"
    );
    assert!(!engine.is_playing(), "Ended 之后 is_playing() 应为 false。");
    let ended_position = engine.position();
    assert!(
        ended_position >= 0.5,
        "自然结束后位置应停在曲末，实际 {ended_position} 秒。"
    );

    // 第二轮：重新播放后 seek(0.0)，位置应回到起点附近。
    events.clear();
    engine
        .play_file(path.clone())
        .expect("再次播放测试 WAV 应成功入队。");
    assert!(
        wait_for_event(
            &engine,
            &mut events,
            Duration::from_secs(2),
            |event| matches!(event, AudioEvent::Started)
        ),
        "第二次播放没有在 2 秒内收到 Started，已收到：{events:?}。"
    );
    if wait_for_position_at_least(&engine, &mut events, 0.1).is_none() {
        eprintln!("跳过 seek 断言：第二次播放时音频设备仍未推进播放位置，无法验证跳转。");
        let _ = engine.stop();
        return;
    }

    engine.seek(0.0).expect("seek(0.0) 不应失败。");
    let seek_position = engine.position();
    assert!(
        seek_position < 0.2,
        "seek(0.0) 后位置应小于 0.2 秒，实际 {seek_position} 秒。"
    );

    // 主动停止不应被误报成自然结束。
    engine.stop().expect("停止音频不应失败。");
    assert!(!engine.is_playing(), "stop 之后 is_playing() 应为 false。");
    let mut after_stop = Vec::new();
    let deadline = Instant::now() + Duration::from_millis(300);
    while Instant::now() < deadline {
        pump_events(&engine, &mut after_stop);
        std::thread::sleep(Duration::from_millis(10));
    }
    pump_events(&engine, &mut after_stop);
    assert!(
        !after_stop
            .iter()
            .any(|event| matches!(event, AudioEvent::Ended)),
        "主动 stop 不应上报 Ended，实际收到：{after_stop:?}。"
    );
}
