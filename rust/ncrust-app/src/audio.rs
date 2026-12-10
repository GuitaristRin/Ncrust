// 后台音频输出。
//
// UI 线程只做三件事：下发命令、原子读取播放位置、非阻塞取事件。
// `rodio::OutputStream` 与所有解码工作都留在本模块启动的音频线程内，
// 因此 `AudioEngine` 本身可以安全地在线程之间移动。

use rodio::source::SeekError;
use rodio::{Decoder, OutputStream, OutputStreamHandle, Source};
use std::fs::File;
use std::io::BufReader;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::thread::{self, JoinHandle};
use std::time::Duration;

/// 音频线程轮询命令与播放状态的间隔。
const POLL_INTERVAL: Duration = Duration::from_millis(50);

/// 等待音频线程完成设备初始化的最长时间。
const STARTUP_TIMEOUT: Duration = Duration::from_secs(5);

/// 等待跳转命令回执的最长时间。
const SEEK_TIMEOUT: Duration = Duration::from_secs(2);

/// 播放器事件，由音频线程投递，UI 通过 [`AudioEngine::try_recv`] 非阻塞读取。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AudioEvent {
    /// 一首曲目已经开始播放。
    Started,
    /// 曲目自然播放结束，不含主动停止或暂停。
    Ended,
    /// 播放、解码或设备操作失败，内容为可直接展示的中文说明。
    Error(String),
}

/// 后台音频引擎。
///
/// 设备句柄与解码器都不在结构体里，UI 线程不会触碰音频设备。
pub struct AudioEngine {
    /// 下发给音频线程的命令通道。
    commands: Sender<Command>,
    /// 音频线程上报的事件通道。
    events: Receiver<AudioEvent>,
    /// 当前播放位置，存放 `f64` 秒的 `to_bits` 结果。
    position: Arc<AtomicU64>,
    /// 是否真正处于播放中，暂停、停止与播完均为 false。
    playing: Arc<AtomicBool>,
    /// 音频线程句柄，随引擎销毁而回收。
    worker: Option<JoinHandle<()>>,
}

/// 音频线程命令。
enum Command {
    /// 播放本地文件，旧的曲目先被清空。
    PlayFile(PathBuf),
    /// 暂停当前曲目。
    Pause,
    /// 恢复当前曲目。
    Resume,
    /// 停止并清空当前曲目。
    Stop,
    /// 相对曲目起点跳转，回执返回成功或可读的错误。
    Seek(f64, Sender<Result<(), String>>),
    /// 设置音量，值已在 UI 侧收敛到 0.0..=1.0。
    SetVolume(f32),
    /// 退出音频线程。
    Shutdown,
}

impl AudioEngine {
    /// 启动后台音频线程。
    ///
    /// 没有可用输出设备时返回可读的 `Err`，调用方显示提示即可，不应 panic。
    pub fn spawn() -> Result<Self, String> {
        let (ready_tx, ready_rx) = mpsc::channel();
        let (command_tx, command_rx) = mpsc::channel();
        let (event_tx, event_rx) = mpsc::channel();
        let position = Arc::new(AtomicU64::new(0.0f64.to_bits()));
        let playing = Arc::new(AtomicBool::new(false));

        let thread_position = Arc::clone(&position);
        let thread_playing = Arc::clone(&playing);
        let worker = thread::Builder::new()
            .name("ncrust-audio".to_string())
            .spawn(move || {
                audio_thread(
                    ready_tx,
                    command_rx,
                    event_tx,
                    thread_position,
                    thread_playing,
                );
            })
            .map_err(|error| format!("无法启动音频线程：{error}。"))?;

        match ready_rx.recv_timeout(STARTUP_TIMEOUT) {
            Ok(Ok(())) => Ok(Self {
                commands: command_tx,
                events: event_rx,
                position,
                playing,
                worker: Some(worker),
            }),
            Ok(Err(message)) => {
                // 音频线程已经自行结束，回收句柄避免资源泄漏。
                let _ = worker.join();
                Err(message)
            }
            Err(RecvTimeoutError::Timeout) => {
                // 设备初始化可能卡在驱动里，不能 join，否则 UI 启动会被拖死。
                let _ = command_tx.send(Command::Shutdown);
                Err("音频设备初始化超时，请检查系统的音频服务。".to_string())
            }
            Err(RecvTimeoutError::Disconnected) => {
                let _ = worker.join();
                Err("音频线程在初始化完成前退出。".to_string())
            }
        }
    }

    /// 播放本地文件（mp3 / flac / wav），正在播放时先停掉旧曲目。
    ///
    /// 命令异步交给音频线程，解码失败通过 [`AudioEvent::Error`] 上报。
    pub fn play_file(&self, path: PathBuf) -> Result<(), String> {
        if !path.is_file() {
            return Err(format!(
                "音频文件不存在或不是普通文件：{}。",
                path.display()
            ));
        }
        // 先归零再下发，避免音频线程已经上报 Started 后又被 UI 侧覆盖。
        store_position(&self.position, 0.0);
        self.playing.store(false, Ordering::SeqCst);
        self.send(Command::PlayFile(path))
    }

    /// 暂停当前曲目，没有曲目时是安全的空操作。
    pub fn pause(&self) -> Result<(), String> {
        // 暂停无论是否有曲目都意味着不在播放，UI 可以立即刷新状态。
        self.playing.store(false, Ordering::SeqCst);
        self.send(Command::Pause)
    }

    /// 恢复当前曲目，没有曲目或本来就在播放时是安全的空操作。
    pub fn resume(&self) -> Result<(), String> {
        self.send(Command::Resume)
    }

    /// 停止并清空当前曲目，位置回到起点。
    pub fn stop(&self) -> Result<(), String> {
        // 位置归零与播放状态先生效，音频线程随后完成队列清空。
        self.playing.store(false, Ordering::SeqCst);
        store_position(&self.position, 0.0);
        self.send(Command::Stop)
    }

    /// 相对曲目起点跳转到指定秒数。
    ///
    /// 只有拿到音频线程的回执才返回，失败时给出可读的错误字符串。
    pub fn seek(&self, seconds: f64) -> Result<(), String> {
        if !seconds.is_finite() || seconds < 0.0 {
            return Err("跳转位置必须是非负的有限秒数。".to_string());
        }
        let (reply_tx, reply_rx) = mpsc::channel();
        self.send(Command::Seek(seconds, reply_tx))?;
        match reply_rx.recv_timeout(SEEK_TIMEOUT) {
            Ok(result) => result,
            Err(_) => Err("音频线程没有响应跳转请求。".to_string()),
        }
    }

    /// 设置音量，超出 0.0..=1.0 的值会被收敛，新曲目继续沿用该音量。
    pub fn set_volume(&self, volume: f32) -> Result<(), String> {
        if !volume.is_finite() {
            return Err("音量必须是有限的数值。".to_string());
        }
        self.send(Command::SetVolume(volume.clamp(0.0, 1.0)))
    }

    /// 当前播放位置（秒），通过原子读取，UI 可以每帧调用。
    pub fn position(&self) -> f64 {
        f64::from_bits(self.position.load(Ordering::Relaxed))
    }

    /// 是否处于播放中；暂停、停止与播完都返回 false。
    pub fn is_playing(&self) -> bool {
        self.playing.load(Ordering::SeqCst)
    }

    /// 非阻塞取下一个事件，没有事件时返回 `None`。
    pub fn try_recv(&self) -> Option<AudioEvent> {
        self.events.try_recv().ok()
    }

    /// 向音频线程投递命令，线程已退出时返回可读错误。
    fn send(&self, command: Command) -> Result<(), String> {
        self.commands
            .send(command)
            .map_err(|_| "音频线程已停止，无法发送命令。".to_string())
    }
}

impl Drop for AudioEngine {
    /// 通知音频线程退出并等待其释放设备与解码器。
    fn drop(&mut self) {
        let _ = self.commands.send(Command::Shutdown);
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

/// 音频线程入口，设备与 Sink 只在这个线程里创建和持有。
fn audio_thread(
    ready: Sender<Result<(), String>>,
    commands: Receiver<Command>,
    events: Sender<AudioEvent>,
    position: Arc<AtomicU64>,
    playing: Arc<AtomicBool>,
) {
    let (_stream, stream_handle) = match OutputStream::try_default() {
        Ok(pair) => pair,
        Err(error) => {
            let _ = ready.send(Err(format!(
                "无法打开音频输出设备：{error}；请检查 ALSA 或 PulseAudio 是否可用。"
            )));
            return;
        }
    };

    let sink = match rodio::Sink::try_new(&stream_handle) {
        Ok(sink) => sink,
        Err(error) => {
            let _ = ready.send(Err(format!("无法创建音频播放器：{error}。")));
            return;
        }
    };

    // 设备与 Sink 都就绪后才通知 UI，确保 spawn 的 Err 是真实的失败。
    if ready.send(Ok(())).is_err() {
        return;
    }

    audio_loop(
        commands,
        events,
        position,
        playing,
        stream_handle,
        Some(sink),
    );
}

/// 音频线程主循环：轮询命令、采样位置、检测自然结束。
///
/// 换曲或停止时直接丢弃旧 Sink 并新建，避免 `Sink::clear` 在设备不消费时阻塞。
fn audio_loop(
    commands: Receiver<Command>,
    events: Sender<AudioEvent>,
    position: Arc<AtomicU64>,
    playing: Arc<AtomicBool>,
    stream_handle: OutputStreamHandle,
    mut sink: Option<rodio::Sink>,
) {
    let mut has_track = false;
    let mut paused = false;
    let mut volume = 1.0f32;
    let mut track_duration: Option<Duration> = None;

    loop {
        match commands.recv_timeout(POLL_INTERVAL) {
            Ok(Command::PlayFile(path)) => {
                // 主动换曲不发 Ended；stop 只做标记，不会像 clear 那样等设备消费。
                has_track = false;
                paused = false;
                track_duration = None;
                playing.store(false, Ordering::SeqCst);
                if let Some(old) = sink.take() {
                    old.stop();
                }
                store_position(&position, 0.0);

                // 少数解码后端会在畸形文件上 panic，兜住它以免整个音频线程退出。
                let decoded =
                    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| open_decoder(&path)));
                match decoded {
                    Ok(Ok(decoder)) => {
                        // 空 Sink 的队列默认按 48 kHz 单声道上报格式；先挂上解码器并
                        // 预读一个采样，让 mixer 注册时看到真实的采样率与声道数。
                        let duration = decoder.total_duration();
                        let (new_sink, mut queue) = rodio::Sink::new_idle();
                        new_sink.set_volume(volume);
                        new_sink.append(decoder);
                        let source = Prefetched {
                            first: queue.next(),
                            inner: queue,
                        };
                        match stream_handle.play_raw(source) {
                            Ok(()) => {
                                new_sink.play();
                                track_duration = duration;
                                sink = Some(new_sink);
                                has_track = true;
                                playing.store(true, Ordering::SeqCst);
                                let _ = events.send(AudioEvent::Started);
                            }
                            Err(error) => {
                                new_sink.stop();
                                let _ = events.send(AudioEvent::Error(format!(
                                    "无法创建音频播放器：{error}。"
                                )));
                            }
                        }
                    }
                    Ok(Err(message)) => {
                        let _ = events.send(AudioEvent::Error(message));
                    }
                    Err(_) => {
                        let _ = events.send(AudioEvent::Error(format!(
                            "解码音频文件 {} 时发生内部错误。",
                            path.display()
                        )));
                    }
                }
            }
            Ok(Command::Pause) => {
                if let Some(active) = &sink
                    && has_track
                    && !paused
                {
                    // 暂停前先采样，UI 会停在真实的当前位置。
                    store_position(&position, active.get_pos().as_secs_f64());
                    active.pause();
                    paused = true;
                    playing.store(false, Ordering::SeqCst);
                }
            }
            Ok(Command::Resume) => {
                if let Some(active) = &sink
                    && has_track
                    && paused
                    && !active.empty()
                {
                    active.play();
                    paused = false;
                    playing.store(true, Ordering::SeqCst);
                }
            }
            Ok(Command::Stop) => {
                // 先撤销曲目标记，丢弃旧 Sink 后不会被误判为播完。
                has_track = false;
                paused = false;
                track_duration = None;
                playing.store(false, Ordering::SeqCst);
                if let Some(old) = sink.take() {
                    old.stop();
                }
                store_position(&position, 0.0);
            }
            Ok(Command::Seek(seconds, reply)) => {
                let result = match &sink {
                    Some(active) if has_track && !active.empty() => {
                        match Duration::try_from_secs_f64(seconds) {
                            Ok(target) => active
                                .try_seek(target)
                                .map_err(|error| format!("跳转失败：{error}。"))
                                .map(|()| {
                                    store_position(&position, active.get_pos().as_secs_f64());
                                }),
                            Err(_) => Err("跳转位置超出可表示范围。".to_string()),
                        }
                    }
                    Some(_) if has_track => Err("当前曲目已经播放完毕，无法跳转。".to_string()),
                    _ => Err("当前没有正在播放的曲目，无法跳转。".to_string()),
                };
                let _ = reply.send(result);
            }
            Ok(Command::SetVolume(value)) => {
                volume = value;
                if let Some(active) = &sink {
                    active.set_volume(volume);
                }
            }
            Ok(Command::Shutdown) => break,
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }

        if has_track
            && !paused
            && let Some(active) = &sink
            && !active.empty()
        {
            store_position(&position, active.get_pos().as_secs_f64());
        }

        if has_track && sink.as_ref().is_some_and(|active| active.empty()) {
            // 自然结束才上报 Ended；位置取解码器总时长，保证停在曲末。
            let end_position = track_duration
                .map(|duration| duration.as_secs_f64())
                .or_else(|| sink.as_ref().map(|active| active.get_pos().as_secs_f64()))
                .unwrap_or(0.0);
            store_position(&position, end_position);
            has_track = false;
            paused = false;
            track_duration = None;
            sink = None;
            playing.store(false, Ordering::SeqCst);
            let _ = events.send(AudioEvent::Ended);
        }
    }

    playing.store(false, Ordering::SeqCst);
}

/// 把预读的一个采样放回队列头部，同时沿用队列当前的真实格式。
struct Prefetched<S> {
    first: Option<f32>,
    inner: S,
}

impl<S> Iterator for Prefetched<S>
where
    S: Iterator<Item = f32>,
{
    type Item = f32;

    fn next(&mut self) -> Option<f32> {
        match self.first.take() {
            Some(sample) => Some(sample),
            None => self.inner.next(),
        }
    }

    fn size_hint(&self) -> (usize, Option<usize>) {
        let extra = usize::from(self.first.is_some());
        let (lower, upper) = self.inner.size_hint();
        (
            lower.saturating_add(extra),
            upper.and_then(|value| value.checked_add(extra)),
        )
    }
}

impl<S> Source for Prefetched<S>
where
    S: Source<Item = f32>,
{
    fn current_frame_len(&self) -> Option<usize> {
        // 预读后帧边界不再准确，按连续流处理。
        None
    }

    fn channels(&self) -> u16 {
        self.inner.channels()
    }

    fn sample_rate(&self) -> u32 {
        self.inner.sample_rate()
    }

    fn total_duration(&self) -> Option<Duration> {
        self.inner.total_duration()
    }

    fn try_seek(&mut self, pos: Duration) -> Result<(), SeekError> {
        // 跳转后预读的采样已经失效，丢弃即可。
        self.first = None;
        self.inner.try_seek(pos)
    }
}

/// 打开并解码本地文件，所有 I/O 都发生在音频线程。
fn open_decoder(path: &Path) -> Result<Decoder<BufReader<File>>, String> {
    let file = File::open(path)
        .map_err(|error| format!("无法打开音频文件 {}：{error}。", path.display()))?;
    Decoder::new(BufReader::new(file))
        .map_err(|error| format!("无法解码音频文件 {}：{error}。", path.display()))
}

/// 以 f64 位模式写入播放位置，负数与非有限值统一归零。
fn store_position(slot: &AtomicU64, seconds: f64) {
    let value = if seconds.is_finite() && seconds > 0.0 {
        seconds
    } else {
        0.0
    };
    slot.store(value.to_bits(), Ordering::Relaxed);
}
