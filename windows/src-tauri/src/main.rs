#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use axum::{
    body::Body,
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        Query, State,
    },
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::{get, post},
    Router,
};
use futures_util::StreamExt;
use rand::Rng;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{
    collections::hash_map::DefaultHasher,
    hash::{Hash, Hasher},
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicUsize, Ordering},
        Arc, Mutex,
    },
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tauri::{
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, Manager, State as TauriState, WindowEvent,
};
use tokio::{io::AsyncWriteExt, sync::broadcast};

const PORT: u16 = 8765;

#[derive(Clone)]
struct AppState {
    app: AppHandle,
    code: Arc<String>,
    tx: broadcast::Sender<String>,
    last: Arc<Mutex<u64>>,
    conns: Arc<AtomicUsize>,
}

#[derive(Clone, Serialize)]
struct PairingInfo {
    address: String,
    code: String,
    qr: String,
}

fn hash(s: &str) -> u64 {
    let mut h = DefaultHasher::new();
    s.hash(&mut h);
    h.finish()
}

fn envelope(kind: &str, payload: Value) -> String {
    let ts = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0) as u64;
    json!({ "v": 1, "id": ts.to_string(), "type": kind, "ts": ts, "payload": payload }).to_string()
}

fn log(st: &AppState, msg: String) {
    let _ = st.app.emit("eco-log", msg);
}

fn status(st: &AppState) {
    let n = st.conns.load(Ordering::SeqCst);
    let s = if n > 0 { format!("Connected ({n})") } else { "Waiting for phone".to_string() };
    let _ = st.app.emit("eco-status", s);
}

fn save_dir() -> PathBuf {
    dirs::download_dir().unwrap_or_else(|| PathBuf::from(".")).join("Nothing Eco")
}

#[tauri::command]
fn get_pairing(p: TauriState<PairingInfo>) -> PairingInfo {
    p.inner().clone()
}

#[tauri::command]
fn open_folder() {
    let d = save_dir();
    let _ = std::fs::create_dir_all(&d);
    #[cfg(target_os = "windows")]
    {
        let _ = std::process::Command::new("explorer").arg(&d).spawn();
    }
}

// ---------- clipboard ----------

fn watch_clipboard(st: AppState) {
    std::thread::spawn(move || loop {
        std::thread::sleep(Duration::from_millis(600));
        let text = arboard::Clipboard::new().ok().and_then(|mut c| c.get_text().ok());
        let Some(t) = text else { continue };
        if t.is_empty() {
            continue;
        }
        let h = hash(&t);
        let changed = {
            let mut last = st.last.lock().unwrap();
            if *last != h {
                *last = h;
                true
            } else {
                false
            }
        };
        if changed && st.conns.load(Ordering::SeqCst) > 0 {
            let _ = st.tx.send(envelope("clip.set", json!({ "text": t })));
            log(&st, format!("PC to phone: {}", t.chars().take(40).collect::<String>()));
        }
    });
}

fn set_clipboard(text: String) {
    tokio::task::spawn_blocking(move || {
        if let Ok(mut c) = arboard::Clipboard::new() {
            let _ = c.set_text(text);
        }
    });
}

// ---------- server ----------

async fn serve(st: AppState) {
    let app = Router::new()
        .route("/ws", get(ws_handler))
        .route("/upload", post(upload))
        .with_state(st.clone());
    match tokio::net::TcpListener::bind(("0.0.0.0", PORT)).await {
        Ok(l) => {
            let _ = axum::serve(l, app).await;
        }
        Err(e) => log(&st, format!("Could not start the server: {e}")),
    }
}

async fn ws_handler(ws: WebSocketUpgrade, State(st): State<AppState>) -> Response {
    ws.on_upgrade(move |s| ws_loop(s, st))
}

async fn ws_loop(mut socket: WebSocket, st: AppState) {
    // The first message must be a hello that carries the pairing code.
    let hello: Option<Value> = match socket.recv().await {
        Some(Ok(Message::Text(t))) => serde_json::from_str(&t).ok(),
        _ => None,
    };
    let ok = hello
        .as_ref()
        .map(|v| v["type"] == "hello" && v["payload"]["code"].as_str() == Some(st.code.as_str()))
        .unwrap_or(false);
    if !ok {
        log(&st, "Rejected a connection with a wrong pairing code".into());
        let _ = socket.close().await;
        return;
    }
    let device = hello
        .and_then(|v| v["payload"]["device"].as_str().map(String::from))
        .unwrap_or_else(|| "Phone".into());
    st.conns.fetch_add(1, Ordering::SeqCst);
    status(&st);
    log(&st, format!("{device} connected"));

    let mut rx = st.tx.subscribe();
    loop {
        tokio::select! {
            msg = socket.recv() => match msg {
                Some(Ok(Message::Text(t))) => on_message(&st, &t),
                Some(Ok(Message::Close(_))) | Some(Err(_)) | None => break,
                _ => {}
            },
            Ok(text) = rx.recv() => {
                if socket.send(Message::Text(text)).await.is_err() { break; }
            }
        }
    }
    st.conns.fetch_sub(1, Ordering::SeqCst);
    status(&st);
    log(&st, format!("{device} disconnected"));
}

fn on_message(st: &AppState, raw: &str) {
    let Ok(v) = serde_json::from_str::<Value>(raw) else { return };
    if v["type"] == "clip.set" {
        if let Some(t) = v["payload"]["text"].as_str() {
            *st.last.lock().unwrap() = hash(t);
            set_clipboard(t.to_string());
            log(st, format!("Phone to PC: {}", t.chars().take(40).collect::<String>()));
        }
    }
}

#[derive(Deserialize)]
struct UpQuery {
    name: String,
    code: String,
}

async fn upload(State(st): State<AppState>, Query(q): Query<UpQuery>, body: Body) -> Response {
    if q.code != *st.code {
        return (StatusCode::UNAUTHORIZED, "Wrong pairing code").into_response();
    }
    let dir = save_dir();
    if tokio::fs::create_dir_all(&dir).await.is_err() {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    }
    // Keep only the file name so a request can never write outside the folder.
    let base = Path::new(&q.name)
        .file_name()
        .map(|s| s.to_string_lossy().to_string())
        .unwrap_or_else(|| "file".into());
    let mut path = dir.join(&base);
    let mut n = 1;
    while path.exists() {
        path = dir.join(format!("{n}-{base}"));
        n += 1;
    }
    let Ok(mut f) = tokio::fs::File::create(&path).await else {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    };
    let mut stream = body.into_data_stream();
    while let Some(chunk) = stream.next().await {
        match chunk {
            Ok(b) => {
                if f.write_all(&b).await.is_err() {
                    return StatusCode::INTERNAL_SERVER_ERROR.into_response();
                }
            }
            Err(_) => return StatusCode::BAD_REQUEST.into_response(),
        }
    }
    log(&st, format!("Received {}", path.file_name().unwrap_or_default().to_string_lossy()));
    StatusCode::OK.into_response()
}

// ---------- app ----------

fn show_main(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

fn main() {
    let code = rand::thread_rng().gen_range(100000..1_000_000).to_string();
    let ip = local_ip_address::local_ip().map(|i| i.to_string()).unwrap_or_else(|_| "127.0.0.1".into());
    let address = format!("{ip}:{PORT}");
    let qr = qrcode::QrCode::new(format!("nothingeco://{address}/{code}"))
        .map(|q| q.render::<qrcode::render::svg::Color>().min_dimensions(200, 200).build())
        .unwrap_or_default();
    let info = PairingInfo { address, code: code.clone(), qr };
    let (tx, _) = broadcast::channel::<String>(32);

    tauri::Builder::default()
        .manage(info)
        .invoke_handler(tauri::generate_handler![get_pairing, open_folder])
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                api.prevent_close();
                let _ = window.hide();
            }
        })
        .setup(move |app| {
            #[cfg(target_os = "windows")]
            {
                if let Some(w) = app.get_webview_window("main") {
                    if window_vibrancy::apply_mica(&w, Some(true)).is_err() {
                        let _ = window_vibrancy::apply_acrylic(&w, Some((10, 10, 10, 140)));
                    }
                }
            }

            let open = MenuItem::with_id(app, "show", "Open Nothing Eco", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&open, &quit])?;
            TrayIconBuilder::new()
                .icon(app.default_window_icon().unwrap().clone())
                .tooltip("Nothing Eco")
                .menu(&menu)
                .on_menu_event(|app, e| match e.id.as_ref() {
                    "show" => show_main(app),
                    "quit" => app.exit(0),
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = event {
                        show_main(tray.app_handle());
                    }
                })
                .build(app)?;

            let st = AppState {
                app: app.handle().clone(),
                code: Arc::new(code.clone()),
                tx: tx.clone(),
                last: Arc::new(Mutex::new(0)),
                conns: Arc::new(AtomicUsize::new(0)),
            };
            watch_clipboard(st.clone());
            tauri::async_runtime::spawn(serve(st));
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("Nothing Eco failed to start");
}
