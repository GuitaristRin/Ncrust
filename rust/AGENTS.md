# rust/AGENTS.md —— Ncrust Linux（Rust / Kanesumi）模块规则

本文件只写本目录特有的规则。通用约定见仓根 `AGENTS.md` 与
[`../docs/PLATFORMS.md`](../docs/PLATFORMS.md)。

## 一、技术边界

- 界面一律用 **Kanesumi 0.2.x 的 `TreeApp` + 元素树 + 标准控件**。应用代码不得手算
  `Rect`、写命中函数或直接产出 `Scene`；这类事情属于 `kanesumi-element` / `kanesumi-controls`。
- 依赖只走 **crates.io 上的 Kanesumi 发布版**（`workspace.dependencies` 里钉 `0.2.1`）。
  不改成 `path = "../../Kanesumi"`：那会让构建依赖同级检出，版本也与发布版漂移。
- `ncrust-core` 不依赖任何 GUI 库；协议 / 队列 / 歌词 / 权益规则只放在那里，UI 层不重复实现。
- 音频输出只经 `audio.rs` 的 `AudioEngine`；UI 线程不做阻塞解码，不直接碰 `rodio`。
- 网络只在 `net.rs` 的工作线程里做；`ui.rs` 的 `tick` 只非阻塞收结果。

## 二、跨平台答案

- 加密、音质阶梯、LRC、队列、权益、会话判定以 `../spec/` 为真源；测试**直接读**
  `../spec/fixtures`，不复制夹具。改规则先改 spec。
- 明确的未实现边界（xeapi 收藏写入、歌单写操作、托盘 / 媒体键、8 语言）写在
  `README.md`；不要用占位界面或假数据冒充。

## 三、验证

```bash
cd rust
cargo test
cargo clippy --all-targets   # 必须零警告
```

- UI 行为用 `kanesumi_harness::element::testing::TestHarness` 驱动同一棵树，不另写假控件。
- 界面改动必须出图并亲自看：截图放 `docs/screenshots/`，裁到窗口区域，保留
  `home / search / settings / detail / player / login` 六张基线。
- 联网行为用 `cargo run -p ncrust-core --example probe` 验证；报告里区分
  「编译通过 / 单元测试 / 真机运行」三种证据。

## 四、调试入口

`NCRUST_DEBUG_PAGE` / `NCRUST_DEBUG_SEARCH` / `NCRUST_DEBUG_PLAYLIST` / `NCRUST_DEBUG_PLAY`
只在 `debug_assertions` 下存在，用于截图与冒烟；不得在 release 构建里保留可触发路径。
