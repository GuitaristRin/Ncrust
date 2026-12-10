# Ncrust Linux（Rust / Kanesumi）

Kanesumi 0.2.1 的 **TreeApp** 客户端。界面全部由元素树 + 标准控件（`NavigationView` /
`ListView` / `GridView` / `ScrollView` / `TextBox` / `Slider` / `IconButton` …）构成，
应用代码里没有手算矩形、命中测试或绘制命令 —— 用法与 WinUI 同构。

- 协议与业务规则：`ncrust-core`，直接消费 `../spec/fixtures` 的跨平台夹具。
- 界面 / 网络工作线程 / 音频：`ncrust-app`。
- 设计语言：Kanesumi Design（直角、纯色、UWP 缓动），主题走 `ThemeColor` 令牌。

## 构建与运行

依赖 Kanesumi 0.2.1 的 crates.io 发布包（`kanesumi-harness` / `kanesumi-controls` /
`kanesumi-core` / `kanesumi-canvas` / `kanesumi-platform`），**不需要**同级 Kanesumi 源码检出。

```bash
cd rust
cargo build -p ncrust-app          # 产物 target/debug/ncrust
cargo test                         # core 夹具 + UI 元素树交互 + 音频冒烟
cargo clippy --all-targets         # 零警告（2026-12-10）
./target/debug/ncrust              # Wayland 会话内运行
```

运行环境：Linux / Wayland（KDE Plasma 实测）、可用的 PipeWire 或 ALSA 输出；网页登录需要系统装有 GTK3 与 WebKitGTK 4.1（`webkit2gtk-4.1` / `gtk+-3.0` 的 pkg-config 可用）。
没有可用音频设备时启动日志报错但界面照常打开（播放相关操作会失败）。

字体：`KANESUMI_TEST_FONT` 可指定；未指定时由 harness 按系统字体顺序查找
（本机为 Noto Sans CJK）。

## 已实现（2026-12-10）

| 能力 | 说明 |
|---|---|
| 首页 | 按 Windows `HomePage` 的纵向分区：未登录提示 / 每日推荐（含全部播放）/ 推荐歌单（GridView，异步封面）/ 新歌速递；整页一个 ScrollView，分区按数据显隐 |
| 搜索 | 单曲 / 专辑 / 歌手 / 歌单四类；输入 500 ms 防抖，也可点「搜索」 |
| 歌单 / 专辑详情 | 封面、标题、创建者、曲目数、播放全部、完整曲目列表（歌单按 `trackIds` 补齐并保序） |
| 播放 | eapi 取链 + 7 级音质降级、音频落盘缓存、后台 rodio 解码播放、暂停 / 上一首 / 下一首 / 跳转 |
| 全屏播放器 | 按 Windows `PlayerHost` 的宽窗口构图重排：左栏 320 封面 / 信息 / 进度 / 传输 / 音量，右栏 560 歌词或队列；歌词当前行 30 粗体、其余 22，译文 18，点击跳转；播放器拉起时整页从下 96px 滑入并淡入 380ms，歌词行切换不重放入场；五种播放模式 |
| 播放权益 | 试听 / 无版权 / 需要 VIP / 登录 / 音质被降档都在界面说明（`spec/api/entitlement.md`） |
| 登录 | 对齐 Windows `LoginPage`：网页登录为主（WebKitGTK 独立窗口，读到 `MUSIC_U` 后回传）、扫码为辅（eapi + PC 身份 + `type=3`）；两条路径都先调 `account` 确认会话有效才落盘，Cookie 0600 |
| 设置 | 6 个强调色、深 / 浅 / 跟随系统、7 级音质、音量、账号、关于 |
| 主题 | 运行时切换，整棵树经 `Tree::set_theme` 重量测重画 |

**未做（明确边界）**：

- 收藏写入（xeapi `/api/v1/radio/like`）与歌单写操作 —— Linux 端只读；写入协议、
  `checkToken`、风控与回读确认都未接。
- 托盘、全局媒体键、MPRIS、通知控制。
- 艺术家详情页、每日推荐歌单单独页、音乐库的「收藏专辑」。
- 歌词滚动仅按行高自动定位，没有 Android 的 5 s 手动滚动暂停。
- 运行界面语言只有简体中文（`strings.rs` 留着 en-US 文案，但设置里没有切换入口）。
- 试听 / FLAC 门控以「symphonia 能解 FLAC」为前提恒开；没有设备解码能力探测。
- 没有做跨进程单实例、应用菜单（AppMenu）与更新检查。

## 结构

```
rust/
├── Cargo.toml            # workspace；Kanesumi 0.2.1 走 crates.io
├── ncrust-core/          # 不依赖 GUI 的协议与规则
│   ├── src/crypto.rs     # eapi / weapi（xeapi 未实现）
│   ├── src/api.rs        # REST / eapi / weapi / 扫码登录 / 取链
│   ├── src/quality.rs    # 音质阶梯与出错降档
│   ├── src/lrc.rs        # LRC 解析与双语合并
│   ├── src/queue.rs      # 队列状态机
│   ├── src/entitlement.rs# 权益 / VIP 判定
│   └── tests/spec_fixtures.rs  # 直接读 ../../spec/fixtures
└── ncrust-app/
    ├── src/ui.rs         # TreeApp：整棵元素树 + 控件动作 + 页面刷新
    ├── src/net.rs        # 网络工作线程（请求 / 响应 / 下载 / 封面解码）
    ├── src/audio.rs      # rodio 音频线程（位置原子读、事件通道）
    ├── src/config.rs     # settings.json（0600）与音频缓存目录
    ├── src/theme.rs      # 强调色 × 深浅方案 → MetroTheme
    └── src/strings.rs    # zh-CN / en-US 文案
```

## 验证证据

2026-12-10 本机（KDE Plasma / Wayland / Intel ARL / PipeWire）：

- `cargo test`：`ncrust-core` 14 项单元 + 7 项夹具测试；`ncrust-app` 6 项元素树交互测试
  （导航切页、搜索输入与提交、歌曲点击入队、歌单卡进详情、播放器打开、主题切换）+
  1 项音频冒烟（真实设备上播放 WAV、位置推进、自然结束、seek）。
- `cargo clippy --all-targets`：0 警告。
- 实际运行截图（`docs/screenshots/`，均由本机窗口截取后裁到窗口区域）：
  `home.jpg` `search.jpg` `settings.jpg` `detail.jpg` `player.jpg` `login.jpg`。
- 联网探针：`cargo run -p ncrust-core --example probe` 打印新歌 / 推荐歌单 / 搜索 /
  歌单详情 / 取链 / 扫码 key 的真实结果（2026-12-10 通过）。
- 全屏播放器实测进度从 `00:06 / 04:46` 继续推进，封面、歌词与「音质受限：更好（登录后可播放）」
  同时显示 —— 匿名取链 + 解码 + 播放链路真实跑通。

截图里的窗口标题栏是 KDE 服务端装饰；Kanesumi 自己的标题栏延伸（CSD）没有启用。

## 调试开关（仅 `debug_assertions` 构建）

| 变量 | 作用 |
|---|---|
| `NCRUST_DEBUG_PAGE=search\|library\|settings\|player\|login` | 启动直接进该页（截屏 / 冒烟） |
| `NCRUST_DEBUG_SEARCH=周杰伦` | 启动即发一次搜索 |
| `NCRUST_DEBUG_PLAYLIST=<id>` | 启动即打开歌单详情 |
| `NCRUST_DEBUG_PLAY=1` | 首页数据到位后播放第一首新歌并打开播放器 |
| `NCRUST_DEBUG_LOGIN=qr\|open` | 登录页默认显示扫码面板 / 启动时直接打开网页登录窗口 |

发布构建（`--release`）不包含这些分支。

## 性能

2026-12-10 本机（KDE Plasma / Wayland，Intel ARL 核显，1210×853 窗口）：

| 场景 | 静止首页 | 播放中 |
|---|---|---|
| `--release` | 7.5–9% CPU / 122 MB | 7–9% CPU |
| `debug`（本轮后：应用 `opt-level=1`，依赖 `-O2`） | 7.5–9% CPU / 124 MB | 9% 左右 |
| 优化前 `debug` | 43–66% CPU | 24–40% |

做过的几件事：

- 封面请求每批最多 32 张（原来详情页一次排 144 首，串行下载把后面全堵住）；
  搜索四类结果各留一屏。
- 首页新歌只放 30 行（原来 100 行全部摊进 ScrollView，每行都要量测 / 绘制）。
- 封面到达只重排**当前可见**的列表，不再把首页 / 搜索 / 详情所有列表一起重跑；
  封面 `Image` 只 `invalidate_paint`，不再整棵列表 `invalidate_realize`。
- 去掉每批封面的 `request_full_repaint()`（整窗重绘）；列表改用
  `invalidate_realize` 兜住「只画前几行」。
- 静止轮询 50 ms → 100 ms；`Cargo.toml` 给 dev 构建开 `opt-level=1`、依赖 `-O2`。

## 配置与缓存

- `~/.config/ncrust/settings.json`：强调色 / 主题模式 / 音质 / 音量 / Cookie / 搜索历史，权限 0600。
  环境变量 `NCRUST_COOKIE` 可临时覆盖文件里的 Cookie（适合本机验证，不写日志）。
- `~/.cache/ncrust/audio/`：取链后落盘的音频，超过 2 GiB 按最旧删除。

## 与 spec 的关系

逐条对齐 `spec/fixtures/{crypto,quality,lrc,queue,entitlement}`；协议端点见
`spec/api/endpoints.md`。改动协议或业务规则时先改 spec，再同步本目录（参 `../spec/README.md`）。
