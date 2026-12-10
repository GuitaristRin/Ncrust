// Ncrust Linux —— Kanesumi 0.2 元素树（TreeApp）之上的客户端。
//
// 界面一律走 `TreeApp` + 元素树 + 标准控件（NavigationView / ListView / GridView /
// TextBox / Slider …），不手算矩形、不写命中函数 —— 与 WinUI 的用法同构。
// 协议与业务规则在 `ncrust-core`，音频输出在 `audio`，网络工作线程在 `net`。

pub mod audio;
pub mod config;
pub mod net;
pub mod strings;
pub mod theme;
pub mod ui;
pub mod web_login;

pub use ui::NcrustApp;
