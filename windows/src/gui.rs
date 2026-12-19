//! The window: a web view showing ui.html. The page sends commands as JSON; four times a second
//! the page is handed `engine::snapshot()` if it changed.
use crate::engine::{self, Shared};
use std::path::PathBuf;
use std::time::Duration;
use tao::dpi::LogicalSize;
use tao::event::{Event, WindowEvent};
use tao::event_loop::{ControlFlow, EventLoopBuilder};
use tao::window::{Icon, WindowBuilder};
use windows::core::PCWSTR;
use windows::Win32::UI::WindowsAndMessaging::{MessageBoxW, MB_ICONERROR, MB_OK};
use wry::{DragDropEvent, WebContext, WebViewBuilder};

const UI_HTML: &str = include_str!("ui.html");
const ICON_PNG: &[u8] = include_bytes!("../icon-256.png");

pub fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

pub fn message_box(text: &str) {
    unsafe {
        MessageBoxW(None, PCWSTR(wide(text).as_ptr()), PCWSTR(wide("Air Fiber").as_ptr()), MB_OK | MB_ICONERROR);
    }
}

pub fn icon() -> Option<Icon> {
    let mut reader = png::Decoder::new(std::io::Cursor::new(ICON_PNG)).read_info().ok()?;
    let mut buf = vec![0; reader.output_buffer_size()?];
    let info = reader.next_frame(&mut buf).ok()?;
    buf.truncate(info.buffer_size());
    Icon::from_rgba(buf, info.width, info.height).ok()
}

/// JSON that is safe to paste into a script.
pub fn js(value: &serde_json::Value) -> String {
    value.to_string().replace('<', "\\u003c").replace('\u{2028}', "\\u2028").replace('\u{2029}', "\\u2029")
}

pub const NO_WEBVIEW: &str = "Air Fiber needs Microsoft Edge WebView2, which this PC does not have.\n\nInstall \"WebView2 Runtime\" from microsoft.com, then open Air Fiber again.";

pub fn run(engine: Shared, paths: Vec<PathBuf>) {
    let event_loop = EventLoopBuilder::<String>::with_user_event().build();
    let window = WindowBuilder::new()
        .with_title("Air Fiber")
        .with_inner_size(LogicalSize::new(440.0, 720.0))
        .with_min_inner_size(LogicalSize::new(380.0, 520.0))
        .with_window_icon(icon())
        .build(&event_loop)
        .expect("window");

    let mut context = WebContext::new(Some(engine::data_dir().join("WebView")));
    let ipc = event_loop.create_proxy();
    let drag = event_loop.create_proxy();
    let dropped = engine.clone();
    let built = WebViewBuilder::new_with_web_context(&mut context)
        .with_html(UI_HTML)
        .with_ipc_handler(move |req| {
            let _ = ipc.send_event(req.body().clone());
        })
        .with_drag_drop_handler(move |event| {
            match event {
                DragDropEvent::Enter { .. } => {
                    let _ = drag.send_event("dragenter".into());
                }
                DragDropEvent::Leave => {
                    let _ = drag.send_event("dragleave".into());
                }
                DragDropEvent::Drop { paths, .. } => {
                    let _ = drag.send_event("dragleave".into());
                    engine::add_paths(&dropped, paths);
                }
                _ => {}
            }
            true
        })
        .build(&window);
    let webview = match built {
        Ok(w) => w,
        Err(_) => return message_box(NO_WEBVIEW),
    };

    let ticker = event_loop.create_proxy();
    std::thread::spawn(move || loop {
        std::thread::sleep(Duration::from_millis(250));
        if ticker.send_event("tick".into()).is_err() {
            break;
        }
    });

    let mut startup = Some(paths);
    let mut ready = false;
    let mut last = String::new();
    event_loop.run(move |event, _, control_flow| {
        *control_flow = ControlFlow::Wait;
        match event {
            Event::UserEvent(msg) => match msg.as_str() {
                "tick" => {
                    if ready {
                        let snap = js(&engine::snapshot(&engine));
                        if snap != last {
                            let _ = webview.evaluate_script(&format!("render({snap})"));
                            last = snap;
                        }
                    }
                }
                "dragenter" => {
                    let _ = webview.evaluate_script("dragging(true)");
                }
                "dragleave" => {
                    let _ = webview.evaluate_script("dragging(false)");
                }
                _ => {
                    let cmd: serde_json::Value = serde_json::from_str(&msg).unwrap_or_default();
                    match cmd["cmd"].as_str().unwrap_or("") {
                        "ready" => {
                            ready = true;
                            last.clear();
                            engine::search(&engine);
                            if let Some(paths) = startup.take() {
                                engine::add_paths(&engine, paths);
                            }
                        }
                        "search" => engine::search(&engine),
                        "select" => engine::select(&engine, cmd["host"].as_str().unwrap_or("")),
                        "addHost" => engine::add_host(&engine, cmd["host"].as_str().unwrap_or("")),
                        "cancel" => engine::cancel(&engine),
                        "clear" => engine::clear(&engine),
                        "retry" => engine::retry(&engine),
                        "pick" | "pickFolder" => {
                            // The Windows file window blocks until closed, so it gets its own thread.
                            let folder = cmd["cmd"] == "pickFolder";
                            let engine = engine.clone();
                            std::thread::spawn(move || {
                                let dialog = rfd::FileDialog::new().set_title(if folder { "Choose a folder to send" } else { "Choose files to send" });
                                let picked = if folder { dialog.pick_folders() } else { dialog.pick_files() };
                                if let Some(paths) = picked {
                                    engine::add_paths(&engine, paths);
                                }
                            });
                        }
                        _ => {}
                    }
                }
            },
            Event::WindowEvent { event: WindowEvent::CloseRequested, .. } => {
                engine::cancel(&engine);
                *control_flow = ControlFlow::Exit;
            }
            _ => {}
        }
    });
}
