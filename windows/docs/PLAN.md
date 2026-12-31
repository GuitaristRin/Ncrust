# Ncrust for Windows —— 实施计划（到完成）

本文是 `windows/` 的施工单：把 `AGENTS.md` 的里程碑拆成**可勾选、可验证**的条目，
按依赖排序。规则：每条完成后勾选并简短注明落点（文件 / 测试 / commit）；改设计先改
`AGENTS.md` 与 `KANESUMI_XAML.md`，再动代码。状态标记：`[x]` 已落地、`[~]` 进行中、
`[ ]` 未开始。

依赖方向永远是：`spec/` → `Ncrust.Core` → `Ncrust.App`；`Kanesumi.Xaml` 独立于 Ncrust。

**设计自由**：Windows 允许在 Kanesumi 语言之上做**新设计**，桌面端以美观为先，不追求与
Android 逐像素一致；Kanesumi.Xaml 提供 token 与基础控件，页面层可自行演进布局与视觉。

---

## 阶段 0 · 工程骨架（M0 配套）

- [x] 解决方案四项目：`Ncrust.Core` / `Kanesumi.Xaml` / `Ncrust.App` / `Ncrust.Core.Tests`；
      第五个 `Ncrust.Audio`（Windows 运行时组件，音效）
- [x] Release|x64 构建、.NET Native、MSIX、图标
- [x] Kanesumi.Xaml 的 `Colors` / `Typography` / `Overrides`
- [~] `windows/tools/shot`：`Shot.ps1`（固定尺寸截图 + 点击 / 按键）已落地；UIA / Contrast / ResourceAudit 未移植
- [x] 应用图标：整块绿底唱片纹，`tools/icons/MakeIcons.ps1` 生成 33 张 scale / targetsize 资源
- [ ] 附带评估：UWP on 现代 .NET（半天，只记结论）

## 阶段 1 · Ncrust.Core（协议与业务，全部 dotnet test 可验）

### 1.1 网络与加密

- [x] `Net/Crypto/EapiCrypto`、`WeapiCrypto`（`spec/fixtures/crypto`）
- [x] `Net/NcmHttp`（eapi / eapi-official / weapi / GET / weblog；`UseCookies=false`）
- [x] `spec/api/endpoints.md` 端点目录
- [x] `Api/`：搜索（三类）、歌曲详情、歌词、歌单详情（`SearchApi` / `SongApi` / `PlaylistApi`）
- [x] `Api/`：专辑详情（`AlbumApi`）、歌手专辑（`ArtistApi`）、账号 / 用户歌单（`AccountApi`）
- [x] 端点响应模型 + FakeHandler 单测（搜索 / 详情 / 歌词 / 歌单排序与补齐 / 专辑 / 歌手 / 账号）

### 1.2 JSON 与工具

- [x] `Json/JsonValue` 只读 DOM（零反射）；`Net/JsonText` 写入；`Util/RandomText`

### 1.3 登录与账号

- [x] `Auth/SessionCookie`、`Auth/QrLoginClient`
- [ ] `Auth/CookieSession`：登录态判断、`__csrf` / deviceId / osver 派生、与 `ICredentialStore` 装配
- [ ] 二维码轮询节奏封装（2s / 150 次）与「单次失败继续」策略

### 1.4 播放

- [x] `Playback/PlaybackQueue`（5 模式 + 队列操作，`spec/fixtures/queue`）
- [x] `Playback/QualityLadder`（`spec/fixtures/quality`）
- [x] `Playback/SongUrlResolver`（含 FLAC 门控）
- [x] `Playback/PlayReport` / `PlayReportPolicy`
- [x] `Playback/PlaybackSessionState`：队列 + 模式 + 60s 预载窗口 + `PeekNext/PeekPrevious`；
      `PlaybackPreferences`（设置键同 Android）、`PlaybackStateStore`（playback_state.json）

### 1.5 缓存与持久化

- [x] `Cache/ContentCache` + `Cache/LruCache`：首页快照（15s 新鲜期）+ 专辑 / 歌单 / 歌手 LRU-32 + 用户资料
- [x] `Lyrics/LyricsCache`（200 条，落 `IFileStore`）
- [x] `Search/SearchHistory`（每类 10 条、14 天过期，落 `IFileStore`）
- [x] `Library/LibraryManager`：喜欢的歌曲 / 收藏专辑云同步，**云端读失败不覆盖本地**、待同步表；
      `LibraryApi` / `ApiLibraryCloud` + 红心 ids / 收藏专辑 / like / sub album 端点已补；
      1.0.4 起与 Android 同口径：收藏只走 xeapi（无旧通道回退、不重放、token 缺失不提交），
      意图串行提交、刷新保留待同步，收藏专辑翻页取全量（参 `spec/api/xeapi.md` §3.3 / §6）
- [x] 会话 cookie 轮换落盘（#45 Windows 侧，2026-12-10）：`Net/CookieJarStore`（纯逻辑，与 Android
      同名类同口径）+ `NcmHttp` 9 个发送点统一收口，响应里的 `Set-Cookie` 合并进当前 cookie 后
      才交还调用方；`AppServices` 订阅 `CookieRotated` 直接写 `ICredentialStore`，不走登录 / 退出
      入口。Core 17 条单测通过（`dotnet test` 总计 428 通过）；**App 侧未编译、未上机验证**——
      本机没有 UWP 工具链。

### 1.6 音效

- [x] `Audio/`：10 段均衡器 DSP（RBJ peaking biquad、前级、原地处理、参数快照无锁切换）、
      9 个内置预设、命名用户预设（`eq_presets.json`）、状态存取（`eq_*` 设置键）；`EqualizerTests` 21 个

### 1.7 平台接口

- [x] `Platform/ISettingsStore`、`IFileStore`、`ICredentialStore`、`ICodecProbe`、`INetworkInfo`

## 阶段 2 · Ncrust.App 平台层

- [x] `Platform/` 实现：`LocalSettingsStore`、`LocalFileStore`、`PasswordVaultCredentialStore`、
      `WindowsCodecProbe`（恒 true）、`ConnectionProfileNetworkInfo`（`IsMetered`）
- [x] 播放设置键名对齐 Android（`gapless_playback` / `lyrics_translation` / `wifi_quality` / `mobile_quality`）
- [x] **M0 #4 实测**：浏览器 Cookie 导入**不可行**（App-Bound Encryption，前缀 `v20`；DB 运行中被锁）。
      决策：改用**独立登录窗口**——内嵌 WebView2（主）+ 二维码（辅）。结论已回写 `AGENTS.md`。
- [ ] `Login/LoginWindow`：WebView2 登录 + 二维码渲染（QRCoder）+ 轮询，成功后落 `ICredentialStore`

## 阶段 3 · PlaybackEngine（M0 #2 / #3）

- [x] `AppServices` 服务定位器（NcmHttp / 平台实现 / 各 Api / 缓存 / 播放状态）
- [x] `Playback/PlaybackEngine`：`MediaPlayer` + `MediaPlaybackList` 滑动窗口（当前 + 下一首），
      **不用** `ShuffleEnabled` / `AutoRepeatEnabled`；`CurrentItemChanged` 推进状态机
- [x] `MediaSource.CreateFromMediaBinder` 延迟取 URL（`Binding` + deferral → `SongUrlResolver`）；
      元数据随条目走（`MediaItemDisplayProperties`），SMTC 自动接管
- [x] `ItemFailed` → `QualityLadder` 降级重取（songId@level 3s 去重；失败的是当前曲则切回重建条目；
      全部音质失败按 Android onUnplayable 跳下一首，连续失败满一队停下）
- [x] 进度 500ms ticker（约 2Hz）；60s 预载窗口由 `PlaybackSessionState` 判定；播放上报接入
- [x] review 修正：事件统一封送 UI 线程（原先首次播放即 RPC_E_WRONG_THREAD）；窗口只看「当前项之后
      有没有条目」（原先 CYCLE 回绕会停播）；队列推进用 `PlaybackQueue.MoveNext`（随机模式推进打乱位置）；
      上一首由队列后退并重建窗口；启动恢复上次队列（`PlaybackHost.RestoreAsync`）；
      `SetMode` / `RefreshNext` / 音量 / 静音
- [x] 均衡器：`Ncrust.Audio.EqualizerEffect`（`IBasicAudioEffect`）经 `AddAudioEffect(optional)` 挂载，
      参数走共享 `PropertySet` 即时生效（`AttachEqualizer` / `ApplyEqualizer`）
- [ ] 引擎接线单测（MediaPlayer 不可注入，靠设备实测）
- [ ] **M0 #2 实测**：真实 URL 连播两首无空隙、第二首 URL 在 Binding 里才取、SMTC 元数据正确
- [ ] **M0 #3 实测**：UWP 进程内带 cookie 取每日推荐（`UseCookies=false` 生效）
- [x] Shell 临时入口：登录 / 播放测试曲 / 播放暂停 / 下一首（M0 验证用）

## 阶段 4 · Shell 与窗口

- [x] 自定义标题栏（`ExtendViewIntoTitleBar` + `SetTitleBar`，随显示模式让位），最小尺寸 360x500；
      覆盖层让出标题栏高度
- [x] `ShellPage`：**标准汉堡菜单** `NavigationView`（Version1 样式 + Kanesumi 覆盖，自适应三态）+ 面板搜索框 +
      「我的音乐」分组 + 底部账户项（登录 / 昵称头像）+ 返回按钮 + 内容 `Frame` + 登录覆盖层
- [x] 播放栏占外壳第二行（72），内容不被遮挡 —— 取代原 `BottomOverlayInset` 方案
- [x] 全局快捷键（Space / Ctrl+P / Ctrl+←→ / Ctrl+F / Ctrl+L / F11 / Esc / Alt+← / 鼠标侧键）
- [ ] 剪贴板 / `ncrust://`（M3）

## 阶段 5 · Kanesumi.Xaml 控件（见 `KANESUMI_XAML.md`）

- [x] M1：`KanesumiEasing` / `KanesumiMotion`（tokens → Composition / KeySpline）
- [x] M1 控件起步：`MetroButtonStyle`（主）/ `MetroSecondaryButtonStyle` / `MetroGhostButtonStyle` /
      `MetroIconButtonStyle`、`MetroDividerStyle`、`MetroListRowStyle`；
      `MetroIndication`（PressTint + VisualStates，进入 100ms / 离开 200ms / 悬停 0.5）
- [x] M1：`MetroProgressRing`（Composition 旋转 270° 弧）、`MetroTextBoxStyle`
- [x] M1：`MetroSidebarStyle` / `MetroTabRowStyle`（ListView + 重写 ListViewItem，选中指示条）
      （外壳已改用 NavigationView，`MetroSidebarStyle` 保留但不再使用）
- [x] NavigationView 资源覆盖（`Themes/Controls/Navigation.xaml`）；`MetroGridTileStyle`
- [x] 平台控件优先：搜索页 Tab 改原生 `Pivot`，删除自绘 `MetroSidebarStyle` / `MetroTabRowStyle`（Lists.xaml）
- [x] 强调色跟随 Windows（`KanesumiAccent`），不再覆盖 `SystemAccentColor`
- [x] `MetroLyricsPanel`（SmoothIndex 合成缩放、36% 锚点、手动滚动暂停 5s、淡入、LiveRegion）
- [ ] `MetroDetailScaffold`（详情页目前用 App 侧的 `DetailHeader` + ListView.Header，三态交叉淡化待补）
- [ ] M2：`MetroToggleSwitch` / `MetroComboBox` / `MetroMenuFlyout` / `MetroContentDialog`
      （`MetroBottomNav` 不再需要：窄窗口由 NavigationView 最小模式覆盖）
- [ ] 每个控件：深浅 × 两强调色截图对比 + `Contrast.ps1` + `ResourceAudit.ps1` 零未定义键

## 阶段 6 · 播放器层（Composition）

- [x] `Player/PlayerHost` 覆盖层 + `CompositionPropertySet`（`Progress` / `Fullscreen`）
- [x] **唯一封面元素** + `ExpressionAnimation` 形变（迷你栏 → 卡片 → 真全屏）；换歌旧封面保留
- [x] 展开 400ms `standard` / 收起 260ms `fastOutSlowIn`；鼠标点击封面/词按钮展开
- [x] 真全屏专用按钮 + `F11`；`Esc` 逐层退出（全屏 → 卡片 → 收起）
- [x] 真全屏 = 卡片构图按屏幕等比放大（`ApplyFullscreenScale`，控件 / 歌词 / 进度全在）+ 独立的封面抽象氛围底
      （`CoverBlur` 96² 三次盒式模糊，远近两层反向漂移 26s 一轮）；2026-12-10 1920x1080 上截图验证
- [x] Groove 式传输栏：模式按钮（循环 / 单曲 / 随机 / 顺序）、上一首 / 播放 / 下一首、可拖动进度条
      （松手才 seek）+ 时长、音量浮层（静音）、歌词 / 展开；音量与模式持久化；窄窗口退化为迷你栏
- [x] 卡片不再重复传输控件；封面落在左栏；全屏时传输栏关闭命中测试
- [x] 卡片右栏歌词 / 播放队列（原生 Pivot 切换，代替 `QueueSlide` 标量）：`LyricsController` + `MetroLyricsPanel`、
      `QueuePresenter`（三分区、点播、移除、将要播放区内拖动排序、清空）；收藏按钮；传输栏「词」/ 队列按钮
- [x] 窄窗口（< 600）的歌词 / 队列：`PlayerHost.xaml` 的 Narrow 状态将 `SideTabs` 放入中间行，
      `ApplyCardLayout` 配置小封面与歌词字号；目标窗口尺寸下的设备验收仍待补
- [ ] 触屏拖拽（25% 阈值）；`Progress < 0.05` 重子树 `x:Load` 门控；全屏控件闲置自动隐藏
- [ ] 进度条两次 tick 之间的 Composition 插值（目前是 2Hz 跳动）
- [ ] **M0 #1 实测**：Release 下展开收起无掉帧、拖拽跟手、收起后重子树卸载

## 阶段 7 · 页面（M1）

- [x] Home：每日推荐 / 推荐歌单 / 新歌（缓存优先 + 后台刷新 + `MetroProgressRing` 加载态）
- [x] Home 第二轮：未登录提示卡、空分区隐藏、每日推荐「全部播放」、点歌改为 `playSongItem`（对齐 Android）、
      页面缓存 + 登录状态变化刷新（`AppServices.SessionChanged`）
- [x] `Login/LoginPage`：WebView2（主）+ 二维码（辅），独立登录层
- [x] Search：面板搜索框即时建议（500ms 防抖，选中即播）+ 搜索页三类 Tab、并发请求、取消过期查询、
      点歌记历史；共享模板字典 `Resources/Templates.xaml`
- [x] 专辑 / 歌手结果可点进详情页（并记入搜索历史）
- [x] 搜索历史的展示入口：`ShellPage.SearchGotFocus` / `SearchTextChanged` 在空查询时调用
      `ShowHistoryAsync`，支持历史歌曲 / 专辑 / 歌手与查询词、单条移除及全部清除；设备交互验收待补
- [x] 设置页（移植 Android「我的」+ About：账户 / 音质 / 播放 / 音效 / 外观 / 缓存 / 关于）
- [x] 均衡器子页面（开关、预设、前级 + 10 段、命名保存 / 删除 / 重置）
- [x] 专辑 / 歌手 / 歌单详情页（共用 `DetailHeader`：全部播放 / 插播 / 最后播放；专辑可收藏整张）
- [x] 音乐库（单曲分页 + 待同步提示与重试 / 专辑 / 歌单）
- [x] 歌曲右键菜单（`SongActions`）与专辑 / 歌单磁贴菜单；底部轻提示（`AppShell.Notice`）
- [ ] 页面加载态沿用「缓存优先 + 后台刷新」模式，不整屏替换加载器

## 阶段 8 · M2 对齐 Android 主干

- [x] 音乐库云同步 UI、专辑 / 歌手页
- [x] 私人 FM + INFINITY（`InfinityFeeder` 相似 / FM 续播、去重兜底每日推荐；引擎防重入、队尾提前续播）
- [x] 音质设置（7 档，不计费 / 计费两档默认 3 / 1）、歌词翻译开关、gapless 开关（设置页）
- [x] 主题：强调色跟随 Windows 系统强调色（`KanesumiAccent`，不再做 6 色预设）；
      明暗 3 模式（`AppTheme`，键 `theme_mode` 同 Android）
- [ ] 多选批量操作、窄窗口细节验收（导航与歌词 / 队列布局已接入）
- [ ] dolby / jyeffect 在 Windows 上的解码实测（解不了靠自动降级兜底）

## 阶段 9 · M3 收尾与发布

- [ ] 8 种语言（`Strings` 一一对应英文；运行时切换 + `Bindings.Update()`）
- [ ] `QrPair` 被扫端、`ncrust://` 协议、剪贴板链接
- [~] Android 已接入 xeapi、权益、更新、队列 remove 及 LRC parse 夹具；其余夹具待补，详见根 `spec/README.md`
- [x] 应用内更新：`Ncrust.Core.Update`（版本比较 + GitHub Releases 资产扫描，单测覆盖）+
      `Ncrust.App.Update.UpdateService`（启动静默检查 6h 缓存 + 设置页「检查更新」+ 下载 `.appinstaller`
      交 App Installer）；`tools/release/` 提供 `release.ps1` / `make-appinstaller.ps1` / `install-cert.ps1`
- [x] MSIX 发布流程脚本化（`Package.appxmanifest` 版本 → `CrateStack-*` 班次 → `gh release --draft`）

---

## 设备验收（2026-09-26 晚，第二轮）

第二轮是在负责人不便开应用时写的，当晚上机验收。结果：

| # | 项目 | 结果 |
|---|---|---|
| 1 | 启动不崩 | ✅ `Version1` 与模板字典合并均正常 |
| 2 | 图标 | ⏳ 未专门核对开始菜单 / 任务栏（标题栏小图标正常） |
| 3 | 汉堡菜单 | ✅ 展开态、返回按钮、选中竖条、分组标题、标题栏拖动区；紧凑 / 最小态未测 |
| 4 | 账户 / 登录 | ❌→✅ 打开登录层即**死锁**（二维码在 UI 线程上 `.Wait()`），已修；网页登录与扫码均可用，登录后显示昵称与头像 |
| 5 | 传输栏 | ✅ 按钮可点、播放 / 暂停、进度走动；拖动松手、模式重启保留、音量浮层、窄窗口未逐项测 |
| 6 | 播放 | ✅ 首次播放不崩、下一首正常、队列启动恢复；❌→✅ 封面不显示 / 卡片背景不显示 / 卡片封面发糊，已修；自动续播、随机、SMTC 未测 |
| 7 | 搜索 | ✅ 即时建议、搜索页；❌→✅ 无封面的专辑 / 歌手**闪退**（空串绑 Image.Source），已修；Tab 按负责人要求改用原生 Pivot |
| 8 | 首页 | ✅ 未登录登录卡、登录后每日推荐、「全部播放」按钮 |
| 9 | 快捷键 | ✅ Esc 逐层退出播放器；其余未逐项测 |

另按负责人要求：强调色改为**跟随 Windows 系统强调色**（实测蓝色生效），平台控件优先、不再自绘。

仍待验：紧凑 / 最小导航态、自动续播与随机模式长时间播放、SMTC 媒体键、音量与模式持久化、各快捷键。

## 待验收（2026-09-27，设置页与均衡器）

界面已上机渲染；以下需要负责人配合（要听、要点对话框），未验：

| # | 项目 | 结果 |
|---|---|---|
| 1 | 均衡器音效可闻（低音增强 / 高音增强对比平直；关掉开关立即恢复） | ⏳ |
| 2 | 预设命名保存 / 同名覆盖提示 / 删除确认 / 重置 | ⏳ |
| 3 | 浅色 / 深色 / 跟随系统切换即时生效，标题栏按钮配色跟着变 | ⏳ |
| 4 | 清除缓存（大小归零，登录态与队列不受影响） | ⏳ |
| 5 | 音质下拉改动后下一首生效；登出确认后首页回到登录提示 | ⏳ |

## 设备验收（2026-09-27，对齐 Android 主干）

负责人确认均衡器音效正常。本轮（详情页 / 音乐库 / 歌词与队列）上机截图走查：

| # | 项目 | 结果 |
|---|---|---|
| 1 | 启动、首页 | ✅ 无崩溃；传输栏新增队列按钮 |
| 2 | 卡片歌词 | ✅ 双语、当前行强调色、其余行缩小、当前行停在 36% |
| 3 | 卡片播放队列 | ✅ 三分区、当前曲竖条、移除按钮 |
| 4 | 音乐库 | ✅ 单曲（120 首计数）、专辑墙 |
| 5 | 专辑页 → 歌手页 | ✅ 页头、操作按钮、「取消收藏」、歌手链接、专辑墙 |
| 6 | 右键菜单、拖动排序、私人 FM、INFINITY 续播、歌单页 | ⏳ 需要负责人配合（截图工具只能左键点击） |

## 本地复现与验证（2026-11-13，#40 取不到链接的条目）

「未开通黑胶播 VIP 歌直接卡住」的根因不在取链，而在取链之后的空档：判定「没有可播 URL」时
只完成 `MediaBinder` 的 deferral、不 SetUri，条目会一直停在「打开中」——`MediaPlaybackList`
既不报 `ItemFailed` 也不前进，界面就停在 0:00。

| # | 构造 | 修复前（1.0.3） | 修复后（同一源码 + `05aa361`） |
|---|---|---|---|
| 1 | 队列里塞一个不存在的 `songId`，点传输栏播放 | 进度停在 0:00，不跳歌、不提示 | 打出 `skip(no url) songId=… reason=Unknown`，立即跳到下一首并正常播放 |
| 2 | 预载的下一首取不到链接 | —— | 代码路径为「只从窗口摘掉、不动队列」，未单独构造用例 |

方法：把构造好的 `playback_state.json` 写进 `LocalState`，用 `tools/shot/Shot.ps1` 点播放键并截图；
探针包（`TakahashiRinta.NcrustProbe`，验完即卸）与本机已装的发布包跑的是同一份二进制，
没有卸载重装，负责人本机的登录态、队列、设置都保持原样。

**未验**：真实非会员账号的 VIP 试听链路（本机账号是黑胶），以及「设置 → 非会员遇到 VIP 歌曲 →
直接跳过」的真机上机效果；后者与第 1 条走同一条代码路径。

## 本机工具链落地与首轮上机（2026-12-10）

这台机器此前**没有** VS / MSBuild / Windows SDK，`windows/` 只能 `dotnet test`（Core）。本轮把工具链
装齐并跑通了完整构建与注册运行。

| # | 项目 | 结果 |
|---|---|---|
| 1 | VS 2022 Build Tools + UWP 工作负载 + Win11 SDK 10.0.22621 | ✅ `vs_BuildTools.exe --quiet --wait --norestart --add Microsoft.VisualStudio.Workload.UniversalBuildTools --add Microsoft.VisualStudio.Component.Windows11SDK.22621`，退出码 0 |
| 2 | 开发者模式 | ✅ `HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\AppModelUnlock` 的 `AllowDevelopmentWithoutDevLicense` / `AllowAllTrustedApps` = 1（同一支提权脚本里写） |
| 3 | `MSBuild /t:Restore` + Release\|x64 构建 | ✅ 五个项目全部还原；.NET Native（ilc）出机器码；产物 `AppPackages\Ncrust.App_1.0.4.0_x64_Test\Ncrust.App_1.0.4.0_x64.msix`（4.4 MB） |
| 4 | `Add-AppxPackage -Register bin\Release\ilc\AppxManifest.xml` | ✅ Windows 10 19044 上注册成功（Status: Ok） |
| 5 | 启动 | ✅ `boot.log` 走完 ctor → Navigate → Activate；无 `crash.log`；界面渲染见截图 |
| 6 | Core 单测 | ✅ 444 条通过 |

**踩到的坑**：VS 安装器这一版**不认 `--log`**（`選項 'log' 未知`，退出码 87）。命令行里带它就
在 finalize 阶段一秒失败，且错误只写在 `%TEMP%\dd_installer_*.log` 的「Command line errors」里。
另外 `--installPath` 带空格时若被 PowerShell 拼成裸参数，也会撞同一个 87。

### 本轮修的问题

| issue | 结论 | 证据 |
|---|---|---|
| #42 上一首变成回到开头 | 旧实现把 `SINGLE` 与「队列退不动」合并在一个分支，于是 INFINITY（FM / 相似无限）与 SHUFFLE 首项也被 `Seek(0)`。改为按 Android `playPrevious` 逐分支落地：SINGLE 回开头、INFINITY 不动、SHUFFLE 首项不动、其余后退一步。入口加 `App.Trace`（模式 / 索引 / 队列长度 / 列表项数） | `spec/fixtures/queue` 新增 previous / next 夹具（`709c5f5`）+ Core 测试；**四个分支已真机验证**，见下节 |
| #38 定时播放（Windows 侧缺失） | 新增 `Playback/SleepTimer`（15/30/45/60 分钟 + **自定义 1–600**，到点暂停）+ 设置页「播放」分组的下拉与「剩余 MM:SS」状态行 | **到点暂停已实测**：自定义设 1 分钟 → 轻提示「睡眠定时器：1 分钟后暂停」+「剩余 00:59 后自动暂停」→ `boot.log` 打出 `sleep timer fired: pausing, playing=True`，播放停在 2:14（暂停态），下拉自动复位「关闭」、状态行消失。选中预设、倒计时递减、选「关闭」取消也都验过 |
| #45 未登录却显示「登录已失效」 | 截图发现：全新安装、从未登录，首页顶部挂着失效横幅，且「曾登录」标记被写脏。根因是 `SessionMonitor` 收到 301 就 `MarkExpired()`，**不管本地有没有凭证**，且一次就清持久化 cookie。按 Android `ExpiryConfirmation` 重写：连续 2 次 `account/get` 明确失效才清 cookie，301 只翻状态，无凭证时什么都不做 | 清空 `LocalState` 后重新注册运行：`boot.log` 只有 `session: LoggedOut`，横幅不再出现；`dotnet test` 444 条（新增会话 / 确认计数 9 条） |
| #40 VIP 歌曲卡住 | 1.0.3 的 `SkipUnopenable` 修复仍在；本轮用「未登录 + VIP 歌」复现了同一条链路 | 见下节：`skip(no url) songId=186016 level=lossless`，随后自动播下一首，不再停在 0:00 |

## 真机复现（2026-12-10，未登录）

**关键发现：未登录也能取到「新歌速递」里部分歌的播放链接**（`standard` 档、`Full` 权益），
所以 #42 / #40 这类播放行为不必等登录态就能验。方法是 `Ncrust.Core` 的 `SongUrlResolver`
直接打真实接口筛一遍：

| 歌 | 结果 |
|---|---|
| 入阵曲 / 后来的我们 / 拥抱（新歌速递首三首） | `hasUrl=True`、`ent=Full` —— 可播 |
| 晴天 186016、海阔天空 347230、鬼迷心窍 108340、七里香 186001、平凡之路 28815250 | `hasUrl=False`、`ent=Unavailable` —— 正是 #40 的「非会员遇到 VIP 歌」 |

### #42 四个分支

队列 [入阵曲, 后来的我们, 拥抱]，从第 3 首（`index=2`）开始，用 `tools/shot/Shot.ps1` 点传输栏：

| 模式 | 点「上一首」前 | 点之后 | `boot.log` |
|---|---|---|---|
| CYCLE | 拥抱 0:03 | **后来的我们** 0:03（换歌，正是 #42 要的） | `previous mode=Cycle index=2 count=3 current=3470876312 listIndex=0 items=1` |
| SINGLE | 后来的我们 0:25 | 同一首回到 **0:00** | `previous mode=Single index=1 count=3 …` |
| SHUFFLE（打乱表首项） | 后来的我们 0:52 | **0:55 继续走，没重置** | `previous mode=Shuffle index=1 count=3 …` |
| INFINITY | 入阵曲 1:12 | **1:16 继续走，没重置** | `previous mode=Infinity index=0 count=3 …` |

后两行就是旧实现的破绽：以前它们都会 `Seek(0)`（进度条跳回 0:00）。SINGLE 回到开头是**设计如此**
（Android `playPrevious` 在 SINGLE 下 `seekTo(0)`）。

### #40 未登录遇 VIP 歌

把 `LocalState/playback_state.json` 写成 [晴天(VIP, 不可播), 入阵曲(可播)]、`index=0`，重启应用后点播放：

```
11:20:48.651 skip(no url) songId=186016 level=lossless reason=Unknown
```

随后界面自动切到「入阵曲」并正常播放（0:05 / 4:47），**不再停在 0:00**。这就是 1.0.3 那条
`SkipUnopenable` 修复在真机上的效果，也是 #40 报的现象的反面。

`reason=Unknown` 是我手写队列没带 `privilege` 造成的：同一首歌走真实接口（带 `privilege`）判定是
`Unavailable/Copyright`，界面文案才会具体。真实点歌路径一定带 `privilege`，所以线上不受影响。

### 工具侧注意

`Shot.ps1` 单次调用里连点同一个按钮（间隔 500 ms）会被吞：实测连点 4 次模式键只前进 1 步
（模式从 CYCLE 到 SINGLE），拆成"一次调用一击"则每次都成功。要连点就拆多次调用，别用多个 `-Click`。

### #45 Windows 侧接线验证（真实响应）

单元测试只能证明合并规则，证明不了「响应里的 `Set-Cookie` 真的走到了这段代码」。用同一个
`NcmHttp` 打真实接口（带一个假 `MUSIC_U`，否则 `ShouldPersist` 按设计不落盘）观察：

```
CookieRotated #1 keys=4 stillHasMusicU=True
new songs ok: 100; rotations after GET = 1; keys=3 → 4
cookie: MUSIC_U=…; __csrf=…; os=pc; NMTID=00Ok1ut0…      ← 服务端下发的 NMTID 合并进来了
```

即：真实响应里的 `Set-Cookie` → `CookieJarStore.Merge` → `ShouldPersist` 放行 → 事件触发一次。
**仍未验**的是账号级的 `MUSIC_U` 轮换（要真登录 + 隔天观察，见 #45 的原始报告）。
另外确认了一件事：未登录时服务端也会下发 `NMTID` 这类设备 cookie，而 `ShouldPersist` 会拒绝落盘 ——
这正是「未登录不能把设备 cookie 当成登录态」那条设计的现场证据。

### 一次误判：首页「封面全一样」

有人反馈首页新歌速递的封面全是一个样式。查证结论是**数据本来就长这样，不是渲染 bug**：

- 那四行（入阵曲 / 后来的我们 / 拥抱 / 倔强）是同一张合辑《女也 2》（`albumId=414468692`），
  `song/detail` 返回的 `al.picUrl` 完全相同；
- 列表往下滚，封面各不相同（Sorry I'm not a Playboy / 浪漫集结体 / 爱是神明 / 25°C / 12000KM …），
  说明 `DisplayFormat.Cover` 与模板绑定都正常。

中间还差点误判成「首页列表不刷新」：11:47 用 `limit=5` 探针拿到的头几首和界面不一样。
再按 `limit=30`（界面用的就是 30）同一时刻对比，接口返回与界面完全一致 ——
**新歌速递的返回会随 limit 变化**，换 limit 做对照会得出错误的「缓存没刷新」结论。以后比对首页数据，
limit 必须与界面一致。

## 调查与修复（2026-12-10，第二轮：#36 后台媒体键 / #45 登录掉线）

### #36 三星后台「下一首」没反应 —— 找到一条能自证的缺陷

报告的分支很具体：「后台约 5 秒后系统控件的下一首都没反应，上一曲和暂停正常，
点过没反应再进 app 就直接切换了」。代码里能对上的是**回调被界面带走**这一支：

- `PlayerViewModel.onCleared()` 会把 `PlaybackService` 的 `onPlaybackNext` /
  `onPlaybackPrevious` / `onPlaybackEnded` 全部置空；Activity 在后台被系统回收时
  ViewModel 随之清除，而播放仍在前台服务里继续；
- 旧实现 `onPlaybackNext?.invoke()` 在这时静默吞掉按键，而**暂停照常工作**——
  它走 `MediaSessionCompat.Callback.onPause → player.pause()`，根本不经过回调。
  「下一首没用、暂停有用」这个不对称正是这一支的指纹；
- 还有一支同样成立：Window stopped 时 Compose 不出帧，凡是靠 `LaunchedEffect` 消费
  状态变化的推进都会停摆（`c9274f4` 已修自然结束与媒体键那部分）。

改动（`fix: 后台媒体键不再依赖界面存活的队列推进`）：模式判定抽成
`PlaybackQueueLogic.stepNext/stepPrevious` 纯函数，界面与 `PlaybackService.backgroundNavigate`
共用；回调不在时用整块落盘的会话自己取链起播。媒体命令与兜底路径各补一行日志，
下次真机反馈可直接定性。**仍未做**：三星机上的真机复测（需要设备）。

后续补的两处（同一条线，别再留半截）：

- **自然结束也走兜底**（`fix: 自然结束在无界面时也走兜底`）：`onPlaybackEnded` 原来还是
  `?.invoke()`，界面被回收后播到队尾就停住。现在走 `backgroundNavigate(natural = true)`，
  并给 `planWithoutUi` 加了 `natural` 参数 —— 否则单曲循环在后台会被按「手动下一首」推进，
  变成顺序播放。
- **静态核对**：`grep` 确认 `onPlaybackNext/Previous/Ended` 只在 `PlayerViewModel.onCleared()`
  一处被置空；`MainActivity` 没有 `onDestroy` 停服务；三个媒体入口（通知 PendingIntent、
  `MediaSessionCompat`、media3 命令）现在全部经过 `navigateNext/Previous`。

### #45 登录掉线 —— 第二轮：不再自毁凭据

上一轮解决了「不处理 `Set-Cookie` 轮换」。这一轮查下来，剩下的掉登录里有三条是**客户端自己**
造成的：

| 缺陷 | 平台 | 处理 |
|---|---|---|
| `Cookie` 无锁，「读→合并→写回」并发交错，旧值盖回新值 → 下一次请求带作废 `MUSIC_U` → 301 | Win | 加锁 + 用 `SameLoginSession` 丢弃跨会话轮换（`3fc51c5`） |
| `PasswordVault` 先 `Clear` 再 `Add`；超长 `Add` 失败 → 凭据被删 | Win | 可回滚写入 + 存不下时写 `LocalFolder` 文件（`cb11dac`） |
| `account/get` 连续两次确认失效就清 cookie | 双 | 只翻状态挂横幅，只有主动退出才清（`a5975ee` / `072ca2b`） |
| 「已登录」判据是「cookie 串非空」，设备 cookie 也算 | 双 | 要求非空 `MUSIC_U`（同上两个 commit） |

核对过的事实（本轮只读审计）：两端都持久化**整串** cookie（`__csrf` / `NMTID` / `MUSIC_A` /
`_ntes_nuid` 全存全回传），`__csrf` 随同一套合并更新，`Domain=.music.163.com` 两侧都接受；
不存在「只存 MUSIC_U」。**仍是推测**的是：网易对多端同一账号的 `MUSIC_U` 轮换是否会让
两个客户端各自维护的链条互相作废（开发者本人 Windows + Android 同账号），
这一条没法在客户端证明，只能观察。

验证：Core 444 用例通过、Android 288 用例通过；Windows 重装注册后 `boot.log` 仍打
`session: Valid cookie=yes`，侧栏昵称与每日推荐正常（凭据读回没有回归）。

### 同一轮的补充

- **换账号判据**：`PlaylistEditApi` / `PlaylistReadApi` 原先比整串 cookie，`MUSIC_U` 轮换会被判成
  「account changed」→ 歌单写入中止并报假 301、读接口漏报真实失效码。改成
  `RetrofitClient.sessionEpoch()`（只有登录 / 退出自增）。
- **通知重建去重**：`updateNotify()` 在切歌瞬间被 `onIsPlayingChanged` 与 `applyNowPlaying` 各调一次，
  每次都装配 3 个 PendingIntent + 位图。判据抽成 `NotificationSignature`（标题 / 歌手 / 播放态 /
  封面 / 主色），内容没变就跳过。#34 里「掉帧」若指界面，这是唯一一处每次切歌都发生的主线程额外工作。
  写「字段不能串味」这条单测时立刻抓到真 bug：`|` 直接拼接时 `("a|b","c")` 与 `("a","b|c")` 同签名。
- **cookie 轮换判据补齐测试**：`CookieRotationTests`（5 例）钉住「接受什么、丢弃什么」——
  跨会话轮换丢弃、未登录设备 cookie 不落盘、`MUSIC_U` 删除要生效、无 `Set-Cookie` 不发通知。
  Core 449 例。
- **Windows 播放观测点**：`PlaybackStateChanged` / `BufferingStarted` / `BufferingEnded` 各记一行到
  `boot.log`（带 songId 与位置秒数）。本机实测点「全部播放」后出现
  `playback state=Playing songId=3348909132 pos=0.0`，正常播放期间没有 buffering 行。
- **媒体键在 Windows 侧本机实测有效**：`PlaybackEngine` 只开了 `CommandManager.IsEnabled`，下一首/上一首
  由 `MediaPlaybackList` 的滑动窗口天然承接。用 `keybd_event(VK_MEDIA_NEXT)` 触发后 `boot.log` 出现
  `playback state=Paused songId=3348909132 pos=226.1` → `Opening songId=22497479` →
  `Playing songId=22497479`，说明 **#36 的后台媒体键缺陷是 Android 侧独有的结构问题**
  （队列与媒体会话分属两层、回调绑在界面上），Windows 不做对应改动。
- **封面解码 + Palette 的成本已经是最小可用值，别按「Palette 很贵」去优化**（2026-12-10 复核）：
  `Palette.from()` 默认就会把位图缩到 112×112 再算（`DEFAULT_RESIZE_BITMAP_AREA`），所以
  `resizeBitmapArea` 没有收益；真正的成本是每首一次 1024² 解码 + 4 MB ARGB copy，而 1024 是
  「任务栏/锁屏媒体卡片是大图、512 会糊」这条既有结论定下的，不能降。想省这块只能不换封面图，
  那是功能回退。
- **身份矩阵**：见 `spec/api/login.md` 新增一节 —— 各通道的身份是**按需不同**、不可统一（统一会
  403 / 静默降权 / 上报不入账），正确约束是「同一通道内四个字段自洽」。

## 真机验证（2026-12-10，#36 的兜底路径，Sony XQ-ES72 / Android 16）

设备：`HQ645D0044`（Sony XQ-ES72，Android 16 / SDK 36）。把 release 包（R8，本机开发密钥）
`adb install -r` 覆盖上去，签名相同，所以登录态与队列都保留。

**先说清一件事**：`settings put global always_finish_activities 1` 在这台机器上**没有**把
后台的 Activity 结束掉 —— 因为前台服务让进程始终是 `foreground` 状态，系统不会去回收它的
Activity。所以「Activity 被系统回收」这个具体场景没法用开关直接复刻（三星上会，本机不会）。
改用**等价且更彻底**的方式：先 `am force-stop`（完全没有界面），再以服务意图驱动同一段代码。

三条实测（logcat 原文）：

```
# 1) 手动下一首，且完全没有界面
D PlaybackService: background navigate forward=true natural=false actual=-1 mode=4 plan=Play(index=6 queue=29 shuffle=0@0)
D PlaybackService: Playing: songId=399355006 title=Spiridus

# 2) 自然结束，同样没有界面（seek 到 315s 等它播完）
D PlaybackService: STATE_ENDED count=1 index=0 songId=399355006
D PlaybackService: natural end -> background (no ui callback)
D PlaybackService: background navigate forward=true natural=true actual=399355006 mode=4 plan=Play(index=7 queue=29 shuffle=0@0)
D PlaybackService: Playing: songId=399353973 title=JSDF

# 3) 界面还在时的媒体键（KEYCODE_MEDIA_NEXT）
D PlaybackService: media command next (legacy session)
D PlaybackService: navigate next -> ui
D MainScreen: playNext natural=false mode=4 index=3 step=Play(index=4, shuffledPosition=-1)
D PlaybackService: Playing: songId=399355005 title=Campaign Menu
```

结论：**「命令到了、能落地的人不在了」这一支已经真机跑通**，取链 / 起播 / 落盘新索引都正常。
另外观察到通知去重按要求生效（`notification unchanged, skip rebuild` 出现在同一首歌的第二次
调用上，不是切歌那次）。

### 顺带发现的限制（未修，记录备查）

系统反复打 `MediaResumeListener: Cannot resume … MediaBrowser: onConnectFailed`：SystemUI 的
「继续播放」卡片按平台 `android.media.browse.MediaBrowserService` 的 action 去绑服务，而 media3 的
`MediaLibraryService` 不实现这个 action，所以**重启 / 强停之后系统级的「继续播放」永远不出现**。
它不影响通知栏与锁屏的媒体控件（那是 MediaStyle + MediaSession），与 #36 无关，但属于已知缺口。

## 当前状态速览

- **阶段 1（Ncrust.Core）全部完成**，Core 测试 449 个通过（含均衡器、INFINITY 续播、会话失效确认、cookie 轮换判据）；
  阶段 2 平台层 + 独立登录窗口完成；阶段 3 PlaybackEngine 经 review 修正并上机验证可播放。
  2026-12-10 起本机工具链齐备：Release|x64 + .NET Native 构建零错误，MSIX 已注册运行。
- 外壳（标准汉堡菜单 + 自定义标题栏）、Groove 式传输栏、搜索页（原生 Pivot）、首页均已上机验证（见上节）。
- 设置页与 10 段均衡器已落地，均衡器负责人已验（历史记录见上节）；当前清单版本为 1.0.4.0。
  设置页「播放」分组现有：歌词翻译、非会员遇到 VIP 歌曲、无缝播放、睡眠定时器（2026-12-10 新增，本机点击验收）。
- 歌词 / 队列、详情页、音乐库、右键菜单、私人 FM / INFINITY 已落地，与 Android 主干基本对齐。
- 搜索历史入口与窄窗口歌词 / 队列已有源码实现；设备交互验收仍待补。后续功能包括多选批量与 i18n。
- **仍未验**：真实登录态下的播放（#42 真机复现、#40 VIP 跳过链路）。
- **媒体键（#41，2026-12-31）**：上文「媒体键在 Windows 侧本机实测有效」只在开着无缝播放时成立。默认关闭时播放窗口里只有
  当前一首，系统把上一首 / 下一首都判为不可用。改由 `RouteMediaCommands` 接管后本机实测：媒体会话从
  `next=False prev=False` 变为 `True / True`，`VK_MEDIA_NEXT` / `VK_MEDIA_PREV` 在 `boot.log` 留下 `media command …`，
  播放器活动时最小化同样收到命令（暂停后被系统挂起的情形未验）。当时本机取链不通（系统代理 + 无回环豁免），**没有**验证到切歌后真正出声。
- 任意自定义组合键的全局热键与托盘（#31）在 UWP AppContainer 里做不到，需要附带完全信任的 Win32 辅助进程，
  属立项级决策，负责人已决定暂缓（见 `docs/PLAN_2026-10.md`）。
