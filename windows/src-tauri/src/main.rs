#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use axum::{
    body::Body,
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        Path as AxPath, Query, State,
    },
    http::{header, StatusCode},
    response::{IntoResponse, Response},
    routing::{get, post},
    Router,
};
use axum_server::tls_rustls::RustlsConfig;
use base64::Engine as _;
use futures_util::StreamExt;
use rand::Rng;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    collections::{hash_map::DefaultHasher, HashMap},
    net::SocketAddr,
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
    AppHandle, Emitter, LogicalPosition, LogicalSize, Manager, State as TauriState, WindowEvent,
};
use tokio::{io::AsyncWriteExt, sync::broadcast};
use tokio_util::io::ReaderStream;

const PORT: u16 = 8765;

#[derive(Clone)]
struct AppState {
    app: AppHandle,
    code: Arc<String>,
    tx: broadcast::Sender<String>,
    last: Arc<Mutex<u64>>,
    conns: Arc<AtomicUsize>,
    offers: Arc<Mutex<HashMap<String, PathBuf>>>,
}

#[derive(Clone, Serialize)]
struct PairingInfo {
    address: String,
    alt: String,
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

struct Identity {
    cert: String,
    key: String,
    fp: String,
    code: String,
}

fn data_dir() -> PathBuf {
    dirs::data_local_dir().unwrap_or_else(|| PathBuf::from(".")).join("NothingEco")
}

/// The certificate and pairing code are created once and kept, so a paired phone reconnects after restarts.
fn load_identity() -> Identity {
    let d = data_dir();
    let _ = std::fs::create_dir_all(&d);
    let read = |n: &str| std::fs::read_to_string(d.join(n)).ok();
    if let (Some(cert), Some(key), Some(fp), Some(code)) =
        (read("cert.pem"), read("key.pem"), read("fp.txt"), read("code.txt"))
    {
        return Identity { cert, key, fp: fp.trim().to_string(), code: code.trim().to_string() };
    }
    let ck = rcgen::generate_simple_self_signed(vec!["nothing-eco.local".to_string()])
        .expect("could not create a certificate");
    let cert = ck.cert.pem();
    let key = ck.key_pair.serialize_pem();
    let der: &[u8] = ck.cert.der();
    let fp: String = Sha256::digest(der).iter().map(|b| format!("{b:02x}")).collect();
    let code = rand::thread_rng().gen_range(10_000_000..100_000_000).to_string();
    let _ = std::fs::write(d.join("cert.pem"), &cert);
    let _ = std::fs::write(d.join("key.pem"), &key);
    let _ = std::fs::write(d.join("fp.txt"), &fp);
    let _ = std::fs::write(d.join("code.txt"), &code);
    Identity { cert, key, fp, code }
}

fn save_dir() -> PathBuf {
    dirs::download_dir().unwrap_or_else(|| PathBuf::from(".")).join("Nothing Eco")
}

#[tauri::command]
fn get_pairing(p: TauriState<PairingInfo>) -> PairingInfo {
    p.inner().clone()
}

#[tauri::command]
fn send_files(paths: Vec<String>, st: TauriState<AppState>) {
    for p in paths {
        let path = PathBuf::from(&p);
        let Ok(meta) = std::fs::metadata(&path) else { continue };
        if !meta.is_file() {
            log(&st, "Folders can't be sent yet".into());
            continue;
        }
        if st.conns.load(Ordering::SeqCst) == 0 {
            log(&st, "No phone connected".into());
            return;
        }
        let name = path
            .file_name()
            .map(|s| s.to_string_lossy().to_string())
            .unwrap_or_else(|| "file".into());
        let id = format!("{:x}", rand::thread_rng().gen::<u64>());
        st.offers.lock().unwrap().insert(id.clone(), path);
        let _ = st.tx.send(envelope("file.offer", json!({ "id": id, "name": name, "size": meta.len() })));
        log(&st, format!("Sending {name} to phone"));
    }
}

#[tauri::command]
fn to_phone(kind: String, payload: Value, st: TauriState<AppState>) {
    const ALLOWED: [&str; 16] = [
        "notif.dismiss", "notif.reply", "sms.threads.get", "sms.thread.get", "sms.send", "call.answer", "call.end",
        "screen.stop", "screen.key", "input.tap", "input.swipe", "input.key", "input.text", "hp.get",
        "phone.ring", "phone.stop",
    ];
    if !ALLOWED.contains(&kind.as_str()) {
        return;
    }
    if st.conns.load(Ordering::SeqCst) == 0 {
        log(&st, "No phone connected".into());
        return;
    }
    let _ = st.tx.send(envelope(&kind, payload));
}

/// Shows the small popup window in the bottom-right corner, sized to its content.
#[tauri::command]
fn popup_show(app: AppHandle, height: f64) {
    let Some(w) = app.get_webview_window("popup") else { return };
    let width = 380.0;
    let _ = w.set_size(LogicalSize::new(width, height));
    if let Ok(Some(m)) = w.primary_monitor() {
        let sf = m.scale_factor();
        let x = m.size().width as f64 / sf - width - 16.0;
        let y = m.size().height as f64 / sf - height - 64.0;
        let _ = w.set_position(LogicalPosition::new(x, y));
    }
    let _ = w.show();
}

#[tauri::command]
fn popup_hide(app: AppHandle) {
    if let Some(w) = app.get_webview_window("popup") {
        let _ = w.hide();
    }
}

/// Lists Bluetooth devices connected to this PC that report a battery level (as JSON).
#[tauri::command]
async fn pc_headphones() -> String {
    tokio::task::spawn_blocking(|| {
        #[cfg(target_os = "windows")]
        {
            use std::os::windows::process::CommandExt;
            let script = r#"$r = @(Get-PnpDevice -Class Bluetooth -PresentOnly -ErrorAction SilentlyContinue | Where-Object { $_.InstanceId -like 'BTHENUM\DEV_*' -or $_.InstanceId -like 'BTHLE\DEV_*' } | ForEach-Object { $p = Get-PnpDeviceProperty -InstanceId $_.InstanceId -KeyName '{104EA319-6EE2-4701-BD47-8DDBF425BBE5} 2' -ErrorAction SilentlyContinue; if ($p -and $p.Data -ne $null) { [pscustomobject]@{ name = $_.FriendlyName; battery = [int]$p.Data } } }); ConvertTo-Json -InputObject $r -Compress"#;
            if let Ok(o) = std::process::Command::new("powershell")
                .args(["-NoProfile", "-NonInteractive", "-Command", script])
                .creation_flags(0x0800_0000)
                .output()
            {
                let t = String::from_utf8_lossy(&o.stdout).trim().to_string();
                if t.starts_with('[') {
                    return t;
                }
            }
        }
        "[]".to_string()
    })
    .await
    .unwrap_or_else(|_| "[]".to_string())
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
            let _ = st.app.emit("eco-clip", json!({ "from": "pc", "text": t }).to_string());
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

async fn serve(st: AppState, id: Identity) {
    let _ = rustls::crypto::ring::default_provider().install_default();
    let app = Router::new()
        .route("/ws", get(ws_handler))
        .route("/upload", post(upload))
        .route("/dl/:id", get(download))
        .with_state(st.clone());
    let cfg = match RustlsConfig::from_pem(id.cert.into_bytes(), id.key.into_bytes()).await {
        Ok(c) => c,
        Err(e) => {
            log(&st, format!("Could not load the certificate: {e}"));
            return;
        }
    };
    let addr = SocketAddr::from(([0, 0, 0, 0], PORT));
    if let Err(e) = axum_server::bind_rustls(addr, cfg).serve(app.into_make_service()).await {
        log(&st, format!("Could not start the server: {e}"));
    }
}

#[derive(Deserialize)]
struct DlQuery {
    code: String,
}

async fn download(State(st): State<AppState>, AxPath(id): AxPath<String>, Query(q): Query<DlQuery>) -> Response {
    if q.code != *st.code {
        return (StatusCode::UNAUTHORIZED, "Wrong pairing code").into_response();
    }
    let path = st.offers.lock().unwrap().get(&id).cloned();
    let Some(path) = path else { return StatusCode::NOT_FOUND.into_response() };
    let Ok(f) = tokio::fs::File::open(&path).await else { return StatusCode::NOT_FOUND.into_response() };
    let len = f.metadata().await.map(|m| m.len()).unwrap_or(0);
    let mut resp = Response::new(Body::from_stream(ReaderStream::new(f)));
    resp.headers_mut().insert(header::CONTENT_LENGTH, len.into());
    resp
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
                Some(Ok(Message::Binary(b))) => on_binary(&st, &b),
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

/// Screen video from the phone. The window decodes it, so it is passed on as base64.
fn on_binary(st: &AppState, b: &[u8]) {
    let s = base64::engine::general_purpose::STANDARD.encode(b);
    let _ = st.app.emit_to("main", "eco-frame", s);
}

fn on_message(st: &AppState, raw: &str) {
    let Ok(v) = serde_json::from_str::<Value>(raw) else { return };
    let kind = v["type"].as_str().unwrap_or("");
    if kind.starts_with("notif.") || kind.starts_with("sms.") || kind.starts_with("call.") || kind.starts_with("screen.") || kind.starts_with("hp.") || kind.starts_with("phone.") {
        let _ = st.app.emit("eco-msg", raw.to_string());
        return;
    }
    if v["type"] == "clip.set" {
        if let Some(t) = v["payload"]["text"].as_str() {
            *st.last.lock().unwrap() = hash(t);
            let _ = st.app.emit("eco-clip", json!({ "from": "phone", "text": t }).to_string());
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
    let identity = load_identity();
    let code = identity.code.clone();
    let ip = local_ip_address::local_ip().map(|i| i.to_string()).unwrap_or_else(|_| "127.0.0.1".into());
    let address = format!("{ip}:{PORT}");
    // If Tailscale is installed, its address (100.64.0.0/10) lets the phone connect over mobile data.
    let alt = local_ip_address::list_afinet_netifas()
        .ok()
        .and_then(|v| {
            v.into_iter().find_map(|(_, ip)| match ip {
                std::net::IpAddr::V4(a) if a.octets()[0] == 100 && (a.octets()[1] & 0xC0) == 64 => {
                    Some(format!("{a}:{PORT}"))
                }
                _ => None,
            })
        })
        .unwrap_or_default();
    let alt_q = if alt.is_empty() { String::new() } else { format!("&alt={alt}") };
    let qr = qrcode::QrCode::new(format!("nothingeco://{address}/{code}?fp={}{alt_q}", identity.fp))
        .map(|q| q.render::<qrcode::render::svg::Color>().min_dimensions(200, 200).build())
        .unwrap_or_default();
    let info = PairingInfo { address, alt, code: code.clone(), qr };
    let (tx, _) = broadcast::channel::<String>(32);

    tauri::Builder::default()
        .manage(info)
        .invoke_handler(tauri::generate_handler![get_pairing, open_folder, send_files, to_phone, popup_show, popup_hide, pc_headphones])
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
                offers: Arc::new(Mutex::new(HashMap::new())),
            };
            app.manage(st.clone());
            watch_clipboard(st.clone());
            tauri::async_runtime::spawn(serve(st, identity));
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("Nothing Eco failed to start");
}
