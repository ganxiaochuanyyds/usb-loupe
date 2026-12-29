// The GUI owns the only MCP server. Stdio transports are disposable, and
// terminate on socket EOF even when the client leaves stdin open.
use super::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use std::{
    fs,
    io::{BufRead, BufReader},
    path::PathBuf,
};
// Clockwise quarter turns, initialized to the same default as the viewer.
pub static ROTATION: AtomicU32 = AtomicU32::new(2);

fn oriented_jpeg(bytes: Vec<u8>, turns: u32) -> image::ImageResult<Vec<u8>> {
    use image::{codecs::jpeg::JpegEncoder, ImageFormat, ImageReader, Limits};
    if turns == 0 {
        return Ok(bytes);
    }
    let mut reader = ImageReader::with_format(io::Cursor::new(bytes), ImageFormat::Jpeg);
    let mut limits = Limits::default();
    limits.max_image_width = Some(1920);
    limits.max_image_height = Some(1080);
    reader.limits(limits);
    let raw = reader.decode()?;
    let view = match turns {
        1 => raw.rotate90(),
        2 => raw.rotate180(),
        _ => raw.rotate270(),
    };
    let mut jpeg = Vec::new();
    JpegEncoder::new_with_quality(&mut jpeg, 95).encode_image(&view)?;
    Ok(jpeg)
}

fn camera_point(x: f64, y: f64, turns: u32) -> (f64, f64) {
    match turns {
        1 => (y, 1. - x),
        2 => (1. - x, 1. - y),
        3 => (1. - y, x),
        _ => (x, y),
    }
}
#[cfg(unix)]
fn path() -> PathBuf {
    PathBuf::from(std::env::var_os("HOME").unwrap()).join("Library/Caches/dev.cat.loupe/mcp.sock")
}
#[cfg(windows)]
fn path() -> PathBuf {
    let base = std::env::var_os("LOCALAPPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(crate::app_data_dir);
    base.join("dev.cat.loupe").join("mcp.addr")
}
pub struct Server(PathBuf);
impl Drop for Server {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}
fn serve_client<S: Read + Write>(
    stream: S,
    frame: Frame,
    cmd: Arc<AtomicU32>,
    flags: Arc<AtomicI32>,
) {
    let mut reader = BufReader::new(stream);
    loop {
        let mut buf = String::new();
        if !matches!(
            reader.by_ref().take(65537).read_line(&mut buf),
            Ok(1..=65536)
        ) {
            break;
        }
        let Ok(q) = serde_json::from_str::<Value>(&buf) else {
            continue;
        };
        let Some(id) = q.get("id") else { continue };
        let result = match q["method"].as_str().unwrap_or_default() {
            "initialize" => {
                let v = match q["params"]["protocolVersion"].as_str() {
                    Some(v @ ("2024-11-05" | "2025-03-26" | "2025-06-18" | "2025-11-25")) => v,
                    _ => "2025-06-18",
                };
                json!({"protocolVersion":v,"capabilities":{"tools":{}},"serverInfo":{"name":"loupe","version":env!("CARGO_PKG_VERSION")}})
            }
            "ping" => json!({}),
            "tools/list" => json!({"tools":tools()}),
            "tools/call" => call(&q["params"], &frame, &cmd, flags.load(SeqCst)),
            _ => {
                if writeln!(
                    reader.get_mut(),
                    "{}",
                    json!({"jsonrpc":"2.0","id":id,"error":{"code":-32601,"message":"Method not found"}})
                )
                .is_err()
                {
                    break;
                }
                continue;
            }
        };
        if writeln!(
            reader.get_mut(),
            "{}",
            json!({"jsonrpc":"2.0","id":id,"result":result})
        )
        .is_err()
        {
            break;
        }
    }
}
#[cfg(unix)]
pub fn bridge() -> io::Result<()> {
    use std::os::unix::net::UnixStream;
    let mut conn = UnixStream::connect(path())
        .map_err(|_| io::Error::other("请先打开微镜，再重新连接 MCP"))?;
    let mut write = conn.try_clone()?;
    thread::spawn(move || {
        let _ = io::copy(&mut io::stdin().lock(), &mut write);
        let _ = write.shutdown(std::net::Shutdown::Write);
    });
    io::copy(&mut conn, &mut io::stdout().lock())?;
    Ok(())
}
#[cfg(windows)]
pub fn bridge() -> io::Result<()> {
    let text = fs::read_to_string(path())
        .map_err(|_| io::Error::other("请先打开微镜，再重新连接 MCP"))?;
    let mut parts = text.split_whitespace();
    let port: u16 = parts
        .next()
        .and_then(|s| s.parse().ok())
        .ok_or_else(|| io::Error::other("请先打开微镜，再重新连接 MCP"))?;
    let token = parts
        .next()
        .ok_or_else(|| io::Error::other("请先打开微镜，再重新连接 MCP"))?;
    let mut conn = TcpStream::connect(("127.0.0.1", port))
        .map_err(|_| io::Error::other("请先打开微镜，再重新连接 MCP"))?;
    let _ = conn.set_nodelay(true);
    writeln!(conn, "AUTH {token}")?;
    conn.flush()?;
    let mut write = conn.try_clone()?;
    thread::spawn(move || {
        let _ = io::copy(&mut io::stdin().lock(), &mut write);
        let _ = write.shutdown(std::net::Shutdown::Write);
    });
    io::copy(&mut conn, &mut io::stdout().lock())?;
    Ok(())
}
type Frame = Arc<Mutex<Vec<u8>>>;
#[cfg(unix)]
pub fn serve(frame: Frame, cmd: Arc<AtomicU32>, flags: Arc<AtomicI32>) -> io::Result<Server> {
    use std::os::unix::{
        fs::DirBuilderExt,
        net::{UnixListener, UnixStream},
    };
    let p = path();
    fs::DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(p.parent().unwrap())?;
    if UnixStream::connect(&p).is_ok() {
        return Err(io::Error::other("微镜已运行"));
    }
    if p.exists() {
        fs::remove_file(&p)?;
    }
    let l = UnixListener::bind(&p)?;
    thread::spawn(move || {
        for s in l.incoming().flatten() {
            let (frame, cmd, flags) = (frame.clone(), cmd.clone(), flags.clone());
            thread::spawn(move || serve_client(s, frame, cmd, flags));
        }
    });
    Ok(Server(p))
}
#[cfg(windows)]
pub fn serve(frame: Frame, cmd: Arc<AtomicU32>, flags: Arc<AtomicI32>) -> io::Result<Server> {
    use std::net::TcpListener;
    let p = path();
    fs::create_dir_all(p.parent().unwrap())?;
    if let Ok(old) = fs::read_to_string(&p) {
        if let Some(port) = old.split_whitespace().next().and_then(|s| s.parse::<u16>().ok()) {
            if TcpStream::connect_timeout(&std::net::SocketAddr::from(([127, 0, 0, 1], port)), Duration::from_millis(200)).is_ok() {
                return Err(io::Error::other("微镜已运行"));
            }
        }
        let _ = fs::remove_file(&p);
    }
    let l = TcpListener::bind(("127.0.0.1", 0))?;
    let port = l.local_addr()?.port();
    let mut raw = [0u8; 16];
    getrandom::getrandom(&mut raw).map_err(|_| io::Error::other("OS randomness"))?;
    let token: String = raw.iter().map(|b| format!("{b:02x}")).collect();
    fs::write(&p, format!("{port} {token}\n"))?;
    let expected = format!("AUTH {token}");
    thread::spawn(move || {
        for s in l.incoming().flatten() {
            let (frame, cmd, flags, expected) =
                (frame.clone(), cmd.clone(), flags.clone(), expected.clone());
            thread::spawn(move || {
                let _ = s.set_nodelay(true);
                let _ = s.set_read_timeout(Some(Duration::from_secs(2)));
                let mut reader = BufReader::new(s);
                let mut auth = String::new();
                if !matches!(reader.by_ref().take(256).read_line(&mut auth), Ok(1..=255))
                    || auth.trim_end_matches(['\r', '\n']) != expected
                {
                    return;
                }
                let s = reader.into_inner();
                let _ = s.set_read_timeout(None);
                serve_client(s, frame, cmd, flags);
            });
        }
    });
    Ok(Server(p))
}
fn tools() -> Vec<Value> {
    let coord = json!({"type":"number","minimum":0,"maximum":1});
    [
 ("loupe_status","读取实时连接、镜头、对焦及补光状态",json!({}),vec![]),
 ("loupe_frame","仅在用户要求查看时获取实时全幅 JPEG，方向跟随 Mac 预览，忽略定格、缩放和平移。可能包含私密信息。",json!({}),vec![]),
 ("loupe_focus","按当前 loupe_frame 图片方向指定对焦点，左上角为 (0,0)，右下角为 (1,1)",json!({"x":coord,"y":coord}),vec!["x","y"]),
 ("loupe_lens","选择自动微距、主摄或长焦，使用 status 确认实际镜头",json!({"lens":{"type":"string","enum":["main","macro","auto"]}}),vec!["lens"]),
 ("loupe_light","设置手机补光灯开关",json!({"on":{"type":"boolean"}}),vec!["on"])
 ].into_iter().map(|(name,description,properties,required)|json!({"name":name,"description":description,"inputSchema":{"type":"object","properties":properties,"required":required,"additionalProperties":false}})).collect()
}
fn msg(t: &str, err: bool) -> Value {
    json!({"isError":err,"content":[{"type":"text","text":t}]})
}
fn call(p: &Value, frame: &Frame, cmd: &AtomicU32, f: i32) -> Value {
    let a = &p["arguments"];
    let name = p["name"].as_str().unwrap_or_default();
    if name == "loupe_status" {
        let mut status = if f < 0 {
            json!({"connected":false})
        } else {
            json!({"connected":true,"rotationDegrees":ROTATION.load(SeqCst)*90,"phoneMic":f&1024!=0,"transport":if f&512!=0{"lan"}else if f&256!=0{"wifi"}else{"usb"},"telephotoAvailable":f&128!=0,"autoMacro":f&4096!=0,"autoMacroAvailable":if f&512!=0{Some(f&8192!=0)}else{None},"macroRequested":f&16!=0,"activeLens":if f&32!=0{"telephoto"}else{"main"},"torch":f&4!=0,"focus":if f&8!=0{"locked"}else if f&64!=0{"failed"}else{"auto"}})
        };
        if f >= 0 {
            if (f >> 15) & 31 != 0 {
                status["targetFps"] = json!((f >> 15) & 31);
            }
            status["codec"] = json!(if f & 16384 != 0 { "H.264" } else { "JPEG" });
            let (bits, step) = exposure_meta(&frame.lock().unwrap());
            if bits != 0 {
                status["exposure"] = json!({
                    "baseEV": ((bits&63) as i32-31) as f64 * step as f64/1000.,
                    "currentEV": ((bits>>21&63) as i32-31) as f64 * step as f64/1000.,
                    "aeLock":bits&64!=0, "awbLock":bits&128!=0, "antiGlare":bits&256!=0,
                    "aeLockAvailable":bits&512!=0, "awbLockAvailable":bits&1024!=0
                });
            }
        }
        return msg(&status.to_string(), false);
    }
    if f < 0 {
        return msg("手机未连接", true);
    }
    let code = match name {
        "loupe_frame" => {
            let data = frame.lock().unwrap().clone();
            if data.is_empty() {
                return msg("无实时画面", true);
            }
            let Ok(data) = oriented_jpeg(data, ROTATION.load(SeqCst)) else {
                return msg("画面旋转失败，请重新取帧", true);
            };
            return json!({"content":[{"type":"image","mimeType":"image/jpeg","data":STANDARD.encode(data)}]});
        }
        "loupe_focus" => {
            let (Some(x), Some(y)) = (a["x"].as_f64(), a["y"].as_f64()) else {
                return msg("需要 x 和 y", true);
            };
            if !(0.0..=1.).contains(&x) || !(0.0..=1.).contains(&y) {
                return msg("坐标超出范围", true);
            }
            let (x, y) = camera_point(x, y, ROTATION.load(SeqCst));
            4 | (((x * 255.).round() as u32) << 8) | (((y * 255.).round() as u32) << 16)
        }
        "loupe_light" if f & 2 != 0 => match a["on"].as_bool() {
            Some(on) if on == (f & 4 != 0) => return msg("已处于目标状态", false),
            Some(_) => 2,
            None => return msg("需要 on", true),
        },
        "loupe_lens" => match a["lens"].as_str() {
            Some("auto") if f & 128 != 0 && (f & 512 == 0 || f & 8192 != 0) => 12,
            Some("macro") if f & 128 != 0 => 5,
            Some("main") => 6,
            _ => return msg("不支持该镜头", true),
        },
        _ => return msg("工具不可用", true),
    };
    if cmd.compare_exchange(1, code, SeqCst, SeqCst).is_err() {
        return msg("请稍后再试", true);
    }
    msg("指令已排队，请用 loupe_status 核实", false)
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{Rgb, RgbImage};
    #[test]
    fn frame_and_focus_agree_in_all_four_orientations() {
        let img = RgbImage::from_fn(96, 64, |x, y| {
            Rgb([
                if x < 48 { 20 } else { 225 },
                if y < 32 { 20 } else { 225 },
                40,
            ])
        });
        let mut src = Vec::new();
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut src, 95)
            .encode_image(&img)
            .unwrap();
        for turns in 0..4 {
            let dst = oriented_jpeg(src.clone(), turns).unwrap();
            let decoded = image::load_from_memory(&dst).unwrap().into_rgb8();
            assert_eq!(
                decoded.dimensions(),
                if turns % 2 == 0 { (96, 64) } else { (64, 96) }
            );
            let expected = [(0.25, 0.25), (0.25, 0.75), (0.75, 0.75), (0.75, 0.25)];
            assert_eq!(camera_point(0.25, 0.25, turns), expected[turns as usize]);
            for x in [0.25, 0.75] {
                for y in [0.25, 0.75] {
                    let (u, v) = camera_point(x, y, turns);
                    let original = img.get_pixel((u * 96.) as u32, (v * 64.) as u32);
                    let actual = decoded.get_pixel(
                        (x * decoded.width() as f64) as u32,
                        (y * decoded.height() as f64) as u32,
                    );
                    assert!(original
                        .0
                        .iter()
                        .zip(actual.0)
                        .all(|(a, b)| a.abs_diff(b) < 10));
                }
            }
        }
        assert!(oriented_jpeg(vec![0; 50], 2).is_err());
    }
}
