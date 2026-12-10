//! 独立 WebKitGTK 登录窗口（对齐 Windows 的 WebView2 网页登录）。
//!
//! 主进程用 `--web-login <cookie-path>` 拉起同一个可执行文件；这里只负责开窗、加载
//! 网易云登录页，读到非空 `MUSIC_U` 后把整串 cookie 原子写入文件并退出。会话是否真的
//! 有效由主进程再调一次 `account` 校验，不能只凭 cookie 名字判断（Windows 同款处理）。

use gtk::prelude::*;
use webkit2gtk::{CookieManagerExt, WebContextExt, WebViewExt};

const LOGIN_URL: &str = "https://music.163.com/#/login";

pub fn run(cookie_path: &str) -> ! {
    if gtk::init().is_err() {
        eprintln!("gtk 初始化失败");
        std::process::exit(2);
    }

    let window = gtk::Window::new(gtk::WindowType::Toplevel);
    window.set_title("Ncrust · 登录");
    window.set_default_size(960, 720);
    window.connect_destroy(|_| gtk::main_quit());

    let Some(context) = webkit2gtk::WebContext::default() else {
        eprintln!("WebKit WebContext 初始化失败");
        std::process::exit(2);
    };
    let view = webkit2gtk::WebView::with_context(&context);
    view.load_uri(LOGIN_URL);
    window.add(&view);
    window.show_all();

    let path = cookie_path.to_string();
    if let Some(manager) = context.cookie_manager() {
        glib::timeout_add_seconds_local(1, move || {
            let manager = manager.clone();
            let path = path.clone();
            manager.cookies(
                "https://music.163.com",
                gio::Cancellable::NONE,
                move |result| {
                    let Ok(cookies) = result else { return };
                    let mut jar = Vec::new();
                    let mut has_session = false;
                    for mut cookie in cookies {
                        let name = cookie.name().map(|v| v.to_string()).unwrap_or_default();
                        let value = cookie.value().map(|v| v.to_string()).unwrap_or_default();
                        if name.is_empty() {
                            continue;
                        }
                        if name == "MUSIC_U" && !value.is_empty() {
                            has_session = true;
                        }
                        jar.push(format!("{name}={value}"));
                    }
                    if has_session {
                        // 写临时文件再 rename，父进程轮询时不会读到半截 cookie。
                        let tmp = format!("{path}.tmp");
                        if std::fs::write(&tmp, jar.join("; ")).is_ok() {
                            let _ = std::fs::rename(&tmp, &path);
                        }
                        gtk::main_quit();
                    }
                },
            );
            glib::ControlFlow::Continue
        });
    }

    gtk::main();
    std::process::exit(0);
}
