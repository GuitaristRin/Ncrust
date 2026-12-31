# 多来源播放与本地音乐边界

状态：**Android 的设计基线，不是功能发布说明。§3 播放缓存已在 Android 实现（默认关闭，未经真机验收）；其余章节尚未实现。** 先确定身份和信任边界，再改播放器，避免为增加一个页面而引入串歌、账号共享或远程代码执行。Windows / Lumia / Linux 本期不跟进实现。

## 1. 来源身份（必须先做）

- `netease` 的数字 ID 只是该来源的主键，不能兼任全局曲目身份。
- 统一值语义 `TrackKey(source, opaqueId)`；缺失来源的旧持久化记录一律解释为 `netease + 原 Long ID`。
- 本地曲目使用导入时生成并保存的 UUID。禁止用负 Long、哈希 Long、MediaStore 行号或文件路径冒充全局 ID；这些都可能碰撞或失效。
- `MediaItem.mediaId` 使用可逆、带版本的编码，例如 `v1:netease:<id>` / `v1:local:<uuid>`。完整查询 URL、token、本地路径不进入 mediaId 或日志。
- 队列去重、当前索引回查、Lazy key、拖放、播放会话、预载和后台推送全部比较同一 `TrackKey`。网易歌单写入、分享、云收藏和歌词仍显式使用原 Long ID。
- 混合来源播放不改变 `playbackQueue[currentQueueIndex] == current song` 的不变量；旧 JSON / legacy obfuscated keys 仍须可迁移，并保留显式 TypeToken / 显式信封及 R8 验收。

### 最低身份夹具

- `netease:42` 与 `local:<uuid>` 的宿主显示 ID 即使同为 42，也不去重、不互切、不共用歌词或缓存。
- 同一 local UUID 多次导入仍是同一曲目；所有失效处理都按 UUID，而非文件名/URI 字符串。
- 进程重启、Activity 不存在、上一曲/下一曲、随机/单曲/列表结束、INFINITY 和 Android Auto 使用同一个编码/队列定义。
- 任何本地或插件错误都不得回退成同数字 ID 的 NetEase 请求，也不得使用 `song/media/outer/url`。

## 2. 本地内容

- 使用 SAF `ACTION_OPEN_DOCUMENT` / `OPEN_DOCUMENT_TREE`，保存 `takePersistableUriPermission`。不用全盘读取权限，不持久化 raw path，不把 `file://` 当对外输入。
- `LocalTrackRecord` 保存 UUID、内容 URI、标题、艺术家、专辑、长度和私有封面引用，不保存瞬时在线播放签名 URL。
- 统一 `PlaybackSourceResolver`：NetEase 保留现有权益/音质阶梯/FLAC 门控；本地只进行 URI 权限/文件有效性校验，输出 `actualLevel=local`。
- ViewModel 开播/预载、无 UI 的 Service 推进、Android Auto 选曲必须共享 resolver，而不是只做一条 UI 快捷路径。
- 本地内容不发 NetEase 听歌上报，不请求碰撞 ID 的歌词，不走 NetEase 降级权益，不让 INFINITY 拿本地 ID 求相似歌曲。INFINITY 遇到本地种子必须停止自动扩展或明确使用另一来源。
- Service 只接受内部 key 并从受控 catalog 解析 URI，绝不接受外部 Intent 注入任意可播 URI 或文件。旧 `url` 命令也必须在独立版本前审计/收紧。
- Auto 的「本地音乐」是只读目录。点按目录内一项时用该目录有序快照替换队列并定位 source key；不能把外部单曲塞进 ExoPlayer 而让应用队列指到另一首。
- 本地图片直接读元数据/私有缓存，不经过 NetEase `CoverUrls`。恢复时 URI 授权撤销、文件删除、进程死亡均要有明确不可播状态，不能静默联网代替。

## 3. 播放缓存（独立于本地库）

- 播放缓存是受控容量内、应用私有、仅供本 App 回放的媒体缓存，不是可分享的手动下载目录。
- 缓存键必须包含完整 source key 与实际音质，不能包含易过期的签名 URL 或认证参数；相同曲目的不同档位不得错用。
- NetEase 的键格式为 `v1:netease:<songId>:<实际档位>:<取链响应的 md5>`。带 md5 是因为同一首歌同一档位也会换源文件，缺了它两个版本的字节会拼进同一份缓存；响应没有 md5 时不缓存。
- 只缓存完整权益的取链结果；试听片段（带 `freeTrialInfo`）没有键。
- 离线回放只在取链**因网络失败**时启用。服务端明确答复不可播（下架、需会员）时按原判定处理，不拿缓存绕过。
- 离线选档：请求的档位优先，其次不高于它的最高档，再次更高的最低档；界面显示实际档位。
- 解析 / 解码错误要丢弃该条缓存后再重试；断网造成的错误保留已缓存的部分。
- 默认关闭，由用户选择容量上限后启用；选「关闭」同时清空。默认不强制用户导出文件；提供容量管理、LRU、清理与离线失败反馈。播放中清理不能破坏 DataSource 或 Service 生命周期。
- 只有已确认完整可播的数据才可宣称“离线可播”：必须有相同歌曲/档位、清单计数、断网完整重播、LRU 和清理验证。`SongUrlFetcher` 的 5 分钟 URL 记忆与 gapless 预载都不是离线缓存。
- #44 在真机断网重播验证前不关闭；USB DAC 独占需额外能力矩阵，media3 offload 或日志里的 `USB` 设备名均不构成 bit-perfect 证据。

## 4. LX / 第三方来源：不捆绑代码，内置边界

考察对象：<https://github.com/pdone/lx-music-source>。2026-12-17 通过仓库元数据及 README 核对：

- 它聚合多组可长期变更、常混淆压缩的 JS，并提供在线导入链接；这不是可安全放入 Stable 的固定依赖。
- GitHub `license` 元数据是 `null`，仓库没有总 LICENSE；文件头部的作者/来源字段不是通用再分发许可。也不能由“公开仓库”推断音乐/API 使用授权。
- 许可、上游逐文件权利、音乐服务条款和更新源是四层独立事项，必须逐项验证。

### 建议的优雅集成

内置的是**可选的用户自供源适配层**，而不是 pdone 的脚本、音源清单、账号或静默更新器。

- 首次启动全局 OFF，每源 OFF，请求 OFF；用户主动导入并查看来源地址、权限、隐私/许可说明后逐项启用。无后台静默拉取或更新。
- 不信任脚本提供的 UI、Intent、URI 或进程指令。宿主只接受 schema 校验后的元数据、音源地址和超时/网络约束；输出标注来源，错误隔离。
- 若未来需要兼容 LX JS，使用无 Android bridge 的隔离引擎和最小宿主 API；禁止 dex/APK 动态加载、WebView JS bridge、shell、任意的文件/content URI 访问。
- 网络由宿主代理：HTTPS、允许的 host 清单、重定向/响应体/超时/并发限制；localhost/LAN 默认拒绝。请求会泄露 IP 与选曲意图，启用前明确披露。
- 由外部 source 提供的 cookie 仅属于那个 source profile，不与 NetEase cookie、WebView、播放历史、曲库或系统备份共享。日志剥离 query 签名、Authorization、Cookie、本地 URI 和听歌查询。
- 更新需固定 hash、重审权限和用户确认；不把 `latest.js` 当版本锁定。

## 5. 独立版本 / Stable 闸门

`pdone/lx-music-source` **不进入本轮 Stable**。后续独立版本须另立产物、applicationId、签名、版本线、隐私说明、第三方 notices 和可选源状态；不复用 Ncrust 主导航里的未脱敏账号信任状态。

本轮先完成 Android Issue 修复与动态/性能证据，再小规模实现纯 identity + SAF + resolver，测试混合队列、后台与 Auto。未经这组验收，宁可交付本地能力设计，也不把“能播放一个本地 URI”冒充集成本地音乐。

可量化发布证据至少包括：真实交互录屏（包含中间帧）、Macrobenchmark/Perfetto、可取消拖拽结尾、宽屏 anchor、进程恢复、无 UI 推送和 mixed-source ID 冲突测试。软件模拟器只作功能/相对变化证据，不冒充实体手机的帧率或蓝牙音频证明。
