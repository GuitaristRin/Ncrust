<div align="center">

# Ncrust

### 把网易云的曲库，装进一块直角玻璃

**Kanesumi Design · GPU 零重组动画 · 无缝播放（实验） · 7 级音质 · 车机适配 · 8 语言**

Android · Kotlin + Jetpack Compose + Media3 ｜ Windows · C# + UWP + WinUI 2 ｜ eapi 加密直连 · 无中间服务器

平台主线：Windows（C#/WinUI）、Android（Kotlin）、Linux（Rust/Kanesumi）、Lumia 950（C++/WinUI）、Android 4 极简版。当前实现与计划状态见 [平台规划](docs/PLATFORMS.md)；Lumia 原型在 `lumia/`；Linux 的 Rust/Kanesumi 原型闭环已在 `rust/` 落地（见 [rust/README.md](rust/README.md)），Android 4 尚只有任务书。当前先推进 Ncrust，Ritsudou 的独立技术方向暂缓。

[![Version](https://img.shields.io/badge/version-1.5.1-brightgreen?style=flat-square)](https://github.com/GuitaristRin/Ncrust/releases)
[![APK](https://img.shields.io/badge/APK-4.4%20MB-blue?style=flat-square)](https://github.com/GuitaristRin/Ncrust/releases)
[![API](https://img.shields.io/badge/API-24%2B-green?style=flat-square&logo=android)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-purple?style=flat-square&logo=kotlin)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Compose-BOM%202024.12-blue?style=flat-square&logo=jetpackcompose)](https://developer.android.com/jetpack/compose)
[![Windows](https://img.shields.io/badge/Windows-1.0.4-0078D4?style=flat-square&logo=windows11)](https://github.com/GuitaristRin/Ncrust/releases)
[![Linux](https://img.shields.io/badge/Linux-0.1.0-FCC624?style=flat-square&logo=linux&logoColor=black)](https://github.com/GuitaristRin/Ncrust/releases)
[![License](https://img.shields.io/badge/license-MIT-yellow?style=flat-square)](LICENSE)

[**下载安装**](https://github.com/GuitaristRin/Ncrust/releases) · [**Wiki 文档**](https://github.com/GuitaristRin/Ncrust/wiki) · [**问题反馈**](https://github.com/GuitaristRin/Ncrust/issues) · [**Kanesumi 设计库**](https://github.com/GuitaristRin/Kanesumi-sec-a)

</div>

> **⚠️ 重要声明**
>
> 本项目仅供学习交流使用，请勿用于任何违法违规用途。
>
> 使用本工具产生的一切后果由用户自行承担。
>
> 请尊重版权，支持正版音乐。

---

## 为什么是 Ncrust

> 网易云官方客户端很全，但它不是为「直角、克制、信息优先」设计的。
> Ncrust 是一次从零开始的重写：**没有圆角，没有弹簧回弹，没有多余装饰。**

| | |
|---|---|
| 🟩 **直角美学** | 全应用遵循 Kanesumi Design：直角切割、纯色细线、封面贴屏边、浮层返回箭头 |
| ⚡ **GPU 零重组** | 播放器动画由单个 `progress` 经 `graphicsLayer` 驱动，展开 / 收起时**不重组** |
| 🎧 **真·无损** | eapi 直连拉取 FLAC / Hi-Res / 杜比全景声，逐级降级兜底，弱机自动跳过无解档位 |
| 🔀 **5 种播放模式** | 顺序循环 / 单曲循环 / 乱序 / 顺序线性 / 相似无限（私人 FM 电台） |
| 🚗 **车机就绪** | Android Auto / Automotive 媒体源与浏览树，车机系统栏 inset 专项适配 |
| 🪶 **3.9 MB** | R8 全量混淆 + 资源 shrink，冷启动预热，进程被杀也能恢复队列 |
| 🪟 **跨平台** | Monorepo 内含 Windows 客户端（UWP + WinUI 2），协议与行为由共享的 `spec/` 规格与测试夹具约束 |
| 🌐 **8 语言** | 运行时切换，不依赖系统 locale |
| 🔐 **登录无忧** | 浏览器登录 + 二维码登录 + 手机扫码授权平板，全程无需手动粘贴 Cookie |

---

## ✨ 功能一览

### 🏠 发现

- **每日推荐**、**推荐歌单**、**新歌速递**，懒加载分页，缓存命中秒开
- **私人 FM**：首页电台入口，持续拉取私人 FM 流无限续播
- **分享与链接接收**：歌曲菜单一键分享（系统分享面板发送标准网易云链接）；复制 `music.163.com` / `163cn.tv` 分享链接、或从其他 App 分享 / 打开链接（`ACTION_SEND` / `ACTION_VIEW`）回到 App 自动识别 —— 三个入口共用同一解析器，单曲只载入不自动播放

### 🔍 搜索

- 单曲 / 专辑 / 艺人 / 播放列表四标签，500 ms 防抖，三态 Crossfade 过渡
- 本地搜索历史（每类 10 条、14 天过期），输入时在框下就地展开历史建议（AutoSuggestBox）
- 横滑 Pivot 切换分类（库页 / 搜索结果同语言）
- 专辑 / 艺人长按可批量「播放全部 / 下一首 / 添加到队尾」

### 📚 曲库

- **收藏单曲**：云端同步「我喜欢的音乐」，列表懒加载分页
- **收藏专辑**：云端订阅专辑网格
- **收藏歌单**：当前账号的用户歌单
- 单曲可收藏 / 插播 / 加队列，本地乐观更新后异步同步云端

### 🎵 播放

- **7 级音质**：压缩 → 较好 → 更好 → 无损 → 高解析 → 高清环绕声 → 杜比全景声
- **分网络偏好**：Wi-Fi 与移动数据独立设置，默认无损 / 较好
- **无缝播放（gapless，实验）**：默认关闭；在播放设置中手动开启后，进入最后 60 秒预加载下一首。目前仍可能出现交接不稳定，详见设置页实验提示
- **自动降档**：解码失败或音频输出故障时同曲降一档重试，避免「进度在走但没声音」
- **三区队列**：已播 / 当前 / 待播，触摸即拖重排、边缘自动滚动、清空队列
- **睡眠定时器**：15/30/45/60 分钟到点自动暂停，离开设置页 / 切歌不中断
- **播放上报**：复刻官方 `webLog`，本地收听计入推荐与听歌指数

### 🎨 界面

- **全屏播放器**：三层图层架构，拖拽 25% 阈值吸附，展开 / 收起只做位移缩放
- **歌词**：LRC 逐行解析（一行多时间戳各成一行）、黄金分割定位、手动滚动 5 秒后恢复、双语翻译合并、点击行跳转
- **主题**：6 种主题色 × 3 种模式（跟随系统 / 深色 / 浅色），运行时切换
- **Kanesumi 新视觉（2026-12）**：UWP InfoBar 淡底横幅、Expander 设置分区、Pivot 横滑页、AutoSuggestBox 建议框、UWP 单选框
- **响应式**：窄屏限宽居中，宽屏（≥ 600dp）左侧 200dp 常驻 Sidebar
- **进程恢复**：被杀后恢复进度、歌曲信息、封面、歌词与完整队列

### 🔔 系统集成

- **媒体控制**：MediaLibraryService + MediaStyle 通知，锁屏 / 控制中心 / 蓝牙按键，封面主色调着色
- **车机**：Android Auto / Android Automotive（AAOS）媒体源与浏览树
- **后台播放**：`WAKE_LOCK` + 电池优化白名单引导，熄屏不被 ROM 清理
- **音频焦点**：ExoPlayer 自动处理

---

## 🎼 支持音质

| API 参数 | 说明 | 要求 |
|---|---|:--:|
| `standard` | 压缩（128 kbps） | 普通账号 |
| `higher` | 较好 | 普通账号 |
| `exhigh` | 更好（320 kbps） | 普通账号 |
| `lossless` | 无损（FLAC） | 黑胶 VIP |
| `hires` | 高解析 | 黑胶 VIP |
| `jyeffect` | 高清环绕声 | 黑胶 VIP |
| `dolby` | 杜比全景声 | 黑胶 VIP |

> 设备没有 MediaCodec FLAC 解码器（API < 27 或精简 ROM）时会自动跳过无损档位，避免无声。

---

## 📦 安装

1. 打开 [Releases](https://github.com/GuitaristRin/Ncrust/releases) 的最新一班（Latest），下载 Android 通用包 `ncrust-android-universal-*.apk`（约 **3.9 MB**）
2. 允许「未知来源」安装
3. 打开 App，在用户页登录（见下）

### 🔐 登录

App 不提供手动粘贴 Cookie，登录方式：

- **浏览器登录（手机默认）** — 用户页 → 头像 → 应用内 WebView 打开网易云登录页，登录后自动提取凭证
- **扫码登录（平板 / 宽屏）** — 生成二维码，用手机网易云 App 扫码
- **手机扫码授权平板** — 平板显示二维码后，用已登录 Ncrust 的手机扫描，经局域网把凭证加密传给平板

登录成功后自动同步云端收藏。

---

## 🛠️ 从源码构建

### 环境要求

Android Studio Hedgehog+ · JDK 21（`gradle/gradle-daemon-jvm.properties` 固定 Gradle daemon 使用 21）· Kotlin 1.9.24 · Gradle 9.3.1 · Android SDK 36（minSdk 24）。AGP 8.5 本身最低要求 JDK 17；本项目按 daemon 配置准备 JDK 21，Java / Kotlin 编译目标仍为 11。

### ⚠️ 必须先克隆 Kanesumi

`settings.gradle.kts` 通过 `includeBuild("../Kanesumi-sec-a")` 直接依赖同级的 [Kanesumi](https://github.com/GuitaristRin/Kanesumi-sec-a) 源码仓库。**单独克隆 Ncrust 无法构建**，目录结构必须是：

```
projects/
├── Ncrust/
└── Kanesumi-sec-a/
```

### 构建命令

```bash
git clone https://github.com/GuitaristRin/Ncrust.git
git clone https://github.com/GuitaristRin/Kanesumi-sec-a.git

cd Ncrust
./gradlew assembleDebug            # Debug APK -> app/build/outputs/apk/debug/
./gradlew assembleRelease          # Release APK（R8 minify，需 keystore.properties）

benchmark/run_benchmark.sh all     # Macrobenchmark：冷启动 / 滚动 / 播放器展开
```

### 🪟 构建 Windows 版

UWP 项目**只能在 Windows 上用 MSBuild 构建**（不支持 `dotnet build`），且只有 `Release|x64` 一种配置
（Debug 版 .NET Native 依赖默认不预装的调试运行时）。环境：VS 2022 Build Tools + UWP 工作负载
（Windows SDK 10.0.22621）+ .NET 9 SDK。

```powershell
$msbuild = "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\MSBuild\Current\Bin\MSBuild.exe"

& $msbuild windows\Ncrust.Windows.sln /t:Restore /p:Configuration=Release /p:Platform=x64
& $msbuild windows\Ncrust.Windows.sln /p:Configuration=Release /p:Platform=x64
# 产物：windows\src\Ncrust.App\AppPackages\Ncrust.App_<版本>_x64_Test\*.msix

# 协议与业务核心的单元测试（net9.0，无需部署 UWP；同时校验 spec/design/tokens.json）
dotnet test windows\tests\Ncrust.Core.Tests
```

Windows 端的构建细节、本地注册运行与已知坑见 [`windows/AGENTS.md`](windows/AGENTS.md)。

---

## 🧭 技术架构

本仓库是 **monorepo**：`app/`（Android）、`windows/`（Windows 客户端）、`spec/`（跨平台规格与测试夹具）。
协议或业务行为变更**先改 `spec/`，再改各端实现**。下表为 Android 端架构；Windows 端见
[`windows/AGENTS.md`](windows/AGENTS.md)，跨平台规格见 [`spec/README.md`](spec/README.md)。

| 主题 | 说明 |
|---|---|
| **Kanesumi Design** | 直角、无圆角、无弹簧；共享组件与动画词汇（`Metro*` / `sokuou`）位于外部 Kanesumi 库，App 内**已无 `material3` 依赖** |
| **GPU 零重组** | 播放器动画由单个 `progress: Animatable<Float>` 驱动，视觉属性只在 `graphicsLayer {}` 内读取 |
| **三层图层** | 主页面 / 播放卡 / 导航栏为独立 composable 层，手势转场互不干扰 |
| **网络直连** | 自有 `EapiCrypto`（AES-128-ECB + MD5 签名）与 `WeapiCrypto`（双 AES-CBC + 原始 RSA），直连网易云，无中间服务器 |
| **ContentCache** | 内存网络快照 + Crossfade，消除「空屏 → spinner → 跳变」；LRU-32 详情缓存 |
| **持久化** | 全部 SharedPreferences + Gson，无 Room |
| **性能** | R8 全量混淆 + 资源 shrink（release 3.9 MB）、`AppWarmup` 冷启动预热、状态订阅下推至叶子组件、播放器折叠态子树 gating |

```
app/src/main/java/com/takahashirinta/ncrust/
├── MainActivity.kt        # 入口 + MainScreen 编排（导航 / 队列 / 播放模式）
├── auth/                  # Cookie + 局域网扫码配对
├── cache/                 # ContentCache（内存，不持久化）
├── library/               # 云端收藏 + 搜索历史
├── lyric/                 # LRC 解析 + 歌词缓存
├── network/               # Retrofit / eapi / weapi / 加密
├── player/                # PlaybackService / SongUrlFetcher / PlayReporter
├── warmup/  power/        # 冷启动预热、电池白名单
└── ui/                    # screen / player / components / theme / i18n / navigation
```

> 更完整的架构说明见 [AGENTS.md](AGENTS.md) 与 [Wiki](https://github.com/GuitaristRin/Ncrust/wiki)。

---

## 🪟 Windows 版

Windows 客户端在本仓库的 [`windows/`](windows/) 目录，用 **C# + UWP + WinUI 2** 编写，与 Android 版不共享实现代码：
控件从 Kanesumi-sec-a 移植，保证两端视觉一致；协议、音质阶梯、队列行为等由 [`spec/`](spec/) 里的共享规格与测试夹具约束。

**当前版本 1.0.4**，功能已与 Android 主干基本对齐：首页（含私人 FM）/ 搜索 / 专辑·歌手·歌单详情 / 音乐库 /
播放卡片与歌词·队列 / 5 种播放模式与 INFINITY 续播 / 7 级音质自动降档 / 播放上报 / 10 段均衡器（桌面独有）。

### 📥 下载安装（Windows 10 1809+ / x64）

1. 打开 [Releases](https://github.com/GuitaristRin/Ncrust/releases) 里最新一班 `CrateStack-*`，下载
   `ncrust-windows-x86_64-<版本>.appinstaller`（推荐：经它安装后**自动更新**）与同目录的 `.cer`；
   各平台最新版索引见 [`docs/RELEASES.md`](docs/RELEASES.md)。
2. 首次安装需先把自签证书装进**机器级**存储（MSIX 的签名校验由系统在本地计算机存储里查，
   只装「当前用户」会以 `0x800B0109` 拒装）：**管理员** PowerShell 运行
   `windows/tools/release/install-cert.ps1 -CerPath <下载的 .cer>`，
   或 `certlm.msc` → 受信任人 → 导入。
3. 需要 [WebView2 Runtime](https://developer.microsoft.com/microsoft-edge/webview2/)（登录窗口使用）

> 各平台最新版索引见 [`docs/RELEASES.md`](docs/RELEASES.md)（GitHub 只有一个 Latest 徽章，不代表各平台最新版）。

---

## 📋 版本历史

| 版本 | 日期 | 亮点 |
|---|---|---|
| v0.1.0-beta | 2026-04-26 | 初始 MVP，核心播放流程跑通 |
| v1.0.0 | 2026-04-30 | 首个正式版：多屏幕适配、状态持久化、队列管理 |
| v1.0.1 ~ v1.0.3 | 2026-05-04 | 零重组修复、主题色系统、多语言框架、歌单页闪退与 WebView 登录修复 |
| v1.1.0 | 2026-05-05 | 收藏 / 队列 / 音质完善 |
| v1.1.4 | 2026-05-17 | 无缝播放元数据同步、URL 缓存去重、多语言扩充 |
| v1.2.0 | 2026-07-28 | Sokuou 动画系统、ContentCache + Crossfade、专辑收藏、批量入队 |
| v1.2.1 | 2026-07-29 | Kanesumi 化收官、冷启动预热、播放器重组归零、R8（25 MB → 4.1 MB） |
| v1.2.2 | 2026-08-04 | 全页面 Kanesumi 统一、底部导航与迷你条衔接、登录统一为浏览器方式 |
| v1.3.0 | 2026-09-10 | 平板 / 大屏 Sidebar 与宽屏两栏、唯一封面、弱网缓冲、AudioSink 降档兜底、歌词竞态与定位修复、队列拖拽重排、私人 FM 续播 |
| v1.3.1 | 2026-09-11 | 车机（Android Auto / AAOS）媒体源与浏览树、浅色模式与主题模式切换、扫码登录重构（平板扫码 + 手机扫码授权平板 + weapi 加密修正）、冷启动与歌词性能优化、播放卡与浅色修复 |
| v1.4.0 | 2026-10-15 | 应用内更新检查与下载安装、小屏高度档、收藏 / 登录 / 播放上报修复、播放性能第二轮、无缝播放默认关闭 |
| **v1.5.0** | **2026-12-09** | **Kanesumi 2026-12 新视觉（InfoBar / Expander / Pivot / AutoSuggestBox / RadioButton）、睡眠定时器、#47 底栏间隙、#46 歌词一行多时间戳、#37 Pad 控件重叠、#45 登录掉线（Set-Cookie 轮换持久化）** |
| **v1.5.1** | **2026-12-31** | **首页磁贴拼贴与大字页头、自绘单线图标、歌词逐行滑动与切歌过渡、可选播放缓存（默认关闭）、播放器拖拽与展开性能、长按菜单与底栏残线修复、登录 cookie 不进系统备份** |
| **v1.3.2** | **2026-09-28** | **无缝播放元数据串歌修复（以 MediaItem 身份为准）、收藏同步可观测化（云端读失败不再清空本地、点赞待同步状态）、歌曲分享出口与外部链接 / 分享接收；当日晚间原地更换资产，追加 release 冷启动闪退修复（会话改显式键信封落盘）** |
| Windows v1.0.0 | 2026-09-27 | Windows 端首个正式版（UWP + WinUI 2）：与 Android 主干功能对齐、`.appinstaller` 自动更新、10 段均衡器 |

---

## 🔗 相关项目

| 项目 | 说明 |
|---|---|
| [Kanesumi-sec-a](https://github.com/GuitaristRin/Kanesumi-sec-a) | Kanesumi Design 组件与动画库（Apache-2.0），本项目 UI 依赖 |
| [163CMAnalyser](https://github.com/GuitaristRin/163CMAnalyser) | Rust CLI 无损下载工具 |
| [Netease_url](https://github.com/Suxiaoqinx/Netease_url) | Python 原版网易云解析（MIT） |

---

## 📄 许可证

本项目以 **MIT** 许可发布，Copyright (c) 2026 Takahashi_Rinta。完整文本见 [LICENSE](LICENSE)。Kanesumi 库为 Apache-2.0。

---

<div align="center">

## ⭐ Star History

<a href="https://www.star-history.com/?repos=GuitaristRin%2FNcrust&type=date&legend=top-left">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=GuitaristRin/Ncrust&type=date&theme=dark&legend=top-left&sealed_token=-LRNV-LDu7Vj6bFSSrS8kUQlcdjj0utMO2u3MTcbZRDlMP4VOyWmJAJTQk4piLt-FZ7Mo6oSr-Kj5S5UeoN28q87yNN0v05vMrCYRlf6Htd9mtnCxlwQbEQ_bW5KhFdVzpmhb3_RXC9bBp7D5T9unPUL2TOf-Cd1p4AYAqx6ru63QXFwh_7fAvmlKd3V" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=GuitaristRin/Ncrust&type=date&theme=light&legend=top-left&sealed_token=-LRNV-LDu7Vj6bFSSrS8kUQlcdjj0utMO2u3MTcbZRDlMP4VOyWmJAJTQk4piLt-FZ7Mo6oSr-Kj5S5UeoN28q87yNN0v05vMrCYRlf6Htd9mtnCxlwQbEQ_bW5KhFdVzpmhb3_RXC9bBp7D5T9unPUL2TOf-Cd1p4AYAqx6ru63QXFwh_7fAvmlKd3V" />
    <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=GuitaristRin/Ncrust&type=date&legend=top-left&sealed_token=-LRNV-LDu7Vj6bFSSrS8kUQlcdjj0utMO2u3MTcbZRDlMP4VOyWmJAJTQk4piLt-FZ7Mo6oSr-Kj5S5UeoN28q87yNN0v05vMrCYRlf6Htd9mtnCxlwQbEQ_bW5KhFdVzpmhb3_RXC9bBp7D5T9unPUL2TOf-Cd1p4AYAqx6ru63QXFwh_7fAvmlKd3V" />
  </picture>
</a>

**如果 Ncrust 让你重新爱上听歌，请赐一颗 Star ⭐**

[问题反馈](https://github.com/GuitaristRin/Ncrust/issues) · [Wiki](https://github.com/GuitaristRin/Ncrust/wiki) · [Releases](https://github.com/GuitaristRin/Ncrust/releases)

</div>
