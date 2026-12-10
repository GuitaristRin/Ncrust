// Ncrust Linux 入口：元素树外壳。
//
// 应用只实现 `TreeApp`；窗口、输入、IME、焦点与重绘由 kanesumi-harness 承担。

#[cfg(target_os = "linux")]
fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.get(1).map(String::as_str) == Some("--web-login") {
        let path = args.get(2).cloned().unwrap_or_default();
        ncrust_app::web_login::run(&path);
    }
    let mut host = kanesumi_harness::TreeHost::new(ncrust_app::NcrustApp::new());
    // 系统外观（深浅 / 强调色）与通知走平台服务；没有会话总线时自动退化。
    host.enable_platform();
    kanesumi_harness::platform::run(Box::leak(Box::new(host)));
}

#[cfg(not(target_os = "linux"))]
fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.get(1).map(String::as_str) == Some("--web-login") {
        let path = args.get(2).cloned().unwrap_or_default();
        ncrust_app::web_login::run(&path);
    }
    println!("Ncrust Linux 仅支持 Linux 目标");
}
