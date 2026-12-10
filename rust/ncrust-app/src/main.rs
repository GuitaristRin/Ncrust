// Ncrust Linux 入口：元素树外壳。
//
// 应用只实现 `TreeApp`；窗口、输入、IME、焦点与重绘由 kanesumi-harness 承担。

#[cfg(target_os = "linux")]
fn main() {
    let mut host = kanesumi_harness::TreeHost::new(ncrust_app::NcrustApp::new());
    // 系统外观（深浅 / 强调色）与通知走平台服务；没有会话总线时自动退化。
    host.enable_platform();
    kanesumi_harness::platform::run(Box::leak(Box::new(host)));
}

#[cfg(not(target_os = "linux"))]
fn main() {
    println!("Ncrust Linux 仅支持 Linux 目标");
}
