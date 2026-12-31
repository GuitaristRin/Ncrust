# Ncrust 发布索引

Ncrust 在同一个仓库里发布多个平台，各平台**版本线独立**。发布走**滚动多平台班次
（release train）**：一个 Release 装载当日各平台的最新版资产，tag 形如
`CrateStack-YYYYMMDD<序号>`（如 `CrateStack-20260928A`），GitHub 的「Latest」徽章即指向
当前班次。班次内附 [`manifest.json`](https://github.com/GuitaristRin/Ncrust/releases/download/CrateStack-20260928A/manifest.json)
（版本 × 资产清单，机器可读），产物命名规范 `ncrust-[平台]-[架构]-[版本]`。

> 历史版本按平台独立 tag 发布（`v1.3.1`、`win-v1.0.0` 等），旧资产链接保持有效。
> 某平台的最新版一律以本表为准，**不要看 Latest 徽章判断**——徽章只指向最近一班。

## 各平台最新版

| 平台 | 版本 | 所在班次 | 下载 | 日期 |
|---|---|---|---|---|
| Android（通用包） | 1.5.1 | [`CrateStack-20261231A`](https://github.com/GuitaristRin/Ncrust/releases/tag/CrateStack-20261231A) | [`ncrust-android-universal-1.5.1.apk`](https://github.com/GuitaristRin/Ncrust/releases/download/CrateStack-20261231A/ncrust-android-universal-1.5.1.apk) | 2026-12-31 |
| Windows（UWP，x64） | 1.0.6 | [`CrateStack-20261231A`](https://github.com/GuitaristRin/Ncrust/releases/tag/CrateStack-20261231A) | [`.appinstaller`](https://github.com/GuitaristRin/Ncrust/releases/download/CrateStack-20261231A/ncrust-windows-x86_64-1.0.6.appinstaller) · [`.msix`](https://github.com/GuitaristRin/Ncrust/releases/download/CrateStack-20261231A/ncrust-windows-x86_64-1.0.6.msix) · [`.cer`](https://github.com/GuitaristRin/Ncrust/releases/download/CrateStack-20261231A/ncrust-windows-x86_64-1.0.6.cer) | 2026-12-31 |
| Windows Phone（Lumia 950 等） | — | — | — | 计划中 |
| Linux（x86_64，Wayland） | 0.1.0 | [`CrateStack-20261210A`](https://github.com/GuitaristRin/Ncrust/releases/tag/CrateStack-20261210A) | [`ncrust-linux-x86_64-0.1.0.tar.gz`](https://github.com/GuitaristRin/Ncrust/releases/download/CrateStack-20261210A/ncrust-linux-x86_64-0.1.0.tar.gz) · [AUR `ncrust-bin`](https://aur.archlinux.org/packages/ncrust-bin) | 2026-12-10 |
| macOS | — | — | — | 计划中 |

> 注意：`CrateStack-20261015A` 里的 Android 1.4.0 与 Windows 1.0.2 都**不含**次日提交的
> 「收藏写入体补 checkToken」修复（`4410100` / `142e908`，2026-10-16）——这两个版本上
> 「收藏隔天消失」依旧存在，修复随 1.4.1 / 1.0.3 发布。

> 2026-11-15：班次 `CrateStack-20261115A`（Android 1.4.3 / Windows 1.0.4）已发布。Android 1.4.2 未发布过，1.4.3 包含 1.4.1 之后的全部改动。
>
> 2026-12-10：班次 `CrateStack-20261210A` 已公开发布，装载 **Android 1.5.0**、**Windows 1.0.5** 与
> **Linux 0.1.0**（首个对外版本）。Windows 1.0.5 覆盖 1.0.4 之后的亚克力播放卡片与独立标题栏层、
> 睡眠定时器自定义时长、#45 第二轮（凭据落盘可回滚、失效不再删凭据、轮换合并加锁与会话校验）
> 与播放状态 / 缓冲诊断日志；签名证书与 1.0.4 相同（指纹 `DA20E89D234D8AD5381CBF71BED91D6F7AD9B26D`），
> 已信任过旧证书的机器无需重新安装 `.cer`。Linux 只提供 x86_64 tar.gz。

> 2026-12-31：班次 `CrateStack-20261231A` 已公开发布，装载 **Android 1.5.1** 与 **Windows 1.0.6**，并原样带上
> Linux 0.1.0。两端签名证书与上一版相同，可直接覆盖升级。

本表于 2026-12-31 按 GitHub Releases 核对：`CrateStack-20261231A` 为 `isDraft=false`、`isPrerelease=false`，发布于 10:42:26 UTC。相同版本号的主干源码可能继续变化，具体功能以班次说明与发布资产为准。发布时更新本表。

## 版本与班次

- 滚动班次 tag：`CrateStack-YYYYMMDD<A..Z>`（同日多班依次编号），每班装载当时各平台
  最新版资产；班次内附 `manifest.json`，程序化检查以它为准。
- 资产命名：`ncrust-[平台]-[架构]-[版本]`，如 `ncrust-android-universal-1.3.2.apk`、
  `ncrust-windows-x86_64-1.0.0.msix`。
- 各平台版本号字段各自维护。Android 唯一来源 `app/build.gradle.kts` 的
  `versionName` / `versionCode`；Windows 唯一来源 `Package.appxmanifest` 的
  `Identity Version`（`X.Y.Z.0`，第 4 段是开发构建号）。
- 修复类改动允许**不 bump 版本号、原地更换班次里的同名资产**（先例：2026-09-28 晚更换
  Android 1.3.2 修复冷启动闪退），但必须在 Release 说明里注明更换时间与原因，
  并同步本表。
- **原地换包 ≠ 应用内更新。** 应用内检查只认**严格高于当前版本**的版本，安装又要求
  `versionCode` 高于已安装值；同名同版本资产原地替换后版本号没变，**已安装用户的应用内
  更新不会发现它**，只能由用户手动到 Release 页下载重装。**要让已安装用户通过应用内
  更新收到这次修复，必须把 `versionName`、`versionCode` 与资产名里的版本段三者一起递增。**
  该契约由跨端夹具 `spec/fixtures/update/releases.json`（`update.train.same-version`）锁死，
  不要把应用内检查改成支持同版本更新。

## Linux 下载与运行

- Arch Linux：`yay -S ncrust-bin`（AUR 包 `ncrust-bin`，维护者 Takahashi Rinta）。
- 通用资产：`ncrust-linux-x86_64-0.1.0.tar.gz`（内含 `ncrust` 二进制、`README.md`、`AGENTS.md`）。
- 解压后在 Wayland 会话中直接运行 `./ncrust`；首次启动不需要配置文件。
- 运行依赖：GTK3 与 WebKitGTK 4.1（网页登录用），PipeWire 或 ALSA 音频输出。
  没有 WebKitGTK 时扫码登录仍可用。
- 边界：只读账号数据（不做收藏 / 歌单写入）、无托盘与全局媒体键、界面仅简体中文、
  无艺术家详情页；详见 `rust/README.md`。

## Windows 下载与更新

- Windows 每班发布三样：**签名 MSIX** + **`.appinstaller`** + **公开证书 `.cer`**。
- **请用 `.appinstaller` 安装**：只有经它安装的包，系统的 App Installer 才会自动更新；
  直接装 `.msix` 的没有更新源，永远不会自动更新。
- 首次安装需要信任自签证书，且必须装进**机器级**存储：MSIX 的签名校验由 SYSTEM 上下文
  执行、查「本地计算机」证书存储，只装「当前用户」照样 `0x800B0109` 拒装（2026-10-21
  事件日志实测）。用**管理员** PowerShell 运行
  `windows/tools/release/install-cert.ps1 -CerPath <下载的 .cer>`，或 `certlm.msc` →
  受信任人 → 导入。若日后换成正规代码签名证书，这一步就不需要了。
- 应用内提供「**检查更新 + 一键安装**」：启动静默检查（6 小时缓存），或在「设置 → 关于」手动检查；
  发现新版会**下载 `.appinstaller` 并交给系统的 App Installer** 完成安装。UWP 无法静默自装，
  真正在后台自动更新的是 `.appinstaller` 的 `<UpdateSettings>`（所以务必用 `.appinstaller` 安装）。
- 发布脚本：`windows/tools/release/release.ps1`（编译 + 签名 + 生成 `.appinstaller` + 导出 `.cer`）；
  证书信任：`windows/tools/release/install-cert.ps1`。
- 包身份（`Identity Name` + `Publisher = CN=TakahashiRinta`）永不改变；改了会导致老版本无法升级。

详细规则见 `windows/AGENTS.md` 的「版本与发布」。
