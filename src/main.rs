#![cfg_attr(all(target_os = "windows", not(debug_assertions)), windows_subsystem = "windows")]
mod lan;
mod mcp;
mod photo;
use std::{
    io::{self, Read, Write},
    net::TcpStream,
    path::PathBuf,
    process::Command,
    sync::{
        atomic::{AtomicI32, AtomicU32, Ordering::*},
        Arc, Mutex,
    },
    thread,
    time::Duration,
};

pub(crate) fn app_data_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Some(base) = std::env::var_os("APPDATA") {
            return PathBuf::from(base).join("dev.cat.loupe");
        }
        if let Some(home) = std::env::var_os("USERPROFILE") {
            return PathBuf::from(home).join("AppData/Roaming/dev.cat.loupe");
        }
        PathBuf::from(".").join("dev.cat.loupe")
    }
    #[cfg(not(target_os = "windows"))]
    {
        PathBuf::from(std::env::var_os("HOME").unwrap())
            .join("Library/Application Support/dev.cat.loupe")
    }
}

#[cfg(target_os = "windows")]
fn window_icon() -> Option<tao::window::Icon> {
    let img = image::load_from_memory(include_bytes!("../phone/res/drawable-nodpi/loupe.png"))
        .ok()?
        .into_rgba8();
    let (w, h) = img.dimensions();
    tao::window::Icon::from_rgba(img.into_raw(), w, h).ok()
}
use tao::{
    dpi::LogicalSize,
    event::{Event, WindowEvent},
    event_loop::{ControlFlow, EventLoopBuilder},
    window::WindowBuilder,
};
use wry::{http::Response, WebViewBuilder};

mod link;
use link::*;
fn exposure_meta(jpeg: &[u8]) -> (u32, u16) {
    if jpeg.len() < 14 || !jpeg.starts_with(&[255, 216, 255, 239, 0, 10, 76, 69]) {
        return (0, 0);
    }
    (
        u32::from_be_bytes(jpeg[8..12].try_into().unwrap()),
        u16::from_be_bytes(jpeg[12..14].try_into().unwrap()),
    )
}
fn read_frame(s: &mut impl Read) -> io::Result<(i32, Vec<u8>)> {
    let mut h = [0; 4];
    s.read_exact(&mut h)?;
    let flags = h[0] as i32 | ((h[1] as i32 & 0xe0) << 5);
    h[1] &= 31;
    h[0] = 0;
    let n = u32::from_be_bytes(h) as usize;
    if !(4..=8_000_000).contains(&n) {
        return Err(io::Error::other("invalid frame size"));
    }
    let mut buf = vec![0; n];
    s.read_exact(&mut buf)?;
    if !buf.starts_with(&[255, 216]) || !buf.ends_with(&[255, 217]) {
        return Err(io::Error::other("invalid jpeg"));
    }
    Ok((flags, buf))
}
fn stream(
    dev: &Device,
    hub: &lan::Hub,
    mode: &AtomicU32,
    selected: u32,
    cmd: &AtomicU32,
    mut show: impl FnMut(i32, Vec<u8>),
) -> io::Result<()> {
    let port = dev
        .run(&["forward", "tcp:0", "localabstract:dev.cat.loupe.v1"])?
        .parse::<u16>()
        .map_err(io::Error::other)?;
    let _guard = Forward(dev, format!("tcp:{port}"));
    let mut s = TcpStream::connect(("127.0.0.1", port))?;
    s.set_read_timeout(Some(Duration::from_secs(2)))?;
    s.set_nodelay(true)?;
    // Keep one extra frame in flight on Wi-Fi to overlap the network round trip.
    s.write_all(&[if dev.wifi { 7 } else { 8 }])?;
    if dev.wifi {
        s.write_all(&[1])?;
    }

    loop {
        if hub.live.load(SeqCst) || selected != mode.load(SeqCst) {
            return Err(io::Error::other("changed transport"));
        }
        let (flags, data) = read_frame(&mut s)?;
        show(i32::from(flags) | if dev.wifi { WIFI } else { 0 }, data);
        let c = cmd
            .fetch_update(SeqCst, SeqCst, |v| (v != 9).then_some(1))
            .unwrap_or(9);
        s.write_all(&c.to_le_bytes()[..if matches!(c & 255, 4 | 13) { 3 } else { 1 }])?;
        if c == 9 {
            return Ok(());
        }
    }
}
fn main() {
    if std::env::args().nth(1).as_deref() == Some("--mcp") {
        if let Err(e) = mcp::bridge() {
            eprintln!("{e}");
            std::process::exit(1)
        }
        return;
    }
    let el = EventLoopBuilder::<i32>::with_user_event().build();
    let _ = photo::EVENTS.set(el.create_proxy());
    #[allow(unused_mut)]
    let mut wb = WindowBuilder::new()
        .with_title("微镜  ·  Loupe")
        .with_inner_size(LogicalSize::new(1140., 756.))
        .with_min_inner_size(LogicalSize::new(740., 510.));
    #[cfg(target_os = "windows")]
    if let Some(icon) = window_icon() {
        wb = wb.with_window_icon(Some(icon));
    }
    let win = wb.build(&el).unwrap();
    let frame = Arc::new(Mutex::new(Vec::new()));
    let cmd = Arc::new(AtomicU32::new(1));
    let state = Arc::new(AtomicI32::new(-1));
    let server = mcp::serve(frame.clone(), cmd.clone(), state.clone()).expect("微镜 MCP");
    let (slot, c, proxy) = (frame.clone(), cmd.clone(), el.create_proxy());
    let mode = Arc::new(AtomicU32::new(AUTO));
    let route = mode.clone();
    let data_dir = app_data_dir();
    let hub = lan::Hub::new(data_dir.clone(), false);
    let receiver = hub.clone();
    let ui = el.create_proxy();
    let qr = Arc::new(Mutex::new(String::new()));
    let code = qr.clone();
    let mut since = std::time::Instant::now();
    let mut received_count = 0;
    // Coalesce preview ticks while the UI is busy. Shutter and disconnect events
    // retain their own queue entries.
    let pending = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let queued = pending.clone();
    let latest = state.clone();
    let worker = thread::spawn(move || 'retry: loop {
        if c.load(SeqCst) == 9 {
            break;
        }
        if receiver.live.load(SeqCst) {
            let received = {
                let guard = receiver.frame.lock().unwrap();
                let (mut slot, _) = receiver
                    .changed
                    .wait_timeout_while(guard, Duration::from_millis(250), |data| {
                        data.is_none() && receiver.live.load(SeqCst)
                    })
                    .unwrap();
                slot.take()
            };
            if let Some(msg) = received {
                received_count += 1;
                if since.elapsed().as_secs() >= 5 {
                    eprintln!(
                        "decoded packets {:.1} FPS",
                        received_count as f32 / since.elapsed().as_secs_f32()
                    );
                    received_count = 0;
                    since = std::time::Instant::now();
                }

                let f = msg[0] as i32
                    | 512
                    | ((msg[3] as i32 & 128) << 7)
                    | ((msg[3] as i32 & 31) << 15)
                    | ((msg[1] as i32 & 1) << 10)
                    | ((msg[2] as i32 & 1) << 11)
                    | ((msg[1] as i32 & 6) << 11);
                {
                    let mut jpeg = slot.lock().unwrap();
                    jpeg.clear();
                    jpeg.extend_from_slice(&msg[4..]);
                }
                state.store(f, SeqCst);
                if f & 2048 != 0 || !queued.swap(true, SeqCst) {
                    let _ = proxy.send_event(f);
                }
            }
            if let Ok(v) = c.fetch_update(SeqCst, SeqCst, |v| {
                if v == 1 || v == 9 {
                    None
                } else {
                    Some(1)
                }
            }) {
                receiver.cmd.store(v, SeqCst)
            }
            continue;
        }
        if state.load(SeqCst) >= 0 {
            state.store(-1, SeqCst);
            slot.lock().unwrap().clear();
            let _ = proxy.send_event(-1);
        }
        let selected = route.load(SeqCst);
        for dev in if selected == 3 || (selected == AUTO && receiver.paired()) {
            vec![]
        } else {
            devices(selected).unwrap_or_default()
        } {
            if c.load(SeqCst) == 9 {
                break 'retry;
            }
            if receiver.live.load(SeqCst) {
                continue 'retry;
            }
            if stream(&dev, &receiver, &route, selected, &c, |f, data| {
                *slot.lock().unwrap() = data;
                state.store(f, SeqCst);
                if f & 2048 != 0 || !queued.swap(true, SeqCst) {
                    let _ = proxy.send_event(f);
                }
            })
            .is_ok()
            {
                break 'retry;
            }
            state.store(-1, SeqCst);
            slot.lock().unwrap().clear();
            if selected != route.load(SeqCst) {
                continue 'retry;
            }
        }
        let _ = proxy.send_event(-1);
        for _ in 0..10 {
            if receiver.live.load(SeqCst) || c.load(SeqCst) == 9 || selected != route.load(SeqCst) {
                break;
            }
            thread::sleep(Duration::from_millis(100));
        }
    });
    let mut handle = Some(worker);
    let ctrl = cmd.clone();
    let preview = frame.clone();
    #[cfg(target_os = "windows")]
    let mut web_context = wry::WebContext::new(Some(data_dir.join("webview2")));
    #[cfg(target_os = "windows")]
    let webview_builder = WebViewBuilder::new_with_web_context(&mut web_context);
    #[cfg(not(target_os = "windows"))]
    let webview_builder = WebViewBuilder::new();
    let view = webview_builder
        .with_custom_protocol("loupe".into(), move |_, req| {
            let (mime, data) = if req.uri().path() == "/frame" {
                ("image/jpeg", frame.lock().unwrap().clone())
            } else if req.uri().path() == "/logo" {
                (
                    "image/png",
                    include_bytes!("../phone/res/drawable-nodpi/loupe.png").to_vec(),
                )
            } else {
                (
                    "text/html; charset=utf-8",
                    include_bytes!("view.html").to_vec(),
                )
            };
            Response::builder()
                .header("Content-Type", mime)
                .header("Cache-Control", "no-store")
                .body(data.into())
                .unwrap()
        })
        .with_ipc_handler(move |r| match r.body().as_str() {
            "voiceOn" => ctrl.store(10, SeqCst),
            "voiceOff" => ctrl.store(11, SeqCst),
            "direct" => mode.store(3, SeqCst),
            "checkPort" => {
                if hub.failed.load(SeqCst) {
                    let _ = ui.send_event(-35);
                }
            }
            "invite" => {
                if hub.live.load(SeqCst) {
                    let _ = ui.send_event(-33);
                    return;
                }
                let ticket = hub.invite();
                if ticket.is_empty() {
                    let _ = ui.send_event(-32);
                    return;
                }
                if let Ok(q) = qrcode::QrCode::new(ticket.as_bytes()) {
                    *code.lock().unwrap() = q
                        .render::<qrcode::render::svg::Color>()
                        .min_dimensions(360, 360)
                        .build();
                    let _ = ui.send_event(-30);
                }
            }
            "cancel" => {
                hub.cancel();
                code.lock().unwrap().clear();
            }
            "forget" => {
                hub.forget();
                code.lock().unwrap().clear();
                let _ = ui.send_event(-31);
            }
            "paired" => {
                let state = if hub.live.load(SeqCst) {
                    -33
                } else if hub.paired() {
                    -36
                } else {
                    -34
                };
                let _ = ui.send_event(state);
            }
            msg if msg.starts_with("rotation ") => {
                if let Ok(turns @ 0..=3) = msg[9..].parse::<u32>() {
                    mcp::ROTATION.store(turns, SeqCst);
                }
            }
            "album" => photo::reveal(),
            data if data.starts_with("save ") => photo::save(&data[5..]),
            "auto" => mode.store(AUTO, SeqCst),
            "wifi" => mode.store(WIRELESS, SeqCst),
            "usb" => mode.store(USB, SeqCst),
            "start" => {
                let selected = mode.load(SeqCst);
                thread::spawn(move || {
                    for dev in devices(selected).unwrap_or_default() {
                        if dev
                            .run(&["shell", "am", "start", "-n", "dev.cat.loupe/.Lens"])
                            .is_ok()
                        {
                            break;
                        }
                    }
                });
            }
            "autoLens" => ctrl.store(12, SeqCst),
            "macro" => ctrl.store(5, SeqCst),
            "main" => ctrl.store(6, SeqCst),
            msg if msg.starts_with("point ") => {
                if let Ok(v) = msg[6..].parse::<u32>() {
                    if v <= 65535 {
                        ctrl.store(4 | (v << 8), SeqCst)
                    }
                }
            }
            msg if msg.starts_with("exposure ") => {
                if let Ok(v) = msg[9..].parse::<u32>() {
                    if v <= 511 {
                        ctrl.store(13 | (v << 8), SeqCst)
                    }
                }
            }
            "focus" => ctrl.store(3, SeqCst),
            "light" => ctrl.store(2, SeqCst),
            msg if msg.starts_with("stats ") => eprintln!("{}", msg),
            _ => {}
        })
        .with_url("loupe://localhost/")
        .build(&win)
        .unwrap();
    el.run(move |event, _, flow| {
        *flow = ControlFlow::Wait;
        let _keep = &server;
        match event {
            Event::UserEvent(-30) => {
                let svg = qr.lock().unwrap().clone();
                let _ = view.evaluate_script(&format!(
                    "window.pairCode?.({})",
                    serde_json::to_string(&svg).unwrap()
                ));
            }
            Event::UserEvent(n) if n <= -10 => {
                let _ = view.evaluate_script(&format!("window.action?.({})", -n));
            }
            Event::UserEvent(mut f) => {
                if f >= 0 && f & 2048 == 0 {
                    pending.store(false, SeqCst);
                    let value = latest.load(SeqCst);
                    f = if value < 0 { -1 } else { value & !2048 };
                }
                let (settings, step) = exposure_meta(&preview.lock().unwrap());
                let _ = view.evaluate_script(&format!("window.tick?.({f},{settings},{step})"));
            }
            Event::WindowEvent {
                event: WindowEvent::CloseRequested,
                ..
            } => {
                cmd.store(9, SeqCst);
                if let Some(h) = handle.take() {
                    for _ in 0..120 {
                        if h.is_finished() {
                            break;
                        }
                        thread::sleep(Duration::from_millis(10));
                    }
                }
                *flow = ControlFlow::Exit;
            }
            _ => {}
        }
    })
}
#[test]
fn framing() {
    assert_eq!(
        read_frame(&mut &[3, 0xe0, 0, 4, 255, 216, 255, 217][..])
            .unwrap()
            .0,
        3 | 1024 | 2048 | 4096
    );
    assert!(read_frame(&mut &[0, 255, 255, 255][..]).is_err());
    assert!(read_frame(&mut &[0, 0, 0, 4, 255][..]).is_err());
    assert_eq!(
        read_frame(&mut &[3, 0, 0, 4, 255, 216, 255, 217][..])
            .unwrap()
            .0,
        3
    );
}

#[test]
fn exposure_metadata_survives_adb_framing() {
    let packet = [
        3, 0, 0, 16, 255, 216, 255, 239, 0, 10, 76, 69, 1, 2, 3, 4, 0, 167, 255, 217,
    ];
    let (_, jpeg) = read_frame(&mut &packet[..]).unwrap();
    assert_eq!(exposure_meta(&jpeg), (0x01020304, 167));
    assert_eq!(exposure_meta(&jpeg[..13]), (0, 0));
    assert_eq!(exposure_meta(&[255, 216, 255, 217]), (0, 0));
}

#[cfg(target_vendor = "apple")]
#[test]
#[ignore = "requires synthetic sample from Android PowerCheck"]
fn android_avc_sample() {
    let bytes = std::fs::read("out/synthetic.h264").unwrap();
    let mut packet = vec![
        1, 0, 1, 128, 255, 216, 255, 239, 0, 10, 76, 69, 1, 2, 3, 4, 0, 167, 7, 128, 4, 56,
    ];
    packet.extend(bytes);
    for _ in 0..4 {
        let result = lan::apple::decode(&packet).expect("VideoToolbox decoder");
        assert_eq!(result[..18], packet[..18]);
        assert_eq!(exposure_meta(&result[4..]), (0x1020304, 167));
        let image = image::load_from_memory(&result[4..]).unwrap().to_rgb8();
        assert_eq!(image.dimensions(), (1920, 1080));
        assert!(image.get_pixel(100, 100).0[0].abs_diff(150) < 22);
    }
}
